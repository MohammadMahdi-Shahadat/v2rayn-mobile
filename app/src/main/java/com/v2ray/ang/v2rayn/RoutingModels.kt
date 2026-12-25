package com.v2ray.ang.v2rayn

/**
 * Data formats of v2rayN 8.x (ServiceLib/Models/Entities). Field names are the camelCase form of
 * the C# properties, which is what v2rayN itself writes when rules are exported to the clipboard.
 */
object RuleType {
    const val ALL = 0
    const val ROUTING = 1
    const val DNS = 2
}

data class RulesItem(
    val id: String = "",
    val remarks: String? = null,
    val outboundTag: String? = null,
    val port: String? = null,
    val network: String? = null,
    val inboundTag: List<String>? = null,
    val ip: List<String>? = null,
    val domain: List<String>? = null,
    val protocol: List<String>? = null,
    val process: List<String>? = null,
    val enabled: Boolean = true,
    val ruleType: Int? = null,
) {
    val hasMatcher: Boolean
        get() = !port.isNullOrBlank() || !network.isNullOrBlank() ||
            listOf(inboundTag, ip, domain, protocol, process).any { !it.isNullOrEmpty() }
}

/** One named rule set. Exactly one set is active at a time. */
data class RoutingItem(
    val id: String = "",
    val remarks: String = "",
    val url: String = "",
    val rules: List<RulesItem> = emptyList(),
    val enabled: Boolean = true,
    val domainStrategy: String = "",
    /** Outbound for traffic that matches no rule. Empty means the proxy outbound. */
    val finalOutboundTag: String = "",
    val sort: Int = 0,
    val isActive: Boolean = false,
)

data class RoutingTemplate(
    val version: String,
    val routingItems: List<RoutingItem>,
)

/** v2rayN SimpleDNSItem, reduced to the fields the Xray generator consumes. */
data class SimpleDnsItem(
    val addCommonHosts: Boolean = true,
    val fakeIP: Boolean = false,
    val globalFakeIp: Boolean = true,
    val fakeIPRange: String = Tags.FAKE_IP_RANGE,
    val fakeIPv6: Boolean = false,
    val fakeIPv6Range: String = Tags.FAKE_IPV6_RANGE,
    val blockAAAAQuery: Boolean = false,
    val directDNS: String = "",
    val remoteDNS: String = "",
    val bootstrapDNS: String = "",
    val strategy4Freedom: String = "",
    val strategy4Proxy: String = "",
    val strategy4ProxyDial: String = "",
    val serveStale: Boolean = false,
    val parallelQuery: Boolean = false,
    val hosts: String = "",
    val directExpectedIPs: String = "",
)

object Tags {
    const val PROXY = "proxy"
    const val DIRECT = "direct"
    const val BLOCK = "block"
    const val DNS_OUTBOUND = "dns"
    const val DNS_MODULE = "dns-module"
    const val DIRECT_DNS = "direct-dns"
    const val TUN = "tun"
    const val SOCKS = "socks"
    const val BALANCER_SUFFIX = "-balancer"
    const val LOOPBACK = "127.0.0.1"
    const val COMMA_ESCAPE = "<COMMA>"
    const val FAKE_IP_RANGE = "198.18.0.0/15"
    const val FAKE_IPV6_RANGE = "fc00::/18"

    const val AS_IS = "AsIs"
    const val IP_IF_NON_MATCH = "IPIfNonMatch"
    const val IP_ON_DEMAND = "IPOnDemand"

    val BUILTIN_OUTBOUNDS = listOf(PROXY, DIRECT, BLOCK)
    val DOMAIN_STRATEGIES = listOf(AS_IS, IP_IF_NON_MATCH, IP_ON_DEMAND)
}
