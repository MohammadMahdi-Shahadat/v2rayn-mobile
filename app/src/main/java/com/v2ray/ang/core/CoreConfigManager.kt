package com.v2ray.ang.core

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.ConfigResult
import com.v2ray.ang.dto.entities.ProfileEntry
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.BalancerStrategyType
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.V2rayNSettings
import com.v2ray.ang.smart.SiteRoutes
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.PackageUidResolver
import com.v2ray.ang.util.Utils
import com.v2ray.ang.v2rayn.ConfigGenerationException
import com.v2ray.ang.v2rayn.GeneratorContext
import com.v2ray.ang.v2rayn.GeneratorSettings
import com.v2ray.ang.v2rayn.GeoCheck
import com.v2ray.ang.v2rayn.LocalProxySettings
import com.v2ray.ang.v2rayn.MultipleLoad
import com.v2ray.ang.v2rayn.NetUtils
import com.v2ray.ang.v2rayn.OutboundNode
import com.v2ray.ang.v2rayn.RouteReportSettings
import com.v2ray.ang.v2rayn.RoutingItem
import com.v2ray.ang.v2rayn.Tags
import com.v2ray.ang.v2rayn.TunSettings
import com.v2ray.ang.v2rayn.UnencryptedServers
import com.v2ray.ang.v2rayn.XrayConfigGenerator
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Turns the selected profile and the stored settings into an Xray config. */
object CoreConfigManager {
    private const val MAX_GROUP_DEPTH = 4
    private const val RESOLVE_TIMEOUT_SECONDS = 4L

    /** Set by the running service while it wants to learn which sites are opened. */
    @Volatile
    var routeReport: RouteReportSettings? = null

    fun getV2rayConfig(context: Context, guid: String): ConfigResult = attempt(context, guid) {
        val profile = requireProfile(context, guid)
        if (profile.configType == EConfigType.CUSTOM) return@attempt buildCustomConfig(context, guid)

        val node = buildNode(context, ProfileEntry(guid, profile), required = true)
            ?: throw ConfigGenerationException(text(context, R.string.error_no_usable_server))
        val routing = V2rayNSettings.activeRouting()
        val siteRules = SiteRoutes.toRules(V2rayNSettings.siteRoutes())
        val config = XrayConfigGenerator(
            GeneratorContext(
                node = node,
                routing = (routing ?: RoutingItem()).let { it.copy(rules = siteRules + it.rules) },
                dns = V2rayNSettings.dns(),
                settings = generatorSettings(),
                customDns = V2rayNSettings.customDns(),
                resolveOutbound = { name -> resolveRuleTarget(context, name) },
                resolveProcesses = { names ->
                    if (SettingsManager.canUseProcessRouting()) PackageUidResolver.packageNamesToUids(context, names) else emptyList()
                },
            )
        ).generate()
        GeoCheck.problem(config, File(Utils.userAssetPath(context)))?.let { problem ->
            throw ConfigGenerationException(when (problem) {
                is GeoCheck.Problem.MissingFile -> text(context, R.string.error_geo_file_missing, problem.file)
                is GeoCheck.Problem.MissingCategory -> text(context, R.string.error_geo_category_missing, problem.code, problem.file)
            })
        }
        resolveServerNames(config)
        XrayConfigGenerator.toText(config)
    }

    fun getV2rayConfig4Speedtest(context: Context, guid: String): ConfigResult = attempt(context, guid) {
        val profile = requireProfile(context, guid)
        if (profile.configType == EConfigType.CUSTOM) return@attempt buildCustomConfig(context, guid)
        val node = buildNode(context, ProfileEntry(guid, profile), required = true)
            ?: throw ConfigGenerationException(text(context, R.string.error_no_usable_server))
        XrayConfigGenerator.toText(XrayConfigGenerator.delayConfig(node))
    }

    /** Servers that can be compared side by side in one core instance; the others are left out. */
    fun probeNodes(context: Context, guids: List<String>): List<Pair<String, OutboundNode>> = guids.mapNotNull { guid ->
        val profile = MmkvManager.decodeServerConfig(guid)?.takeUnless { it.configType.isComplexType() } ?: return@mapNotNull null
        buildNode(context, ProfileEntry(guid, profile), required = false)?.let { guid to it }
    }

    private inline fun attempt(context: Context, guid: String, build: () -> String): ConfigResult = try {
        ConfigResult(true, guid, build())
    } catch (e: ConfigGenerationException) {
        ConfigResult(status = false, guid = guid, errorMessage = e.message.orEmpty())
    } catch (e: Exception) {
        // The message of a parser error can quote the config, so only its type is reported.
        LogUtil.e(AppConfig.TAG, "Config generation failed: ${e.javaClass.simpleName}")
        ConfigResult(status = false, guid = guid, errorMessage = text(context, R.string.error_config_generation, e.javaClass.simpleName))
    }

    private fun requireProfile(context: Context, guid: String): ProfileItem = MmkvManager.decodeServerConfig(guid)
        ?: throw ConfigGenerationException(text(context, R.string.toast_config_file_invalid))

    /** Unit tests have no resources, so they put their own lookup here. */
    internal var lookUpText: (Context, Int) -> String = { context, id -> AppLocaleManager.localizedContext(context).getString(id) }

    private fun text(context: Context, id: Int, vararg args: Any): String =
        lookUpText(context, id).let { if (args.isEmpty()) it else it.format(*args) }

    private fun generatorSettings(): GeneratorSettings {
        val vpn = SettingsManager.isVpnMode()
        val localProxy = !vpn || MmkvManager.decodeSettingsBool(AppConfig.PREF_ENABLE_LOCAL_PROXY, true)
        return GeneratorSettings(
            logLevel = MmkvManager.decodeSettingsString(AppConfig.PREF_LOGLEVEL) ?: "warning",
            localProxy = if (!localProxy) null else LocalProxySettings(
                port = SettingsManager.getSocksPort(),
                udpEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_SOCKS_ENABLE_UDP, AppConfig.DEFAULT_SOCKS_ENABLE_UDP),
                user = SettingsManager.getSocksUsername(),
                pass = SettingsManager.getSocksPassword(),
            ),
            tun = if (vpn) TunSettings(mtu = SettingsManager.getVpnMtu()) else null,
            sniffingEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_SNIFFING_ENABLED, true),
            destOverride = listOf("http", "tls", "quic"),
            routeOnly = MmkvManager.decodeSettingsBool(AppConfig.PREF_ROUTE_ONLY_ENABLED, false),
            domainStrategy = MmkvManager.decodeSettingsString(AppConfig.PREF_ROUTING_DOMAIN_STRATEGY) ?: Tags.AS_IS,
            statistics = true,
            probeUrl = SettingsManager.getDelayTestUrl(),
            leastPingInterval = duration(AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL, AppConfig.OBSERVATORY_LEAST_PING_INTERVAL),
            leastLoadInterval = duration(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_INTERVAL, AppConfig.OBSERVATORY_LEAST_LOAD_INTERVAL),
            leastLoadTimeout = duration(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT, AppConfig.OBSERVATORY_LEAST_LOAD_TIMEOUT),
            leastLoadSampling = MmkvManager.decodeSettingsString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING)?.trim()?.toIntOrNull()
                ?.takeIf { it > 0 } ?: AppConfig.OBSERVATORY_LEAST_LOAD_SAMPLING.toInt(),
            routeReport = routeReport,
        )
    }

    private fun duration(key: String, default: String): String =
        MmkvManager.decodeSettingsString(key)?.trim()?.takeIf { AppConfig.OBSERVATORY_DURATION_PATTERN.matches(it) } ?: default

    // region profiles to nodes

    /** A rule names a server by its remarks, as in v2rayN; learned site routes use the guid. */
    private fun resolveRuleTarget(context: Context, name: String): OutboundNode? {
        val entry = if (name.startsWith(SiteRoutes.GUID_PREFIX)) {
            val guid = name.removePrefix(SiteRoutes.GUID_PREFIX)
            MmkvManager.decodeServerConfig(guid)?.let { ProfileEntry(guid, it) }
                // A subscription update replaces guids, so fall back to the remembered name.
                ?: V2rayNSettings.siteRoutes().firstOrNull { it.serverGuid == guid }?.serverName
                    ?.takeIf { it.isNotEmpty() }?.let(SettingsManager::getProfileEntryViaRemarks)
        } else {
            SettingsManager.getProfileEntryViaRemarks(name)
        } ?: return null
        if (entry.profile.configType == EConfigType.CUSTOM) return null
        return buildNode(context, entry, required = false)
    }

    /**
     * @param required true for the selected server: a problem is then an error with an explanation
     * instead of a silently skipped group member.
     */
    private fun buildNode(context: Context, entry: ProfileEntry, required: Boolean, depth: Int = 0): OutboundNode? {
        if (depth > MAX_GROUP_DEPTH) return null
        val profile = entry.profile
        return when (profile.configType) {
            EConfigType.CUSTOM -> null
            EConfigType.POLICYGROUP -> {
                val members = CoreConfigContextBuilder.policyGroupMembers(profile)
                    .mapNotNull { buildNode(context, it, required = false, depth = depth + 1) }
                if (members.isEmpty()) null else OutboundNode.Group(entry.guid, profile.remarks, members, loadOf(profile))
            }
            EConfigType.PROXYCHAIN -> chainOf(entry, CoreConfigContextBuilder.proxyChainMembers(profile)
                .mapNotNull { buildNode(context, it, required = false, depth = depth + 1) })
            else -> {
                val current = buildSingle(context, entry, required) ?: return null
                val (previous, next) = CoreConfigContextBuilder.subscriptionNeighbors(profile)
                val hops = listOfNotNull(
                    previous?.let { buildSingle(context, it, required = false) },
                    current,
                    next?.let { buildSingle(context, it, required = false) },
                )
                chainOf(entry, hops)
            }
        }
    }

    private fun chainOf(entry: ProfileEntry, hops: List<OutboundNode>): OutboundNode? = when (hops.size) {
        0 -> null
        1 -> hops.single()
        else -> OutboundNode.Chain(entry.guid, entry.profile.remarks, hops)
    }

    private fun loadOf(profile: ProfileItem): MultipleLoad = when (BalancerStrategyType.from(profile.policyGroupType)) {
        BalancerStrategyType.LEAST_LOAD -> MultipleLoad.LEAST_LOAD
        BalancerStrategyType.RANDOM -> MultipleLoad.RANDOM
        BalancerStrategyType.ROUND_ROBIN -> MultipleLoad.ROUND_ROBIN
        BalancerStrategyType.LEAST_PING -> MultipleLoad.LEAST_PING
    }

    private fun buildSingle(context: Context, entry: ProfileEntry, required: Boolean): OutboundNode.Single? {
        val profile = entry.profile
        if (profile.configType == EConfigType.CUSTOM_OUTBOUND) {
            val outbounds = readOutbounds(MmkvManager.decodeServerRaw(entry.guid))
            return if (outbounds.isEmpty()) null else OutboundNode.Single(entry.guid, profile.remarks, outbounds)
        }
        if (profile.configType.isComplexType()) return null
        if (UnencryptedServers.isRefusedByCore(profile.configType.name, profile.security, profile.method, profile.server)) {
            if (required) throw ConfigGenerationException(text(context, R.string.error_unencrypted_server))
            return null
        }
        val outbound = runCatching { CoreOutboundBuilder.convert(profile) }.getOrNull() ?: return null
        val json = JsonUtil.parseString(JsonUtil.toJson(outbound)) ?: return null
        return OutboundNode.Single(entry.guid, profile.remarks, listOf(json), listOfNotNull(profile.server).filter(NetUtils::isDomain))
    }

    /** A custom outbound is one JSON object, or an array that forms a hand-written chain. */
    private fun readOutbounds(raw: String?): List<JsonObject> {
        val element: JsonElement = runCatching { JsonParser.parseString(raw.orEmpty()) }.getOrNull() ?: return emptyList()
        return when (element) {
            is JsonObject -> listOf(element)
            is JsonArray -> element.map { it as? JsonObject ?: return emptyList() }
            else -> emptyList()
        }
    }

    // endregion

    /**
     * Pins the addresses of the servers in the DNS hosts. The core then never has to look up its
     * own server while the network is changing. Limited in time, because it runs before connecting.
     */
    private fun resolveServerNames(config: JsonObject) {
        if (MmkvManager.decodeSettingsString(AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD, AppConfig.DEFAULT_OUTBOUND_DOMAIN_RESOLVE_METHOD) != "1") return
        val dialing = config.getAsJsonArray("outbounds").mapNotNull { it as? JsonObject }
            .filter { it.get("protocol")?.asString !in setOf("freedom", "blackhole", "dns") }
            .mapNotNull { outbound -> serverName(outbound)?.let { it to outbound } }
            .groupBy({ it.first }, { it.second })
        if (dialing.isEmpty()) return

        val preferIpv6 = MmkvManager.decodeSettingsBool(AppConfig.PREF_PREFER_IPV6, false)
        val executor = Executors.newFixedThreadPool(minOf(dialing.size, 8))
        val resolved = try {
            val names = dialing.keys.toList()
            executor.invokeAll(names.map { name -> java.util.concurrent.Callable { HttpUtil.resolveHostToIP(name, preferIpv6) } },
                RESOLVE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .mapIndexedNotNull { index, future ->
                    val ips = if (future.isCancelled) null else runCatching { future.get() }.getOrNull()
                    ips?.takeIf { it.isNotEmpty() }?.let { names[index] to it }
                }
        } finally {
            executor.shutdownNow()
        }

        val dns = config.getAsJsonObject("dns") ?: return
        val hosts = dns.get("hosts") as? JsonObject ?: JsonObject().also { dns.add("hosts", it) }
        for ((name, ips) in resolved) {
            if (!hosts.has(name)) hosts.add(name, JsonArray().apply { ips.forEach { add(it) } })
            dialing.getValue(name).forEach { outbound ->
                val sockopt = child(child(outbound, "streamSettings"), "sockopt")
                if (sockopt.has("domainStrategy")) return@forEach
                sockopt.addProperty("domainStrategy", "UseIP")
                sockopt.add("happyEyeballs", JsonObject().apply {
                    addProperty("prioritizeIPv6", preferIpv6)
                    addProperty("interleave", 2)
                })
            }
        }
    }

    private fun serverName(outbound: JsonObject): String? {
        val settings = outbound.get("settings") as? JsonObject ?: return null
        val address = (settings.get("address") as? JsonPrimitive)?.asString
            ?: ((settings.get("peers") as? JsonArray)?.firstOrNull() as? JsonObject)?.get("endpoint")?.asString?.substringBeforeLast(':')
        return address?.takeIf(NetUtils::isDomain)
    }

    private fun child(parent: JsonObject, name: String): JsonObject =
        parent.get(name) as? JsonObject ?: JsonObject().also { parent.add(name, it) }

    // region custom configs

    /** A complete config of the user. Only what Android needs is changed. */
    private fun buildCustomConfig(context: Context, guid: String): String {
        val json = runCatching { JsonParser.parseString(MmkvManager.decodeServerRaw(guid).orEmpty()) as? JsonObject }.getOrNull()
            ?: throw ConfigGenerationException(text(context, R.string.toast_config_file_invalid))
        val inbounds = json.get("inbounds") as? JsonArray ?: JsonArray().also { json.add("inbounds", it) }
        // Listeners of an imported config must not be reachable from other devices either.
        inbounds.mapNotNull { it as? JsonObject }.filter { it.has("port") }.forEach { it.addProperty("listen", Tags.LOOPBACK) }

        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED, true)) {
            if (!json.has("stats")) json.add("stats", JsonObject())
            val system = child(child(json, "policy"), "system")
            system.addProperty("statsOutboundUplink", true)
            system.addProperty("statsOutboundDownlink", true)
        }
        if (SettingsManager.isVpnMode()) {
            if (inbounds.none { (it as? JsonObject)?.get("protocol")?.asString == "tun" }) {
                inbounds.add(JsonObject().apply {
                    addProperty("tag", Tags.TUN)
                    addProperty("protocol", "tun")
                    add("settings", JsonObject().apply {
                        addProperty("name", "xray0")
                        addProperty("MTU", SettingsManager.getVpnMtu())
                    })
                    add("sniffing", JsonObject().apply {
                        addProperty("enabled", true)
                        add("destOverride", JsonArray().apply { listOf("http", "tls", "quic").forEach { add(it) } })
                    })
                })
            }
            replacePackageNames(context, json)
        }
        return XrayConfigGenerator.toText(json)
    }

    private fun replacePackageNames(context: Context, json: JsonObject) {
        val rules = (json.get("routing") as? JsonObject)?.get("rules") as? JsonArray ?: return
        for (rule in rules.mapNotNull { it as? JsonObject }) {
            val names = (rule.get("process") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.asString } ?: continue
            val uids = PackageUidResolver.packageNamesToUids(context, names)
            if (uids.isNotEmpty()) rule.add("process", JsonArray().apply { uids.forEach { add(it) } })
        }
    }

    // endregion
}
