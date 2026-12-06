package com.mf.minecraftlauncher.core

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * A small real HTTP server for tests, built from plain sockets.
 *
 * The tests used to start the JDK's built-in `com.sun.net.httpserver.HttpServer`, but the Android Gradle plugin compiles
 * unit tests against Android's class list, which does not contain that class, so the tests did not compile on the build
 * machine. This keeps the same small surface the tests need (`createContext`, `sendResponseHeaders`, `responseBody`, ...).
 *
 * Like the JDK server's default setup it answers one request at a time (a handler that waits holds up the others), it
 * picks the context with the longest matching path prefix, and it answers 404 where no context matches. Every answer
 * closes its connection, so a client never keeps an idle connection that would hold the single worker.
 */
class LocalHttpServer private constructor(bindTo: InetSocketAddress, backlog: Int) {
    private val socket = ServerSocket().apply { reuseAddress = true; bind(bindTo, backlog) }
    private val contexts = java.util.concurrent.CopyOnWriteArrayList<Pair<String, (Exchange) -> Unit>>()
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "local-http-worker").apply { isDaemon = true } }
    @Volatile private var stopped = false
    private var acceptor: Thread? = null

    val address: InetSocketAddress get() = socket.localSocketAddress as InetSocketAddress

    fun createContext(path: String, handler: (Exchange) -> Unit) {
        require(path.startsWith("/")) { "context path must start with /" }
        contexts.add(path to handler)
    }

    fun start() {
        check(acceptor == null) { "already started" }
        acceptor = Thread({
            while (!stopped) {
                val client = try { socket.accept() } catch (e: IOException) { break }
                try { worker.execute { serve(client) } } catch (e: java.util.concurrent.RejectedExecutionException) { closeQuietly(client); break }
            }
        }, "local-http-accept").apply { isDaemon = true; start() }
    }

    /** Stops listening and interrupts a handler that is still waiting. [delaySeconds] is accepted for the same call shape and ignored. */
    @Suppress("UNUSED_PARAMETER")
    fun stop(delaySeconds: Int) {
        stopped = true
        closeQuietly(socket)
        worker.shutdownNow()
    }

    private fun serve(client: Socket) {
        try {
            client.soTimeout = 10_000
            val request = readRequest(client.getInputStream()) ?: return
            val handler = contexts.filter { request.target.path.startsWith(it.first) }.maxByOrNull { it.first.length }?.second
            val exchange = Exchange(client, request)
            if (handler == null) {
                exchange.sendResponseHeaders(404, -1)
            } else {
                handler(exchange)
            }
        } catch (e: Throwable) {
            // A handler that throws, or a client that went away, only ends this one connection (as the JDK server does).
        } finally {
            closeQuietly(client)
        }
    }

    internal class Request(val method: String, val target: URI, val headers: Headers)

    private fun readRequest(input: InputStream): Request? {
        val head = ByteArrayOutputStream()
        var matched = 0 // how much of "\r\n\r\n" the last bytes matched
        val end = byteArrayOf(13, 10, 13, 10)
        while (head.size() < 64 * 1024) {
            val b = input.read()
            if (b < 0) return null
            head.write(b)
            matched = if (b.toByte() == end[matched]) matched + 1 else if (b.toByte() == end[0]) 1 else 0
            if (matched == 4) break
        }
        if (matched != 4) return null
        val lines = String(head.toByteArray(), Charsets.ISO_8859_1).split("\r\n").filter { it.isNotEmpty() }
        val parts = lines.firstOrNull()?.split(" ") ?: return null
        if (parts.size < 3) return null
        val headers = Headers()
        for (line in lines.drop(1)) {
            val i = line.indexOf(':')
            if (i > 0) headers.add(line.substring(0, i).trim(), line.substring(i + 1).trim())
        }
        return Request(parts[0], URI.create(parts[1]), headers)
    }

    private fun closeQuietly(c: AutoCloseable) { try { c.close() } catch (ignored: Exception) { } }

    /** Header names compare without regard to upper or lower case, like HTTP does. */
    class Headers {
        private val map = LinkedHashMap<String, MutableList<String>>()
        fun add(name: String, value: String) { map.getOrPut(name.lowercase()) { mutableListOf() }.add(value) }
        fun getFirst(name: String): String? = map[name.lowercase()]?.firstOrNull()
        internal fun lines(): List<String> = map.flatMap { (k, vs) -> vs.map { "$k: $it" } }
    }

    /** One request and its answer. */
    class Exchange internal constructor(private val client: Socket, private val request: Request) {
        val requestMethod: String get() = request.method
        val requestURI: URI get() = request.target
        val requestHeaders: Headers get() = request.headers
        val responseHeaders = Headers()
        private val out = BufferedOutputStream(client.getOutputStream(), 16 * 1024)
        private var sent = false

        /** [length] > 0: a body of exactly that many bytes follows; -1: no body; 0: a body of unknown length (ends when the connection closes). */
        fun sendResponseHeaders(code: Int, length: Long) {
            check(!sent) { "headers already sent" }
            sent = true
            val sb = StringBuilder("HTTP/1.1 $code ${reason(code)}\r\n")
            when {
                length > 0 -> sb.append("Content-Length: $length\r\n")
                length < 0 -> sb.append("Content-Length: 0\r\n")
            }
            sb.append("Connection: close\r\n")
            for (l in responseHeaders.lines()) sb.append(l).append("\r\n")
            sb.append("\r\n")
            out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
            if (length < 0) out.flush()
        }

        /** The answer's body. Closing it ends the answer. */
        val responseBody: OutputStream = object : OutputStream() {
            override fun write(b: Int) = out.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun flush() = out.flush()
            override fun close() { finish() }
        }

        /** Ends the answer now, even if fewer bytes than promised were written (the client sees the connection cut off). */
        fun close() { finish() }

        private fun finish() {
            try { out.flush() } catch (ignored: IOException) { }
            try { client.shutdownOutput() } catch (ignored: IOException) { }
            try { client.close() } catch (ignored: IOException) { }
        }

        private fun reason(code: Int) = when (code) {
            200 -> "OK"; 206 -> "Partial Content"; 301 -> "Moved Permanently"; 302 -> "Found"; 304 -> "Not Modified"
            400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"; 416 -> "Range Not Satisfiable"
            500 -> "Internal Server Error"; 503 -> "Service Unavailable"; else -> "Status"
        }
    }

    companion object {
        fun create(address: InetSocketAddress, backlog: Int): LocalHttpServer = LocalHttpServer(address, backlog)
    }
}
