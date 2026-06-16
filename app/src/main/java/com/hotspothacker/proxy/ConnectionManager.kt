package com.hotspothacker.proxy

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class ConnectionPoolConfig(
    val maxConnections: Int = 100,
    val maxConnectionsPerHost: Int = 10,
    val connectionTimeoutMs: Long = 30000,
    val idleTimeoutMs: Long = 60000,
    val cleanupIntervalMs: Long = 30000
)

data class ConnectionStats(
    val totalConnections: Int = 0,
    val activeConnections: Int = 0,
    val idleConnections: Int = 0,
    val bytesTransferred: Long = 0,
    val requestsHandled: Int = 0
)

class ConnectionManager(
    private val config: ConnectionPoolConfig = ConnectionPoolConfig()
) {
    
    private val scope = CoroutineScope(Dispatchers.IO)
    private val activeConnections = ConcurrentHashMap<String, ProxyConnection>()
    private val connectionCounter = AtomicInteger(0)
    private val hostConnectionCount = ConcurrentHashMap<String, AtomicInteger>()
    
    private val _stats = MutableStateFlow(ConnectionStats())
    val stats: StateFlow<ConnectionStats> = _stats.asStateFlow()
    
    private val _bytesTransferred = MutableStateFlow(0L)
    val bytesTransferred: StateFlow<Long> = _bytesTransferred.asStateFlow()
    
    private val _requestsHandled = MutableStateFlow(0)
    val requestsHandled: StateFlow<Int> = _requestsHandled.asStateFlow()
    
    private var cleanupJob: Job? = null
    
    /**
     * Start the connection manager
     */
    fun start() {
        if (cleanupJob == null) {
            cleanupJob = scope.launch {
                while (true) {
                    delay(config.cleanupIntervalMs)
                    cleanupIdleConnections()
                }
            }
        }
    }
    
    /**
     * Stop the connection manager
     */
    fun stop() {
        cleanupJob?.cancel()
        cleanupJob = null
        
        // Cancel all active connections
        activeConnections.values.forEach { connection ->
            connection.job?.cancel()
        }
        activeConnections.clear()
        hostConnectionCount.clear()
    }
    
    /**
     * Register a new connection
     */
    fun registerConnection(connection: ProxyConnection): Boolean {
        val hostKey = "${connection.targetHost}:${connection.targetPort}"
        
        // Check max connections
        if (activeConnections.size >= config.maxConnections) {
            return false
        }
        
        // Check max connections per host
        val hostCount = hostConnectionCount.getOrPut(hostKey) { AtomicInteger(0) }
        if (hostCount.get() >= config.maxConnectionsPerHost) {
            return false
        }
        
        // Add connection
        activeConnections[connection.id] = connection
        hostCount.incrementAndGet()
        connectionCounter.incrementAndGet()
        
        updateStats()
        return true
    }
    
    /**
     * Unregister a connection
     */
    fun unregisterConnection(connectionId: String) {
        val connection = activeConnections.remove(connectionId)
        if (connection != null) {
            val hostKey = "${connection.targetHost}:${connection.targetPort}"
            hostConnectionCount[hostKey]?.decrementAndGet()
            updateStats()
        }
    }
    
    /**
     * Get connection by ID
     */
    fun getConnection(connectionId: String): ProxyConnection? {
        return activeConnections[connectionId]
    }
    
    /**
     * Get all active connections
     */
    fun getActiveConnections(): List<ProxyConnection> {
        return activeConnections.values.toList()
    }
    
    /**
     * Get connections for a specific host
     */
    fun getConnectionsForHost(host: String, port: Int): List<ProxyConnection> {
        val hostKey = "$host:$port"
        return activeConnections.values.filter { 
            "${it.targetHost}:${it.targetPort}" == hostKey 
        }
    }
    
    /**
     * Get number of active connections
     */
    fun getActiveConnectionCount(): Int {
        return activeConnections.size
    }
    
    /**
     * Check if can accept new connection
     */
    fun canAcceptConnection(host: String, port: Int): Boolean {
        if (activeConnections.size >= config.maxConnections) {
            return false
        }
        
        val hostKey = "$host:$port"
        val hostCount = hostConnectionCount[hostKey]?.get() ?: 0
        return hostCount < config.maxConnectionsPerHost
    }
    
    /**
     * Record bytes transferred
     */
    fun recordBytesTransferred(bytes: Int) {
        _bytesTransferred.value += bytes
    }
    
    /**
     * Record request handled
     */
    fun recordRequestHandled() {
        _requestsHandled.value++
    }
    
    /**
     * Cleanup idle connections
     */
    private fun cleanupIdleConnections() {
        val now = System.currentTimeMillis()
        val toRemove = mutableListOf<String>()
        
        activeConnections.forEach { (id, connection) ->
            val idleTime = now - connection.startTime
            if (idleTime > config.idleTimeoutMs) {
                toRemove.add(id)
            }
        }
        
        toRemove.forEach { id ->
            val connection = activeConnections.remove(id)
            connection?.job?.cancel()
            val hostKey = "${connection?.targetHost}:${connection?.targetPort}"
            hostConnectionCount[hostKey]?.decrementAndGet()
        }
        
        if (toRemove.isNotEmpty()) {
            updateStats()
        }
    }
    
    /**
     * Update connection statistics
     */
    private fun updateStats() {
        val now = System.currentTimeMillis()
        val idleCount = activeConnections.values.count { 
            (now - it.startTime) > config.connectionTimeoutMs 
        }
        
        _stats.value = ConnectionStats(
            totalConnections = connectionCounter.get(),
            activeConnections = activeConnections.size,
            idleConnections = idleCount,
            bytesTransferred = _bytesTransferred.value,
            requestsHandled = _requestsHandled.value
        )
    }
    
    /**
     * Get current statistics
     */
    fun getCurrentStats(): ConnectionStats {
        return _stats.value
    }
    
    /**
     * Reset statistics
     */
    fun resetStats() {
        _bytesTransferred.value = 0
        _requestsHandled.value = 0
        updateStats()
    }
    
    /**
     * Force close all connections
     */
    fun forceCloseAll() {
        activeConnections.values.forEach { connection ->
            connection.job?.cancel()
        }
        activeConnections.clear()
        hostConnectionCount.clear()
        updateStats()
    }
    
    /**
     * Force close connections for a specific host
     */
    fun forceCloseHostConnections(host: String, port: Int) {
        val hostKey = "$host:$port"
        val toRemove = activeConnections.values.filter { 
            "${it.targetHost}:${it.targetPort}" == hostKey 
        }
        
        toRemove.forEach { connection ->
            connection.job?.cancel()
            activeConnections.remove(connection.id)
        }
        
        hostConnectionCount.remove(hostKey)
        updateStats()
    }
}
