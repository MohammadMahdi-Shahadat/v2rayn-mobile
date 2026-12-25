package com.v2ray.ang.smart

data class ServerRef(val guid: String, val name: String)

data class ServerOutcome(val server: ServerRef, val outcome: ProbeOutcome)

sealed interface SiteDecision {
    /** The current route is fine, or no other route is better. */
    data object Keep : SiteDecision
    data class Change(val target: SiteTarget, val server: ServerRef? = null) : SiteDecision
    data object NothingWorks : SiteDecision
}

/** Pure decision logic of the per-site route check. */
object SiteDecider {
    fun isIranian(host: String, direct: ProbeOutcome?, directAddressInIran: Boolean): Boolean =
        host.endsWith(".ir") || directAddressInIran || (direct?.works == true && direct.looksPersian)

    /** The current route is a server and it failed. */
    fun afterProxyFailure(
        direct: ProbeOutcome,
        servers: List<ServerOutcome>,
        iranian: Boolean,
        allowDirectForForeign: Boolean,
    ): SiteDecision {
        if (iranian && direct.works) return SiteDecision.Change(SiteTarget.DIRECT)
        fastest(servers)?.let { return SiteDecision.Change(SiteTarget.SERVER, it) }
        if (direct.works && allowDirectForForeign) return SiteDecision.Change(SiteTarget.DIRECT)
        return SiteDecision.NothingWorks
    }

    /** The current route is the phone's own connection and it failed. */
    fun afterDirectFailure(proxy: ProbeOutcome, servers: List<ServerOutcome>): SiteDecision {
        if (proxy.works) return SiteDecision.Change(SiteTarget.PROXY)
        fastest(servers)?.let { return SiteDecision.Change(SiteTarget.SERVER, it) }
        return SiteDecision.NothingWorks
    }

    private fun fastest(servers: List<ServerOutcome>): ServerRef? =
        servers.filter { it.outcome.works }.minByOrNull { it.outcome.millis }?.server
}
