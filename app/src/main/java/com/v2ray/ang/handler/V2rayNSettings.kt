package com.v2ray.ang.handler

import android.content.Context
import com.google.gson.Gson
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.smart.SiteRoute
import com.v2ray.ang.smart.SiteRoutes
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import com.v2ray.ang.v2rayn.RoutingImportException
import com.v2ray.ang.v2rayn.RoutingItem
import com.v2ray.ang.v2rayn.RoutingJson
import com.v2ray.ang.v2rayn.RoutingSets
import com.v2ray.ang.v2rayn.SimpleDnsItem

enum class RoutingPreset(val assetName: String, val titleRes: Int) {
    IRAN_WHITELIST("custom_routing_white_iran", R.string.preset_iran_whitelist),
    BLACKLIST("custom_routing_black", R.string.preset_blacklist),
    GLOBAL("custom_routing_global", R.string.preset_global),
    CHINA_WHITELIST("custom_routing_white", R.string.preset_china_whitelist),
}

/** Storage of the features that follow v2rayN: rule sets, DNS and per-site routes. */
object V2rayNSettings {
    private val gson = Gson()
    private val lock = Any()

    // region routing

    fun initRouting(context: Context) {
        if (!MmkvManager.decodeSettingsString(AppConfig.PREF_ROUTING_SETS).isNullOrEmpty()) return
        val sets = listOf(RoutingPreset.IRAN_WHITELIST, RoutingPreset.BLACKLIST, RoutingPreset.GLOBAL)
            .mapNotNull { loadPreset(context, it) }
        saveRoutingSets(RoutingSets.addAll(emptyList(), sets))
    }

    fun loadPreset(context: Context, preset: RoutingPreset): RoutingItem? = try {
        val text = Utils.readTextFromAssets(context, preset.assetName)
        val rules = (RoutingJson.import(text) as RoutingJson.Imported.Rules).rules
        val name = AppLocaleManager.localizedContext(context).getString(preset.titleRes)
        RoutingSets.importRules(RoutingItem(remarks = name), rules, replace = true)
    } catch (e: RoutingImportException) {
        LogUtil.e(AppConfig.TAG, "Preset ${preset.name} cannot be read", e)
        null
    }

    fun routingSets(): List<RoutingItem> = try {
        RoutingJson.readStorage(MmkvManager.decodeSettingsString(AppConfig.PREF_ROUTING_SETS))
    } catch (e: RoutingImportException) {
        LogUtil.e(AppConfig.TAG, "Stored rule sets are damaged", e)
        emptyList()
    }

    fun saveRoutingSets(sets: List<RoutingItem>): Boolean =
        MmkvManager.encodeSettings(AppConfig.PREF_ROUTING_SETS, RoutingJson.writeStorage(sets))

    fun activeRouting(): RoutingItem? = RoutingSets.active(routingSets())

    // endregion

    // region DNS

    fun dns(): SimpleDnsItem {
        val text = MmkvManager.decodeSettingsString(AppConfig.PREF_SIMPLE_DNS)
        if (text.isNullOrEmpty()) return SimpleDnsItem()
        // Gson skips Kotlin defaults, so merge the stored fields over a fresh object.
        return runCatching {
            val merged = gson.toJsonTree(SimpleDnsItem()).asJsonObject
            com.google.gson.JsonParser.parseString(text).asJsonObject.entrySet()
                .filter { merged.has(it.key) && it.value.isJsonPrimitive }.forEach { merged.add(it.key, it.value) }
            gson.fromJson(merged, SimpleDnsItem::class.java)
        }.getOrDefault(SimpleDnsItem())
    }

    fun saveDns(item: SimpleDnsItem) = MmkvManager.encodeSettings(AppConfig.PREF_SIMPLE_DNS, gson.toJson(item))

    /** Null when custom DNS is switched off. */
    fun customDns(): String? = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_DNS)
        ?.takeIf { it.isNotBlank() && MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_DNS_ENABLED, false) }

    // endregion

    // region smart routing

    fun siteRoutes(): List<SiteRoute> = SiteRoutes.read(MmkvManager.decodeSettingsString(AppConfig.PREF_SITE_ROUTES))

    fun putSiteRoute(route: SiteRoute) = synchronized(lock) { saveSiteRoutes(SiteRoutes.put(siteRoutes(), route)) }

    fun removeSiteRoute(host: String) = synchronized(lock) { saveSiteRoutes(siteRoutes().filterNot { it.host == host }) }

    fun clearLearnedRoutes() = synchronized(lock) { saveSiteRoutes(siteRoutes().filterNot { it.auto }) }

    private fun saveSiteRoutes(routes: List<SiteRoute>) =
        MmkvManager.encodeSettings(AppConfig.PREF_SITE_ROUTES, SiteRoutes.write(routes))

    val siteCheckEnabled get() = MmkvManager.decodeSettingsBool(AppConfig.PREF_SMART_SITES, true)
    val failoverEnabled get() = MmkvManager.decodeSettingsBool(AppConfig.PREF_SMART_FAILOVER, true)
    val directForForeign get() = MmkvManager.decodeSettingsBool(AppConfig.PREF_SMART_DIRECT_FOREIGN, true)

    // endregion
}
