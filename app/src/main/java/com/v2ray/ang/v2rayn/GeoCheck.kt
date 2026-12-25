package com.v2ray.ang.v2rayn

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Finds geo files or categories that a config needs but the phone does not have. */
object GeoCheck {
    sealed interface Problem {
        data class MissingFile(val file: String) : Problem
        data class MissingCategory(val code: String, val file: String) : Problem
    }

    private class Cached(val length: Long, val modified: Long, val codes: Set<String>)

    private val cache = ConcurrentHashMap<String, Cached>()

    fun problem(config: JsonObject, folder: File): Problem? {
        for ((fileName, code) in references(config)) {
            val codes = try {
                categories(File(folder, fileName))
            } catch (_: IOException) {
                return Problem.MissingFile(fileName)
            }
            if (code.substringBefore('@').lowercase() !in codes) return Problem.MissingCategory(code, fileName)
        }
        return null
    }

    /** Pairs of file name and category, found in the routing rules and the DNS servers. */
    fun references(config: JsonObject): Set<Pair<String, String>> {
        val result = LinkedHashSet<Pair<String, String>>()
        collect(config.get("routing"), result)
        collect(config.get("dns"), result)
        return result
    }

    private fun collect(element: JsonElement?, into: MutableSet<Pair<String, String>>) {
        when (element) {
            is JsonObject -> element.entrySet().forEach { (key, value) ->
                // Host names of the DNS hosts map can be geosite references as well.
                parse(key)?.let(into::add)
                collect(value, into)
            }
            is JsonArray -> element.forEach { collect(it, into) }
            is JsonPrimitive -> if (element.isString) parse(element.asString)?.let(into::add)
            else -> Unit
        }
    }

    private fun parse(raw: String): Pair<String, String>? {
        val value = raw.trim().removePrefix("!")
        return when {
            value.startsWith("geosite:") -> "geosite.dat" to value.substring(8).removePrefix("!")
            value.startsWith("geoip:") -> "geoip.dat" to value.substring(6).removePrefix("!")
            value.startsWith("ext:") || value.startsWith("ext-ip:") || value.startsWith("ext-domain:") -> {
                val parts = value.split(':', limit = 3)
                if (parts.size == 3) parts[1] to parts[2].removePrefix("!") else null
            }
            else -> null
        }
    }

    private fun categories(file: File): Set<String> {
        val length = file.length()
        val modified = file.lastModified()
        cache[file.path]?.takeIf { it.length == length && it.modified == modified }?.let { return it.codes }
        val codes = GeoData.categories(file)
        cache[file.path] = Cached(length, modified, codes)
        return codes
    }
}
