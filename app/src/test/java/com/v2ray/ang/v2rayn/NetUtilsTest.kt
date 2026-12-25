package com.v2ray.ang.v2rayn

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NetUtilsTest {
    private fun parsed(url: String) = NetUtils.parseUrl(url).let { listOf(it.domain, it.scheme, it.port, it.path) }

    @Test
    fun `parses dns server addresses`() {
        assertEquals(listOf("dns.google", "https", 0, "/dns-query"), parsed("https://dns.google/dns-query"))
        assertEquals(listOf("dns.google", "https", 8443, "/q?a=1"), parsed("https://dns.google:8443/q?a=1"))
        assertEquals(listOf("8.8.8.8", "tcp", 53, "/"), parsed("tcp://8.8.8.8:53"))
        assertEquals(listOf("8.8.8.8", "", 5353, ""), parsed("8.8.8.8:5353"))
        assertEquals(listOf("dns.example", "", 53, ""), parsed("dns.example:53"))
        assertEquals(listOf("dns.google", "https+local", 0, "/dns-query"), parsed("https+local://dns.google/dns-query"))
        assertEquals(listOf("localhost", "", 0, ""), parsed("localhost"))
        assertEquals(listOf("2001:db8::1", "tcp", 53, "/"), parsed("tcp://[2001:db8::1]:53"))
        assertEquals(listOf("", "", 0, ""), parsed("  "))
    }

    @Test
    fun `tells domains from addresses without a lookup`() {
        for (ip in listOf("1.1.1.1", "255.255.255.255", "::1", "2606:4700::1111", "::ffff:1.2.3.4")) {
            assertTrue(NetUtils.isIpAddress(ip), ip)
            assertFalse(NetUtils.isDomain(ip), ip)
        }
        for (name in listOf("256.1.1.1", "1.1.1", "a:b", "1:2", "example.com", "", ":::")) assertFalse(NetUtils.isIpAddress(name), name)
        for (name in listOf("example.com", "a-b.co.uk", "xn--mgbaam7a8h", "_dmarc.x.org", "سایت.ir")) assertTrue(NetUtils.isDomain(name), name)
        for (name in listOf(null, "", "a b.com", "-a.com", "a..com", "config.json", "http://a.com", "1.2.3")) assertFalse(NetUtils.isDomain(name), "$name")
    }

    @Test
    fun `parses hosts lines`() {
        val hosts = NetUtils.parseHosts("# note\nresolver.example 1.1.1.1\r\na.b\t2.2.2.2 3.3.3.3\nbroken\na.b 4.4.4.4")
        assertEquals(mapOf("resolver.example" to listOf("1.1.1.1"), "a.b" to listOf("2.2.2.2", "3.3.3.3", "4.4.4.4")), hosts)
        assertEquals(emptyMap<String, List<String>>(), NetUtils.parseHosts(null))
    }
}
