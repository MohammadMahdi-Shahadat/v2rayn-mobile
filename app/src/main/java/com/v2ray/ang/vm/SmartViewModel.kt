package com.v2ray.ang.vm

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.V2rayNSettings
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.service.ProbeClient
import com.v2ray.ang.smart.ProbeOutcome
import com.v2ray.ang.smart.ServerRef
import com.v2ray.ang.smart.SiteProbe
import com.v2ray.ang.smart.SiteRoute
import com.v2ray.ang.smart.SiteRoutes
import com.v2ray.ang.smart.SiteTarget
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One way to reach a site, with the result of trying it. [outcome] is null while it is running. */
data class SiteOption(val target: SiteTarget, val server: ServerRef? = null, val outcome: ProbeOutcome? = null)

data class SiteCheckState(val host: String, val running: Boolean, val options: List<SiteOption>)

data class SmartUiState(
    val routes: List<SiteRoute> = emptyList(),
    val batteryUnrestricted: Boolean = true,
    val check: SiteCheckState? = null,
)

class SmartViewModel(application: Application) : BaseViewModel(application) {
    private val _uiState = MutableStateFlow(SmartUiState())
    val uiState: StateFlow<SmartUiState> = _uiState.asStateFlow()

    private val probes = ProbeClient(application)
    private var checkJob: Job? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.getIntExtra("key", 0) == AppConfig.MSG_SITE_ROUTES_CHANGED) refresh()
        }
    }

    init {
        ContextCompat.registerReceiver(app, receiver, IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY), Utils.receiverFlags())
        probes.bind()
        refresh()
    }

    override fun onCleared() {
        app.unregisterReceiver(receiver)
        probes.unbind()
        super.onCleared()
    }

    fun refresh() {
        viewModelScope.launch {
            val routes = withContext(Dispatchers.IO) { V2rayNSettings.siteRoutes() }
            val power = app.getSystemService(PowerManager::class.java)
            _uiState.update { it.copy(routes = routes, batteryUnrestricted = power.isIgnoringBatteryOptimizations(app.packageName)) }
        }
    }

    /** The service applies it at once; without a running service it counts from the next start. */
    fun notifyService() = MessageHelper.sendMsg2Service(app, AppConfig.MSG_SMART_SETTINGS_CHANGED, "")

    fun saveRoute(host: String, option: SiteOption) = change {
        V2rayNSettings.putSiteRoute(
            SiteRoute(host, option.target, option.server?.guid.orEmpty(), option.server?.name.orEmpty(), auto = false, updatedAt = System.currentTimeMillis())
        )
    }

    fun removeRoute(host: String) = change { V2rayNSettings.removeSiteRoute(host) }

    fun clearLearned() = change { V2rayNSettings.clearLearnedRoutes() }

    private fun change(block: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { block() }
            notifyService()
            refresh()
        }
    }

    /** Opens the site over every route and shows which ones work. */
    fun checkSite(input: String) {
        val host = SiteRoutes.hostOf(input)
        if (host == null) {
            toastError(R.string.smart_bad_site)
            return
        }
        checkJob?.cancel()
        checkJob = viewModelScope.launch {
            val servers = withContext(Dispatchers.IO) { candidates() }
            val options = listOf(SiteOption(SiteTarget.DIRECT)) + servers.mapIndexed { index, server ->
                if (index == 0) SiteOption(SiteTarget.PROXY, server) else SiteOption(SiteTarget.SERVER, server)
            }
            _uiState.update { it.copy(check = SiteCheckState(host, true, options)) }
            coroutineScope {
                val direct = async(Dispatchers.IO) { SiteProbe().probe(host, null) }
                val others = async { probes.site(host, 443, servers) }
                show(host) { if (it.target == SiteTarget.DIRECT) it.copy(outcome = direct.await()) else it }
                val outcomes = others.await().associateBy({ it.server.guid }, { it.outcome })
                show(host) {
                    if (it.target == SiteTarget.DIRECT) it
                    else it.copy(outcome = outcomes[it.server?.guid] ?: ProbeOutcome(error = "no answer"))
                }
            }
            _uiState.update { state -> state.copy(check = state.check?.copy(running = false)) }
        }
    }

    private suspend fun show(host: String, change: suspend (SiteOption) -> SiteOption) {
        val check = _uiState.value.check?.takeIf { it.host == host } ?: return
        val options = check.options.map { change(it) }
        _uiState.update { it.copy(check = check.copy(options = options)) }
    }

    fun closeCheck() {
        checkJob?.cancel()
        _uiState.update { it.copy(check = null) }
    }

    /** The selected server first, then the fastest others of its group. */
    private fun candidates(): List<ServerRef> {
        val selected = MmkvManager.getSelectServer() ?: return emptyList()
        val profile = MmkvManager.decodeServerConfig(selected) ?: return emptyList()
        val group = MmkvManager.decodeServerList(profile.subscriptionId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID })
        val others = group.filter { it != selected }.mapNotNull { guid ->
            val item = MmkvManager.decodeServerConfig(guid)?.takeUnless { it.configType.isComplexType() } ?: return@mapNotNull null
            val delay = MmkvManager.decodeServerAffiliationInfo(guid)?.testDelayMillis ?: 0L
            Triple(ServerRef(guid, item.remarks), if (delay > 0) 0 else if (delay == 0L) 1 else 2, delay)
        }.sortedWith(compareBy({ it.second }, { it.third })).map { it.first }
        return listOf(ServerRef(selected, profile.remarks)) + others.take(MAX_OTHER_SERVERS)
    }

    private companion object {
        const val MAX_OTHER_SERVERS = 11
    }
}
