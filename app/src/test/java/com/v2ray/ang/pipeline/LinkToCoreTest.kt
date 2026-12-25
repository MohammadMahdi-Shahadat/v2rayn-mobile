package com.v2ray.ang.pipeline

import android.content.ContextWrapper
import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.V2rayNSettings
import com.v2ray.ang.smart.SiteRoute
import com.v2ray.ang.smart.SiteTarget
import com.v2ray.ang.v2rayn.RoutingItem
import com.v2ray.ang.v2rayn.RoutingJson
import com.v2ray.ang.v2rayn.RoutingSets
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * The whole way of a server: share link or subscription text, storage, Xray config, and finally the
 * check of the real core. The last step needs XRAY_BIN and XRAY_LOCATION_ASSET, see RealCoreTest.
 */
class LinkToCoreTest {
    private val geo = System.getenv("XRAY_LOCATION_ASSET")?.let(::File)?.takeIf { File(it, "geoip.dat").exists() }
    private val xray = System.getenv("XRAY_BIN")?.takeIf { File(it).canExecute() }

    private val context = object : ContextWrapper(null) {
        override fun getDir(name: String, mode: Int): File = geo ?: File("/nonexistent")
    }

    private val links = linkedMapOf(
        "vless-reality" to "vless://$ID@203.0.113.10:443?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.example.com&fp=chrome&pbk=$PUBLIC_KEY&sid=6ba85179e30d4fc2&type=tcp#vless-reality",
        "vless-ws" to "vless://$ID@vps.example.com:8443?encryption=none&security=tls&sni=cdn.example.com&type=ws&host=cdn.example.com&path=%2Fchat%3Fed%3D2048#vless-ws",
        "vless-grpc" to "vless://$ID@203.0.113.11:443?encryption=none&security=tls&sni=g.example.com&alpn=h2&type=grpc&serviceName=svc&mode=gun#vless-grpc",
        "vless-xhttp" to "vless://$ID@203.0.113.12:443?encryption=none&security=reality&sni=x.example.com&fp=firefox&pbk=$PUBLIC_KEY&type=xhttp&path=%2Fx&mode=auto#vless-xhttp",
        "vless-upgrade" to "vless://$ID@203.0.113.13:443?encryption=none&security=tls&sni=u.example.com&type=httpupgrade&host=u.example.com&path=%2Fup#vless-upgrade",
        "vless-ipv6" to "vless://$ID@[2001:db8::7]:443?encryption=none&security=tls&sni=six.example.com&type=tcp#vless-ipv6",
        "vmess-ws" to "vmess://" + base64("""{"v":"2","ps":"vmess-ws","add":"203.0.113.14","port":"443","id":"$ID","aid":"0","scy":"auto","net":"ws","type":"none","host":"m.example.com","path":"/ws","tls":"tls","sni":"m.example.com"}"""),
        "vmess-tcp" to "vmess://" + base64("""{"v":"2","ps":"vmess-tcp","add":"203.0.113.15","port":10086,"id":"$ID","aid":0,"net":"tcp","type":"none","tls":""}"""),
        "trojan" to "trojan://pass%2Fword@203.0.113.16:443?security=tls&sni=t.example.com&type=tcp#trojan",
        "ss-sip002" to "ss://" + base64("aes-256-gcm:secret").trimEnd('=') + "@203.0.113.17:8388#ss-sip002",
        "ss-2022" to "ss://2022-blake3-aes-128-gcm:AAECAwQFBgcICQoLDA0ODw%3D%3D@203.0.113.18:8388#ss-2022",
        "socks" to "socks://" + base64("user:pass") + "@203.0.113.19:1080#socks",
        "hysteria2" to "hysteria2://letmein@203.0.113.20:443?sni=h.example.com&obfs=salamander&obfs-password=hidden#hysteria2",
        "wireguard" to "wireguard://$PRIVATE_KEY@203.0.113.21:51820?publickey=${PEER_KEY}&address=10.0.0.2%2F32&mtu=1420&reserved=1,2,3#wireguard",
    )

    @BeforeEach
    fun clean() {
        MMKV.resetForTest()
        CoreConfigManager.lookUpText = { _, _ -> "message" }
        Log.LINES.clear()
        val rules = listOf("src/main/assets", "app/src/main/assets").map { File(it, "custom_routing_white_iran") }.first { it.exists() }.readText()
        val set = RoutingSets.importRules(RoutingItem(remarks = "Iran"), (RoutingJson.import(rules) as RoutingJson.Imported.Rules).rules, replace = true)
        V2rayNSettings.saveRoutingSets(RoutingSets.addAll(emptyList(), listOf(set)))
    }

    private fun base64(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

    private fun importedServers() = MmkvManager.decodeAllServerList().associateBy { checkNotNull(MmkvManager.decodeServerConfig(it)).remarks }

    private fun assertAccepted(name: String, config: String) {
        if (xray == null) {
            check(System.getenv("REQUIRE_XRAY") != "1") { "XRAY_BIN is not usable" }
            return
        }
        val file = File.createTempFile("pipeline", ".json").apply { writeText(config); deleteOnExit() }
        val process = ProcessBuilder(xray, "run", "-test", "-config", file.path).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS))
        assertEquals(0, process.exitValue(), "$name was rejected:\n${output.takeLast(700)}")
    }

    @Test
    fun aMixedSubscriptionImportsEveryServer() {
        val broken = listOf("vless://", "vmess://not-base64!", "trojan://@:0", "ss://%%%", "hello", "", "vless://$ID@:443?type=tcp#nohost")
        val text = base64((links.values + broken).joinToString("\n"))
        val (count, _) = AngConfigManager.importBatchConfig(text, AppConfig.DEFAULT_SUBSCRIPTION_ID, true)
        val names = importedServers().keys
        assertTrue(names.containsAll(links.keys), "missing: ${links.keys - names}")
        assertTrue(count >= links.size, "count $count")
    }

    @Test
    fun importingTextWithoutLinksNeverThrows() {
        for (text in listOf(null, "", "   ", "{}", "[]", "{\"a\":", "\u0000\u0001", "vless://", "vmess://e30=", "https://", "ss://", "a".repeat(100_000))) {
            assertEquals(0, AngConfigManager.importBatchConfig(text, "", true).first, "text ${text?.take(20)}")
        }
    }

    @Test
    fun everyProtocolBecomesAConfigThatTheCoreAccepts() {
        if (geo == null) {
            check(System.getenv("REQUIRE_XRAY") != "1") { "XRAY_LOCATION_ASSET has no geo files" }
            return
        }
        AngConfigManager.importBatchConfig(links.values.joinToString("\n"), "", true)
        val servers = importedServers()
        V2rayNSettings.putSiteRoute(SiteRoute("learned.example.com", SiteTarget.SERVER, servers.getValue("trojan"), "trojan"))
        for ((name, guid) in servers) {
            val result = CoreConfigManager.getV2rayConfig(context, guid)
            assertTrue(result.status, "$name: ${result.errorMessage}")
            val config = JsonParser.parseString(result.content).asJsonObject
            checkInvariants(name, config)
            assertAccepted(name, result.content)

            val delay = CoreConfigManager.getV2rayConfig4Speedtest(context, guid)
            assertTrue(delay.status, "$name speed test")
            assertAccepted("$name speed test", delay.content)
        }
        assertEquals(servers.size, CoreConfigManager.probeNodes(context, servers.values.toList()).size)
        val secrets = listOf(ID, "203.0.113.", "secret", "letmein", PRIVATE_KEY, "vps.example.com", "learned.example.com")
        val leaks = Log.LINES.filter { line -> secrets.any { it in line } }
        assertEquals(emptyList<String>(), leaks, "server data in the log")
    }

    private fun checkInvariants(name: String, config: JsonObject) {
        val inbounds = config.getAsJsonArray("inbounds").map { it.asJsonObject }
        assertTrue(inbounds.any { it.get("protocol").asString == "tun" }, name)
        inbounds.filter { it.get("protocol").asString != "tun" }.forEach { assertEquals("127.0.0.1", it.get("listen").asString, name) }
        val rules = config.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        fun outboundOf(field: String, value: String) = rules.first { (it.get(field) as? JsonArray)?.any { e -> e.asString == value } == true }.get("outboundTag").asString
        assertEquals("direct", outboundOf("domain", "geosite:category-ir"), name)
        assertEquals("direct", outboundOf("ip", "geoip:ir"), name)
        // Queries to port 53 are answered by the core, otherwise they would leave outside the tunnel.
        assertTrue(rules.any { it.get("port")?.asString == "53" && it.get("outboundTag")?.asString == "dns" }, "$name: port 53 is not captured")
    }

    @Test
    fun aBadServerGivesAnErrorAndNotACrash() {
        AngConfigManager.importBatchConfig("vless://$ID@203.0.113.30:80?encryption=none&security=none&type=tcp#open", "", true)
        val guid = importedServers().getValue("open")
        val result = CoreConfigManager.getV2rayConfig(context, guid)
        assertFalse(result.status)
        assertEquals("message", result.errorMessage)
        assertFalse(CoreConfigManager.getV2rayConfig(context, "no-such-server").status)
        assertEquals(0, CoreConfigManager.probeNodes(context, listOf("no-such-server")).size)
    }

    private companion object {
        const val ID = "b831381d-6324-4d53-ad4f-8cda48b30811"
        const val PUBLIC_KEY = "Vlz9MHlqPBU_kxAVuDUDLyHnDLbqpJNDUUIHaGAwDQo"
        const val PRIVATE_KEY = "yAnz5TF%2BlXXJte14tji3zlMNq%2BhkNi3pm7Oy0FRKmmE%3D"
        const val PEER_KEY = "xTIBA5rboUvnH4htodjb6e697QjLERt1NAB4mZqp8Dg%3D"
    }
}
