package com.v2ray.ang.smart

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Base64
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Result of opening a site over one route. [status] is null when no HTTP answer arrived. */
data class ProbeOutcome(
    val status: Int? = null,
    val millis: Long = -1,
    val error: String? = null,
    val address: InetAddress? = null,
    val looksPersian: Boolean = false,
) {
    /**
     * 403, 429 and 451 are how sites refuse an address, 5xx is how they and their CDNs fail.
     * Any other answer (404 or 401 included) proves that the route reaches the site.
     */
    val works: Boolean get() = status != null && status in 200..499 && status !in REFUSED

    companion object {
        val REFUSED = setOf(403, 429, 451)
    }
}

data class ProxyEndpoint(val port: Int, val user: String? = null, val pass: String? = null)

/**
 * Opens a site the way a browser would, directly or through a local HTTP proxy listener of the
 * core. Uses plain sockets so that no connection pool can mix up two routes.
 */
class SiteProbe(
    private val timeoutMs: Int = 8000,
    private val sslFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
) {
    fun probe(host: String, proxy: ProxyEndpoint?, port: Int = 443): ProbeOutcome {
        val start = System.nanoTime()
        var url = URI(if (port == 80) "http" else "https", null, host, if (port == 80 || port == 443) -1 else port, "/", null, null)
        var address: InetAddress? = null
        try {
            repeat(MAX_REDIRECTS) {
                val answer = request(url, proxy)
                if (address == null) address = answer.address
                val next = answer.location?.let { runCatching { url.resolve(it) }.getOrNull() }
                val follow = answer.status in 300..399 && next?.host != null && next.scheme in setOf("http", "https")
                if (!follow) return outcome(answer, address, start)
                url = next ?: return outcome(answer, address, start)
            }
            // A long redirect chain still means that the site answered.
            return ProbeOutcome(status = 302, millis = elapsed(start), address = address)
        } catch (e: IOException) {
            return ProbeOutcome(error = e.javaClass.simpleName, address = address)
        } catch (e: IllegalArgumentException) {
            return ProbeOutcome(error = e.javaClass.simpleName, address = address)
        }
    }

    /**
     * Downloads [url] for at most [maxMillis] and returns bytes per second, or -1 on failure.
     * The first moments are left out, because TCP is still speeding up then.
     */
    fun measureDownload(url: String, proxy: ProxyEndpoint?, maxMillis: Long, isCancelled: () -> Boolean = { false }): Long {
        var target = runCatching { URI(url) }.getOrNull()?.takeIf { it.host != null } ?: return -1
        try {
            repeat(MAX_REDIRECTS) {
                open(target, proxy).use { connection ->
                    val next = connection.headers["location"]?.let { runCatching { target.resolve(it) }.getOrNull() }
                    if (connection.status in 300..399 && next?.host != null) {
                        target = next
                        return@use
                    }
                    if (connection.status != 200) return -1
                    return readForSpeed(connection.input, maxMillis, isCancelled)
                }
            }
        } catch (_: IOException) {
            return -1
        } catch (_: IllegalArgumentException) {
            return -1
        }
        return -1
    }

    private fun readForSpeed(input: InputStream, maxMillis: Long, isCancelled: () -> Boolean): Long {
        val buffer = ByteArray(64 * 1024)
        val start = System.nanoTime()
        var total = 0L
        var warmUpBytes = 0L
        var warmUpEnd = start
        while (elapsed(start) < maxMillis && !isCancelled()) {
            val count = try { input.read(buffer) } catch (_: IOException) { -1 }
            if (count < 0) break
            total += count
            if (elapsed(start) < WARM_UP_MS) {
                warmUpBytes = total
                warmUpEnd = System.nanoTime()
            }
        }
        if (total == 0L || isCancelled()) return -1
        val measuredNanos = System.nanoTime() - warmUpEnd
        // A small file can end during the warm-up; then the whole transfer is all there is.
        if (total - warmUpBytes < buffer.size || measuredNanos < 200_000_000) {
            return total * 1_000_000_000 / (System.nanoTime() - start).coerceAtLeast(1)
        }
        return (total - warmUpBytes) * 1_000_000_000 / measuredNanos
    }

    private fun outcome(answer: Answer, address: InetAddress?, start: Long) =
        ProbeOutcome(answer.status, elapsed(start), null, address, looksPersian(answer.body))

    private fun elapsed(start: Long) = (System.nanoTime() - start) / 1_000_000

    private class Answer(val status: Int, val location: String?, val body: String, val address: InetAddress?)

    private class Connection(
        private val raw: Socket, val input: InputStream, val status: Int, val headers: Map<String, String>, val address: InetAddress?,
    ) : java.io.Closeable {
        override fun close() = raw.close()
    }

    private fun request(url: URI, proxy: ProxyEndpoint?): Answer = open(url, proxy).use { connection ->
        val body = if (connection.status in 200..299 || connection.status == 403) readBody(connection.input) else ""
        Answer(connection.status, connection.headers["location"], body, connection.address)
    }

    /** Sends the request and reads the answer head. The caller closes the result. */
    private fun open(url: URI, proxy: ProxyEndpoint?): Connection {
        val secure = url.scheme == "https"
        val port = if (url.port > 0) url.port else if (secure) 443 else 80
        val target = if (proxy == null) InetSocketAddress(url.host, port) else InetSocketAddress(LOOPBACK, proxy.port)
        if (target.isUnresolved) throw IOException("Unknown host")
        val raw = Socket()
        try {
            raw.connect(target, timeoutMs)
            raw.soTimeout = timeoutMs
            if (proxy != null) openTunnel(raw, proxy, url.host, port)
            val socket = if (secure) startTls(raw, url.host, port) else raw
            val path = (url.rawPath.orEmpty().ifEmpty { "/" }) + (url.rawQuery?.let { "?$it" } ?: "")
            socket.getOutputStream().apply {
                write(("GET $path HTTP/1.1\r\nHost: ${url.host}\r\nUser-Agent: $USER_AGENT\r\n" +
                    "Accept: text/html,application/xhtml+xml,*/*;q=0.8\r\nAccept-Language: fa-IR,fa;q=0.9,en;q=0.8\r\n" +
                    "Accept-Encoding: identity\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                flush()
            }
            val input = BufferedInputStream(socket.getInputStream())
            val (status, headers) = readHead(input)
            return Connection(raw, input, status, headers, if (proxy == null) raw.inetAddress else null)
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw e
        }
    }

    private fun openTunnel(socket: Socket, proxy: ProxyEndpoint, host: String, port: Int) {
        val auth = if (proxy.user.isNullOrEmpty()) "" else {
            val token = Base64.getEncoder().encodeToString("${proxy.user}:${proxy.pass.orEmpty()}".toByteArray())
            "Proxy-Authorization: Basic $token\r\n"
        }
        socket.getOutputStream().apply {
            write("CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\n$auth\r\n".toByteArray(Charsets.ISO_8859_1))
            flush()
        }
        val (status, _) = readHead(socket.getInputStream())
        if (status != 200) throw IOException("Proxy answered $status")
    }

    private fun startTls(raw: Socket, host: String, port: Int): Socket {
        val socket = sslFactory.createSocket(raw, host, port, true) as SSLSocket
        // Without this check a filtering page with a foreign certificate would count as the site.
        socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        socket.soTimeout = timeoutMs
        socket.startHandshake()
        return socket
    }

    private fun readHead(input: InputStream): Pair<Int, Map<String, String>> {
        val statusLine = readLine(input) ?: throw IOException("Connection closed")
        val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
        if (!statusLine.startsWith("HTTP/") || status == null) throw IOException("Not an HTTP answer")
        val headers = HashMap<String, String>()
        repeat(200) {
            val line = readLine(input)
            if (line.isNullOrEmpty()) return status to headers
            val colon = line.indexOf(':')
            if (colon > 0) headers.putIfAbsent(line.substring(0, colon).trim().lowercase(), line.substring(colon + 1).trim())
        }
        throw IOException("Too many headers")
    }

    private fun readLine(input: InputStream): String? {
        val builder = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte == -1) return if (builder.isEmpty()) null else builder.toString()
            if (byte == '\n'.code) return builder.toString().trimEnd('\r')
            builder.append(byte.toChar())
            if (builder.length > 16_384) throw IOException("Header line is too long")
        }
    }

    private fun readBody(input: InputStream): String {
        val buffer = ByteArray(8192)
        var size = 0
        try {
            while (size < buffer.size) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
        } catch (_: IOException) {
            // The status is already known; a cut body only loses the language hint.
        }
        return String(buffer, 0, size, Charsets.UTF_8)
    }

    private fun looksPersian(body: String): Boolean =
        PERSIAN_LANG.containsMatchIn(body) || body.count { it in "پچژگکی" } >= 15

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val MAX_REDIRECTS = 4
        const val WARM_UP_MS = 1000L
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36"
        val PERSIAN_LANG = Regex("""<html[^>]*\blang\s*=\s*["']?fa\b""", RegexOption.IGNORE_CASE)
    }
}
