package com.hotspothacker.network

import java.io.ByteArrayOutputStream
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress

/**
 * Minimal DNS server that resolves all A-record queries to the proxy IP.
 * When devices on the hotspot use this as their DNS server, all HTTP/HTTPS
 * connections are routed to the proxy — making traffic appear as phone-originated
 * connections (TTL=64, Android User-Agent) rather than tethered device traffic.
 *
 * Attempts to bind port 53 first; falls back to port 5353.
 * Port 53 works on some Android ROMs/versions; 5353 is a fallback for manual config.
 */
class DnsServer(private val proxyIp: String) {

    private var socket: DatagramSocket? = null
    @Volatile private var running = false
    var boundPort: Int = -1
        private set

    fun start(): Boolean {
        return try {
            socket = DatagramSocket(null).apply { reuseAddress = true }
            boundPort = when {
                tryBind(53) -> 53
                tryBind(5353) -> 5353
                else -> return false
            }
            running = true
            Thread {
                val buf = ByteArray(512)
                while (running) {
                    try {
                        val pkt = DatagramPacket(buf.copyOf(), buf.size)
                        socket!!.receive(pkt)
                        val response = buildDnsResponse(pkt.data.copyOf(pkt.length), proxyIp)
                            ?: continue
                        socket!!.send(DatagramPacket(response, response.size, pkt.address, pkt.port))
                    } catch (e: Exception) {
                        if (!running) break
                    }
                }
            }.apply { isDaemon = true; start() }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun tryBind(port: Int): Boolean {
        return try {
            socket!!.bind(InetSocketAddress(port))
            true
        } catch (e: BindException) {
            false
        }
    }

    fun stop() {
        running = false
        socket?.close()
        socket = null
        boundPort = -1
    }

    companion object {
        /**
         * Build a DNS response that answers all A-record queries with [ip].
         * Non-A queries (AAAA, MX, etc.) receive an empty NOERROR response.
         */
        fun buildDnsResponse(request: ByteArray, ip: String): ByteArray? {
            if (request.size < 17) return null
            if (request[2].toInt() and 0x80 != 0) return null // ignore non-queries

            var pos = 12
            while (pos < request.size && request[pos] != 0.toByte()) {
                val labelLen = request[pos].toInt() and 0xFF
                if (labelLen == 0 || pos + labelLen >= request.size) return null
                pos += labelLen + 1
            }
            if (pos + 4 >= request.size) return null
            pos++ // skip null terminator of the name

            val qtype  = ((request[pos].toInt()     and 0xFF) shl 8) or (request[pos + 1].toInt() and 0xFF)
            val qclass = ((request[pos + 2].toInt() and 0xFF) shl 8) or (request[pos + 3].toInt() and 0xFF)
            val questionSection = request.copyOfRange(12, pos + 4)

            val isAQuery = qtype == 1 && qclass == 1

            val out = ByteArrayOutputStream()
            out.write(request[0].toInt() and 0xFF)  // Transaction ID high
            out.write(request[1].toInt() and 0xFF)  // Transaction ID low
            out.write(0x81)  // QR=1 (response), Opcode=0, AA=1, TC=0, RD=1
            out.write(0x80)  // RA=1, Z=0, RCODE=0 (no error)
            out.write(0x00); out.write(0x01) // QDCOUNT = 1
            out.write(0x00); out.write(if (isAQuery) 0x01 else 0x00) // ANCOUNT
            out.write(0x00); out.write(0x00) // NSCOUNT
            out.write(0x00); out.write(0x00) // ARCOUNT
            out.write(questionSection) // copy question section

            if (isAQuery) {
                out.write(0xC0); out.write(0x0C) // name pointer → offset 12
                out.write(0x00); out.write(0x01) // Type A
                out.write(0x00); out.write(0x01) // Class IN
                out.write(0x00); out.write(0x00); out.write(0x00); out.write(0x1E) // TTL = 30s
                out.write(0x00); out.write(0x04) // RDLENGTH = 4 bytes
                for (part in ip.split(".")) out.write(part.toInt() and 0xFF)
            }

            return out.toByteArray()
        }
    }
}
