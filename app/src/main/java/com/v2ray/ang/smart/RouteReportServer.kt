package com.v2ray.ang.smart

import com.google.gson.JsonParser
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Receives the core's routing webhook on 127.0.0.1. Other apps can reach loopback ports too, so
 * every request must carry the random token that only the generated config contains.
 */
class RouteReportServer(private val onConnection: (host: String, port: Int, outboundTag: String) -> Unit) : Closeable {
    val token: String = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val socket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort

    private val workers = ThreadPoolExecutor(1, 2, 10, TimeUnit.SECONDS, ArrayBlockingQueue(128),
        { Thread(it, "route-report").apply { isDaemon = true } },
        // Too many at once, or already closed: a lost report only means that a site is checked later.
        { task, _ -> (task as Report).client.close() })
    private val acceptor = Thread({
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: IOException) {
                break
            }
            workers.execute(Report(client))
        }
    }, "route-report-accept").apply { isDaemon = true }

    private inner class Report(val client: Socket) : Runnable {
        override fun run() = handle(client)
    }

    fun start() = acceptor.start()

    override fun close() {
        runCatching { socket.close() }
        workers.shutdownNow().forEach { (it as Report).client.close() }
    }

    private fun handle(client: Socket) = client.use {
        try {
            it.soTimeout = 2000
            // The core keeps its connection open, so answer requests until it closes.
            val input = BufferedInputStream(it.getInputStream())
            while (true) {
                val requestLine = readLine(input) ?: return@use
                var length = 0
                var authorized = false
                while (true) {
                    val line = readLine(input)
                    if (line.isNullOrEmpty()) break
                    val name = line.substringBefore(':').trim()
                    val value = line.substringAfter(':', "").trim()
                    if (name.equals("Content-Length", true)) length = value.toIntOrNull() ?: 0
                    if (name.equals("X-Token", true)) {
                        authorized = MessageDigest.isEqual(value.toByteArray(), token.toByteArray())
                    }
                }
                if (length !in 0..MAX_BODY) return@use
                val body = ByteArray(length)
                var offset = 0
                while (offset < length) {
                    val count = input.read(body, offset, length - offset)
                    if (count < 0) return@use
                    offset += count
                }
                val accepted = authorized && requestLine.startsWith("POST /route ")
                val status = if (accepted) "204 No Content" else "403 Forbidden"
                it.getOutputStream().apply {
                    write("HTTP/1.1 $status\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    flush()
                }
                if (!accepted) return@use
                parse(String(body, Charsets.UTF_8))
            }
        } catch (_: IOException) {
            // The core dropped the connection; the next event opens a new one.
        }
    }

    private fun parse(json: String) {
        runCatching {
            val event = JsonParser.parseString(json).asJsonObject
            val destination = event.get("destination")?.asString ?: return
            val colon = destination.lastIndexOf(':')
            val port = destination.substring(colon + 1).toInt()
            onConnection(destination.substring(0, colon), port, event.get("outboundTag")?.asString.orEmpty())
        }
    }

    private fun readLine(input: InputStream): String? {
        val builder = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte == -1) return null
            if (byte == '\n'.code) return builder.toString().trimEnd('\r')
            builder.append(byte.toChar())
            if (builder.length > 8192) throw IOException("Line too long")
        }
    }

    private companion object {
        const val MAX_BODY = 65_536
    }
}
