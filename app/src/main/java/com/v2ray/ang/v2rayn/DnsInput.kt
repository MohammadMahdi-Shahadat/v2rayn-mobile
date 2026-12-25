package com.v2ray.ang.v2rayn

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

enum class DnsProblem { BAD_ADDRESS, BAD_RANGE, BAD_HOSTS, BAD_JSON }

/** Checks what the user typed on the DNS screen before it is stored. */
object DnsInput {
    /** Values of v2rayN's lists that make sense in Iran, plus the empty choice for the default. */
    val REMOTE_SUGGESTIONS = listOf(
        "https://cloudflare-dns.com/dns-query", "https://dns.google/dns-query",
        "https://1.1.1.1/dns-query,https://8.8.8.8/dns-query", "https://dns.quad9.net/dns-query", "8.8.8.8", "1.1.1.1",
    )
    val DIRECT_SUGGESTIONS = listOf("8.8.8.8", "1.1.1.1", "9.9.9.9", "https://dns.google/dns-query")
    val STRATEGIES = listOf("", "AsIs", "UseIP", "UseIPv4v6", "UseIPv6v4", "UseIPv4", "UseIPv6")

    private val schemes = setOf("https", "h2c", "https+local", "quic+local", "tcp", "tcp+local")

    /** An empty list means "use the default". */
    fun isValidList(value: String): Boolean = NetUtils.string2List(value).map { it.trim() }.filter { it.isNotEmpty() }.all(::isValidAddress)

    fun isValidAddress(address: String): Boolean {
        if (!address.contains("://")) {
            if (NetUtils.isIpAddress(address)) return true
            val host = address.substringBeforeLast(':', "")
            val port = address.substringAfterLast(':', "").toIntOrNull() ?: return false
            return port in 1..65535 && NetUtils.isIpAddress(host.removeSurrounding("[", "]"))
        }
        val scheme = address.substringBefore("://").lowercase()
        if (scheme !in schemes) return false
        val target = NetUtils.parseUrl("https://" + address.substringAfter("://"))
        return NetUtils.isIpAddress(target.domain) || NetUtils.isDomain(target.domain)
    }

    fun isValidRange(value: String, ipv6: Boolean): Boolean {
        val address = value.substringBefore('/')
        val bits = value.substringAfter('/', "").toIntOrNull() ?: return false
        if (!NetUtils.isIpAddress(address) || address.contains(':') != ipv6) return false
        // The pool needs at least a few hundred addresses, or sites would push each other out.
        return if (ipv6) bits in 8..118 else bits in 8..22
    }

    /** Each line holds a domain and at least one address or another domain. */
    fun areValidHosts(text: String): Boolean = text.split('\r', '\n').map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith('#') }.all { line -> line.split(' ', '\t').count { it.isNotEmpty() } >= 2 }

    fun isValidCustom(text: String): Boolean {
        val dns = runCatching { JsonParser.parseString(text) }.getOrNull() as? JsonObject ?: return false
        val servers = dns.get("servers") as? JsonArray ?: return false
        return servers.size() > 0
    }

    fun check(item: SimpleDnsItem, custom: String?): DnsProblem? = when {
        custom != null -> if (isValidCustom(custom)) null else DnsProblem.BAD_JSON
        !listOf(item.remoteDNS, item.directDNS, item.bootstrapDNS).all(::isValidList) -> DnsProblem.BAD_ADDRESS
        // The bootstrap server resolves the names of the other DNS servers, so it cannot have a name itself.
        NetUtils.string2List(item.bootstrapDNS).any { it.isNotBlank() && !isNumeric(it.trim()) } -> DnsProblem.BAD_ADDRESS
        item.fakeIP && !isValidRange(item.fakeIPRange, ipv6 = false) -> DnsProblem.BAD_RANGE
        item.fakeIP && item.fakeIPv6 && !isValidRange(item.fakeIPv6Range, ipv6 = true) -> DnsProblem.BAD_RANGE
        !areValidHosts(item.hosts) -> DnsProblem.BAD_HOSTS
        else -> null
    }

    private fun isNumeric(address: String): Boolean =
        if (address.contains("://")) NetUtils.isIpAddress(NetUtils.parseUrl("https://" + address.substringAfter("://")).domain) else isValidAddress(address)
}
