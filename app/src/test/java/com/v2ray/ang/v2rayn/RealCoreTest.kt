package com.v2ray.ang.v2rayn

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.smart.ProxyEndpoint
import com.v2ray.ang.smart.RouteReportServer
import com.v2ray.ang.smart.SiteProbe
import com.v2ray.ang.smart.SiteRoute
import com.v2ray.ang.smart.SiteRoutes
import com.v2ray.ang.smart.SiteTarget
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Runs generated configs in the real Xray core. Needs XRAY_BIN and XRAY_LOCATION_ASSET (a folder
 * with geoip.dat and geosite.dat). Without them the class prints a notice and checks nothing; CI
 * always sets both and fails when they are missing.
 */
class RealCoreTest {
    private val binary = System.getenv("XRAY_BIN")?.let(::File)?.takeIf { it.canExecute() }
    private val closing = ArrayList<AutoCloseable>()

    @AfterEach
    fun cleanUp() = closing.asReversed().forEach { runCatching { it.close() } }

    private fun withCore(block: (File) -> Unit) {
        if (binary == null) {
            check(System.getenv("REQUIRE_XRAY") != "1") { "XRAY_BIN is not usable" }
            println("RealCoreTest: XRAY_BIN is not set, nothing was checked")
        } else block(binary)
    }

    private fun assertAccepted(name: String, config: JsonObject) = withCore { bin ->
        val file = File.createTempFile("config", ".json").apply { writeText(XrayConfigGenerator.toText(config)); deleteOnExit() }
        val process = ProcessBuilder(bin.path, "run", "-test", "-config", file.path).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS))
        assertEquals(0, process.exitValue(), "$name was rejected:\n${output.takeLast(600)}")
    }

    private fun preset(name: String): RoutingItem {
        val file = listOf("src/main/assets", "app/src/main/assets").map { File(it, "custom_routing_$name") }.first { it.exists() }
        return RoutingSets.importRules(RoutingItem(id = name), (RoutingJson.import(file.readText()) as RoutingJson.Imported.Rules).rules, true)
    }

    private fun vless(id: String, port: Int, address: String = "127.0.0.1") = OutboundNode.Single(id, id, listOf(JsonParser.parseString(
        """{"protocol":"vless","settings":{"address":"$address","port":$port,"id":"$USER","encryption":"none"},"streamSettings":{"network":"raw"${if (address == "127.0.0.1") "" else SECURED}}}"""
    ).asJsonObject), if (NetUtils.isDomain(address)) listOf(address) else emptyList())

    private fun generate(node: OutboundNode, routing: RoutingItem?, dns: SimpleDnsItem = SimpleDnsItem(),
                         settings: GeneratorSettings = GeneratorSettings(), custom: String? = null, others: List<OutboundNode> = emptyList()) =
        XrayConfigGenerator(GeneratorContext(node, routing, dns, settings, custom,
            resolveOutbound = { name -> others.firstOrNull { it.remarks == name || SiteRoutes.GUID_PREFIX + it.id == name } },
            resolveProcesses = { listOf("10123") })).generate()

    @Test
    fun `the core accepts every preset with every strategy`() {
        for (name in listOf("white_iran", "white", "black", "global")) for (strategy in Tags.DOMAIN_STRATEGIES) {
            assertAccepted("$name/$strategy", generate(vless("a", 443, "vps.example.com"), preset(name).copy(domainStrategy = strategy)))
        }
    }

    @Test
    fun `the core accepts dns variants`() {
        val iran = preset("white_iran")
        assertAccepted("fake ip", generate(vless("a", 443), iran, SimpleDnsItem(fakeIP = true, fakeIPv6 = true)))
        assertAccepted("expected ip", generate(vless("a", 443), iran, SimpleDnsItem(directExpectedIPs = "geoip:ir", hosts = "a.test 1.2.3.4 5.6.7.8")))
        assertAccepted("many servers", generate(vless("a", 443), iran, SimpleDnsItem(
            directDNS = "tcp://8.8.8.8:53,1.1.1.1:5353,localhost,2001:4860:4860::8888", remoteDNS = "https://1.1.1.1/dns-query,h2c://dns.google/dns-query,quic+local://dns.adguard.com",
            serveStale = true, parallelQuery = true, blockAAAAQuery = true)))
        assertAccepted("strategies", generate(vless("a", 443), iran, SimpleDnsItem(strategy4Freedom = "UseIPv4", strategy4Proxy = "UseIPv4v6", strategy4ProxyDial = "UseIP")))
        assertAccepted("custom", generate(vless("a", 443, "vps.example.com"), iran, custom = """{"servers":["8.8.8.8",{"address":"1.1.1.1","domains":["geosite:google"]}]}"""))
    }

    @Test
    fun `the core accepts groups chains apps and route reports`() {
        val a = vless("a", 443); val b = vless("b", 444); val c = vless("c", 445)
        val iran = preset("white_iran")
        for (load in MultipleLoad.entries) assertAccepted("group $load", generate(OutboundNode.Group("g", "گروه 🇩🇪", listOf(a, b), load), iran))
        assertAccepted("chain", generate(OutboundNode.Chain("x", "x", listOf(a, b)), iran))
        assertAccepted("group chain", generate(OutboundNode.Chain("x", "x", listOf(OutboundNode.Group("g", "G", listOf(a, b)), c)), iran))
        val rules = SiteRoutes.toRules(listOf(SiteRoute("a.com", SiteTarget.SERVER, "b"), SiteRoute("b.com", SiteTarget.DIRECT))) +
            RulesItem(outboundTag = "c", process = listOf("com.app"), protocol = listOf("bittorrent"), network = "tcp,udp", port = "1-100,443") + iran.rules
        assertAccepted("everything", generate(a, iran.copy(rules = rules), settings = GeneratorSettings(statistics = true,
            localProxy = LocalProxySettings(10808, user = "u", pass = "p"), routeReport = RouteReportSettings(1, "t")), others = listOf(b, c)))
    }

    @Test
    fun `a missing geo category is refused by the core`() = withCore { bin ->
        val config = generate(vless("a", 443), RoutingItem(rules = listOf(RulesItem(outboundTag = "direct", domain = listOf("geosite:no-such-list")))))
        val file = File.createTempFile("config", ".json").apply { writeText(XrayConfigGenerator.toText(config)); deleteOnExit() }
        val process = ProcessBuilder(bin.path, "run", "-test", "-config", file.path).redirectErrorStream(true).start()
        process.inputStream.bufferedReader().readText()
        process.waitFor()
        assertTrue(process.exitValue() != 0)
    }

    @Test
    fun `unencrypted servers are recognized exactly like the core does it`() {
        val cases = listOf("8.8.8.8", "vps.example.com", "10.1.2.3", "192.168.1.1", "127.0.0.1", "localhost", "box.lan", "2001:db8::1", "fd00::1", "169.254.1.1")
        for (address in cases) for (protocol in listOf("vless", "trojan")) {
            val settings = if (protocol == "vless") """"id":"$USER","encryption":"none"""" else """"password":"p""""
            val node = OutboundNode.Single("a", "a", listOf(JsonParser.parseString(
                """{"protocol":"$protocol","settings":{"address":"$address","port":80,$settings},"streamSettings":{"network":"ws"}}""").asJsonObject))
            val refused = UnencryptedServers.isRefusedByCore(protocol, null, "none", address)
            val result = runCatching { assertAccepted("$protocol $address", generate(node, null)) }
            if (binary != null) assertEquals(refused, result.isFailure, "$protocol $address: ${result.exceptionOrNull()?.message}")
        }
        assertEquals(false, UnencryptedServers.isRefusedByCore("vless", "reality", "none", "8.8.8.8"))
        assertEquals(false, UnencryptedServers.isRefusedByCore("vless", "", "mlkem768x25519plus.native", "8.8.8.8"))
        assertEquals(false, UnencryptedServers.isRefusedByCore("vmess", null, null, "8.8.8.8"))
    }

    // region live traffic

    private fun freePort() = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun startCore(bin: File, config: String, port: Int) {
        val file = File.createTempFile("live", ".json").apply { writeText(config); deleteOnExit() }
        val log = File.createTempFile("live", ".log").apply { deleteOnExit() }
        val process = ProcessBuilder(bin.path, "run", "-config", file.path).redirectErrorStream(true).redirectOutput(log).start()
        closing.add(AutoCloseable { process.destroy(); process.waitFor(5, TimeUnit.SECONDS) })
        repeat(100) {
            if (!process.isAlive) error("core stopped: ${log.readText().takeLast(500)}")
            if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return
            Thread.sleep(100)
        }
        error("core did not open port $port: ${log.readText().takeLast(500)}")
    }

    /** Answers every request with a fixed status; stands for "the site as seen from one country". */
    private fun startSite(status: Int, bodyBytes: Int = 0): Int {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        closing.add(server)
        Thread {
            while (!server.isClosed) runCatching {
                server.accept().use { client ->
                    val input = client.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) Unit
                    val output = client.getOutputStream()
                    output.write("HTTP/1.1 $status X\r\nContent-Length: $bodyBytes\r\nConnection: close\r\n\r\n".toByteArray())
                    val chunk = ByteArray(64 * 1024)
                    var left = bodyBytes
                    while (left > 0) { val count = minOf(left, chunk.size); output.write(chunk, 0, count); left -= count }
                }
            }
        }.apply { isDaemon = true }.start()
        return server.localPort
    }

    /** A VLESS server whose exit always reaches [site], whatever name was asked for. */
    private fun startServer(bin: File, site: Int): Int = freePort().also { port ->
        startCore(bin, """{"log":{"loglevel":"warning"},"inbounds":[{"listen":"127.0.0.1","port":$port,"protocol":"vless",
            "settings":{"clients":[{"id":"$USER"}],"decryption":"none"}}],"outbounds":[{"protocol":"freedom","settings":{"redirect":"127.0.0.1:$site","firewall":[{"action":"allow"}]}}]}""", port)
    }

    @Test
    fun `live traffic follows site routes and is reported back`() = withCore { bin ->
        val serverA = vless("a", startServer(bin, startSite(403)))
        val serverB = vless("b", startServer(bin, startSite(200)))
        val reports = CopyOnWriteArrayList<Triple<String, Int, String>>()
        val receiver = RouteReportServer { host, port, tag -> reports.add(Triple(host, port, tag)) }.also { it.start(); closing.add(it) }
        val port = freePort()
        val rules = SiteRoutes.toRules(listOf(SiteRoute("moved.example.com", SiteTarget.SERVER, "b"))) +
            RulesItem(outboundTag = "block", domain = listOf("domain:blocked.example.com"))
        startCore(bin, XrayConfigGenerator.toText(generate(serverA, RoutingItem(rules = rules), others = listOf(serverB), settings = GeneratorSettings(
            localProxy = LocalProxySettings(port, user = "me", pass = "pw"), routeReport = RouteReportSettings(receiver.port, receiver.token)))), port)

        val probe = SiteProbe(timeoutMs = 5000)
        val proxy = ProxyEndpoint(port, "me", "pw")
        assertEquals(403, probe.probe("refused.example.com", proxy, 80).status)
        assertEquals(200, probe.probe("moved.example.com", proxy, 80).status)
        assertEquals(null, probe.probe("blocked.example.com", proxy, 80).status)
        assertEquals(null, probe.probe("moved.example.com", ProxyEndpoint(port, "me", "wrong"), 80).status)

        repeat(50) { if (reports.isEmpty()) Thread.sleep(50) }
        assertEquals(listOf(Triple("refused.example.com", 80, "proxy")), reports.toList())
    }

    @Test
    fun `live probes tell a refusing a working and a dead server apart`() = withCore { bin ->
        val nodes = listOf(vless("a", startServer(bin, startSite(403))), vless("b", startServer(bin, startSite(200))), vless("dead", freePort()))
        val ports = List(3) { freePort() }
        val config = XrayConfigGenerator.probeConfig(nodes, ports, "probe", "pw")
        startCore(bin, XrayConfigGenerator.toText(config), ports[0])
        val probe = SiteProbe(timeoutMs = 4000)
        val outcomes = ports.map { probe.probe("site.example.com", ProxyEndpoint(it, "probe", "pw"), 80) }
        assertEquals(listOf(403, 200, null), outcomes.map { it.status })
        assertEquals(listOf(false, true, false), outcomes.map { it.works })
        // Without the password another app on the phone gets nothing.
        assertEquals(null, probe.probe("site.example.com", ProxyEndpoint(ports[1]), 80).status)
    }

    @Test
    fun `live speed test measures a download through a server`() = withCore { bin ->
        val port = freePort()
        startCore(bin, XrayConfigGenerator.toText(XrayConfigGenerator.probeConfig(
            listOf(vless("a", startServer(bin, startSite(200, bodyBytes = 30_000_000)))), listOf(port), "probe", "pw")), port)
        val speed = SiteProbe().measureDownload("http://file.example.com/50mb.test", ProxyEndpoint(port, "probe", "pw"), 5000)
        assertTrue(speed > 1_000_000, "speed $speed")
        assertEquals(-1L, SiteProbe(timeoutMs = 2000).measureDownload("http://file.example.com/x", ProxyEndpoint(freePort()), 1000))
        assertEquals(-1L, SiteProbe().measureDownload("nonsense", ProxyEndpoint(port, "probe", "pw"), 1000))
    }

    @Test
    fun `every preset finds its geo categories in the bundled files`() = withCore {
        val folder = File(checkNotNull(System.getenv("XRAY_LOCATION_ASSET")))
        for (name in listOf("white_iran", "white", "black", "global")) {
            assertEquals(null, GeoCheck.problem(generate(vless("a", 443, "vps.example.com"), preset(name)), folder), name)
        }
        val bad = generate(vless("a", 443), RoutingItem(rules = listOf(RulesItem(outboundTag = "direct", domain = listOf("geosite:no-such-list")))))
        assertEquals(GeoCheck.Problem.MissingCategory("no-such-list", "geosite.dat"), GeoCheck.problem(bad, folder))
    }

    @Test
    fun `live balancer survives a dead member`() = withCore { bin ->
        val alive = vless("a", startServer(bin, startSite(204)))
        val dead = vless("dead", freePort())
        val port = freePort()
        startCore(bin, XrayConfigGenerator.toText(generate(OutboundNode.Group("g", "g", listOf(dead, alive)), null, settings = GeneratorSettings(
            localProxy = LocalProxySettings(port), probeUrl = "http://probe.example.com/", leastPingInterval = "1s"))), port)
        val probe = SiteProbe(timeoutMs = 3000)
        var status: Int? = null
        repeat(20) { if (status == null) { status = probe.probe("any.example.com", ProxyEndpoint(port), 80).status; Thread.sleep(300) } }
        assertEquals(204, status)
        repeat(5) { assertEquals(204, probe.probe("any.example.com", ProxyEndpoint(port), 80).status) }
    }

    // endregion

    private companion object {
        const val SECURED = ",\"security\":\"tls\""
        const val USER = "b831381d-6324-4d53-ad4f-8cda48b30811"
    }
}
