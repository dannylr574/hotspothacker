package com.hotspothacker.proxy

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class CoroutineProxyServer(
    private val bindAddress: String = "0.0.0.0",
    private val port: Int = 8080
) {
    
    private val isRunning = AtomicBoolean(false)
    private val serverScope = CoroutineScope(Dispatchers.IO)
    private var serverJob: Job? = null
    private var serverSocket: ServerSocket? = null
    
    private val activeConnections = ConcurrentHashMap<String, ProxyConnection>()
    private val connectionCounter = AtomicInteger(0)
    
    /**
     * Start the proxy server using coroutines
     */
    suspend fun start(): Boolean = withContext(Dispatchers.IO) {
        if (isRunning.get()) {
            return@withContext false
        }
        
        try {
            serverSocket = ServerSocket(port, 50, InetAddress.getByName(bindAddress))
            isRunning.set(true)
            
            serverJob = serverScope.launch {
                while (isActive && isRunning.get()) {
                    try {
                        val clientSocket = serverSocket!!.accept()
                        launch {
                            handleConnection(clientSocket)
                        }
                    } catch (e: Exception) {
                        if (isActive && isRunning.get()) {
                            e.printStackTrace()
                        }
                    }
                }
            }
            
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
        
        // Cancel all connection jobs
        activeConnections.values.forEach { connection ->
            connection.job?.cancel()
        }
        activeConnections.clear()
        
        // Cancel server job
        serverJob?.cancel()
        serverJob = null
        
        // Close server socket
        serverSocket?.close()
        serverSocket = null
        
        true
    }
    
    /**
     * Handle incoming client connection using coroutines
     */
    private suspend fun handleConnection(clientSocket: Socket) = coroutineScope {
        val connectionId = "conn_${connectionCounter.incrementAndGet()}"
        val clientAddress = clientSocket.inetAddress?.hostAddress ?: "unknown"
        
        try {
            // Read HTTP request
            val reader = BufferedReader(InputStreamReader(clientSocket.getInputStream()))
            val writer = OutputStreamWriter(clientSocket.getOutputStream())
            
            // Read request line
            val requestLine = reader.readLine() ?: return@coroutineScope
            val parts = requestLine.split(" ")
            
            if (parts.size < 3) return@coroutineScope
            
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
            
            if (host.isEmpty()) {
                sendErrorResponse(writer, 400, "Bad Request")
                return@coroutineScope
            }
            
            // Create connection record
            val connection = ProxyConnection(
                id = connectionId,
                clientAddress = clientAddress,
                targetHost = host,
                targetPort = port,
                job = null // Will be set when handling request
            )
            activeConnections[connectionId] = connection
            
            // Handle request based on method
            when (method.uppercase()) {
                "CONNECT" -> {
                    val job = launch {
                        handleConnect(clientSocket, host, port, reader, writer)
                    }
                    activeConnections[connectionId] = connection.copy(job = job)
                }
                else -> {
                    val job = launch {
                        handleHttpRequest(clientSocket, method, host, port, path, headers, reader, writer)
                    }
                    activeConnections[connectionId] = connection.copy(job = job)
                }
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
        val port = if (hostParts.size > 1) hostParts[1].toIntOrNull() ?: 80 else 80
        val path = url
        
        return Triple(host, port, path)
    }
    
    /**
     * Handle HTTP CONNECT method (HTTPS tunneling) using coroutines
     */
    private suspend fun handleConnect(
        clientSocket: Socket,
        host: String,
        port: Int,
        reader: BufferedReader,
        writer: OutputStreamWriter
    ) = withContext(Dispatchers.IO) {
        try {
            // Connect to target server
            val targetSocket = Socket(host, port)
            
            // Send 200 Connection established response
            writer.write("HTTP/1.1 200 Connection Established\r\n")
            writer.write("Proxy-agent: HotspotHacker/1.0\r\n")
            writer.write("\r\n")
            writer.flush()
            
            // Tunnel data between client and target using coroutines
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
     * Handle regular HTTP request using coroutines
     */
    private suspend fun handleHttpRequest(
        clientSocket: Socket,
        method: String,
        host: String,
        port: Int,
        path: String,
        headers: Map<String, String>,
        reader: BufferedReader,
        writer: OutputStreamWriter
    ) = withContext(Dispatchers.IO) {
        try {
            // Connect to target server
            val targetSocket = Socket(host, port)
            val targetWriter = OutputStreamWriter(targetSocket.getOutputStream())
            val targetReader = BufferedReader(InputStreamReader(targetSocket.getInputStream()))
            
            // Forward request to target, rewriting headers to look like native phone traffic
            targetWriter.write("$method $path HTTP/1.1\r\n")
            headers.forEach { (key, value) ->
                when (key.lowercase()) {
                    "proxy-connection" -> { /* strip proxy header */ }
                    "user-agent" -> targetWriter.write(
                        "User-Agent: Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/AD1A.240905.004) " +
                        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.6668.70 Mobile Safari/537.36\r\n"
                    )
                    "x-forwarded-for" -> { /* strip tethering fingerprint header */ }
                    "via" -> { /* strip via header that reveals proxy */ }
                    else -> targetWriter.write("$key: $value\r\n")
                }
            }
            targetWriter.write("\r\n")
            targetWriter.flush()
            
            // Read response from target and forward to client
            var line: String?
            while (targetReader.readLine().also { line = it } != null) {
                writer.write(line!! + "\r\n")
                writer.flush()
                if (line!!.isEmpty()) break
            }
            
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
     * Tunnel data between two sockets using coroutines (for HTTPS)
     */
    private suspend fun tunnelData(socket1: Socket, socket2: Socket) = coroutineScope {
        val job1 = async(Dispatchers.IO) {
            try {
                val input = socket1.getInputStream()
                val output = socket2.getOutputStream()
                val buffer = ByteArray(4096)
                var bytesRead = 0
                while (isActive && input.read(buffer).also { bytesRead = it } != -1) {
                    output.write(buffer, 0, bytesRead)
                    output.flush()
                }
            } catch (e: Exception) {
                // Connection closed
            }
        }
        
        val job2 = async(Dispatchers.IO) {
            try {
                val input = socket2.getInputStream()
                val output = socket1.getOutputStream()
                val buffer = ByteArray(4096)
                var bytesRead = 0
                while (isActive && input.read(buffer).also { bytesRead = it } != -1) {
                    output.write(buffer, 0, bytesRead)
                    output.flush()
                }
            } catch (e: Exception) {
                // Connection closed
            }
        }
        
        // Wait for both directions to complete
        try {
            awaitAll(job1, job2)
        } catch (e: Exception) {
            // One direction failed, cancel the other
            job1.cancel()
            job2.cancel()
        }
    }
    
    /**
     * Send error response to client
     */
    private fun sendErrorResponse(writer: OutputStreamWriter, code: Int, message: String) {
        try {
            writer.write("HTTP/1.1 $code $message\r\n")
            writer.write("Content-Type: text/plain\r\n")
            writer.write("\r\n")
            writer.write("$code $message\r\n")
            writer.flush()
        } catch (e: Exception) {
            e.printStackTrace()
        }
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
