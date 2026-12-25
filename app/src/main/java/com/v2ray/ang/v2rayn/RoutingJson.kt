package com.v2ray.ang.v2rayn

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import java.io.StringReader

class RoutingImportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Reads and writes the routing formats of v2rayN on Windows.
 *
 * v2rayN matches property names case-insensitively, skips comments and writes camelCase on export,
 * so both `OutboundTag` (database form) and `outboundTag` (clipboard form) must be accepted here.
 */
object RoutingJson {
    private val pretty = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
    private val compact = GsonBuilder().disableHtmlEscaping().create()

    sealed interface Imported {
        data class Rules(val rules: List<RulesItem>) : Imported
        data class Sets(val sets: List<RoutingItem>) : Imported
    }

    /** Accepts a rule array, one rule set, an array of rule sets, or a v2rayN routing template. */
    fun import(text: String?): Imported {
        val root = parse(text)
        if (root is JsonObject) {
            root.child("routingItems")?.asArrayOrNull()?.let { items ->
                val version = root.string("version").orEmpty()
                return Imported.Sets(nonEmpty(items.mapNotNull { it.asObjectOrNull() }.map { obj ->
                    readRoutingItem(obj).let { set ->
                        if (version.isEmpty()) set else set.copy(remarks = "$version-${set.remarks}")
                    }
                }))
            }
            if (root.child("ruleSet") != null || root.child("rules") != null) {
                return Imported.Sets(listOf(readRoutingItem(root)))
            }
            if (root.child("outboundTag") != null) return Imported.Rules(nonEmpty(listOf(readRule(root))))
            throw RoutingImportException("No routing rules found")
        }
        val array = root.asArrayOrNull() ?: throw RoutingImportException("Expected a JSON array of rules")
        val objects = array.mapNotNull { it.asObjectOrNull() }
        if (objects.size != array.size()) throw RoutingImportException("Every rule must be a JSON object")
        return if (objects.any { it.child("ruleSet") != null || it.child("rules") != null }) {
            Imported.Sets(nonEmpty(objects.map(::readRoutingItem)))
        } else {
            Imported.Rules(nonEmpty(objects.map(::readRule)))
        }
    }

    fun readRules(text: String?): List<RulesItem> {
        if (text.isNullOrBlank()) return emptyList()
        val array = parse(text).asArrayOrNull() ?: throw RoutingImportException("Expected a JSON array of rules")
        return array.map { readRule(it.asObjectOrNull() ?: throw RoutingImportException("Every rule must be a JSON object")) }
    }

    /** Same shape as "Export selected rules" in v2rayN: camelCase, indented, no id and no nulls. */
    fun exportRules(rules: List<RulesItem>): String =
        pretty.toJson(JsonArray().apply { rules.forEach { add(writeRule(it, withId = false)) } })

    /** A v2rayN routing template (`version` + `routingItems`); v2rayN imports it by URL. */
    fun exportTemplate(sets: List<RoutingItem>, version: String): String = pretty.toJson(
        JsonObject().apply {
            addProperty("version", version)
            add("routingItems", JsonArray().apply {
                sets.forEach { add(writeRoutingItem(it, forStorage = false)) }
            })
        }
    )

    fun writeStorage(sets: List<RoutingItem>): String =
        compact.toJson(JsonArray().apply { sets.forEach { add(writeRoutingItem(it, forStorage = true)) } })

    fun readStorage(text: String?): List<RoutingItem> {
        if (text.isNullOrBlank()) return emptyList()
        return parse(text).asArrayOrNull().orEmpty().mapNotNull { it.asObjectOrNull() }.map(::readRoutingItem)
    }

    // region reading

    private fun parse(text: String?): JsonElement {
        if (text.isNullOrBlank()) throw RoutingImportException("The input is empty")
        try {
            // Lenient mode is what skips comments, as JsonCommentHandling.Skip does in v2rayN.
            val reader = JsonReader(StringReader(text.trim().removePrefix("\uFEFF")))
            @Suppress("DEPRECATION")
            reader.isLenient = true
            return JsonParser.parseReader(reader)
        } catch (e: Exception) {
            throw RoutingImportException("The input is not valid JSON", e)
        } catch (e: StackOverflowError) {
            throw RoutingImportException("The input is nested too deeply", e)
        }
    }

    private fun <T> nonEmpty(list: List<T>): List<T> =
        list.ifEmpty { throw RoutingImportException("No routing rules found") }

    private fun readRoutingItem(obj: JsonObject): RoutingItem {
        val rawRules = obj.child("ruleSet") ?: obj.child("rules")
        val rules = when {
            rawRules == null -> emptyList()
            rawRules is JsonArray -> rawRules.mapNotNull { it.asObjectOrNull() }.map(::readRule)
            // v2rayN keeps the rules as a JSON string inside the item.
            rawRules is JsonPrimitive && rawRules.isString -> readRules(rawRules.asString)
            else -> throw RoutingImportException("The rule set has no rules")
        }
        return RoutingItem(
            id = obj.string("id").orEmpty(),
            remarks = obj.string("remarks").orEmpty(),
            url = obj.string("url").orEmpty(),
            rules = rules,
            enabled = obj.bool("enabled") ?: true,
            domainStrategy = obj.string("domainStrategy")?.takeIf { it in Tags.DOMAIN_STRATEGIES }.orEmpty(),
            finalOutboundTag = obj.string("finalOutboundTag").orEmpty(),
            sort = obj.int("sort") ?: 0,
            isActive = obj.bool("isActive") ?: false,
        )
    }

    private fun readRule(obj: JsonObject): RulesItem = RulesItem(
        id = obj.string("id").orEmpty(),
        remarks = obj.string("remarks"),
        outboundTag = obj.string("outboundTag"),
        port = obj.string("port"),
        network = obj.string("network"),
        inboundTag = obj.strings("inboundTag"),
        ip = obj.strings("ip"),
        domain = obj.strings("domain"),
        protocol = obj.strings("protocol"),
        process = obj.strings("process"),
        enabled = obj.bool("enabled") ?: true,
        ruleType = when (val type = obj.string("ruleType")) {
            null -> null
            else -> type.toIntOrNull() ?: when (type.lowercase()) {
                "all" -> RuleType.ALL
                "routing" -> RuleType.ROUTING
                "dns" -> RuleType.DNS
                else -> null
            }
        },
    )

    private fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject
    private fun JsonElement?.asArrayOrNull(): JsonArray? = this as? JsonArray
    private fun JsonArray?.orEmpty(): List<JsonElement> = this?.toList() ?: emptyList()

    private fun JsonObject.child(name: String): JsonElement? {
        val exact = get(name) ?: entrySet().firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        return exact?.takeUnless { it is JsonNull }
    }

    private fun JsonObject.string(name: String): String? =
        (child(name) as? JsonPrimitive)?.asString

    private fun JsonObject.int(name: String): Int? = string(name)?.toDoubleOrNull()?.toInt()

    private fun JsonObject.bool(name: String): Boolean? =
        (child(name) as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean

    private fun JsonObject.strings(name: String): List<String>? = when (val value = child(name)) {
        null -> null
        is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.asString }.filter { it.isNotEmpty() }
        // Xray itself also allows a comma separated string here.
        is JsonPrimitive -> NetUtils.string2List(value.asString).map { it.trim() }
        else -> null
    }

    // endregion

    // region writing

    private fun writeRoutingItem(item: RoutingItem, forStorage: Boolean) = JsonObject().apply {
        if (forStorage) addProperty("id", item.id)
        addProperty("remarks", item.remarks)
        addProperty("url", item.url)
        val rules = JsonArray().apply { item.rules.forEach { add(writeRule(it, withId = forStorage)) } }
        // v2rayN declares RuleSet as a string, so a template must carry serialized rules.
        if (forStorage) add("rules", rules) else addProperty("ruleSet", compact.toJson(rules))
        addProperty("ruleNum", item.rules.size)
        addProperty("ruleVersion", 1)
        addProperty("enabled", item.enabled)
        addProperty("domainStrategy", item.domainStrategy)
        addProperty("finalOutboundTag", item.finalOutboundTag)
        addProperty("sort", item.sort)
        if (forStorage) addProperty("isActive", item.isActive)
    }

    private fun writeRule(rule: RulesItem, withId: Boolean) = JsonObject().apply {
        if (withId) addProperty("id", rule.id)
        rule.port?.let { addProperty("port", it) }
        rule.network?.let { addProperty("network", it) }
        strings("inboundTag", rule.inboundTag)
        rule.outboundTag?.let { addProperty("outboundTag", it) }
        strings("ip", rule.ip)
        strings("domain", rule.domain)
        strings("protocol", rule.protocol)
        strings("process", rule.process)
        addProperty("enabled", rule.enabled)
        rule.remarks?.let { addProperty("remarks", it) }
        rule.ruleType?.let { addProperty("ruleType", it) }
    }

    private fun JsonObject.strings(name: String, values: List<String>?) {
        values?.let { add(name, JsonArray().apply { it.forEach(::add) }) }
    }

    // endregion
}
