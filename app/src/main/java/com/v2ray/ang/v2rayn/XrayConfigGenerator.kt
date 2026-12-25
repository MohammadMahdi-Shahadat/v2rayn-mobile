package com.v2ray.ang.v2rayn

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

enum class MultipleLoad { LEAST_PING, FALLBACK, RANDOM, ROUND_ROBIN, LEAST_LOAD }

/** A server as the generator sees it. Protocol specific JSON is built before it gets here. */
sealed interface OutboundNode {
    val id: String
    val remarks: String

    /** More than one element means a hand-written chain: first is the entry, last one dials out. */
    data class Single(
        override val id: String,
        override val remarks: String,
        val outbounds: List<JsonObject>,
        /** Host names that must be resolved without the tunnel, see v2rayN ProtectDomainList. */
        val protectDomains: List<String> = emptyList(),
    ) : OutboundNode

    data class Group(
        override val id: String,
        override val remarks: String,
        val children: List<OutboundNode>,
        val load: MultipleLoad = MultipleLoad.LEAST_PING,
    ) : OutboundNode

    /** Ordered along the traffic: the first child is dialed first, the last one is the exit. */
    data class Chain(
        override val id: String,
        override val remarks: String,
        val children: List<OutboundNode>,
    ) : OutboundNode
}

data class TunSettings(
    val name: String = "xray0",
    val mtu: Int = 1500,
    /** v2rayN default: sniffed names are used for routing only, the original IP is still dialed. */
    val routeOnly: Boolean = true,
)

data class LocalProxySettings(
    val port: Int,
    val udpEnabled: Boolean = true,
    val user: String? = null,
    val pass: String? = null,
)

/** Reports matched connections to a listener inside this app, for the per-site route check. */
data class RouteReportSettings(val port: Int, val token: String)

data class GeneratorSettings(
    val logLevel: String = "warning",
    /** Null means no local listener at all. The address is always 127.0.0.1. */
    val localProxy: LocalProxySettings? = LocalProxySettings(10808),
    val tun: TunSettings? = null,
    val sniffingEnabled: Boolean = true,
    val destOverride: List<String> = listOf("http", "tls"),
    val routeOnly: Boolean = false,
    val domainStrategy: String = Tags.AS_IS,
    val statistics: Boolean = false,
    val probeUrl: String = "https://www.google.com/generate_204",
    val leastPingInterval: String = "3m",
    val leastLoadInterval: String = "5m",
    val leastLoadTimeout: String = "30s",
    val leastLoadSampling: Int = 2,
    val routeReport: RouteReportSettings? = null,
)

data class GeneratorContext(
    val node: OutboundNode,
    val routing: RoutingItem?,
    val dns: SimpleDnsItem,
    val settings: GeneratorSettings,
    /** A complete Xray `dns` object. When present it replaces [dns], as custom DNS does in v2rayN. */
    val customDns: String? = null,
    /** Finds the server that a rule names in `outboundTag`; null sends the rule to the proxy. */
    val resolveOutbound: (String) -> OutboundNode? = { null },
    /** Maps Android package names of `process` rules to uids. */
    val resolveProcesses: (List<String>) -> List<String> = { emptyList() },
)

class ConfigGenerationException(message: String) : Exception(message)

/**
 * Kotlin port of v2rayN's CoreConfigV2rayService (inbounds, routing, DNS, groups and chains).
 *
 * Deliberate differences for Android, all covered by tests:
 *  - the TUN inbound has no interface/route settings, because VpnService owns the interface;
 *  - there are no "direct executable" rules, because the app itself is excluded from the VPN;
 *  - `process` holds uids, and a process rule that matches no installed app is dropped, since
 *    keeping it without the process condition would apply it to every app;
 *  - LAN listeners do not exist, listeners are always on 127.0.0.1.
 */
class XrayConfigGenerator(private val context: GeneratorContext) {
    private val settings = context.settings
    private val outbounds = ArrayList<JsonObject>()
    private val rules = ArrayList<JsonObject>()
    private val balancers = ArrayList<JsonObject>()
    private var observatorySelectors: MutableList<String>? = null
    private var burstSelectors: MutableList<String>? = null
    private var domainStrategy = settings.domainStrategy
    private val isTun = settings.tun != null
    private val protectDomains = LinkedHashSet<String>()

    fun generate(): JsonObject {
        val config = JsonObject()
        // The live log shows where traffic goes, but no complete addresses.
        config.add("log", obj("loglevel" to settings.logLevel, "maskAddress" to "half"))
        config.add("inbounds", buildInbounds())
        genOutbounds()
        genRouting()
        val dns = genDns(config)
        genStatistics(config)
        genFinalRule()

        config.add("outbounds", outbounds.toJsonArray())
        config.add("routing", JsonObject().apply {
            addProperty("domainStrategy", domainStrategy)
            add("rules", this@XrayConfigGenerator.rules.toJsonArray())
            if (balancers.isNotEmpty()) add("balancers", balancers.toJsonArray())
        })
        config.add("dns", dns)
        genObservatories(config)
        return config
    }

    // region inbounds

    private fun buildInbounds() = JsonArray().apply {
        settings.localProxy?.let { proxy ->
            add(obj(
                "tag" to Tags.SOCKS,
                "port" to proxy.port,
                "listen" to Tags.LOOPBACK,
                "protocol" to "mixed",
                "sniffing" to buildSniffing(settings.routeOnly),
                "settings" to JsonObject().apply {
                    val secured = !proxy.user.isNullOrEmpty() && !proxy.pass.isNullOrEmpty()
                    addProperty("auth", if (secured) "password" else "noauth")
                    addProperty("udp", proxy.udpEnabled)
                    addProperty("allowTransparent", false)
                    if (secured) add("accounts", listOf(obj("user" to proxy.user, "pass" to proxy.pass)).toJsonArray())
                },
            ))
        }
        settings.tun?.let { tun ->
            add(obj(
                "tag" to Tags.TUN,
                "protocol" to "tun",
                "sniffing" to buildSniffing(tun.routeOnly),
                "settings" to obj("name" to tun.name, "MTU" to tun.mtu),
            ))
        }
    }

    private fun buildSniffing(routeOnly: Boolean): JsonObject {
        val fakeIp = context.dns.fakeIP && context.customDns.isNullOrBlank()
        return if (fakeIp && !settings.sniffingEnabled) {
            obj("enabled" to true, "destOverride" to listOf("fakedns"), "routeOnly" to routeOnly, "metadataOnly" to true)
        } else {
            val override = if (fakeIp) (settings.destOverride + "fakedns").distinct() else settings.destOverride
            obj("enabled" to settings.sniffingEnabled, "destOverride" to override, "routeOnly" to routeOnly)
        }
    }

    // endregion

    // region outbounds

    private fun genOutbounds() {
        val proxies = buildNode(context.node, Tags.PROXY)
        if (proxies.isEmpty()) throw ConfigGenerationException("The selected server has no usable outbound")
        outbounds.addAll(proxies)
        outbounds.add(obj("tag" to Tags.DIRECT, "protocol" to "freedom"))
        outbounds.add(obj("tag" to Tags.BLOCK, "protocol" to "blackhole"))
        if (isTun) outbounds.add(obj("tag" to Tags.DNS_OUTBOUND, "protocol" to "dns"))
        addBalancerIfNeeded(context.node, proxies, Tags.PROXY)
    }

    private fun buildNode(node: OutboundNode, tag: String): List<JsonObject> = when (node) {
        is OutboundNode.Single -> buildSingle(node, tag)
        is OutboundNode.Group -> buildGroup(node, tag)
        is OutboundNode.Chain -> buildChain(node, tag)
    }

    private fun buildSingle(node: OutboundNode.Single, tag: String): List<JsonObject> {
        protectDomains.addAll(node.protectDomains)
        val copies = node.outbounds.map { it.deepCopy() }
        copies.firstOrNull()?.addProperty("tag", tag)
        return copies
    }

    private fun buildGroup(group: OutboundNode.Group, tag: String): List<JsonObject> {
        val children = group.children
        return children.flatMapIndexed { index, child ->
            buildNode(child, if (children.size == 1) tag else "$tag-${index + 1}-${child.remarks}")
        }
    }

    private fun buildChain(chain: OutboundNode.Chain, tag: String): List<JsonObject> {
        // The exit node carries the public tag and dials through the hop before it.
        val hops = chain.children.asReversed()
        var result = ArrayList<JsonObject>()
        hops.forEachIndexed { index, hop ->
            val currentTag = if (index == 0) tag else "chain-$tag-$index-${hop.remarks}"
            val dialerTag = hops.getOrNull(index + 1)?.let { "chain-$tag-${index + 1}-${it.remarks}" }
            val built = buildNode(hop, currentTag)
            if (dialerTag != null) built.filter { it.dialerProxy().isNullOrEmpty() }.forEach { it.setDialerProxy(dialerTag) }

            if (index != 0 && hop is OutboundNode.Group) {
                val starts = built.filter { it.tag().startsWith(currentTag) }
                if (starts.size == 1) {
                    result.filter { it.dialerProxy() == currentTag }.forEach { it.setDialerProxy(starts[0].tag()) }
                } else if (starts.size > 1) {
                    // Each group member needs its own copy of the hops in front of it.
                    val existing = result
                    result = ArrayList()
                    starts.forEachIndexed { startIndex, start ->
                        val clones = existing.map { it.deepCopy() }
                        clones.forEach { it.addProperty("tag", "${it.tag()}-clone-${startIndex + 1}") }
                        clones.forEachIndexed { k, clone ->
                            val next = clones.getOrNull(k + 1)?.tag() ?: start.tag()
                            clone.setDialerProxy(if (clone.dialerProxy() == currentTag) start.tag() else next)
                            result.add(clone)
                        }
                    }
                }
            }
            result.addAll(built)
        }
        return result
    }

    private fun JsonObject.tag(): String = get("tag")?.asString.orEmpty()

    private fun JsonObject.dialerProxy(): String? =
        getAsJsonObject("streamSettings")?.getAsJsonObject("sockopt")?.get("dialerProxy")?.asString

    private fun JsonObject.setDialerProxy(tag: String) {
        val stream = child("streamSettings")
        stream.child("sockopt").addProperty("dialerProxy", tag)
        val download = (stream.get("xhttpSettings") as? JsonObject)?.let { it.get("extra") as? JsonObject }
            ?.let { it.get("downloadSettings") as? JsonObject }
        download?.child("sockopt")?.addProperty("dialerProxy", tag)
    }

    private fun JsonObject.child(name: String): JsonObject =
        get(name) as? JsonObject ?: JsonObject().also { add(name, it) }

    // endregion

    // region balancer

    private fun addBalancerIfNeeded(node: OutboundNode, built: List<JsonObject>, tag: String) {
        if (built.count { it.tag().startsWith(tag) } <= 1) return
        val load = firstGroupLoad(node) ?: MultipleLoad.LEAST_PING
        when (load) {
            MultipleLoad.LEAST_LOAD, MultipleLoad.FALLBACK ->
                burstSelectors = (burstSelectors ?: mutableListOf()).apply { if (none { tag.startsWith(it) }) add(tag) }
            MultipleLoad.LEAST_PING ->
                observatorySelectors = (observatorySelectors ?: mutableListOf()).apply { if (none { tag.startsWith(it) }) add(tag) }
            else -> Unit
        }
        val strategy = JsonObject().apply {
            addProperty("type", when (load) {
                MultipleLoad.RANDOM -> "random"
                MultipleLoad.ROUND_ROBIN -> "roundRobin"
                MultipleLoad.LEAST_PING -> "leastPing"
                MultipleLoad.LEAST_LOAD, MultipleLoad.FALLBACK -> "leastLoad"
            })
            if (load == MultipleLoad.LEAST_LOAD) add("settings", obj("expected" to 1))
            if (load == MultipleLoad.FALLBACK) {
                add("settings", obj("expected" to 1, "maxRTT" to "5000ms", "tolerance" to 0.2))
            }
        }
        balancers.add(obj("selector" to listOf(tag), "strategy" to strategy, "tag" to tag + Tags.BALANCER_SUFFIX))
    }

    /** Breadth first: the policy group nearest to the root decides the strategy. */
    private fun firstGroupLoad(node: OutboundNode): MultipleLoad? {
        val queue = ArrayDeque(listOf(node))
        while (queue.isNotEmpty()) {
            when (val current = queue.removeFirst()) {
                is OutboundNode.Group -> return current.load
                is OutboundNode.Chain -> queue.addAll(current.children)
                is OutboundNode.Single -> Unit
            }
        }
        return null
    }

    private fun genObservatories(config: JsonObject) {
        observatorySelectors?.let {
            config.add("observatory", obj(
                "subjectSelector" to it, "probeUrl" to settings.probeUrl,
                "probeInterval" to settings.leastPingInterval, "enableConcurrency" to true,
            ))
        }
        burstSelectors?.let {
            config.add("burstObservatory", obj(
                "subjectSelector" to it,
                "pingConfig" to obj(
                    "destination" to settings.probeUrl, "interval" to settings.leastLoadInterval,
                    "sampling" to settings.leastLoadSampling, "timeout" to settings.leastLoadTimeout,
                ),
            ))
        }
    }

    // endregion

    // region routing

    private fun genRouting() {
        if (isTun) {
            rules.add(obj("network" to "udp", "port" to "135,137-139,5353", "outboundTag" to Tags.BLOCK))
            rules.add(obj("ip" to listOf("224.0.0.0/3", "ff00::/8"), "outboundTag" to Tags.BLOCK))
            // Every plain DNS query of every app ends in the core's DNS module, so none can leak.
            rules.add(obj("inboundTag" to listOf(Tags.TUN), "port" to "53", "outboundTag" to Tags.DNS_OUTBOUND))
        }
        context.routing?.domainStrategy?.takeIf { it.isNotEmpty() }?.let { domainStrategy = it }
        context.routing?.rules.orEmpty()
            .filter { it.enabled && it.ruleType != RuleType.DNS }
            .forEach(::addUserRule)
    }

    private fun addUserRule(item: RulesItem) {
        val processes = item.process.orEmpty().filter { it.isNotBlank() }
        val uids = if (processes.isEmpty()) emptyList() else context.resolveProcesses(processes)
        if (processes.isNotEmpty() && uids.isEmpty()) return

        val domains = item.domain.orEmpty().filterNot { it.startsWith('#') }.map { it.replace(Tags.COMMA_ESCAPE, ",") }
        // v2rayN keeps a rule whose domains are all commented out, which turns it into a catch-all.
        if (domains.isEmpty() && !item.domain.isNullOrEmpty() && item.copy(domain = null).hasMatcher.not()) return
        if (!item.hasMatcher) return

        val target = outboundTagFor(item.outboundTag?.takeIf { it.isNotEmpty() } ?: Tags.PROXY)
        val rule = JsonObject()
        item.port?.takeIf { it.isNotBlank() }?.let { rule.addProperty("port", it) }
        item.network?.takeIf { it.isNotBlank() }?.let { rule.addProperty("network", it) }
        item.inboundTag?.takeIf { it.isNotEmpty() }?.let { rule.add("inboundTag", it.toStringArray()) }
        rule.setTarget(target)
        item.ip?.takeIf { it.isNotEmpty() }?.let { rule.add("ip", it.toStringArray()) }
        domains.takeIf { it.isNotEmpty() }?.let { rule.add("domain", it.toStringArray()) }
        item.protocol?.takeIf { it.isNotEmpty() }?.let { rule.add("protocol", it.toStringArray()) }
        uids.takeIf { it.isNotEmpty() }?.let { rule.add("process", it.toStringArray()) }
        if (target == Tags.DIRECT && !isPrivateOnly(item)) rule.addRouteReport()
        rules.add(rule)
    }

    private fun isPrivateOnly(item: RulesItem): Boolean {
        val matchers = item.ip.orEmpty() + item.domain.orEmpty()
        return matchers.isEmpty() || matchers.all { it == "geoip:private" || it == "geosite:private" }
    }

    private fun JsonObject.setTarget(tag: String) {
        if (balancers.any { it.tag() == tag + Tags.BALANCER_SUFFIX }) addProperty("balancerTag", tag + Tags.BALANCER_SUFFIX)
        else addProperty("outboundTag", tag)
    }

    private fun JsonObject.addRouteReport() {
        val report = settings.routeReport ?: return
        add("webhook", obj(
            "url" to "http://${Tags.LOOPBACK}:${report.port}/route",
            "headers" to obj("X-Token" to report.token),
        ))
    }

    /** Returns the tag of a built-in outbound, or builds the server that the rule names. */
    private fun outboundTagFor(name: String): String {
        if (name in Tags.BUILTIN_OUTBOUNDS) return name
        val node = context.resolveOutbound(name) ?: return Tags.PROXY
        val tag = "${node.id}-${Tags.PROXY}-${node.remarks}"
        if (outbounds.any { it.tag().startsWith(tag) }) return tag
        val built = buildNode(node, tag)
        if (built.isEmpty()) return Tags.PROXY
        outbounds.addAll(built)
        addBalancerIfNeeded(node, built, tag)
        return tag
    }

    private fun finalTag(): String = outboundTagFor(RoutingRuleUtils.finalOutboundTag(context.routing))

    private fun genFinalRule() {
        val tag = finalTag()
        val hasBalancer = balancers.any { it.tag() == tag + Tags.BALANCER_SUFFIX }
        // The first outbound already receives unmatched traffic, so v2rayN omits a plain proxy rule.
        if (!hasBalancer && tag == Tags.PROXY && settings.routeReport == null) return
        val rule = JsonObject()
        if (domainStrategy == Tags.IP_IF_NON_MATCH) rule.add("ip", listOf("0.0.0.0/0", "::/0").toStringArray())
        else rule.addProperty("network", "tcp,udp")
        rule.setTarget(tag)
        if (tag != Tags.BLOCK) rule.addRouteReport()
        rules.add(rule)
    }

    // endregion

    // region DNS

    private class DnsPlan {
        var direct = emptyList<String>()
        var remote = emptyList<String>()
        var bootstrap = emptyList<String>()
        val serverDomains = LinkedHashSet<String>()
        val directDomains = LinkedHashSet<String>()
        val directGeosites = LinkedHashSet<String>()
        val proxyDomains = LinkedHashSet<String>()
        val proxyGeosites = LinkedHashSet<String>()
        val expectedDomains = LinkedHashSet<String>()
        val expectedIps = LinkedHashSet<String>()
        var useDirect = false
    }

    private fun genDns(config: JsonObject): JsonElement {
        context.customDns?.takeIf { it.isNotBlank() }?.let { return genCustomDns(it) }

        val item = context.dns
        applyStrategies(item)
        val plan = buildDnsPlan(item)
        val fakeDomains = LinkedHashSet<String>()
        if (item.fakeIP) {
            fakeDomains += plan.proxyDomains + plan.proxyGeosites
            if (item.globalFakeIp) fakeDomains += plan.directDomains + plan.directGeosites + plan.expectedDomains
        }
        if (fakeDomains.isNotEmpty()) config.add("fakedns", buildFakeDns(item))

        val dns = JsonObject()
        buildHosts(item)?.let { dns.add("hosts", it) }
        dns.add("servers", buildDnsServers(plan, fakeDomains))
        if (item.serveStale) dns.addProperty("serveStale", true)
        if (item.parallelQuery) dns.addProperty("enableParallelQuery", true)
        dns.addProperty("disableFallbackIfMatch", true)
        if (item.blockAAAAQuery) dns.addProperty("queryStrategy", "UseIPv4")
        dns.addProperty("tag", Tags.DNS_MODULE)

        rules.add(0, obj("inboundTag" to listOf(Tags.DIRECT_DNS), "outboundTag" to Tags.DIRECT))
        rules.add(obj("inboundTag" to listOf(Tags.DNS_MODULE)).apply { setTarget(finalTag()) })
        return dns
    }

    private fun applyStrategies(item: SimpleDnsItem) {
        fun active(value: String) = value.isNotEmpty() && value != Tags.AS_IS
        if (active(item.strategy4Freedom)) {
            outbounds.firstOrNull { it.tag() == Tags.DIRECT }
                ?.child("streamSettings")?.child("sockopt")?.addProperty("domainStrategy", item.strategy4Freedom)
        }
        val proxies = outbounds.filter { it.get("protocol")?.asString !in setOf("freedom", "blackhole", "dns") }
        if (active(item.strategy4Proxy)) proxies.forEach { it.addProperty("targetStrategy", item.strategy4Proxy) }
        if (active(item.strategy4ProxyDial)) proxies.forEach {
            it.child("streamSettings").child("sockopt").addProperty("domainStrategy", item.strategy4ProxyDial)
        }
    }

    private fun buildDnsPlan(item: SimpleDnsItem) = DnsPlan().apply {
        direct = parseDnsAddresses(item.directDNS, DEFAULT_DIRECT_DNS)
        remote = parseDnsAddresses(item.remoteDNS, DEFAULT_REMOTE_DNS)
        bootstrap = parseDnsAddresses(item.bootstrapDNS, DEFAULT_BOOTSTRAP_DNS)
        (direct + remote).filterNot(NetUtils::isIpAddress).forEach {
            val domain = NetUtils.parseUrl(it).domain
            if (domain != "localhost" && NetUtils.isDomain(domain)) serverDomains.add("full:$domain")
        }
        expectedIps += NetUtils.string2List(item.directExpectedIPs).map { it.trim() }.filter { it.isNotEmpty() }
        val regions = expectedIps.filter { it.startsWith("geoip:", true) }.map { it.drop(6) }.filter { it.isNotEmpty() }

        val rules = context.routing?.rules.orEmpty()
        // The core stops at the first match, so only the first catch-all decides the default path.
        val catchAll = rules.firstOrNull { RoutingRuleUtils.isCatchAllRule(it) }
        useDirect = (catchAll?.outboundTag ?: RoutingRuleUtils.finalOutboundTag(context.routing)) == Tags.DIRECT

        val classified = HashSet<String>()
        for (rule in rules) {
            if (!rule.enabled || rule.domain.isNullOrEmpty()) continue
            if (rule.ruleType == RuleType.ROUTING || rule.outboundTag == Tags.BLOCK) continue
            // The DNS module does not know which app asked, so an app rule must not steer it.
            if (!rule.process.isNullOrEmpty()) continue
            val isDirect = rule.outboundTag == Tags.DIRECT
            for (raw in rule.domain) {
                if (raw.startsWith('#')) continue
                val domain = raw.replace(Tags.COMMA_ESCAPE, ",")
                if (!classified.add(domain.lowercase())) continue
                val geosite = domain.startsWith("geosite:") || domain.startsWith("ext:")
                when {
                    geosite && !isDirect -> proxyGeosites.add(domain)
                    geosite && regions.any { isRegionDomain(domain, it) } -> expectedDomains.add(domain)
                    geosite -> directGeosites.add(domain)
                    isDirect -> directDomains.add(domain)
                    else -> proxyDomains.add(domain)
                }
            }
        }
    }

    private fun isRegionDomain(domain: String, region: String) =
        domain.endsWith("-$region", true) || domain.endsWith("@$region", true) || domain.equals("geosite:$region", true)

    private fun parseDnsAddresses(value: String, fallback: String): List<String> =
        NetUtils.string2List(value).map { it.trim() }.filter { it.isNotEmpty() }
            .map { if (it.startsWith("dhcp", true)) "localhost" else it }.distinct().ifEmpty { listOf(fallback) }

    private fun buildDnsServers(plan: DnsPlan, fakeDomains: Set<String>) = JsonArray().apply {
        fun add(
            addresses: List<String>, domains: Set<String>?, isDirect: Boolean = false,
            finalQuery: Boolean = true, expected: Set<String> = emptySet(), skipFallback: Boolean = true,
        ) {
            if (domains != null && domains.isEmpty()) return
            addresses.forEachIndexed { index, address ->
                add(buildDnsServer(address).apply {
                    domains?.let { add("domains", it.toStringArray()) }
                    addProperty("skipFallback", skipFallback)
                    if (expected.isNotEmpty()) add("expectedIPs", expected.toStringArray())
                    if (finalQuery && index == addresses.lastIndex) addProperty("finalQuery", true)
                    if (isDirect) addProperty("tag", Tags.DIRECT_DNS)
                })
            }
        }

        add(plan.bootstrap, plan.serverDomains)
        add(plan.direct, protectDomains, isDirect = true)
        if (fakeDomains.isNotEmpty()) add(obj("address" to "fakedns", "domains" to fakeDomains.toList()))
        add(plan.remote, plan.proxyDomains)
        add(plan.direct, plan.directDomains, isDirect = true)
        add(plan.remote, plan.proxyGeosites)
        add(plan.direct, plan.directGeosites, isDirect = true)
        add(plan.direct, plan.expectedDomains, isDirect = true, finalQuery = false, expected = plan.expectedIps)
        add(plan.remote, plan.expectedDomains)
        if (plan.useDirect) add(plan.direct, null, isDirect = true, skipFallback = false)
        else plan.remote.forEach { add(JsonPrimitive(it)) }
    }

    private fun buildDnsServer(address: String): JsonObject {
        if (NetUtils.isIpAddress(address)) return obj("address" to address)
        val url = NetUtils.parseUrl(address)
        val port = url.port.takeIf { it > 0 }
        return when {
            url.scheme.isEmpty() || url.scheme.startsWith("udp", true) -> obj("address" to url.domain, "port" to port)
            url.scheme.startsWith("tcp", true) -> obj("address" to "${url.scheme}://${url.domain}", "port" to port)
            else -> obj("address" to address)
        }
    }

    private fun buildHosts(item: SimpleDnsItem): JsonObject? {
        val userHosts = NetUtils.parseHosts(item.hosts)
        if (!item.addCommonHosts && userHosts.isEmpty()) return null
        val hosts = JsonObject()
        if (item.addCommonHosts) PREDEFINED_HOSTS.forEach { (name, ips) -> hosts.add(name, ips.toStringArray()) }
        userHosts.forEach { (name, ips) -> hosts.add(name, ips.toStringArray()) }
        return hosts
    }

    private fun buildFakeDns(item: SimpleDnsItem): JsonElement {
        fun pool(range: String, maxBits: Int): JsonObject {
            val bits = range.substringAfter('/', "").toIntOrNull()
            val valid = NetUtils.isIpAddress(range.substringBefore('/')) && bits != null && bits in 1..maxBits - 2
            if (!valid) throw ConfigGenerationException("Invalid FakeIP range: $range")
            // Xray rejects a pool whose size is not strictly below the size of the subnet. Like
            // v2rayN, IPv4 uses the whole subnet and IPv6 at most 65535 addresses.
            val hostBits = maxBits - bits
            val size = if (maxBits == 128 && hostBits >= 16) 65535L else (1L shl hostBits) - 1
            return obj("ipPool" to range, "poolSize" to size)
        }
        val v4 = pool(item.fakeIPRange.ifEmpty { Tags.FAKE_IP_RANGE }, 32)
        if (!item.fakeIPv6 || item.blockAAAAQuery) return v4
        return listOf(v4, pool(item.fakeIPv6Range.ifEmpty { Tags.FAKE_IPV6_RANGE }, 128)).toJsonArray()
    }

    private fun genCustomDns(text: String): JsonElement {
        val dns = runCatching { com.google.gson.JsonParser.parseString(text) as? JsonObject }.getOrNull()
            ?: throw ConfigGenerationException("The custom DNS is not a JSON object")
        if (protectDomains.isNotEmpty()) {
            val servers = dns.get("servers") as? JsonArray
                ?: throw ConfigGenerationException("The custom DNS has no server list")
            servers.add(obj(
                "address" to DEFAULT_BOOTSTRAP_DNS, "skipFallback" to true,
                "domains" to protectDomains.toList(), "tag" to Tags.DIRECT_DNS,
            ))
            rules.add(0, obj("inboundTag" to listOf(Tags.DIRECT_DNS), "outboundTag" to Tags.DIRECT))
        }
        dns.addProperty("tag", Tags.DNS_MODULE)
        rules.add(obj("inboundTag" to listOf(Tags.DNS_MODULE)).apply { setTarget(Tags.PROXY) })
        return dns
    }

    // endregion

    private fun genStatistics(config: JsonObject) {
        if (!settings.statistics) return
        config.add("stats", JsonObject())
        config.add("policy", obj("system" to obj("statsOutboundUplink" to true, "statsOutboundDownlink" to true)))
    }

    companion object {
        const val DEFAULT_DIRECT_DNS = "8.8.8.8"
        const val DEFAULT_REMOTE_DNS = "https://cloudflare-dns.com/dns-query"
        const val DEFAULT_BOOTSTRAP_DNS = "8.8.8.8"

        private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

        fun toText(config: JsonObject): String = gson.toJson(config)

        /**
         * One local listener per server, like v2rayN's speed test config. Several servers can then
         * be compared inside a single core instance. Servers keep the order of [ports].
         */
        fun probeConfig(nodes: List<OutboundNode>, ports: List<Int>, user: String, pass: String): JsonObject {
            require(nodes.size == ports.size)
            val inbounds = ArrayList<JsonObject>()
            val outbounds = ArrayList<JsonObject>()
            val rules = ArrayList<JsonObject>()
            nodes.forEachIndexed { index, node ->
                // Chains and single servers are supported; a group would need its own balancer.
                val tag = "probe-$index"
                val built = XrayConfigGenerator(GeneratorContext(node, null, SimpleDnsItem(), GeneratorSettings())).buildNode(node, tag)
                if (built.isEmpty()) return@forEachIndexed
                inbounds.add(obj("tag" to "in-$index", "listen" to Tags.LOOPBACK, "port" to ports[index], "protocol" to "mixed",
                    "settings" to JsonObject().apply {
                        addProperty("auth", "password")
                        add("accounts", listOf(obj("user" to user, "pass" to pass)).toJsonArray())
                    }))
                outbounds.addAll(built)
                rules.add(obj("inboundTag" to listOf("in-$index"), "outboundTag" to tag))
            }
            return obj("log" to obj("loglevel" to "none"), "inbounds" to inbounds.toJsonArray(),
                "outbounds" to outbounds.toJsonArray(), "routing" to obj("domainStrategy" to Tags.AS_IS, "rules" to rules.toJsonArray()))
        }

        /** Outbounds only: the core library drops everything else when it measures a delay. */
        fun delayConfig(node: OutboundNode): JsonObject {
            val built = XrayConfigGenerator(GeneratorContext(node, null, SimpleDnsItem(), GeneratorSettings())).buildNode(node, Tags.PROXY)
            if (built.isEmpty()) throw ConfigGenerationException("The server has no usable outbound")
            return obj("log" to obj("loglevel" to "none"), "outbounds" to built.toJsonArray())
        }

        /** Global.PredefinedHosts of v2rayN. */
        val PREDEFINED_HOSTS: Map<String, List<String>> = linkedMapOf(
            "dns.google" to listOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844"),
            "dns.alidns.com" to listOf("223.5.5.5", "223.6.6.6", "2400:3200::1", "2400:3200:baba::1"),
            "one.one.one.one" to listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001"),
            "1dot1dot1dot1.cloudflare-dns.com" to listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001"),
            "cloudflare-dns.com" to listOf("104.16.249.249", "104.16.248.249", "2606:4700::6810:f8f9", "2606:4700::6810:f9f9"),
            "dns.cloudflare.com" to listOf("162.159.61.8", "172.64.41.8", "2a06:98c1:52::8", "2803:f800:53::8"),
            "dot.pub" to listOf("1.12.12.12", "120.53.53.53"),
            "doh.pub" to listOf("1.12.12.12", "120.53.53.53"),
            "dns.quad9.net" to listOf("9.9.9.9", "149.112.112.112", "2620:fe::fe", "2620:fe::9"),
            "dns.yandex.net" to listOf("77.88.8.8", "77.88.8.1", "2a02:6b8::feed:0ff", "2a02:6b8:0:1::feed:0ff"),
            "dns.sb" to listOf("45.11.45.11", "185.222.222.222", "2a09::", "2a11::"),
            "dns.umbrella.com" to listOf("208.67.220.220", "208.67.222.222", "2620:119:35::35", "2620:119:53::53"),
            "dns.sse.cisco.com" to listOf("208.67.220.220", "208.67.222.222", "2620:119:35::35", "2620:119:53::53"),
            "engage.cloudflareclient.com" to listOf("162.159.192.1", "2606:4700:d0::a29f:c001"),
        )

        private fun obj(vararg entries: Pair<String, Any?>) = JsonObject().apply {
            entries.forEach { (key, value) ->
                when (value) {
                    null -> Unit
                    is JsonElement -> add(key, value)
                    is String -> addProperty(key, value)
                    is Number -> addProperty(key, value)
                    is Boolean -> addProperty(key, value)
                    is List<*> -> add(key, JsonArray().apply { value.forEach { add(it as String) } })
                    else -> error("Unsupported JSON value for $key")
                }
            }
        }

        private fun Collection<String>.toStringArray() = JsonArray().also { array -> forEach(array::add) }
        private fun Collection<JsonObject>.toJsonArray() = JsonArray().also { array -> forEach(array::add) }
    }
}
