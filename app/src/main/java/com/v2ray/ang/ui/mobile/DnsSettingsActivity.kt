package com.v2ray.ang.ui.mobile

import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.ConfirmDialog
import com.v2ray.ang.ui.mobile.compose.FormDropdownField
import com.v2ray.ang.ui.mobile.compose.FormTextField
import com.v2ray.ang.ui.mobile.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.mobile.compose.PreferenceGroupHeader
import com.v2ray.ang.ui.mobile.compose.SettingsSwitchItem
import com.v2ray.ang.v2rayn.DnsInput
import com.v2ray.ang.v2rayn.SimpleDnsItem
import com.v2ray.ang.vm.DnsDraft
import com.v2ray.ang.vm.DnsSettingsViewModel

class DnsSettingsActivity : BaseComponentActivity() {
    private val viewModel: DnsSettingsViewModel by viewModels()

    @Composable
    override fun ScreenContent() {
        val draft by viewModel.draft.collectAsStateWithLifecycle()
        var confirmLeave by rememberSaveable { mutableStateOf(false) }
        val leave = { if (viewModel.isChanged) confirmLeave = true else finish() }
        BackHandler { leave() }
        DnsScreen(
            draft = draft,
            onBackClick = { leave() },
            onEdit = viewModel::edit,
            onCustom = viewModel::editCustom,
            onReset = viewModel::reset,
            onSave = { if (viewModel.save()) finish() },
        )
        if (confirmLeave) ConfirmDialog(
            message = stringResource(R.string.confirm_discard_changes),
            onConfirm = { finish() },
            onDismiss = { confirmLeave = false },
        )
    }
}

@Composable
private fun DnsScreen(
    draft: DnsDraft,
    onBackClick: () -> Unit,
    onEdit: ((SimpleDnsItem) -> SimpleDnsItem) -> Unit,
    onCustom: (Boolean, String) -> Unit,
    onReset: () -> Unit,
    onSave: () -> Unit,
) {
    val item = draft.item
    val simple = !draft.customEnabled
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(title = stringResource(R.string.dns_title), onBackClick = onBackClick, actions = {
                IconButton(onClick = onReset) { Icon(painterResource(R.drawable.ic_restore_24dp), stringResource(R.string.dns_reset)) }
                IconButton(onClick = onSave) { Icon(painterResource(R.drawable.ic_fab_check), stringResource(R.string.acc_save)) }
            })
        },
    ) { innerPadding ->
        Column(
            Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding).imePadding().verticalScroll(rememberScrollState())
        ) {
            Text(
                stringResource(R.string.dns_intro), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp),
            )
            FormDropdownField(
                label = stringResource(R.string.dns_remote), value = item.remoteDNS, options = DnsInput.REMOTE_SUGGESTIONS, editable = true,
                enabled = simple, supportingText = stringResource(R.string.dns_remote_hint), onValueChange = { text -> onEdit { it.copy(remoteDNS = text) } },
            )
            FormDropdownField(
                label = stringResource(R.string.dns_direct), value = item.directDNS, options = DnsInput.DIRECT_SUGGESTIONS, editable = true,
                enabled = simple, supportingText = stringResource(R.string.dns_direct_hint), onValueChange = { text -> onEdit { it.copy(directDNS = text) } },
            )
            FormTextField(
                label = stringResource(R.string.dns_bootstrap), value = item.bootstrapDNS, enabled = simple, keyboardType = KeyboardType.Uri,
                supportingText = stringResource(R.string.dns_bootstrap_hint), onValueChange = { text -> onEdit { it.copy(bootstrapDNS = text) } },
            )
            FormTextField(
                label = stringResource(R.string.dns_hosts), value = item.hosts, enabled = simple, placeholder = "example.com 1.2.3.4",
                supportingText = stringResource(R.string.dns_hosts_hint), onValueChange = { text -> onEdit { it.copy(hosts = text) } },
            )
            Switch(R.string.dns_common_hosts, R.string.dns_common_hosts_summary, item.addCommonHosts, simple) { on -> onEdit { it.copy(addCommonHosts = on) } }

            PreferenceGroupHeader(stringResource(R.string.dns_group_advanced))
            FormDropdownField(
                label = stringResource(R.string.dns_strategy_direct), value = item.strategy4Freedom, options = DnsInput.STRATEGIES,
                enabled = simple, onValueChange = { text -> onEdit { it.copy(strategy4Freedom = text) } },
            )
            FormDropdownField(
                label = stringResource(R.string.dns_strategy_proxy), value = item.strategy4Proxy, options = DnsInput.STRATEGIES,
                enabled = simple, onValueChange = { text -> onEdit { it.copy(strategy4Proxy = text) } },
            )
            FormDropdownField(
                label = stringResource(R.string.dns_expected), value = item.directExpectedIPs, options = listOf("", "geoip:ir"),
                enabled = simple, supportingText = stringResource(R.string.dns_expected_hint),
                onValueChange = { text -> onEdit { it.copy(directExpectedIPs = text) } },
            )
            Switch(R.string.dns_block_aaaa, R.string.dns_block_aaaa_summary, item.blockAAAAQuery, simple) { on -> onEdit { it.copy(blockAAAAQuery = on) } }
            Switch(R.string.dns_parallel, null, item.parallelQuery, simple) { on -> onEdit { it.copy(parallelQuery = on) } }
            Switch(R.string.dns_stale, R.string.dns_stale_summary, item.serveStale, simple) { on -> onEdit { it.copy(serveStale = on) } }
            Switch(R.string.dns_fake, R.string.dns_fake_summary, item.fakeIP, simple) { on -> onEdit { it.copy(fakeIP = on) } }
            if (item.fakeIP) {
                Switch(R.string.dns_fake_global, null, item.globalFakeIp, simple) { on -> onEdit { it.copy(globalFakeIp = on) } }
                FormTextField(
                    label = stringResource(R.string.dns_fake_range), value = item.fakeIPRange, enabled = simple,
                    onValueChange = { text -> onEdit { it.copy(fakeIPRange = text.trim()) } },
                )
                Switch(R.string.dns_fake6, null, item.fakeIPv6, simple) { on -> onEdit { it.copy(fakeIPv6 = on) } }
                if (item.fakeIPv6) FormTextField(
                    label = stringResource(R.string.dns_fake6_range), value = item.fakeIPv6Range, enabled = simple,
                    onValueChange = { text -> onEdit { it.copy(fakeIPv6Range = text.trim()) } },
                )
            }

            PreferenceGroupHeader(stringResource(R.string.dns_group_custom))
            Switch(R.string.dns_custom, R.string.dns_custom_summary, draft.customEnabled, true) { on -> onCustom(on, draft.custom) }
            if (draft.customEnabled) FormTextField(
                label = stringResource(R.string.dns_custom_json), value = draft.custom, maxLines = 16,
                placeholder = "{\"servers\": [\"1.1.1.1\"]}", onValueChange = { onCustom(true, it) },
            )
            NavigationBarsSpacer()
        }
    }
}

@Composable
private fun Switch(title: Int, summary: Int?, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) = SettingsSwitchItem(
    title = stringResource(title), summary = summary?.let { stringResource(it) }, checked = checked, enabled = enabled, onCheckedChange = onChange,
)
