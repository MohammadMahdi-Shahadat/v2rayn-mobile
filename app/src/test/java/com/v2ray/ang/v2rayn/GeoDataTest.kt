package com.v2ray.ang.v2rayn

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress

class GeoDataTest {
    private fun field(tag: Int, body: ByteArray) = ByteArrayOutputStream().apply {
        write(tag)
        var n = body.size
        while (n >= 0x80) { write((n and 0x7F) or 0x80); n = n shr 7 }
        write(n)
        write(body)
    }.toByteArray()

    private fun cidr(ip: String, bits: Int) = field(0x12, field(0x0A, InetAddress.getByName(ip).address) + byteArrayOf(0x10, bits.toByte()))
    private fun entry(code: String, vararg cidrs: ByteArray) = field(0x0A, field(0x0A, code.toByteArray()) + cidrs.fold(ByteArray(0)) { a, b -> a + b })

    private fun <T> withFile(bytes: ByteArray, block: (File) -> T): T {
        val file = File.createTempFile("geo", ".dat")
        try { file.writeBytes(bytes); return block(file) } finally { file.delete() }
    }

    @Test
    fun `reads categories and ranges`() {
        val filler = entry("CN", *Array(300) { cidr("10.0.0.0", 8) })
        withFile(filler + entry("IR", cidr("5.160.0.0", 16), cidr("2a01:5ec0::", 32), cidr("2.144.0.0", 14))) { file ->
            assertEquals(setOf("cn", "ir"), GeoData.categories(file))
            val ranges = GeoData.ipRanges(file, "ir")
            assertEquals(3, ranges.size)
            for (ip in listOf("5.160.1.1", "2.147.255.255", "2a01:5ec0:1::1")) assertTrue(GeoData.contains(ranges, InetAddress.getByName(ip)), ip)
            for (ip in listOf("5.161.0.1", "2.148.0.0", "2a01:5ec1::1", "8.8.8.8")) assertFalse(GeoData.contains(ranges, InetAddress.getByName(ip)), ip)
            assertTrue(GeoData.ipRanges(file, "xx").isEmpty())
        }
    }

    @Test
    fun `damaged files are io errors`() {
        val good = entry("IR", cidr("5.160.0.0", 16))
        for (bad in listOf(ByteArray(0), "<html>404</html>".toByteArray(), good.copyOf(good.size - 3), byteArrayOf(0x0A, 0x7F))) {
            assertThrows(IOException::class.java) { withFile(bad) { GeoData.categories(it) } }
        }
        assertThrows(IOException::class.java) { GeoData.categories(File("/nonexistent/geoip.dat")) }
    }

    @Test
    fun `missing files and categories are named before the core sees them`() {
        val folder = File.createTempFile("geo", "").let { it.delete(); it.mkdirs(); it }
        try {
            File(folder, "geoip.dat").writeBytes(entry("IR", cidr("5.160.0.0", 16)))
            fun check(json: String) = GeoCheck.problem(com.google.gson.JsonParser.parseString(json).asJsonObject, folder)
            assertEquals(null, check("""{"routing":{"rules":[{"ip":["geoip:ir","!geoip:IR","1.1.1.1"],"domain":["full:a.ir"]}]}}"""))
            assertEquals(GeoCheck.Problem.MissingCategory("xx", "geoip.dat"), check("""{"routing":{"rules":[{"ip":["geoip:xx"]}]}}"""))
            assertEquals(GeoCheck.Problem.MissingFile("geosite.dat"), check("""{"dns":{"servers":[{"address":"1.1.1.1","domains":["geosite:category-ir"]}]}}"""))
            assertEquals(GeoCheck.Problem.MissingFile("geosite.dat"), check("""{"dns":{"hosts":{"geosite:category-ads":"127.0.0.1"}}}"""))
            assertEquals(GeoCheck.Problem.MissingFile("my.dat"), check("""{"routing":{"rules":[{"ip":["ext:my.dat:list"]}]}}"""))
            // A replaced file must not be answered from the cache.
            File(folder, "geoip.dat").writeBytes(entry("XX", cidr("5.0.0.0", 8), cidr("6.0.0.0", 8)))
            assertEquals(null, check("""{"routing":{"rules":[{"ip":["geoip:xx"]}]}}"""))
        } finally { folder.deleteRecursively() }
    }
}
