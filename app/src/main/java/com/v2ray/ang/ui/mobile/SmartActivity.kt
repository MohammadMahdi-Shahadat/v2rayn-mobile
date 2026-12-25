package com.v2ray.ang.ui.mobile

import android.annotation.SuppressLint
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.handler.MmkvManager.rememberMmkvBool
import com.v2ray.ang.service.QSTileService
import com.v2ray.ang.smart.ProbeOutcome
import com.v2ray.ang.smart.SiteRoute
import com.v2ray.ang.smart.SiteTarget
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.ConfirmDialog
import com.v2ray.ang.ui.mobile.compose.ItemDivider
import com.v2ray.ang.ui.mobile.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.mobile.compose.PreferenceGroupHeader
import com.v2ray.ang.ui.mobile.compose.SettingsMenuItem
import com.v2ray.ang.ui.mobile.compose.SettingsSwitchItem
import com.v2ray.ang.ui.mobile.compose.colorPing
import com.v2ray.ang.ui.mobile.compose.colorPingRed
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.vm.SiteCheckState
import com.v2ray.ang.vm.SiteOption
import com.v2ray.ang.vm.SmartUiState
import com.v2ray.ang.vm.SmartViewModel

/**
 * Everything that lets the VPN stay on all day: automatic routes per site, moving away from dead
 * servers and the switches Android has for it. Also opens from "Share" in a browser.
 */
class SmartActivity : BaseComponentActivity() {
    private val viewModel: SmartViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) checkSharedSite(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        checkSharedSite(intent)
    }

    private fun checkSharedSite(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        intent.getStringExtra(Intent.EXTRA_TEXT)?.let(viewModel::checkSite)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
    }

    @Composable
    override fun ScreenContent() {
        val state by viewModel.uiState.collectAsStateWithLifecycle()
        SmartScreen(
            state = state,
            onBackClick = { finish() },
            onCheck = viewModel::checkSite,
            onCloseCheck = viewModel::closeCheck,
            onChoose = { host, option -> viewModel.saveRoute(host, option); viewModel.closeCheck() },
            onRemove = viewModel::removeRoute,
            onClearLearned = viewModel::clearLearned,
            onSwitched = viewModel::notifyService,
            onBattery = ::askForBattery,
            onAlwaysOn = { open(Intent(Settings.ACTION_VPN_SETTINGS)) },
            onAddTile = ::addTile,
        )
    }

    @SuppressLint("BatteryLife")
    private fun askForBattery() = open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            LogUtil.w(AppConfig.TAG, "System screen not found: ${intent.action}", e)
            toastError(R.string.toast_system_vpn_settings_unavailable)
        }
    }

    private fun addTile() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            toast(R.string.smart_tile_manual)
            return
        }
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, QSTileService::class.java), getString(R.string.app_name),
            Icon.createWithResource(this, R.drawable.ic_stat_name), mainExecutor,
        ) { result ->
            when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> toast(R.string.smart_tile_exists)
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> toast(R.string.smart_tile_added)
                else -> Unit
            }
        }
    }
}

@Composable
private fun SmartScreen(
    state: SmartUiState,
    onBackClick: () -> Unit,
    onCheck: (String) -> Unit,
    onCloseCheck: () -> Unit,
    onChoose: (String, SiteOption) -> Unit,
    onRemove: (String) -> Unit,
    onClearLearned: () -> Unit,
    onSwitched: () -> Unit,
    onBattery: () -> Unit,
    onAlwaysOn: () -> Unit,
    onAddTile: () -> Unit,
) {
    var sites by rememberMmkvBool(AppConfig.PREF_SMART_SITES, true)
    var direct by rememberMmkvBool(AppConfig.PREF_SMART_DIRECT_FOREIGN, true)
    var failover by rememberMmkvBool(AppConfig.PREF_SMART_FAILOVER, true)
    var boot by rememberMmkvBool(AppConfig.PREF_IS_BOOTED, false)
    var site by rememberSaveable { mutableStateOf("") }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val check = {
        focus.clearFocus()
        if (site.isNotBlank()) onCheck(site)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = { AppTopBar(title = stringResource(R.string.smart_title), onBackClick = onBackClick) },
    ) { innerPadding ->
        LazyColumn(Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding).imePadding()) {
            item {
                PreferenceGroupHeader(stringResource(R.string.smart_group_auto))
                SettingsSwitchItem(
                    title = stringResource(R.string.smart_sites), summary = stringResource(R.string.smart_sites_summary),
                    checked = sites, onCheckedChange = { sites = it; onSwitched() },
                )
                SettingsSwitchItem(
                    title = stringResource(R.string.smart_direct), summary = stringResource(R.string.smart_direct_summary),
                    checked = direct, enabled = sites, onCheckedChange = { direct = it; onSwitched() },
                )
                SettingsSwitchItem(
                    title = stringResource(R.string.smart_failover), summary = stringResource(R.string.smart_failover_summary),
                    checked = failover, onCheckedChange = { failover = it; onSwitched() },
                )
                PreferenceGroupHeader(stringResource(R.string.smart_group_always))
                SettingsSwitchItem(
                    title = stringResource(R.string.title_pref_is_booted), summary = stringResource(R.string.summary_pref_is_booted),
                    checked = boot, onCheckedChange = { boot = it },
                )
                SettingsMenuItem(
                    title = stringResource(R.string.smart_battery),
                    subtitle = stringResource(if (state.batteryUnrestricted) R.string.smart_battery_done else R.string.smart_battery_summary),
                    onClick = onBattery,
                )
                SettingsMenuItem(
                    title = stringResource(R.string.smart_always_on), subtitle = stringResource(R.string.smart_always_on_summary), onClick = onAlwaysOn,
                )
                SettingsMenuItem(
                    title = stringResource(R.string.smart_tile), subtitle = stringResource(R.string.smart_tile_summary), onClick = onAddTile,
                )
                PreferenceGroupHeader(stringResource(R.string.smart_group_sites))
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = site,
                        onValueChange = { site = it },
                        label = { Text(stringResource(R.string.smart_fix_site)) },
                        placeholder = { Text("example.com") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { check() }),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(onClick = { check() }, enabled = site.isNotBlank()) { Text(stringResource(R.string.smart_check)) }
                }
                Text(
                    stringResource(R.string.smart_fix_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            if (state.routes.any { it.auto }) item {
                TextButton(onClick = { confirmClear = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.smart_clear_learned)) }
            }
            if (state.routes.isEmpty()) item {
                Text(stringResource(R.string.smart_no_routes), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
            }
            items(state.routes, key = { it.host }) { route ->
                Column(Modifier.animateItem()) {
                    SiteRouteRow(route, onClick = { onCheck(route.host) }, onRemove = { onRemove(route.host) })
                    ItemDivider()
                }
            }
            item { NavigationBarsSpacer() }
        }
    }

    state.check?.let { SiteCheckDialog(it, onChoose = { option -> onChoose(it.host, option) }, onDismiss = onCloseCheck) }
    if (confirmClear) ConfirmDialog(
        message = stringResource(R.string.smart_clear_confirm),
        onConfirm = { confirmClear = false; onClearLearned() },
        onDismiss = { confirmClear = false },
    )
}

@Composable
private fun SiteRouteRow(route: SiteRoute, onClick: () -> Unit, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(route.host, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                targetText(route.target, route.serverName) + " · " + stringResource(if (route.auto) R.string.smart_by_app else R.string.smart_by_you),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onRemove) { Icon(painterResource(R.drawable.ic_delete_24dp), stringResource(R.string.acc_delete)) }
    }
}

@Composable
private fun targetText(target: SiteTarget, serverName: String): String = when (target) {
    SiteTarget.DIRECT -> stringResource(R.string.smart_target_direct)
    SiteTarget.PROXY -> stringResource(R.string.smart_target_proxy)
    SiteTarget.SERVER -> stringResource(R.string.smart_target_server, serverName)
}

@Composable
private fun SiteCheckDialog(check: SiteCheckState, onChoose: (SiteOption) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(check.host, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Text(stringResource(if (check.running) R.string.smart_checking else R.string.smart_choose), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.size(8.dp))
                AnimatedVisibility(check.running) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(check.options, key = { it.server?.guid ?: "direct" }) { option -> OptionRow(option) { onChoose(option) } }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        containerColor = MaterialTheme.colorScheme.surface,
    )
}

@Composable
private fun OptionRow(option: SiteOption, onClick: () -> Unit) {
    val outcome = option.outcome
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(9.dp).background(outcomeColor(outcome), CircleShape))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                when (option.target) {
                    SiteTarget.DIRECT -> stringResource(R.string.smart_target_direct)
                    else -> option.server?.name.orEmpty()
                },
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (option.target == SiteTarget.PROXY) {
                Text(stringResource(R.string.smart_selected_server), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (outcome == null) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        else Text(outcomeText(outcome), color = outcomeColor(outcome), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun outcomeText(outcome: ProbeOutcome): String {
    val status = outcome.status
    return when {
        outcome.works -> stringResource(R.string.smart_works, outcome.millis)
        status != null -> stringResource(R.string.smart_refused, status)
        else -> stringResource(R.string.smart_no_answer)
    }
}

private fun outcomeColor(outcome: ProbeOutcome?): Color = when {
    outcome == null -> Color.Gray
    outcome.works -> colorPing
    else -> colorPingRed
}
