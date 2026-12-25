package com.v2ray.ang.v2rayn

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DnsInputTest {
    @Test
    fun acceptsWhatTheCoreUnderstands() {
        for (address in DnsInput.REMOTE_SUGGESTIONS + DnsInput.DIRECT_SUGGESTIONS) assertTrue(DnsInput.isValidList(address), address)
        for (address in listOf("8.8.8.8:5353", "[2001:4860:4860::8888]:53", "2001:4860:4860::8888", "tcp://1.1.1.1", "tcp+local://1.1.1.1:53",
            "quic+local://dns.adguard.com", "https+local://223.5.5.5/dns-query", "h2c://dns.example.com/dns-query")) assertTrue(DnsInput.isValidAddress(address), address)
        assertTrue(DnsInput.isValidList(""))
    }

    @Test
    fun rejectsWhatWouldBreakTheConnection() {
        for (address in listOf("dns.google", "8.8.8", "8.8.8.8:99999", "http://1.1.1.1", "ftp://1.1.1.1", "https://", "1.1.1.1 8.8.8.8")) {
            assertFalse(DnsInput.isValidAddress(address), address)
        }
    }

    @Test
    fun defaultsAreValidAndProblemsAreNamed() {
        val item = SimpleDnsItem()
        assertNull(DnsInput.check(item, null))
        assertEquals(DnsProblem.BAD_ADDRESS, DnsInput.check(item.copy(remoteDNS = "nonsense"), null))
        assertEquals(DnsProblem.BAD_ADDRESS, DnsInput.check(item.copy(bootstrapDNS = "https://dns.google/dns-query"), null))
        assertNull(DnsInput.check(item.copy(bootstrapDNS = "https://8.8.8.8/dns-query"), null))
        assertEquals(DnsProblem.BAD_RANGE, DnsInput.check(item.copy(fakeIP = true, fakeIPRange = "198.18.0.0/31"), null))
        assertEquals(DnsProblem.BAD_RANGE, DnsInput.check(item.copy(fakeIP = true, fakeIPv6 = true, fakeIPv6Range = "198.18.0.0/15"), null))
        assertEquals(DnsProblem.BAD_HOSTS, DnsInput.check(item.copy(hosts = "example.com"), null))
        assertNull(DnsInput.check(item.copy(hosts = "# note\nexample.com 1.2.3.4\n\n"), null))
        assertEquals(DnsProblem.BAD_JSON, DnsInput.check(item, "{\"hosts\":{}}"))
        assertNull(DnsInput.check(item.copy(remoteDNS = "nonsense"), "{\"servers\":[\"1.1.1.1\"]}"))
    }
}
