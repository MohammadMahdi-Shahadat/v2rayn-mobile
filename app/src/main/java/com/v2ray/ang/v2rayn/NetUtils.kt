package com.v2ray.ang.v2rayn

import java.net.InetAddress
import java.net.URI

/** Ports of the parsing helpers in v2rayN ServiceLib/Common/Utils.cs. No DNS lookup happens here. */
object NetUtils {
    data class ParsedUrl(val domain: String, val scheme: String, val port: Int, val path: String)

    private val ipv4 = Regex("""^(25[0-5]|2[0-4]\d|1?\d?\d)(\.(25[0-5]|2[0-4]\d|1?\d?\d)){3}$""")
    private val general = Regex("""^(?:([a-zA-Z][a-zA-Z0-9+.-]*):/{2,})?([^/?#]+)([^?#]*)?.*$""")
    private val fileExtensions = setOf("json", "txt", "xml", "cfg", "ini", "log", "yaml", "yml", "toml")
    private val domainLabel = Regex("""^[\p{L}\p{N}_]([\p{L}\p{N}_-]{0,61}[\p{L}\p{N}_])?$""")

    fun string2List(value: String?): List<String> =
        if (value.isNullOrBlank()) emptyList()
        else value.replace("\r", "").replace("\n", "").split(',').filter { it.isNotEmpty() }

    fun isIpv4(value: String): Boolean = ipv4.matches(value)

    fun isIpv6(value: String): Boolean {
        if (value.count { it == ':' } < 2 || value.any { it !in "0123456789abcdefABCDEF:." }) return false
        // Only hex digits, colons and dots are left, so this parses a literal and never resolves a name.
        return runCatching { InetAddress.getByName(value) }.isSuccess
    }

    fun isIpAddress(value: String): Boolean = isIpv4(value) || isIpv6(value)

    fun isDomain(value: String?): Boolean {
        if (value.isNullOrEmpty() || value.length > 253 || isIpAddress(value)) return false
        if (value.contains('.') && value.substringAfterLast('.').lowercase() in fileExtensions) return false
        val labels = value.removeSuffix(".").split('.')
        return labels.all { domainLabel.matches(it) } && !(labels.last().all { it.isDigit() })
    }

    fun parseUrl(url: String?): ParsedUrl {
        if (url.isNullOrBlank()) return ParsedUrl("", "", 0, "")
        runCatching { URI(url) }.getOrNull()?.let { uri ->
            if (uri.isAbsolute && !uri.host.isNullOrEmpty()) {
                val port = if (uri.port == defaultPort(uri.scheme)) 0 else uri.port.coerceAtLeast(0)
                val path = uri.rawPath.orEmpty().ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
                return ParsedUrl(uri.host.removeSurrounding("[", "]"), uri.scheme.lowercase(), port, path)
            }
        }
        general.matchEntire(url)?.let { match ->
            val authority = match.groupValues[2].let { a ->
                val at = a.lastIndexOf('@')
                if (at > 0) a.substring(at + 1) else a
            }
            val (domain, port) = parseAuthority(authority)
            if (domain.isNotEmpty()) return ParsedUrl(domain, match.groupValues[1], port, match.groupValues[3])
        }
        return ParsedUrl(url, "", 0, "")
    }

    private fun defaultPort(scheme: String): Int = when (scheme.lowercase()) {
        "https" -> 443
        "http" -> 80
        else -> -1
    }

    private fun parseAuthority(authority: String): Pair<String, Int> {
        if (authority.startsWith('[')) {
            val end = authority.indexOf(']')
            if (end > 0) {
                val port = authority.substring(end + 1).removePrefix(":").toIntOrNull() ?: 0
                return authority.substring(1, end) to port
            }
        }
        val colon = authority.lastIndexOf(':')
        if (colon > 0 && authority.indexOf(':') == colon) {
            val port = authority.substring(colon + 1).toIntOrNull()
            if (port != null && port in 1..65535) return authority.substring(0, colon) to port
        }
        return authority to 0
    }

    /** `domain ip [ip...]` per line, comments start with '#'. */
    fun parseHosts(content: String?): Map<String, List<String>> {
        val result = LinkedHashMap<String, MutableList<String>>()
        content.orEmpty().split('\r', '\n').map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith('#') }
            .map { line -> line.split(' ', '\t').filter { it.isNotEmpty() } }
            .filter { it.size >= 2 }
            .forEach { parts -> result.getOrPut(parts[0]) { mutableListOf() }.addAll(parts.drop(1)) }
        return result
    }
}
