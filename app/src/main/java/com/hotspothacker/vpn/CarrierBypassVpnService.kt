package com.hotspothacker.vpn

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.*
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.*
import java.util.concurrent.ConcurrentHashMap

/**
 * VPN-based carrier bypass service.
 *
 * Creates a TUN interface that intercepts all outgoing IP packets and:
 *   1. Normalizes TTL to 64 (phone's native TTL — eliminates the TTL=63 tethering signal)
 *   2. Forwards each connection via a protected socket (bypasses the VPN loop)
 *      so the carrier sees connections originating from the phone's own network stack.
 *
 * On devices where Android routes hotspot traffic through the VPN TUN interface,
 * this also normalizes traffic from tethered devices such as Roku TVs.
 */
class CarrierBypassVpnService : VpnService() {

    // ---------- connection key (string-based to avoid ByteArray equality issues) ----------
    data class ConnKey(val srcIp: String, val srcPort: Int, val dstIp: String, val dstPort: Int)

    inner class TcpConn(
        val socket: Socket,
        @Volatile var ourSeq: Long,
        @Volatile var theirSeq: Long
    )

    // ---------- state ----------
    private var vpnIface: ParcelFileDescriptor? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val tcpConns = ConcurrentHashMap<ConnKey, TcpConn>()
    private val tunLock = Any()

    companion object {
        const val ACTION_START = "com.hotspothacker.START_VPN"
        const val ACTION_STOP  = "com.hotspothacker.STOP_VPN"
        @Volatile var isRunning = false

        // TCP flags
        private const val F_FIN     = 0x01
        private const val F_SYN     = 0x02
        private const val F_RST     = 0x04
        private const val F_ACK     = 0x10
        private const val F_SYN_ACK = F_SYN or F_ACK
        private const val F_FIN_ACK = F_FIN or F_ACK
    }

    // ---------- lifecycle ----------
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startVpn()
            ACTION_STOP  -> stopVpn()
        }
        return START_STICKY
    }

    private fun startVpn() {
        if (isRunning) return
        val iface = Builder()
            .setSession("HotspotHacker Bypass")
            .addAddress("10.233.0.1", 28)
            .addDnsServer("8.8.8.8")
            .addDnsServer("8.8.4.4")
            .addRoute("0.0.0.0", 0)
            .setMtu(1500)
            .addDisallowedApplication(packageName) // exclude self to prevent routing loops
            .establish() ?: return

        vpnIface = iface
        isRunning = true
        scope.launch { packetLoop(iface) }
    }

    fun stopVpn() {
        isRunning = false
        scope.cancel()
        tcpConns.values.forEach { runCatching { it.socket.close() } }
        tcpConns.clear()
        vpnIface?.close()
        vpnIface = null
        stopSelf()
    }

    override fun onDestroy() { stopVpn(); super.onDestroy() }

    // ---------- main packet loop ----------
    private suspend fun packetLoop(iface: ParcelFileDescriptor) = withContext(Dispatchers.IO) {
        val inp = FileInputStream(iface.fileDescriptor)
        val out = FileOutputStream(iface.fileDescriptor)
        val buf = ByteArray(32767)
        while (isActive && isRunning) {
            val len = inp.read(buf)
            if (len <= 0) { delay(1); continue }
            handleIpPacket(buf.copyOf(len), out)
        }
    }

    // ---------- IP dispatch ----------
    private suspend fun handleIpPacket(pkt: ByteArray, tun: FileOutputStream) {
        if (pkt.size < 20) return
        if ((pkt[0].toInt() and 0xF0) != 0x40) return // IPv4 only
        val ihl   = (pkt[0].toInt() and 0x0F) * 4
        val proto = pkt[9].toInt() and 0xFF
        val srcIp = pkt.copyOfRange(12, 16)
        val dstIp = pkt.copyOfRange(16, 20)

        // ← Core carrier-bypass: normalize TTL to phone's native value
        pkt[8] = 64
        fixIpChecksum(pkt, ihl)

        when (proto) {
            6  -> handleTcp(pkt, ihl, srcIp, dstIp, tun)
            17 -> handleUdp(pkt, ihl, srcIp, dstIp, tun)
        }
    }

    // ---------- TCP ----------
    private suspend fun handleTcp(
        pkt: ByteArray, ihl: Int,
        srcIp: ByteArray, dstIp: ByteArray,
        tun: FileOutputStream
    ) {
        if (pkt.size < ihl + 20) return
        val srcPort  = ru16(pkt, ihl)
        val dstPort  = ru16(pkt, ihl + 2)
        val seqNum   = ru32(pkt, ihl + 4)
        val dataOff  = (pkt[ihl + 12].toInt() and 0xF0) shr 2
        val flags    = pkt[ihl + 13].toInt() and 0xFF
        val isSyn    = flags and F_SYN != 0
        val isAck    = flags and F_ACK != 0
        val isFin    = flags and F_FIN != 0
        val isRst    = flags and F_RST != 0
        val key      = ConnKey(ip4(srcIp), srcPort, ip4(dstIp), dstPort)

        if (isSyn && !isAck) {
            // ── New connection ──────────────────────────────────────────────
            val sock = Socket()
            protect(sock) // prevents this socket from going back through VPN
            try {
                sock.connect(InetSocketAddress(InetAddress.getByAddress(dstIp), dstPort), 5000)
            } catch (e: Exception) {
                sock.runCatching { close() }
                val rst = tcpPkt(dstIp, dstPort, srcIp, srcPort, 0L, seqNum + 1, F_RST)
                synchronized(tunLock) { tun.write(rst) }
                return
            }

            val conn = TcpConn(sock, ourSeq = 0x4A3B2C1DL, theirSeq = seqNum + 1)
            tcpConns[key] = conn

            // SYN-ACK
            synchronized(tunLock) {
                tun.write(tcpPkt(dstIp, dstPort, srcIp, srcPort, conn.ourSeq, conn.theirSeq, F_SYN_ACK))
            }
            conn.ourSeq++

            // Coroutine: read from real socket, write to TUN
            scope.launch {
                val buf = ByteArray(4096)
                try {
                    val ins = sock.getInputStream()
                    while (isActive) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        val data = buf.copyOf(n)
                        synchronized(tunLock) {
                            tun.write(tcpPkt(dstIp, dstPort, srcIp, srcPort,
                                conn.ourSeq, conn.theirSeq, F_ACK, data))
                        }
                        conn.ourSeq += n
                    }
                } catch (_: Exception) {
                } finally {
                    runCatching {
                        synchronized(tunLock) {
                            tun.write(tcpPkt(dstIp, dstPort, srcIp, srcPort,
                                conn.ourSeq, conn.theirSeq, F_FIN_ACK))
                        }
                    }
                    tcpConns.remove(key)
                    sock.runCatching { close() }
                }
            }
        } else {
            val conn = tcpConns[key] ?: return
            when {
                isRst || isFin -> {
                    conn.socket.runCatching { close() }
                    tcpConns.remove(key)
                }
                isAck -> {
                    val dataStart = ihl + dataOff
                    val dataLen = pkt.size - dataStart
                    if (dataLen > 0) {
                        conn.theirSeq += dataLen
                        conn.socket.getOutputStream().apply {
                            write(pkt, dataStart, dataLen)
                            flush()
                        }
                        synchronized(tunLock) {
                            tun.write(tcpPkt(dstIp, dstPort, srcIp, srcPort,
                                conn.ourSeq, conn.theirSeq, F_ACK))
                        }
                    }
                }
            }
        }
    }

    // ---------- UDP (DNS + others) ----------
    private fun handleUdp(
        pkt: ByteArray, ihl: Int,
        srcIp: ByteArray, dstIp: ByteArray,
        tun: FileOutputStream
    ) {
        if (pkt.size < ihl + 8) return
        val srcPort = ru16(pkt, ihl)
        val dstPort = ru16(pkt, ihl + 2)
        val dataLen = ru16(pkt, ihl + 4) - 8
        if (dataLen <= 0) return
        val data = pkt.copyOfRange(ihl + 8, ihl + 8 + dataLen)

        scope.launch(Dispatchers.IO) {
            try {
                val ds = DatagramSocket()
                protect(ds)
                ds.soTimeout = 3000
                ds.send(DatagramPacket(data, data.size,
                    InetAddress.getByAddress(dstIp), dstPort))
                val rb = ByteArray(4096)
                val rp = DatagramPacket(rb, rb.size)
                ds.receive(rp)
                ds.close()
                val resp = udpPkt(dstIp, dstPort, srcIp, srcPort, rb.copyOf(rp.length))
                synchronized(tunLock) { tun.write(resp) }
            } catch (_: Exception) { }
        }
    }

    // ---------- packet builders ----------
    private fun tcpPkt(
        sIp: ByteArray, sPort: Int,
        dIp: ByteArray, dPort: Int,
        seq: Long, ack: Long,
        flags: Int,
        data: ByteArray = ByteArray(0)
    ): ByteArray {
        val total = 40 + data.size
        val p = ByteArray(total)
        // IP header
        p[0] = 0x45.toByte(); p[8] = 64; p[9] = 6
        wu16(p, 2, total)
        System.arraycopy(sIp, 0, p, 12, 4)
        System.arraycopy(dIp, 0, p, 16, 4)
        fixIpChecksum(p, 20)
        // TCP header
        wu16(p, 20, sPort); wu16(p, 22, dPort)
        wu32(p, 24, seq);    wu32(p, 28, ack)
        p[32] = 0x50.toByte()          // data offset = 5 (20 bytes)
        p[33] = flags.toByte()
        wu16(p, 34, 65535)             // window
        if (data.isNotEmpty()) System.arraycopy(data, 0, p, 40, data.size)
        fixTcpChecksum(p, 20, 20 + data.size)
        return p
    }

    private fun udpPkt(
        sIp: ByteArray, sPort: Int,
        dIp: ByteArray, dPort: Int,
        data: ByteArray
    ): ByteArray {
        val udpLen = 8 + data.size
        val p = ByteArray(20 + udpLen)
        p[0] = 0x45.toByte(); p[8] = 64; p[9] = 17
        wu16(p, 2, 20 + udpLen)
        System.arraycopy(sIp, 0, p, 12, 4)
        System.arraycopy(dIp, 0, p, 16, 4)
        fixIpChecksum(p, 20)
        wu16(p, 20, sPort); wu16(p, 22, dPort); wu16(p, 24, udpLen)
        System.arraycopy(data, 0, p, 28, data.size)
        fixUdpChecksum(p, 20, udpLen)
        return p
    }

    // ---------- checksum utilities ----------
    private fun fixIpChecksum(p: ByteArray, ihl: Int) {
        p[10] = 0; p[11] = 0
        var s = 0
        for (i in 0 until ihl step 2)
            s += (p[i].toInt() and 0xFF shl 8) or (p[i + 1].toInt() and 0xFF)
        while (s shr 16 != 0) s = (s and 0xFFFF) + (s shr 16)
        s = s.inv() and 0xFFFF
        p[10] = (s shr 8).toByte(); p[11] = (s and 0xFF).toByte()
    }

    private fun fixTcpChecksum(p: ByteArray, ihl: Int, tcpLen: Int) {
        p[ihl + 16] = 0; p[ihl + 17] = 0
        var s = pseudoSum(p, 6, tcpLen)
        var i = ihl
        while (i < ihl + tcpLen - 1) { s += (p[i].toInt() and 0xFF shl 8) or (p[i + 1].toInt() and 0xFF); i += 2 }
        if (tcpLen % 2 != 0) s += (p[ihl + tcpLen - 1].toInt() and 0xFF) shl 8
        while (s shr 16 != 0) s = (s and 0xFFFF) + (s shr 16)
        s = s.inv() and 0xFFFF
        p[ihl + 16] = (s shr 8).toByte(); p[ihl + 17] = (s and 0xFF).toByte()
    }

    private fun fixUdpChecksum(p: ByteArray, ihl: Int, udpLen: Int) {
        p[ihl + 6] = 0; p[ihl + 7] = 0
        var s = pseudoSum(p, 17, udpLen)
        var i = ihl
        while (i < ihl + udpLen - 1) { s += (p[i].toInt() and 0xFF shl 8) or (p[i + 1].toInt() and 0xFF); i += 2 }
        if (udpLen % 2 != 0) s += (p[ihl + udpLen - 1].toInt() and 0xFF) shl 8
        while (s shr 16 != 0) s = (s and 0xFFFF) + (s shr 16)
        s = s.inv() and 0xFFFF
        p[ihl + 6] = (s shr 8).toByte(); p[ihl + 7] = (s and 0xFF).toByte()
    }

    private fun pseudoSum(p: ByteArray, proto: Int, len: Int): Int {
        var s = 0
        for (i in 12..19 step 2) s += (p[i].toInt() and 0xFF shl 8) or (p[i + 1].toInt() and 0xFF)
        return s + proto + len
    }

    // ---------- helpers ----------
    private fun ru16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun ru32(b: ByteArray, o: Int) =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o+1].toLong() and 0xFF) shl 16) or
        ((b[o+2].toLong() and 0xFF) shl 8)  or  (b[o+3].toLong() and 0xFF)
    private fun wu16(b: ByteArray, o: Int, v: Int) { b[o] = (v shr 8).toByte(); b[o+1] = (v and 0xFF).toByte() }
    private fun wu32(b: ByteArray, o: Int, v: Long) {
        b[o]=(v shr 24 and 0xFF).toByte(); b[o+1]=(v shr 16 and 0xFF).toByte()
        b[o+2]=(v shr 8 and 0xFF).toByte(); b[o+3]=(v and 0xFF).toByte()
    }
    private fun ip4(b: ByteArray) = b.joinToString(".") { (it.toInt() and 0xFF).toString() }
}
