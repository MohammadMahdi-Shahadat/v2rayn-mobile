package com.v2ray.ang.smart

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.v2ray.ang.v2rayn.NetUtils
import com.v2ray.ang.v2rayn.RulesItem
import com.v2ray.ang.v2rayn.Tags

/** Where the traffic of one site goes. DIRECT leaves with the phone's own (Iranian) address. */
enum class SiteTarget { DIRECT, PROXY, SERVER }

/** An exception for one host, either learned by the route check or set by the user. */
data class SiteRoute(
    val host: String,
    val target: SiteTarget,
    val serverGuid: String = "",
    val serverName: String = "",
    val auto: Boolean = true,
    val updatedAt: Long = 0L,
)

object SiteRoutes {
    /** Prefix of an outbound name that carries a server guid instead of a server name. */
    const val GUID_PREFIX = "guid:"
    private const val MAX_ROUTES = 500
    private val gson = Gson()

    /** Accepts a pasted address or a shared page and returns its bare host name, or null. */
    fun hostOf(input: String?): String? {
        val text = input.orEmpty().trim()
        val candidate = Regex("""https?://\S+""").find(text)?.value ?: text.split(Regex("""\s+""")).first()
        val host = NetUtils.parseUrl(candidate).domain.trimEnd('.').lowercase()
        val ascii = runCatching { java.net.IDN.toASCII(host) }.getOrNull()?.lowercase() ?: return null
        return ascii.takeIf { NetUtils.isDomain(it) && it.contains('.') }
    }

    fun put(routes: List<SiteRoute>, route: SiteRoute): List<SiteRoute> {
        val others = routes.filterNot { it.host == route.host }
        // Manual entries are never pushed out by learned ones.
        val overflow = others.size + 1 - MAX_ROUTES
        val dropped = if (overflow <= 0) emptySet() else
            others.filter { it.auto }.sortedBy { it.updatedAt }.take(overflow).mapTo(HashSet()) { it.host }
        return listOf(route) + others.filterNot { it.host in dropped }
    }

    /**
     * Rules that go in front of the active rule set. They only match TCP, so the rule that blocks
     * QUIC still applies and browsers fall back to TCP, where the chosen route works.
     */
    fun toRules(routes: List<SiteRoute>): List<RulesItem> = routes
        .groupBy { if (it.target == SiteTarget.SERVER) GUID_PREFIX + it.serverGuid else it.target.name }
        .map { (key, group) ->
            val tag = when (group.first().target) {
                SiteTarget.DIRECT -> Tags.DIRECT
                SiteTarget.PROXY -> Tags.PROXY
                SiteTarget.SERVER -> key
            }
            RulesItem(id = "site-$key", remarks = "Site routes", outboundTag = tag, network = "tcp",
                domain = group.flatMap(::matchers).distinct())
        }

    private fun matchers(route: SiteRoute): List<String> {
        // A learned result is only known for that host; a manual one is meant for the whole site.
        if (route.auto) return listOf("full:${route.host}")
        return listOf("domain:${route.host.removePrefix("www.")}")
    }

    fun find(routes: List<SiteRoute>, host: String): SiteRoute? = routes.firstOrNull {
        if (it.auto) it.host == host
        else it.host.removePrefix("www.").let { base -> host == base || host.endsWith(".$base") }
    }

    fun write(routes: List<SiteRoute>): String = gson.toJson(routes)

    fun read(text: String?): List<SiteRoute> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching {
            JsonParser.parseString(text).asJsonArray.mapNotNull { element ->
                val o = element.asJsonObject
                val host = o.get("host")?.asString ?: return@mapNotNull null
                val target = SiteTarget.entries.firstOrNull { it.name == o.get("target")?.asString } ?: return@mapNotNull null
                SiteRoute(
                    host = host, target = target,
                    serverGuid = o.get("serverGuid")?.asString.orEmpty(),
                    serverName = o.get("serverName")?.asString.orEmpty(),
                    auto = o.get("auto")?.asBoolean ?: true,
                    updatedAt = o.get("updatedAt")?.asLong ?: 0L,
                )
            }
        }.getOrDefault(emptyList())
    }
}
