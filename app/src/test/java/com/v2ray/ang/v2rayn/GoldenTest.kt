package com.v2ray.ang.v2rayn

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Compares routing and DNS with what v2rayN itself generates for the same input. CI creates the
 * expected files with golden/GoldenExport.cs; without GOLDEN_DIR nothing is compared.
 */
class GoldenTest {
    private val expected = System.getenv("GOLDEN_DIR")?.let(::File)

    private fun project(path: String) = listOf(File(path), File("..", path)).first { it.exists() }

    private fun generate(case: JsonObject): JsonObject {
        val dns = case.getAsJsonObject("dns")
        fun text(name: String) = dns.get(name)?.asString.orEmpty()
        fun flag(name: String) = dns.get(name)?.asBoolean ?: false
        val rules = case.get("rules")?.toString()
            ?: project("app/src/main/assets").let { File(it, case.get("preset").asString).readText() }
        val node = OutboundNode.Single("n-main", "main", listOf(JsonParser.parseString(
            """{"protocol":"vmess","settings":{"address":"vps.example.com","port":443,"id":"b831381d-6324-4d53-ad4f-8cda48b30811"}}"""
        ).asJsonObject), listOf("vps.example.com"))
        return XrayConfigGenerator(GeneratorContext(
            node = node,
            routing = RoutingItem(id = "golden", remarks = "golden", rules = RoutingJson.readRules(rules),
                domainStrategy = case.get("domainStrategy").asString, finalOutboundTag = case.get("final").asString),
            dns = SimpleDnsItem(
                addCommonHosts = flag("addCommonHosts"), fakeIP = flag("fakeIP"), globalFakeIp = flag("globalFakeIp"),
                fakeIPRange = text("fakeIPRange"), blockAAAAQuery = flag("blockAAAAQuery"), directDNS = text("directDNS"),
                remoteDNS = text("remoteDNS"), bootstrapDNS = text("bootstrapDNS"), serveStale = flag("serveStale"),
                parallelQuery = flag("parallelQuery"), hosts = text("hosts"), directExpectedIPs = text("directExpectedIPs"),
            ),
            settings = GeneratorSettings(),
        )).generate()
    }

    /** Sorted keys and no nulls, so that only real differences remain. The order of lists matters. */
    private fun canonical(element: JsonElement?): JsonElement = when (element) {
        null -> JsonNull.INSTANCE
        is JsonObject -> JsonObject().also { result ->
            element.entrySet().filter { it.value !is JsonNull }.sortedBy { it.key }.forEach { result.add(it.key, canonical(it.value)) }
        }
        is JsonArray -> JsonArray().also { result -> element.forEach { result.add(canonical(it)) } }
        else -> element
    }

    /** The changed lines with two unchanged lines around them. */
    private fun lineDiff(a: List<String>, b: List<String>): List<String> {
        val common = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            common[i][j] = if (a[i] == b[j]) common[i + 1][j + 1] + 1 else maxOf(common[i + 1][j], common[i][j + 1])
        }
        val lines = ArrayList<String>()
        var i = 0
        var j = 0
        while (i < a.size || j < b.size) when {
            i < a.size && j < b.size && a[i] == b[j] -> { lines += "  ${a[i]}"; i++; j++ }
            j == b.size || (i < a.size && common[i + 1][j] >= common[i][j + 1]) -> lines += "- ${a[i++]}"
            else -> lines += "+ ${b[j++]}"
        }
        return lines.filterIndexed { index, _ -> (index - 2..index + 2).any { lines.getOrNull(it)?.startsWith(" ") == false } }
    }

    @Test
    fun `routing and dns are the same as in v2rayN`() {
        val pretty = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
        val cases = JsonParser.parseString(project("golden/cases.json").readText()).asJsonArray.map { it.asJsonObject }
        assertTrue(cases.isNotEmpty())
        val generated = cases.associate { it.get("name").asString to generate(it) }
        if (expected == null) {
            check(System.getenv("REQUIRE_GOLDEN") != "1") { "GOLDEN_DIR is not set" }
            return
        }
        val differences = generated.flatMap { (name, config) ->
            val reference = JsonParser.parseString(File(expected, "$name.json").readText()).asJsonObject
            listOf("routing", "dns", "fakedns").mapNotNull { section ->
                fun text(source: JsonObject) = pretty.toJson(canonical(source.get(section))).lines()
                val changes = lineDiff(text(reference), text(config))
                if (changes.none { it.startsWith("-") || it.startsWith("+") }) null
                else "== $name: $section (- v2rayN, + this app)\n" + changes.joinToString("\n")
            }
        }
        assertTrue(differences.isEmpty(), differences.joinToString("\n", prefix = "\n"))
    }
}
