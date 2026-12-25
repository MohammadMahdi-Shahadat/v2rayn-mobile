package com.v2ray.ang.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Network
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import java.io.IOException
import java.lang.ref.SoftReference
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Owns the VPN interface. All setup runs on one worker thread that every instance shares, so
 * starts, stops and restarts happen strictly one after the other, also when a new instance is
 * created while the old one still closes its interface.
 */
@SuppressLint("VpnServicePolicy")
class CoreVpnService : VpnService(), ServiceControl {
    @Volatile
    private var tunnel: ParcelFileDescriptor? = null

    @Volatile
    private var stopping = false

    /** Counts the stops. A start is only valid as long as no stop came after it. */
    private val stops = AtomicInteger()

    @Volatile
    private var lastStartId = 0

    override fun onCreate() {
        super.onCreate()
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service created")
        CoreServiceManager.serviceControl = SoftReference(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NotificationManager.ensureForeground()
        // A null intent means that Android restarted the service after its process was killed.
        if (intent == null) ConnectionAlerts.onServiceStart(this)
        // Always-on: the system itself wants the connection, whatever the last command was.
        if (intent?.action == SERVICE_INTERFACE) MmkvManager.encodeSettings(AppConfig.PREF_STOP_REQUESTED, false)
        // Android keeps an instance until its interface is gone, so a start right after a stop can
        // still arrive here. The worker then finishes the stop and starts again.
        lastStartId = startId
        stopping = false
        val valid = stops.get()
        worker.execute { startTunnel(valid) }
        return START_STICKY
    }

    private fun startTunnel(valid: Int) {
        CoreServiceManager.awaitStopped()
        // Equivalent start commands (tile, boot, always-on) must not create a second tunnel.
        if (stops.get() != valid || CoreServiceManager.isRunning()) return
        val fresh = createInterface()
        if (fresh == null) {
            val message = AppLocaleManager.localizedContext(this).getString(R.string.error_vpn_interface)
            MessageHelper.sendMsg2UI(this, AppConfig.MSG_STATE_START_FAILURE, message)
            stopService()
            return
        }
        tunnel = fresh
        val started = CoreServiceManager.startCoreLoop(fresh)
        when {
            // The stop came while the core was starting and found nothing to stop. Its own task
            // is next in the queue and closes the interface.
            stops.get() != valid -> CoreServiceManager.stopCoreLoop()
            !started || LauncherManager.isStopRequested() -> stopService()
        }
    }

    /** Runs after everything that was started before the stop. */
    private fun finishStop() {
        CoreServiceManager.awaitStopped(1_500L)
        close(tunnel)
        tunnel = null
    }

    /**
     * Applies new settings without a gap: the new interface replaces the old one before the old
     * one closes, so no packet leaves outside the VPN in between.
     */
    override fun restartInPlace(): Boolean {
        if (stopping || tunnel == null) return false
        worker.execute {
            val old = tunnel
            val fresh = if (stopping) null else createInterface()
            if (fresh != null) {
                tunnel = fresh
                CoreServiceManager.replaceInterface(fresh)
                close(old)
            } else if (old != null && !stopping) {
                // The old interface still works, so at least the new core settings are applied.
                CoreServiceManager.replaceInterface(old)
            }
        }
        return true
    }

    override fun getService(): Service = this

    override fun startService() = Unit

    override fun stopService() {
        if (stopping) return
        stopping = true
        stops.incrementAndGet()
        val startId = lastStartId
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Stopping")
        CoreServiceManager.stopCoreLoop()
        // The service must be stopped before the interface closes, otherwise the core can keep
        // its ports and the next start fails with "port in use". The id keeps this from cancelling
        // a newer start that is already on its way.
        stopSelf(startId)
        worker.execute(::finishStop)
    }

    override fun onRevoke() {
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: Another app took the VPN over")
        ConnectionAlerts.onRevoked(this)
        stopService()
    }

    override fun onDestroy() {
        if (!stopping) {
            stopping = true
            stops.incrementAndGet()
            CoreServiceManager.stopCoreLoop()
            worker.execute(::finishStop)
        }
        NotificationManager.cancelNotification()
        super.onDestroy()
    }

    override fun vpnProtect(socket: Int): Boolean = protect(socket)

    override fun setUnderlyingNetworks(networks: Array<Network>?): Boolean =
        super<VpnService>.setUnderlyingNetworks(networks)

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(newBase?.let(AppLocaleManager::localizedContext))
    }

    private fun close(descriptor: ParcelFileDescriptor?) {
        try {
            descriptor?.close()
        } catch (e: IOException) {
            LogUtil.w(AppConfig.TAG, "StartCore-VPN: Failed to close the interface", e)
        }
    }

    // region interface

    private fun createInterface(): ParcelFileDescriptor? {
        if (prepare(this) != null) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Permission not granted")
            return null
        }
        return try {
            val builder = Builder().setSession(getString(R.string.app_name)).setMetered(false)
            configureNetwork(builder)
            configureApps(builder)
            builder.establish()
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to establish the interface", e)
            null
        }
    }

    private fun configureNetwork(builder: Builder) {
        val addresses = SettingsManager.getCurrentVpnInterfaceAddressConfig()
        val bypassLan = SettingsManager.routingBypassesLan()
        builder.setMtu(SettingsManager.getVpnMtu())
        builder.addAddress(addresses.ipv4Client, 30)
        if (bypassLan) {
            AppConfig.ROUTED_IP_LIST.forEach { route ->
                builder.addRoute(route.substringBefore('/'), route.substringAfter('/').toInt())
            }
        } else {
            builder.addRoute("0.0.0.0", 0)
        }
        // Without an IPv6 address here Android blocks IPv6 for the captured apps, so it cannot leak.
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED)) {
            builder.addAddress(addresses.ipv6Client, 126)
            if (bypassLan) {
                builder.addRoute("2000::", 3)
                builder.addRoute("fc00::", 18) // FakeIPv6 pool
            } else {
                builder.addRoute("::", 0)
            }
        }
        // Any address works: the core answers every query to port 53 itself. Without a server here
        // apps would ask the resolver of the mobile network, outside the tunnel.
        val servers = SettingsManager.getVpnDnsServers().filter { Utils.isPureIpAddress(it) }
        servers.ifEmpty { listOf(AppConfig.DNS_VPN) }.forEach { builder.addDnsServer(it) }
    }

    /** This app stays outside in every mode; otherwise the core would send its traffic to itself. */
    private fun configureApps(builder: Builder) {
        val self = BuildConfig.APPLICATION_ID
        val chosen = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET).orEmpty()
        val perApp = MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY) && chosen.isNotEmpty()
        val bypass = MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS)
        val installed = if (!perApp) emptyList() else (chosen - self).filter(::isInstalled)
        when {
            perApp && !bypass && installed.isNotEmpty() -> installed.forEach { builder.addAllowedApplication(it) }
            else -> {
                builder.addDisallowedApplication(self)
                if (perApp && bypass) installed.forEach { builder.addDisallowedApplication(it) }
            }
        }
    }

    private fun isInstalled(packageName: String): Boolean = try {
        packageManager.getPackageInfo(packageName, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    // endregion

    private companion object {
        val worker = Executors.newSingleThreadExecutor { Thread(it, "vpn-setup") }
    }
}
