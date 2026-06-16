package com.hotspothacker.proxy

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class ProxyRequest(
    val method: String,
    val host: String,
    val port: Int,
    val path: String,
    val headers: Map<String, String>,
    val body: String? = null
)

data class ProxyConnection(
    val id: String,
    val clientAddress: String,
    val targetHost: String,
    val targetPort: Int,
    val startTime: Long = System.currentTimeMillis(),
    val job: kotlinx.coroutines.Job? = null
)

class ProxyServer(
    private val bindAddress: String = "0.0.0.0",
    private val port: Int = 8080
) {
    
    private val isRunning = AtomicBoolean(false)
    private val serverSocket: ServerSocket? = null
    private val activeConnections = ConcurrentHashMap<String, ProxyConnection>()
    private val connectionCounter = AtomicInteger(0)
    
    private var serverThread: Thread? = null
    
    /**
     * Start the proxy server
     */
    suspend fun start(): Boolean = withContext(Dispatchers.IO) {
        if (isRunning.get()) {
            return@withContext false
        }
        
        try {
            val socket = ServerSocket(port, 50, InetAddress.getByName(bindAddress))
            isRunning.set(true)
            
            serverThread = Thread {
                while (isRunning.get()) {
                    try {
                        val clientSocket = socket.accept()
                        handleConnection(clientSocket)
                    } catch (e: SocketException) {
                        if (isRunning.get()) {
                            e.printStackTrace()
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }.apply { start() }
            
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
    
    /**
     * Stop the proxy server
     */
    suspend fun stop(): Boolean = withContext(Dispatchers.IO) {
        if (!isRunning.get()) {
            return@withContext false
        }
        
        isRunning.set(false)
        
        // Close all active connections
        activeConnections.values.forEach { connection ->
            // Connection cleanup would happen here
        }
        activeConnections.clear()
        
        // Stop server thread
        serverThread?.interrupt()
        serverThread = null
        
        true
    }
    
    /**
     * Handle incoming client connection
     */
    private fun handleConnection(clientSocket: Socket) {
        val connectionId = "conn_${connectionCounter.incrementAndGet()}"
        val clientAddress = clientSocket.inetAddress.hostAddress
        
        try {
            // Read HTTP request
            val reader = BufferedReader(InputStreamReader(clientSocket.getInputStream()))
            val writer = OutputStreamWriter(clientSocket.getOutputStream())
            
            // Read request line
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            
            if (parts.size < 3) return
            
            val method = parts[0]
            val url = parts[1]
            val httpVersion = parts[2]
            
            // Parse headers
            val headers = mutableMapOf<String, String>()
            var line: String?
            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                val headerParts = line!!.split(": ", limit = 2)
                if (headerParts.size == 2) {
                    headers[headerParts[0]] = headerParts[1]
                }
            }
            
            // Parse URL to get host and port
            val (host, port, path) = parseUrl(url, headers)
            
            // Create connection record
            val connection = ProxyConnection(
                id = connectionId,
                clientAddress = clientAddress ?: "unknown",
                targetHost = host,
                targetPort = port
            )
            activeConnections[connectionId] = connection
            
            // Handle request based on method
            when (method.uppercase()) {
                "CONNECT" -> handleConnect(clientSocket, host, port, reader, writer)
                else -> handleHttpRequest(clientSocket, method, host, port, path, headers, reader, writer)
            }
            
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            activeConnections.remove(connectionId)
            try {
                clientSocket.close()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    /**
     * Parse URL to extract host, port, and path
     */
    private fun parseUrl(url: String, headers: Map<String, String>): Triple<String, Int, String> {
        // Handle absolute URL (http://host:port/path)
        if (url.startsWith("http://") || url.startsWith("https://")) {
            val uri = java.net.URI(url)
            val host = uri.host
            val port = if (uri.port > 0) uri.port else if (url.startsWith("https://")) 443 else 80
            val path = uri.path + if (uri.query != null) "?${uri.query}" else ""
            return Triple(host, port, path)
        }
        
        // Handle relative URL (/path) - use Host header
        val hostHeader = headers["Host"] ?: return Triple("", 80, "")
        val hostParts = hostHeader.split(":")
        val host = hostParts[0]
        val port = if (hostParts.size > 1) hostParts[1].toInt() else 80
        val path = url
        
        return Triple(host, port, path)
    }
    
    /**
     * Handle HTTP CONNECT method (HTTPS tunneling)
     */
    private fun handleConnect(
        clientSocket: Socket,
        host: String,
        port: Int,
        reader: BufferedReader,
        writer: OutputStreamWriter
    ) {
        try {
            // Connect to target server
            val targetSocket = Socket(host, port)
            
            // Send 200 Connection established response
            writer.write("HTTP/1.1 200 Connection Established\r\n")
            writer.write("Proxy-agent: HotspotHacker/1.0\r\n")
            writer.write("\r\n")
            writer.flush()
            
            // Tunnel data between client and target
            tunnelData(clientSocket, targetSocket)
            
        } catch (e: Exception) {
            e.printStackTrace()
            try {
                writer.write("HTTP/1.1 502 Bad Gateway\r\n")
                writer.write("\r\n")
                writer.flush()
            } catch (ex: Exception) {
                ex.printStackTrace()
            }
        }
    }
    
    /**
     * Handle regular HTTP request
     */
    private fun handleHttpRequest(
        clientSocket: Socket,
        method: String,
        host: String,
        port: Int,
        path: String,
        headers: Map<String, String>,
        reader: BufferedReader,
        writer: OutputStreamWriter
    ) {
        try {
            // Connect to target server
            val targetSocket = Socket(host, port)
            val targetWriter = OutputStreamWriter(targetSocket.getOutputStream())
            val targetReader = BufferedReader(InputStreamReader(targetSocket.getInputStream()))
            
            // Forward request to target
            targetWriter.write("$method $path HTTP/1.1\r\n")
            headers.forEach { (key, value) ->
                if (key.lowercase() != "proxy-connection") {
                    targetWriter.write("$key: $value\r\n")
                }
            }
            targetWriter.write("\r\n")
            targetWriter.flush()
            
            // Read response from target and forward to client
            val responseBuilder = StringBuilder()
            var line: String?
            while (targetReader.readLine().also { line = it } != null) {
                responseBuilder.append(line).append("\r\n")
                writer.write(line!! + "\r\n")
                if (line!!.isEmpty()) break
            }
            writer.flush()
            
            // Forward response body if present
            // (Simplified - in production, would need to handle chunked encoding, content-length, etc.)
            
            targetSocket.close()
            
        } catch (e: Exception) {
            e.printStackTrace()
            try {
                writer.write("HTTP/1.1 502 Bad Gateway\r\n")
                writer.write("\r\n")
                writer.flush()
            } catch (ex: Exception) {
                ex.printStackTrace()
            }
        }
    }
    
    /**
     * Tunnel data between two sockets (for HTTPS)
     */
    private fun tunnelData(socket1: Socket, socket2: Socket) {
        val thread1 = Thread {
            try {
                val input = socket1.getInputStream()
                val output = socket2.getOutputStream()
                val buffer = ByteArray(4096)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    output.write(buffer, 0, bytesRead)
                    output.flush()
                }
            } catch (e: Exception) {
                // Connection closed
            }
        }
        
        val thread2 = Thread {
            try {
                val input = socket2.getInputStream()
                val output = socket1.getOutputStream()
                val buffer = ByteArray(4096)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    output.write(buffer, 0, bytesRead)
                    output.flush()
                }
            } catch (e: Exception) {
                // Connection closed
            }
        }
        
        thread1.start()
        thread2.start()
        
        thread1.join()
        thread2.join()
    }
    
    /**
     * Get number of active connections
     */
    fun getActiveConnectionCount(): Int {
        return activeConnections.size
    }
    
    /**
     * Get list of active connections
     */
    fun getActiveConnections(): List<ProxyConnection> {
        return activeConnections.values.toList()
    }
    
    /**
     * Check if server is running
     */
    fun isRunning(): Boolean {
        return isRunning.get()
    }
}
