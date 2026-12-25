package com.v2ray.ang.v2rayn

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class RoutingJsonTest {
    private fun rules(text: String) = (RoutingJson.import(text) as RoutingJson.Imported.Rules).rules
    private fun sets(text: String) = (RoutingJson.import(text) as RoutingJson.Imported.Sets).sets
    private fun preset(name: String) = listOf("src/main/assets", "app/src/main/assets")
        .map { File(it, "custom_routing_$name") }.first { it.exists() }.readText()

    @Test
    fun `reads the clipboard export of v2rayN`() {
        val rule = rules("""[{"port":"443","network":"udp","outboundTag":"block","enabled":false,"remarks":"阻断udp443","ruleType":1}]""").single()
        assertEquals("443", rule.port)
        assertEquals("udp", rule.network)
        assertEquals("block", rule.outboundTag)
        assertFalse(rule.enabled)
        assertEquals("阻断udp443", rule.remarks)
        assertEquals(RuleType.ROUTING, rule.ruleType)
    }

    @Test
    fun `property names are case-insensitive and comments are skipped`() {
        val text = """
            // exported by hand
            [ { "OutboundTag": "direct", /* Iran */ "Domain": ["domain:ir"], "Enabled": true, "RuleType": 0 } ]
        """
        val rule = rules(text).single()
        assertEquals("direct", rule.outboundTag)
        assertEquals(listOf("domain:ir"), rule.domain)
        assertEquals(RuleType.ALL, rule.ruleType)
    }

    @Test
    fun `enabled defaults to true as in the v2rayN presets`() {
        assertTrue(rules("""[{"outboundTag":"direct","ip":["geoip:private"]}]""").single().enabled)
    }

    @Test
    fun `reads a routing template with stringified rules`() {
        val text = """{"version":"IR","routingItems":[{"remarks":"White","ruleSet":"[{\"outboundTag\":\"direct\",\"ip\":[\"geoip:ir\"]}]",
            "domainStrategy":"IPIfNonMatch","finalOutboundTag":"proxy"},{"remarks":"Remote","url":"https://example.com/r.json","ruleSet":""}]}"""
        val result = sets(text)
        assertEquals(listOf("IR-White", "IR-Remote"), result.map { it.remarks })
        assertEquals(listOf("geoip:ir"), result[0].rules.single().ip)
        assertEquals("IPIfNonMatch", result[0].domainStrategy)
        assertEquals("https://example.com/r.json", result[1].url)
        assertTrue(result[1].rules.isEmpty())
    }

    @Test
    fun `export round trips and hides ids`() {
        val original = listOf(
            RulesItem(id = "secret-id", remarks = "a", outboundTag = "direct", domain = listOf("domain:ir", "regexp:^a{1<COMMA>2}$"), ruleType = 2),
            RulesItem(id = "2", outboundTag = "my server", port = "80", network = "tcp", protocol = listOf("http"),
                process = listOf("com.example"), inboundTag = listOf("tun"), enabled = false),
        )
        val text = RoutingJson.exportRules(original)
        assertFalse(text.contains("secret-id"))
        assertFalse(text.contains("null"))
        assertEquals(original.map { it.copy(id = "") }, rules(text))
        assertTrue(text.contains("<COMMA>"))
    }

    @Test
    fun `template export has the shape v2rayN deserializes`() {
        val set = RoutingItem(id = "x", remarks = "ایران", rules = listOf(RulesItem(outboundTag = "direct", ip = listOf("geoip:ir"))),
            finalOutboundTag = "proxy", isActive = true)
        val json = JsonParser.parseString(RoutingJson.exportTemplate(listOf(set), "M")).asJsonObject
        val item = json.getAsJsonArray("routingItems")[0].asJsonObject
        assertTrue(item.get("ruleSet").asJsonPrimitive.isString)
        assertNull(item.get("id"))
        assertEquals("M-ایران", sets(json.toString()).single().remarks)
    }

    @Test
    fun `storage keeps everything`() {
        val set = RoutingSets.prepare(RoutingItem(remarks = "a", url = "https://x.y", domainStrategy = "IPOnDemand", sort = 3, isActive = true,
            rules = listOf(RulesItem(outboundTag = "block", port = "1")), finalOutboundTag = "direct"))
        assertEquals(listOf(set), RoutingJson.readStorage(RoutingJson.writeStorage(listOf(set))))
    }

    @Test
    fun `bad input is an import error and nothing else`() {
        val bad = listOf(null, "", "   ", "hello", "[", "[]", "{}", "[1,2]", "[[]]", "null", "\"text\"", "{\"rules\":5}",
            "{\"routingItems\":[]}", "vless://a@b:1", "[".repeat(100_000))
        for (text in bad) assertThrows(RoutingImportException::class.java) { RoutingJson.import(text) }
    }

    @Test
    fun `every bundled preset is valid`() {
        for (name in listOf("white_iran", "white", "black", "global")) {
            val set = RoutingSets.importRules(RoutingItem(), rules(preset(name)), replace = true)
            set.rules.forEach { assertNull(RoutingRuleUtils.validate(it), "$name: ${it.remarks}") }
            assertEquals(if (name == "black") "direct" else "proxy", set.finalOutboundTag, name)
        }
    }

    @Test
    fun `the Iran preset sends Iran and private addresses direct`() {
        val direct = rules(preset("white_iran")).filter { it.outboundTag == "direct" }
        val matchers = direct.flatMap { it.domain.orEmpty() + it.ip.orEmpty() }.toSet()
        assertEquals(setOf("domain:ir", "geosite:category-ir", "geoip:ir", "geosite:private", "geoip:private"), matchers)
        assertTrue(rules(preset("white_iran")).none { it.outboundTag == "proxy" })
    }
}
