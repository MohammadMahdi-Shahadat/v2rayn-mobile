package com.v2ray.ang.v2rayn

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Same cases as v2rayN ServiceLib.Tests/Common/RoutingRuleUtilsTests.cs plus editor validation. */
class RoutingRuleUtilsTest {
    private fun catchAll(tag: String) = RulesItem(outboundTag = tag, port = "0-65535")

    @Test
    fun `wildcard port network and ip are catch-all`() {
        assertTrue(RoutingRuleUtils.isCatchAllRule(catchAll("direct")))
        assertTrue(RoutingRuleUtils.isCatchAllRule(RulesItem(outboundTag = "proxy", port = "1-65535", network = "udp,tcp")))
        assertTrue(RoutingRuleUtils.isCatchAllRule(RulesItem(outboundTag = "proxy", ip = listOf("0.0.0.0/0", " ::/0 "))))
    }

    @Test
    fun `constrained disabled and dns rules are not catch-all`() {
        assertFalse(RoutingRuleUtils.isCatchAllRule(null))
        assertFalse(RoutingRuleUtils.isCatchAllRule(catchAll("direct").copy(enabled = false)))
        assertTrue(RoutingRuleUtils.isCatchAllRule(catchAll("direct").copy(enabled = false), ignoreEnabled = true))
        assertFalse(RoutingRuleUtils.isCatchAllRule(catchAll("direct").copy(ruleType = RuleType.DNS)))
        assertFalse(RoutingRuleUtils.isCatchAllRule(catchAll("direct").copy(domain = listOf("regexp:.*"))))
        assertFalse(RoutingRuleUtils.isCatchAllRule(catchAll("direct").copy(inboundTag = listOf("socks"))))
        assertFalse(RoutingRuleUtils.isCatchAllRule(RulesItem(outboundTag = "block", port = "443", network = "udp")))
    }

    @Test
    fun `normalize moves the first catch-all to the final outbound and drops unreachable rules`() {
        val keep = RulesItem(id = "1", outboundTag = "block", port = "443")
        val dead = RulesItem(id = "3", outboundTag = "proxy", domain = listOf("geosite:google"))
        val dns = RulesItem(id = "4", outboundTag = "direct", domain = listOf("geosite:cn"), ruleType = RuleType.DNS)
        val result = RoutingRuleUtils.normalize(listOf(keep, catchAll("direct"), dead, dns), "proxy")
        assertEquals(listOf("1", "4"), result.rules.map { it.id })
        assertEquals("direct", result.finalOutboundTag)
        assertTrue(result.changed)
        assertEquals(2, result.removedCount)
    }

    @Test
    fun `normalize keeps rules without a catch-all`() {
        val rules = listOf(RulesItem(id = "1", outboundTag = "direct", ip = listOf("geoip:ir")))
        val result = RoutingRuleUtils.normalize(rules, "")
        assertFalse(result.changed)
        assertNull(result.finalOutboundTag)
        assertEquals(rules, result.rules)
    }

    @Test
    fun `validation names the wrong field`() {
        fun check(rule: RulesItem) = RoutingRuleUtils.validate(rule)
        assertEquals(RuleProblem.NO_MATCHER, check(RulesItem(outboundTag = "direct")))
        assertEquals(RuleProblem.BAD_PORT, check(RulesItem(port = "80-")))
        assertEquals(RuleProblem.BAD_PORT, check(RulesItem(port = "70000")))
        assertEquals(RuleProblem.BAD_PORT, check(RulesItem(port = "90-80")))
        assertEquals(RuleProblem.BAD_NETWORK, check(RulesItem(network = "icmp")))
        assertEquals(RuleProblem.BAD_IP, check(RulesItem(ip = listOf("300.1.1.1"))))
        assertEquals(RuleProblem.BAD_IP, check(RulesItem(ip = listOf("10.0.0.0/33"))))
        assertEquals(RuleProblem.BAD_IP, check(RulesItem(ip = listOf("example.com"))))
        assertEquals(RuleProblem.BAD_DOMAIN, check(RulesItem(domain = listOf("regexp:(ab"))))
        assertEquals(RuleProblem.BAD_DOMAIN, check(RulesItem(domain = listOf("a b.com"))))
        assertNull(check(RulesItem(port = "53,443,1000-2000", network = "tcp,udp",
            ip = listOf("geoip:ir", "!geoip:cn", "10.0.0.0/8", "2001:db8::/32", "1.1.1.1", "ext:geoip.dat:ir"),
            domain = listOf("domain:ir", "geosite:category-ir", "full:a.b", "keyword:x", "regexp:^a{1<COMMA>2}$", "example.com", "#note"))))
    }
}
