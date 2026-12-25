package com.v2ray.ang.v2rayn

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Names that start with "v2rayN" repeat the assertions of ServiceLib.Tests/CoreConfig/V2ray. */
class XrayConfigGeneratorTest {
    private fun socks(id: String, name: String, domains: List<String> = emptyList()) = OutboundNode.Single(id, name, listOf(
        JsonParser.parseString("""{"protocol":"socks","settings":{"address":"192.0.2.1","port":1080},"streamSettings":{"network":"raw"}}""").asJsonObject,
    ), domains)

    private val main = socks("n-main", "main")

    private fun generate(
        vararg rules: RulesItem, node: OutboundNode = main, dns: SimpleDnsItem = SimpleDnsItem(),
        settings: GeneratorSettings = GeneratorSettings(), final: String = "", strategy: String = "AsIs",
        others: List<OutboundNode> = emptyList(), customDns: String? = null, uids: Map<String, String> = emptyMap(),
    ): JsonObject = XrayConfigGenerator(GeneratorContext(
        node, RoutingItem(id = "r", rules = rules.toList(), finalOutboundTag = final, domainStrategy = strategy), dns, settings, customDns,
        resolveOutbound = { name -> others.firstOrNull { it.remarks == name } },
        resolveProcesses = { names -> names.mapNotNull(uids::get) },
    )).generate()

    private fun JsonObject.rules() = getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
    private fun JsonObject.servers() = getAsJsonObject("dns").getAsJsonArray("servers").toList()
    private fun JsonObject.serverObjects() = servers().filter { it.isJsonObject }.map { it.asJsonObject }
    private fun JsonObject.str(name: String) = get(name)?.asString
    private fun JsonObject.list(name: String) = (get(name) as? JsonArray)?.map { it.asString }.orEmpty()
    private fun JsonObject.outbounds() = getAsJsonArray("outbounds").map { it.asJsonObject }
    private fun JsonObject.inbounds() = getAsJsonArray("inbounds").map { it.asJsonObject }

    @Test
    fun `v2rayN split of direct and block`() {
        val config = generate(
            RulesItem(outboundTag = "direct", domain = listOf("full:direct.example.com"), ruleType = 1),
            RulesItem(outboundTag = "block", domain = listOf("full:block.example.com"), ruleType = 1),
        )
        assertTrue(config.rules().any { "full:direct.example.com" in it.list("domain") && it.str("outboundTag") == "direct" })
        assertTrue(config.rules().any { "full:block.example.com" in it.list("domain") && it.str("outboundTag") == "block" })
    }

    @Test
    fun `v2rayN rule that names a server gets its own outbound`() {
        val route = socks("n-route", "route-node")
        val config = generate(RulesItem(outboundTag = "route-node", domain = listOf("full:route.example.com")), others = listOf(route))
        assertTrue(config.outbounds().any { it.str("tag") == "n-route-proxy-route-node" })
        assertTrue(config.rules().any { "full:route.example.com" in it.list("domain") && it.str("outboundTag") == "n-route-proxy-route-node" })
    }

    @Test
    fun `a rule that names a missing server uses the proxy`() {
        val config = generate(RulesItem(outboundTag = "gone", domain = listOf("full:a.b")))
        assertEquals("proxy", config.rules().first { it.list("domain").isNotEmpty() }.str("outboundTag"))
    }

    @Test
    fun `v2rayN final outbound appends a rule and the default does not`() {
        val direct = generate(RulesItem(outboundTag = "proxy", domain = listOf("full:p.example.com")), final = "direct")
        assertEquals("direct", direct.rules().last().str("outboundTag"))
        assertEquals("tcp,udp", direct.rules().last().str("network"))
        assertNull(direct.rules().last().get("ip"))
        val plain = generate(RulesItem(outboundTag = "direct", domain = listOf("full:d.example.com")))
        assertFalse(plain.rules().any { it.str("network") == "tcp,udp" && it.str("outboundTag") == "proxy" })
    }

    @Test
    fun `final rule uses addresses with IPIfNonMatch`() {
        val config = generate(final = "direct", strategy = "IPIfNonMatch")
        assertEquals(listOf("0.0.0.0/0", "::/0"), config.rules().last().list("ip"))
        assertEquals("IPIfNonMatch", config.getAsJsonObject("routing").str("domainStrategy"))
    }

    @Test
    fun `v2rayN expected addresses apply to matching regions only`() {
        val dns = SimpleDnsItem(directExpectedIPs = "192.168.0.0/16,geoip:cn")
        for (domain in listOf("geosite:cn", "geosite:geolocation-cn", "geosite:tld-cn", "geosite:google@cn")) {
            val servers = generate(RulesItem(outboundTag = "direct", domain = listOf(domain), ruleType = 2), dns = dns).serverObjects()
            assertTrue(servers.any { it.str("tag") == "direct-dns" && domain in it.list("domains") && it.list("expectedIPs") == listOf("192.168.0.0/16", "geoip:cn") }, domain)
        }
        val other = generate(RulesItem(outboundTag = "direct", domain = listOf("geosite:us"), ruleType = 2), dns = dns).serverObjects()
        assertTrue(other.all { it.list("expectedIPs").isEmpty() })
    }

    @Test
    fun `v2rayN bootstrap resolves the names of dns servers`() {
        val config = generate(dns = SimpleDnsItem(bootstrapDNS = "9.9.9.9", directDNS = "https://dns-direct.example/dns-query", remoteDNS = "https://dns-remote.example/dns-query"))
        assertTrue(config.serverObjects().any { it.str("address") == "9.9.9.9" && it.list("domains") == listOf("full:dns-direct.example", "full:dns-remote.example") })
    }

    @Test
    fun `v2rayN catch-all decides the default dns`() {
        val dns = SimpleDnsItem(directDNS = "1.1.1.1", remoteDNS = "9.9.9.9")
        fun all(tag: String) = RulesItem(outboundTag = tag, ip = listOf("0.0.0.0/0"), port = "0-65535", network = "tcp,udp", ruleType = 1)
        val direct = generate(all("direct"), dns = dns)
        assertTrue(direct.serverObjects().any { it.str("tag") == "direct-dns" && it.str("address") == "1.1.1.1" })
        assertFalse(direct.servers().toString().contains("9.9.9.9"))
        val proxy = generate(all("proxy"), all("direct"), dns = dns)
        assertEquals("9.9.9.9", proxy.servers().last().asString)
        assertFalse(proxy.servers().toString().contains("1.1.1.1"))
    }

    @Test
    fun `v2rayN first rule that mentions a domain classifies it for dns`() {
        val config = generate(
            RulesItem(outboundTag = "direct", domain = listOf("full:dup.example"), ruleType = 2),
            RulesItem(outboundTag = "proxy", domain = listOf("full:DUP.example"), ruleType = 2),
            dns = SimpleDnsItem(directDNS = "2001:4860:4860::8888", remoteDNS = "9.9.9.9"),
        )
        val server = config.serverObjects().single { it.list("domains").any { d -> d.contains("dup", true) } }
        assertEquals("2001:4860:4860::8888", server.str("address"))
        assertNull(server.get("port"))
    }

    @Test
    fun `v2rayN hosts are merged`() {
        val hosts = generate(dns = SimpleDnsItem(hosts = "resolver.example 1.1.1.1")).getAsJsonObject("dns").getAsJsonObject("hosts")
        assertEquals("1.1.1.1", hosts.getAsJsonArray("resolver.example")[0].asString)
        assertTrue(hosts.has("dns.google"))
        assertNull(generate(dns = SimpleDnsItem(addCommonHosts = false)).getAsJsonObject("dns").get("hosts"))
    }

    @Test
    fun `routing rules do not steer dns and dns rules do not route`() {
        val config = generate(
            RulesItem(outboundTag = "direct", domain = listOf("full:route.only"), ruleType = 1),
            RulesItem(outboundTag = "direct", domain = listOf("full:dns.only"), ruleType = 2),
        )
        assertFalse(config.servers().toString().contains("route.only"))
        assertTrue(config.servers().toString().contains("dns.only"))
        assertTrue(config.rules().toString().contains("route.only"))
        assertFalse(config.rules().toString().contains("dns.only"))
    }

    @Test
    fun `dns questions follow the final outbound and direct dns stays direct`() {
        val rules = generate(final = "direct").rules()
        assertEquals(listOf("direct-dns"), rules.first().list("inboundTag"))
        assertEquals("direct", rules.first().str("outboundTag"))
        assertEquals("direct", rules.first { "dns-module" in it.list("inboundTag") }.str("outboundTag"))
        assertEquals("proxy", generate().rules().first { "dns-module" in it.list("inboundTag") }.str("outboundTag"))
    }

    @Test
    fun `server host names are resolved outside the tunnel`() {
        val servers = generate(node = socks("a", "a", listOf("vps.example.com"))).serverObjects()
        assertTrue(servers.any { it.list("domains") == listOf("vps.example.com") && it.str("tag") == "direct-dns" })
    }

    @Test
    fun `tun mode captures every dns query before any user rule`() {
        val config = generate(RulesItem(outboundTag = "direct", port = "53"), settings = GeneratorSettings(tun = TunSettings(mtu = 1400)))
        val rules = config.rules()
        val hijack = rules.indexOfFirst { it.list("inboundTag") == listOf("tun") && it.str("port") == "53" && it.str("outboundTag") == "dns" }
        val user = rules.indexOfFirst { it.str("port") == "53" && !it.has("inboundTag") }
        assertTrue(hijack in 0 until user)
        assertTrue(config.outbounds().any { it.str("protocol") == "dns" && it.str("tag") == "dns" })
        val tun = config.inbounds().single { it.str("protocol") == "tun" }
        assertEquals(1400, tun.getAsJsonObject("settings").get("MTU").asInt)
        assertTrue(tun.getAsJsonObject("sniffing").get("routeOnly").asBoolean)
    }

    @Test
    fun `listeners are on loopback only`() {
        val settings = GeneratorSettings(localProxy = LocalProxySettings(2080, user = "u", pass = "p"), tun = TunSettings())
        val listeners = generate(settings = settings).inbounds().filter { it.has("port") }
        assertEquals(listOf("127.0.0.1"), listeners.map { it.str("listen") })
        assertEquals("password", listeners.single().getAsJsonObject("settings").str("auth"))
        assertTrue(generate(settings = settings.copy(localProxy = null)).inbounds().none { it.has("port") })
    }

    @Test
    fun `app rules use uids and vanish when no app matches`() {
        val rule = RulesItem(outboundTag = "direct", process = listOf("com.bank"), domain = listOf("full:only.app"))
        val found = generate(rule, uids = mapOf("com.bank" to "10123"))
        assertEquals(listOf("10123"), found.rules().first { "full:only.app" in it.list("domain") }.list("process"))
        assertFalse(found.servers().toString().contains("only.app"))
        assertFalse(generate(rule).rules().toString().contains("only.app"))
        assertFalse(generate(rule.copy(process = listOf("chrome.exe"))).rules().toString().contains("only.app"))
    }

    @Test
    fun `comments commas and disabled rules`() {
        val config = generate(
            RulesItem(outboundTag = "direct", domain = listOf("#note", "regexp:a{1<COMMA>2}")),
            RulesItem(outboundTag = "block", domain = listOf("#only a note")),
            RulesItem(outboundTag = "block", domain = listOf("full:off.example"), enabled = false),
            RulesItem(outboundTag = "block"),
        )
        assertEquals(listOf("regexp:a{1,2}"), config.rules().first { it.has("domain") }.list("domain"))
        assertTrue(config.rules().none { it.str("outboundTag") == "block" })
    }

    @Test
    fun `policy group builds a balancer that rules and dns use`() {
        val group = OutboundNode.Group("g", "auto", listOf(socks("a", "A"), socks("b", "B")), MultipleLoad.LEAST_PING)
        val config = generate(RulesItem(outboundTag = "proxy", domain = listOf("full:x.y")), node = group)
        assertEquals(listOf("proxy-1-A", "proxy-2-B"), config.outbounds().take(2).map { it.str("tag") })
        val balancer = config.getAsJsonObject("routing").getAsJsonArray("balancers").single().asJsonObject
        assertEquals("proxy-balancer", balancer.str("tag"))
        assertEquals(listOf("proxy"), balancer.list("selector"))
        assertTrue(config.rules().filter { it.has("domain") || "dns-module" in it.list("inboundTag") }.all { it.str("balancerTag") == "proxy-balancer" && !it.has("outboundTag") })
        assertEquals("proxy-balancer", config.rules().last().str("balancerTag"))
        assertEquals(listOf("proxy"), config.getAsJsonObject("observatory").list("subjectSelector"))
    }

    @Test
    fun `load strategies map to xray strategies`() {
        fun strategy(load: MultipleLoad) = generate(node = OutboundNode.Group("g", "g", listOf(socks("a", "A"), socks("b", "B")), load))
        assertEquals("random", strategy(MultipleLoad.RANDOM).balancerType())
        assertEquals("roundRobin", strategy(MultipleLoad.ROUND_ROBIN).balancerType())
        assertEquals("leastLoad", strategy(MultipleLoad.FALLBACK).balancerType())
        assertTrue(strategy(MultipleLoad.FALLBACK).has("burstObservatory"))
        assertFalse(strategy(MultipleLoad.RANDOM).has("observatory"))
    }

    private fun JsonObject.balancerType() =
        getAsJsonObject("routing").getAsJsonArray("balancers")[0].asJsonObject.getAsJsonObject("strategy").str("type")

    private fun JsonObject.dialer() = getAsJsonObject("streamSettings")?.getAsJsonObject("sockopt")?.str("dialerProxy")

    @Test
    fun `chain exits through its last server`() {
        val config = generate(node = OutboundNode.Chain("c", "chain", listOf(socks("a", "First"), socks("b", "Last"))))
        val chain = config.outbounds().take(2)
        assertEquals(listOf("proxy", "chain-proxy-1-First"), chain.map { it.str("tag") })
        assertEquals("chain-proxy-1-First", chain[0].dialer())
        assertNull(chain[1].dialer())
        assertFalse(config.getAsJsonObject("routing").has("balancers"))
    }

    @Test
    fun `chain behind a group clones the exit for each member`() {
        val group = OutboundNode.Group("g", "G", listOf(socks("a", "A"), socks("b", "B")))
        val config = generate(node = OutboundNode.Chain("c", "chain", listOf(group, socks("z", "Exit"))))
        val exits = config.outbounds().filter { it.str("tag")!!.startsWith("proxy-clone") }
        assertEquals(listOf("chain-proxy-1-G-1-A", "chain-proxy-1-G-2-B"), exits.map { it.dialer() })
        assertEquals(1, config.getAsJsonObject("routing").getAsJsonArray("balancers").size())
    }

    @Test
    fun `fake ip answers proxied and direct domains`() {
        val rules = arrayOf(RulesItem(outboundTag = "proxy", domain = listOf("full:p.x")), RulesItem(outboundTag = "direct", domain = listOf("full:d.x")))
        val all = generate(*rules, dns = SimpleDnsItem(fakeIP = true, fakeIPv6 = true))
        assertEquals(listOf("full:p.x", "full:d.x"), all.serverObjects().single { it.str("address") == "fakedns" }.list("domains"))
        assertEquals(2, all.getAsJsonArray("fakedns").size())
        assertTrue("fakedns" in all.inbounds()[0].getAsJsonObject("sniffing").list("destOverride"))
        val some = generate(*rules, dns = SimpleDnsItem(fakeIP = true, globalFakeIp = false))
        assertEquals(listOf("full:p.x"), some.serverObjects().single { it.str("address") == "fakedns" }.list("domains"))
        assertThrows(ConfigGenerationException::class.java) { generate(*rules, dns = SimpleDnsItem(fakeIP = true, fakeIPRange = "nonsense")) }
    }

    @Test
    fun `custom dns replaces the simple dns`() {
        val config = generate(customDns = """{"servers":["8.8.8.8"],"hosts":{"raw.example":"1.1.1.1"}}""", node = socks("a", "a", listOf("vps.example")))
        assertEquals("8.8.8.8", config.servers().first().asString)
        assertTrue(config.serverObjects().any { it.list("domains") == listOf("vps.example") })
        assertEquals("1.1.1.1", config.getAsJsonObject("dns").getAsJsonObject("hosts").str("raw.example"))
        assertThrows(ConfigGenerationException::class.java) { generate(customDns = "not json") }
    }

    @Test
    fun `route reports cover the final rule and direct rules but not the local network`() {
        val config = generate(
            RulesItem(outboundTag = "direct", ip = listOf("geoip:private")),
            RulesItem(outboundTag = "direct", ip = listOf("geoip:ir")),
            RulesItem(outboundTag = "block", port = "443", network = "udp"),
            settings = GeneratorSettings(routeReport = RouteReportSettings(5555, "tok")),
        )
        val reported = config.rules().filter { it.has("webhook") }
        assertEquals(2, reported.size)
        assertEquals(listOf("geoip:ir"), reported[0].list("ip"))
        assertEquals("proxy", reported[1].str("outboundTag"))
        assertEquals("http://127.0.0.1:5555/route", reported[1].getAsJsonObject("webhook").str("url"))
        assertFalse(generate().toString().contains("webhook"))
    }

    @Test
    fun `generation does not change the input nodes`() {
        val before = main.outbounds.single().toString()
        generate(dns = SimpleDnsItem(strategy4ProxyDial = "UseIP", strategy4Proxy = "UseIP", strategy4Freedom = "UseIPv4"))
        assertEquals(before, main.outbounds.single().toString())
    }
}
