package com.v2ray.ang.service

import android.app.Service
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.V2rayNSettings
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.smart.FailoverEnvironment
import com.v2ray.ang.smart.ProbeOutcome
import com.v2ray.ang.smart.ProxyEndpoint
import com.v2ray.ang.smart.RouteReportServer
import com.v2ray.ang.smart.ServerFailover
import com.v2ray.ang.smart.ServerOutcome
import com.v2ray.ang.smart.ServerRef
import com.v2ray.ang.smart.SiteCheckEnvironment
import com.v2ray.ang.smart.SiteProbe
import com.v2ray.ang.smart.SiteRoute
import com.v2ray.ang.smart.SiteRouteChecker
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import com.v2ray.ang.v2rayn.GeoData
import com.v2ray.ang.v2rayn.RouteReportSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

/** Runs the smart features next to the core, inside the VPN process. */
object SmartController {
    private const val FIRST_CHECK_MS = 4_000L
    private const val INTERVAL_SCREEN_ON_MS = 60_000L
    private const val INTERVAL_SCREEN_OFF_MS = 300_000L
    private const val INTERVAL_DOWN_MS = 20_000L
    private const val RELOAD_DEBOUNCE_MS = 2_500L
    private const val RELOAD_GAP_MS = 15_000L
    private const val MAX_SITE_SERVERS = 8

    private var scope: CoroutineScope? = null
    private var report: RouteReportServer? = null
    private var probes: ProbeClient? = null

    @Volatile
    private var checker: SiteRouteChecker? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val reload = Channel<Unit>(Channel.CONFLATED)
    private var iranRanges: Pair<Long, List<GeoData.IpRange>>? = null

    /** Call before the config is generated, because the config carries the listener's address. */
    @Synchronized
    fun prepare(profile: ProfileItem) {
        val wanted = V2rayNSettings.siteCheckEnabled && profile.configType != EConfigType.CUSTOM
        if (!wanted) {
            report?.close()
            report = null
        } else if (report == null) {
            report = try {
                RouteReportServer { host, port, tag -> checker?.onConnection(host, port, tag) }.also { it.start() }
            } catch (e: IOException) {
                LogUtil.w(AppConfig.TAG, "Route reports are not available", e)
                null
            }
        }
        CoreConfigManager.routeReport = report?.let { RouteReportSettings(it.port, it.token) }
    }

    /** Does nothing when it already runs, so a core reload keeps the learned state. */
    @Synchronized
    fun start(service: Service) {
        if (scope != null) return
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = ProbeClient(service.applicationContext).also { it.bind() }
        val siteChecker = SiteRouteChecker(SiteEnvironment(service, client))
        scope = newScope
        probes = client
        checker = siteChecker
        newScope.launch { siteChecker.run() }
        newScope.launch { reloadLoop() }
        newScope.launch { failoverLoop(service, client) }
    }

    @Synchronized
    fun stop() {
        scope?.cancel()
        scope = null
        checker = null
        probes?.unbind()
        probes = null
        report?.close()
        report = null
        CoreConfigManager.routeReport = null
    }

    fun onNetworkChanged() {
        wake.trySend(Unit)
    }

    /** Settings changed in the UI, for example a site route that the user set by hand. */
    fun requestReload() {
        reload.trySend(Unit)
    }

    private suspend fun reloadLoop() {
        for (request in reload) {
            // Several sites are often learned together, and every reload interrupts connections.
            delay(RELOAD_DEBOUNCE_MS)
            reload.tryReceive()
            CoreServiceManager.reloadCore()
            delay(RELOAD_GAP_MS)
        }
    }

    private suspend fun failoverLoop(service: Service, client: ProbeClient) {
        val failover = ServerFailover(ServerEnvironment(service, client))
        val power = service.getSystemService(PowerManager::class.java)
        var pause = FIRST_CHECK_MS
        while (scope?.isActive == true) {
            withTimeoutOrNull(pause) { wake.receive() }
            pause = if (power.isInteractive) INTERVAL_SCREEN_ON_MS else INTERVAL_SCREEN_OFF_MS
            if (!V2rayNSettings.failoverEnabled) continue
            val result = failover.checkOnce()
            if (result == ServerFailover.Result.ALL_DOWN && power.isInteractive) pause = INTERVAL_DOWN_MS
        }
    }

    // region servers

    private fun selected(): Pair<String, ProfileItem>? {
        val guid = MmkvManager.getSelectServer() ?: return null
        return MmkvManager.decodeServerConfig(guid)?.let { guid to it }
    }

    /** Servers to try next: the same subscription first choice, fastest known first. */
    private fun otherServers(): List<ServerRef> {
        val (guid, profile) = selected() ?: return emptyList()
        val siblings = MmkvManager.decodeServerList(profile.subscriptionId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID })
        val pool = if (siblings.any { it != guid }) siblings else MmkvManager.decodeAllServerList()
        return pool.filter { it != guid }.mapNotNull { id ->
            val item = MmkvManager.decodeServerConfig(id) ?: return@mapNotNull null
            if (item.configType.isComplexType()) return@mapNotNull null
            val delay = MmkvManager.decodeServerAffiliationInfo(id)?.testDelayMillis ?: 0L
            Triple(ServerRef(id, item.remarks), if (delay > 0) 0 else if (delay == 0L) 1 else 2, delay)
        }.sortedWith(compareBy({ it.second }, { it.third })).map { it.first }
    }

    private fun hasNetwork(context: Context): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return connectivity.allNetworks.any { network ->
            val capabilities = connectivity.getNetworkCapabilities(network) ?: return@any false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
    }

    private class ServerEnvironment(private val service: Service, private val client: ProbeClient) : FailoverEnvironment {
        override suspend fun measureCurrent(): Long = withContext(Dispatchers.IO) { CoreServiceManager.measureTunnel() }

        override suspend fun candidates(): List<ServerRef> =
            // A policy group already moves between its members inside the core.
            if (selected()?.second?.configType == EConfigType.POLICYGROUP) emptyList() else otherServers()

        override suspend fun measure(server: ServerRef): Long =
            client.delay(server.guid).also { MmkvManager.encodeServerTestDelayMillis(server.guid, it) }

        override suspend fun switchTo(server: ServerRef): Boolean {
            val previous = MmkvManager.getSelectServer()
            MmkvManager.setSelectServer(server.guid)
            val switched = withContext(Dispatchers.IO) { CoreServiceManager.reloadCore() }
            if (switched) {
                LogUtil.i(AppConfig.TAG, "Failover moved to another server")
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_SERVER_SWITCHED, server.guid)
            } else if (previous != null) {
                MmkvManager.setSelectServer(previous)
            }
            return switched
        }

        override fun hasNetwork(): Boolean = hasNetwork(service)

        override fun onAllServersDown(down: Boolean) = ConnectionAlerts.onServersDown(service, down)
    }

    // endregion

    // region sites

    private class SiteEnvironment(private val service: Service, private val client: ProbeClient) : SiteCheckEnvironment {
        private val probe = SiteProbe()

        override fun currentRoutes(): List<SiteRoute> = V2rayNSettings.siteRoutes()
        override fun allowDirectForForeign(): Boolean = V2rayNSettings.directForForeign

        override suspend fun probeTunnel(host: String, port: Int): ProbeOutcome {
            val listening = !SettingsManager.isVpnMode() || MmkvManager.decodeSettingsBool(AppConfig.PREF_ENABLE_LOCAL_PROXY, true)
            if (!listening) return probeSelectedServer(host, port)
            val endpoint = ProxyEndpoint(SettingsManager.getSocksPort(), SettingsManager.getSocksUsername(), SettingsManager.getSocksPassword())
            return withContext(Dispatchers.IO) { probe.probe(host, endpoint, port) }
        }

        override suspend fun probeSelectedServer(host: String, port: Int): ProbeOutcome {
            val (guid, profile) = selected() ?: return ProbeOutcome(error = "No server")
            return client.site(host, port, listOf(ServerRef(guid, profile.remarks))).firstOrNull()?.outcome
                ?: ProbeOutcome(error = "Probe failed")
        }

        // The app itself is excluded from the VPN, so a plain socket uses the phone's own address.
        override suspend fun probeDirect(host: String, port: Int): ProbeOutcome =
            withContext(Dispatchers.IO) { probe.probe(host, null, port) }

        override suspend fun probeOtherServers(host: String, port: Int): List<ServerOutcome> =
            client.site(host, port, otherServers().take(MAX_SITE_SERVERS))

        override suspend fun isInIran(outcome: ProbeOutcome): Boolean {
            val address = outcome.address ?: return false
            return GeoData.contains(withContext(Dispatchers.IO) { iranRanges(service) }, address)
        }

        override suspend fun proxyIsHealthy(): Boolean =
            hasNetwork(service) && withContext(Dispatchers.IO) { CoreServiceManager.measureTunnel() } >= 0

        override suspend fun directIsHealthy(): Boolean = hasNetwork(service)

        override suspend fun applyRoute(route: SiteRoute) {
            V2rayNSettings.putSiteRoute(route)
            LogUtil.i(AppConfig.TAG, "A site was moved to another route: ${route.target}")
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_SITE_ROUTES_CHANGED, route.host)
            requestReload()
        }
    }

    @Synchronized
    private fun iranRanges(context: Context): List<GeoData.IpRange> {
        val file = File(Utils.userAssetPath(context), AppConfig.GEOIP_DAT)
        val stamp = file.lastModified()
        iranRanges?.takeIf { it.first == stamp }?.let { return it.second }
        val ranges = try {
            GeoData.ipRanges(file, "ir")
        } catch (_: IOException) {
            emptyList()
        }
        iranRanges = stamp to ranges
        return ranges
    }

    // endregion
}
