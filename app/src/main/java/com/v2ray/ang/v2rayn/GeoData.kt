package com.v2ray.ang.v2rayn

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress

/**
 * Minimal reader for the geoip.dat / geosite.dat protobuf lists. It streams the file, because the
 * bundled geoip.dat is close to 20 MB and must not be loaded into the Java heap.
 */
object GeoData {
    data class IpRange(val prefix: ByteArray, val bits: Int) {
        fun contains(address: ByteArray): Boolean {
            if (address.size != prefix.size) return false
            val full = bits / 8
            for (i in 0 until full) if (address[i] != prefix[i]) return false
            val rest = bits % 8
            if (rest == 0) return true
            val mask = (0xFF shl (8 - rest)) and 0xFF
            return (address[full].toInt() and mask) == (prefix[full].toInt() and mask)
        }
    }

    /** Lower-case category codes, or an exception when the file is missing or damaged. */
    @Throws(IOException::class)
    fun categories(file: File): Set<String> {
        val result = HashSet<String>()
        forEachEntry(file) { code, _, _ -> result.add(code.lowercase()); false }
        if (result.isEmpty()) throw IOException("${file.name} contains no categories")
        return result
    }

    @Throws(IOException::class)
    fun ipRanges(file: File, code: String): List<IpRange> {
        val ranges = ArrayList<IpRange>()
        forEachEntry(file) { name, input, remaining ->
            if (!name.equals(code, ignoreCase = true)) return@forEachEntry false
            val body = readExactly(input, remaining)
            val cursor = Cursor(body)
            while (cursor.hasMore()) {
                val tag = cursor.varint().toInt()
                if (tag == 0x12) ranges.add(readCidr(cursor.bytes(cursor.varint().toInt()))) else cursor.skip(tag and 7)
            }
            true
        }
        return ranges
    }

    fun contains(ranges: List<IpRange>, address: InetAddress): Boolean {
        val bytes = address.address
        return ranges.any { it.contains(bytes) }
    }

    private fun readCidr(bytes: ByteArray): IpRange {
        val cursor = Cursor(bytes)
        var ip = ByteArray(0)
        var prefix = 0
        while (cursor.hasMore()) {
            when (val tag = cursor.varint().toInt()) {
                0x0A -> ip = cursor.bytes(cursor.varint().toInt())
                0x10 -> prefix = cursor.varint().toInt()
                else -> cursor.skip(tag and 7)
            }
        }
        if (ip.size != 4 && ip.size != 16 || prefix !in 0..ip.size * 8) throw IOException("Damaged CIDR entry")
        return IpRange(ip, prefix)
    }

    /** [handle] gets the code and the unread rest of the entry; it returns true to stop. */
    private fun forEachEntry(file: File, handle: (String, InputStream, Int) -> Boolean) {
        val total = file.length()
        BufferedInputStream(file.inputStream(), 1 shl 16).use { input ->
            while (true) {
                val tag = input.read()
                if (tag == -1) return
                if (tag != 0x0A) throw IOException("${file.name} is not a geo data file")
                val length = readVarint(input)
                if (length <= 0 || length > total) throw IOException("${file.name} is damaged")
                val limited = Limited(input, length)
                if (limited.read() != 0x0A) throw IOException("${file.name} is damaged")
                val codeLength = readVarint(limited)
                if (codeLength !in 1..256) throw IOException("${file.name} is damaged")
                val code = String(readExactly(limited, codeLength.toInt()), Charsets.UTF_8)
                if (handle(code, limited, limited.remaining.toInt())) return
                limited.drain()
            }
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) throw EOFException("Unexpected end of geo data")
            offset += read
        }
        return buffer
    }

    private fun readVarint(input: InputStream): Long {
        var value = 0L
        var shift = 0
        while (shift < 64) {
            val byte = input.read()
            if (byte < 0) throw EOFException("Unexpected end of geo data")
            value = value or ((byte and 0x7F).toLong() shl shift)
            if (byte < 0x80) return value
            shift += 7
        }
        throw IOException("Damaged varint")
    }

    private class Limited(private val source: InputStream, var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val value = source.read()
            if (value >= 0) remaining--
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val count = source.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (count > 0) remaining -= count
            return count
        }

        fun drain() {
            while (remaining > 0) {
                val skipped = source.skip(remaining)
                if (skipped > 0) remaining -= skipped
                else if (read() < 0) throw EOFException("Unexpected end of geo data")
            }
        }
    }

    private class Cursor(private val data: ByteArray) {
        private var position = 0
        fun hasMore() = position < data.size

        fun varint(): Long {
            var value = 0L
            var shift = 0
            while (shift < 64) {
                if (position >= data.size) throw EOFException("Unexpected end of geo data")
                val byte = data[position++].toInt() and 0xFF
                value = value or ((byte and 0x7F).toLong() shl shift)
                if (byte < 0x80) return value
                shift += 7
            }
            throw IOException("Damaged varint")
        }

        fun bytes(count: Int): ByteArray {
            if (count < 0 || count > data.size - position) throw EOFException("Unexpected end of geo data")
            return data.copyOfRange(position, position + count).also { position += count }
        }

        fun skip(wireType: Int) {
            when (wireType) {
                0 -> varint()
                1 -> bytes(8)
                2 -> bytes(varint().toInt())
                5 -> bytes(4)
                else -> throw IOException("Damaged geo data")
            }
        }
    }
}
