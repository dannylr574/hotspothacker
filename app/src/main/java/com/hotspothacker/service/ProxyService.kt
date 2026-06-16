package com.hotspothacker.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.hotspothacker.network.DnsServer
import com.hotspothacker.proxy.CoroutineProxyServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class ProxyService : Service() {
    
    private val serviceScope = CoroutineScope(Dispatchers.IO)
    private var proxyServer: CoroutineProxyServer? = null
    private var serverJob: Job? = null
    
    private val notificationHelper = NotificationHelper(this)
    private var dnsServer: DnsServer? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _dnsBoundPort = MutableStateFlow(-1)
    val dnsBoundPort: StateFlow<Int> = _dnsBoundPort.asStateFlow()
    
    private val _activeConnections = MutableStateFlow(0)
    val activeConnections: StateFlow<Int> = _activeConnections.asStateFlow()
    
    private val _hotspotIp = MutableStateFlow("0.0.0.0")
    val hotspotIp: StateFlow<String> = _hotspotIp.asStateFlow()
    
    private var bindAddress = "0.0.0.0"
    private var port = 8080
    
    override fun onCreate() {
        super.onCreate()
        notificationHelper.createNotificationChannel()
    }
    
    override fun onBind(intent: Intent?): IBinder? {
        return null
    }
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_BIND_ADDRESS)?.takeIf { it.isNotBlank() }?.let { setBindAddress(it) }
        intent?.getIntExtra(EXTRA_PORT, -1)?.takeIf { it > 0 }?.let { setPort(it) }
        when (intent?.action) {
            ACTION_START -> startProxy()
            ACTION_STOP -> stopProxy()
            ACTION_UPDATE -> updateNotification()
        }
        return START_STICKY
    }
    
    /**
     * Start the proxy server
     */
    private fun startProxy() {
        if (_isRunning.value) return
        
        serverJob = serviceScope.launch {
            proxyServer = CoroutineProxyServer(bindAddress, port)
            val started = proxyServer?.start() ?: false
            
            if (started) {
                _isRunning.value = true

                // Start DNS server — routes all hotspot device DNS queries to this proxy
                dnsServer = DnsServer(_hotspotIp.value.ifBlank { bindAddress })
                if (dnsServer!!.start()) {
                    _dnsBoundPort.value = dnsServer!!.boundPort
                }

                startForeground(
                    notificationHelper.getNotificationId(),
                    notificationHelper.createServiceNotification(
                        isRunning = true,
                        hotspotIp = _hotspotIp.value,
                        port = port,
                        activeConnections = 0
                    )
                )
                
                // Start monitoring connection count
                monitorConnections()
            }
        }
    }
    
    /**
     * Stop the proxy server
     */
    private fun stopProxy() {
        if (!_isRunning.value) return
        
        serverJob?.cancel()
        serverJob = null
        
        serviceScope.launch {
            dnsServer?.stop()
            dnsServer = null
            _dnsBoundPort.value = -1
            proxyServer?.stop()
            proxyServer = null
            _isRunning.value = false
            _activeConnections.value = 0
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }
    
    /**
     * Monitor active connections
     */
    private fun monitorConnections() {
        serviceScope.launch {
            while (_isRunning.value) {
                kotlinx.coroutines.delay(1000)
                val count = proxyServer?.getActiveConnectionCount() ?: 0
                _activeConnections.value = count
                
                // Update notification
                if (_isRunning.value) {
                    notificationHelper.updateNotification(
                        isRunning = true,
                        hotspotIp = _hotspotIp.value,
                        port = port,
                        activeConnections = count
                    )
                }
            }
        }
    }
    
    /**
     * Update notification with current status
     */
    private fun updateNotification() {
        notificationHelper.updateNotification(
            isRunning = _isRunning.value,
            hotspotIp = _hotspotIp.value,
            port = port,
            activeConnections = _activeConnections.value
        )
    }
    
    /**
     * Set the bind address for the proxy server
     */
    fun setBindAddress(address: String) {
        this.bindAddress = address
        _hotspotIp.value = address
    }
    
    /**
     * Set the port for the proxy server
     */
    fun setPort(port: Int) {
        this.port = port
    }
    
    /**
     * Get current bind address
     */
    fun getBindAddress(): String {
        return bindAddress
    }
    
    /**
     * Get current port
     */
    fun getPort(): Int {
        return port
    }
    
    override fun onDestroy() {
        super.onDestroy()
        stopProxy()
        serviceScope.cancel()
    }
    
    companion object {
        const val ACTION_START = "com.hotspothacker.ACTION_START"
        const val ACTION_STOP = "com.hotspothacker.ACTION_STOP"
        const val ACTION_UPDATE = "com.hotspothacker.ACTION_UPDATE"
        const val EXTRA_BIND_ADDRESS = "com.hotspothacker.EXTRA_BIND_ADDRESS"
        const val EXTRA_PORT = "com.hotspothacker.EXTRA_PORT"
    }
}
