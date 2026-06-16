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
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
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
            val clientInput = clientSocket.getInputStream()
            val clientOutput = clientSocket.getOutputStream()

            // Read the request head (request line + headers) straight off the raw
            // stream so we never over-read into a binary request body.
            val head = readHttpHead(clientInput) ?: return@coroutineScope
            val headLines = head.split("\r\n")
            val requestLine = headLines.firstOrNull() ?: return@coroutineScope
            val parts = requestLine.split(" ")

            if (parts.size < 3) return@coroutineScope

            val method = parts[0]
            val url = parts[1]

            // Parse headers (preserve order)
            val headers = LinkedHashMap<String, String>()
            for (i in 1 until headLines.size) {
                val l = headLines[i]
                if (l.isEmpty()) continue
                val headerParts = l.split(": ", limit = 2)
                if (headerParts.size == 2) {
                    headers[headerParts[0]] = headerParts[1]
                }
            }

            // Parse URL to get host and port
            val (host, targetPort, path) = parseUrl(url, headers)

            if (host.isEmpty()) {
                sendErrorResponse(clientOutput, 400, "Bad Request")
                return@coroutineScope
            }

            // Create connection record
            val connection = ProxyConnection(
                id = connectionId,
                clientAddress = clientAddress,
                targetHost = host,
                targetPort = targetPort,
                job = null // Will be set when handling request
            )
            activeConnections[connectionId] = connection

            // Handle request based on method. coroutineScope suspends until the
            // launched child completes, so the socket stays open until then.
            when (method.uppercase()) {
                "CONNECT" -> {
                    val job = launch {
                        handleConnect(clientSocket, clientOutput, host, targetPort)
                    }
                    activeConnections[connectionId] = connection.copy(job = job)
                }
                else -> {
                    val job = launch {
                        handleHttpRequest(clientInput, clientOutput, method, host, targetPort, path, headers)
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
     * Read an HTTP message head (everything up to and including the blank line
     * that terminates the headers) from a raw stream, byte by byte, so no body
     * bytes are consumed. Returns null on EOF before any data.
     */
    private fun readHttpHead(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var match = 0 // tracks progress through the \r\n\r\n terminator
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            buf.write(b)
            match = when {
                b == '\r'.code && (match == 0 || match == 2) -> match + 1
                b == '\n'.code && match == 1 -> 2
                b == '\n'.code && match == 3 -> 4
                else -> 0
            }
            if (match == 4) break
            if (buf.size() > 64 * 1024) break // guard against oversized headers
        }
        return buf.toString("ISO-8859-1")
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
        clientOutput: OutputStream,
        host: String,
        port: Int
    ) = withContext(Dispatchers.IO) {
        try {
            // Connect to target server
            val targetSocket = Socket(host, port)

            // Send 200 Connection established response
            clientOutput.write(
                ("HTTP/1.1 200 Connection Established\r\n" +
                    "Proxy-agent: HotspotHacker/1.0\r\n\r\n").toByteArray()
            )
            clientOutput.flush()

            // Tunnel raw bytes between client and target in both directions
            tunnelData(clientSocket, targetSocket)

        } catch (e: Exception) {
            e.printStackTrace()
            try {
                clientOutput.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
                clientOutput.flush()
            } catch (ex: Exception) {
                ex.printStackTrace()
            }
        }
    }
    
    /**
     * Handle regular HTTP request using coroutines
     */
    private suspend fun handleHttpRequest(
        clientInput: InputStream,
        clientOutput: OutputStream,
        method: String,
        host: String,
        port: Int,
        path: String,
        headers: Map<String, String>
    ) = withContext(Dispatchers.IO) {
        try {
            // Connect to target server
            val targetSocket = Socket(host, port)
            val targetOut = targetSocket.getOutputStream()
            val targetIn = targetSocket.getInputStream()

            // Rebuild the request head, rewriting headers to look like native phone
            // traffic and forcing Connection: close so the response is delimited.
            val sb = StringBuilder()
            sb.append("$method $path HTTP/1.1\r\n")
            headers.forEach { (key, value) ->
                when (key.lowercase()) {
                    "proxy-connection" -> { /* strip proxy header */ }
                    "connection" -> { /* replaced with Connection: close below */ }
                    "keep-alive" -> { /* strip */ }
                    "user-agent" -> sb.append("User-Agent: $ANDROID_USER_AGENT\r\n")
                    "x-forwarded-for" -> { /* strip tethering fingerprint header */ }
                    "via" -> { /* strip via header that reveals proxy */ }
                    else -> sb.append("$key: $value\r\n")
                }
            }
            sb.append("Connection: close\r\n")
            sb.append("\r\n")
            targetOut.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
            targetOut.flush()

            // Forward the request body (e.g. POST/PUT) if one is present
            val contentLength = headers.entries
                .firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }
                ?.value?.trim()?.toLongOrNull() ?: 0L
            if (contentLength > 0) {
                copyBytes(clientInput, targetOut, contentLength)
                targetOut.flush()
            }

            // Relay the full response (status line + headers + body) back to client
            copyStream(targetIn, clientOutput)
            clientOutput.flush()

            targetSocket.close()

        } catch (e: Exception) {
            e.printStackTrace()
            try {
                clientOutput.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
                clientOutput.flush()
            } catch (ex: Exception) {
                ex.printStackTrace()
            }
        }
    }

    /**
     * Copy exactly [count] bytes from [input] to [output].
     */
    private fun copyBytes(input: InputStream, output: OutputStream, count: Long) {
        val buf = ByteArray(8192)
        var remaining = count
        while (remaining > 0) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val n = input.read(buf, 0, toRead)
            if (n < 0) break
            output.write(buf, 0, n)
            remaining -= n
        }
    }

    /**
     * Copy [input] to [output] until end of stream.
     */
    private fun copyStream(input: InputStream, output: OutputStream) {
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            output.write(buf, 0, n)
            output.flush()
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
    private fun sendErrorResponse(output: OutputStream, code: Int, message: String) {
        try {
            output.write(
                ("HTTP/1.1 $code $message\r\n" +
                    "Content-Type: text/plain\r\n\r\n" +
                    "$code $message\r\n").toByteArray()
            )
            output.flush()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    companion object {
        // User-Agent used to make forwarded HTTP requests look phone-originated.
        private const val ANDROID_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/AD1A.240905.004) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.6668.70 Mobile Safari/537.36"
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
