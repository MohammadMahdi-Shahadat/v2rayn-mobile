package com.v2ray.ang.v2rayn

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RuleDraftTest {
    @Test
    fun openingAndSavingARuleChangesNothing() {
        val rule = RulesItem(
            id = "a", remarks = "Test", outboundTag = "direct", port = "80,443", network = "tcp", inboundTag = listOf("tun"),
            ip = listOf("geoip:ir", "10.0.0.0/8"), domain = listOf("geosite:category-ir", "regexp:a{1<COMMA>3}\\.ir"),
            protocol = listOf("tls"), process = listOf("com.example.app"), enabled = false, ruleType = RuleType.ROUTING,
        )
        assertEquals(rule, RuleDraft.from("set", rule).toRule())
    }

    @Test
    fun emptyFieldsBecomeNoCondition() {
        val rule = RuleDraft("set", domains = " a.com ,\n\n b.com\r\na.com", port = " 80 , 443 ").toRule()
        assertEquals(listOf("a.com", "b.com"), rule.domain)
        assertEquals("80,443", rule.port)
        assertNull(rule.ip)
        assertNull(rule.protocol)
        assertNull(rule.network)
        assertNull(rule.remarks)
        assertEquals(Tags.PROXY, rule.outboundTag)
    }
}
