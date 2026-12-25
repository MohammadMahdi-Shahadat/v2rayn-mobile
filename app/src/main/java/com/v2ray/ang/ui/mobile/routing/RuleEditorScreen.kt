package com.v2ray.ang.ui.mobile.routing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.FormDropdownField
import com.v2ray.ang.ui.mobile.compose.FormTextField
import com.v2ray.ang.ui.mobile.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.mobile.compose.PreferenceGroupHeader
import com.v2ray.ang.ui.mobile.compose.SettingsListItem
import com.v2ray.ang.ui.mobile.compose.SettingsSwitchItem
import com.v2ray.ang.v2rayn.RuleDraft
import com.v2ray.ang.v2rayn.RuleType
import com.v2ray.ang.v2rayn.Tags

@Composable
internal fun RuleEditorScreen(
    draft: RuleDraft,
    serverNames: List<String>,
    onBackClick: () -> Unit,
    onEdit: ((RuleDraft) -> RuleDraft) -> Unit,
    onPickApps: () -> Unit,
    onSave: () -> Unit,
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(title = stringResource(if (draft.isNew) R.string.rule_add else R.string.rule_edit), onBackClick = onBackClick, actions = {
                IconButton(onClick = onSave) { Icon(painterResource(R.drawable.ic_fab_check), stringResource(R.string.acc_save)) }
            })
        },
    ) { innerPadding ->
        Column(
            Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding).imePadding().verticalScroll(rememberScrollState())
        ) {
            FormTextField(label = stringResource(R.string.rule_name), value = draft.remarks, onValueChange = { text -> onEdit { it.copy(remarks = text) } })
            val outbounds = (Tags.BUILTIN_OUTBOUNDS + serverNames + draft.outboundTag).distinct()
            SettingsListItem(
                title = stringResource(R.string.rule_outbound), entries = outbounds.map { outboundLabel(it) }, values = outbounds,
                selectedValue = draft.outboundTag, onSelected = { value -> onEdit { it.copy(outboundTag = value) } },
            )
            SettingsSwitchItem(title = stringResource(R.string.rule_enabled), checked = draft.enabled, onCheckedChange = { on -> onEdit { it.copy(enabled = on) } })

            PreferenceGroupHeader(stringResource(R.string.rule_conditions))
            Text(
                stringResource(R.string.rule_conditions_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            FormTextField(
                label = stringResource(R.string.rule_domains), value = draft.domains, maxLines = 10, placeholder = "domain:example.com",
                supportingText = stringResource(R.string.rule_domains_hint), onValueChange = { text -> onEdit { it.copy(domains = text) } },
            )
            FormTextField(
                label = stringResource(R.string.rule_ips), value = draft.ips, maxLines = 10, placeholder = "geoip:ir",
                supportingText = stringResource(R.string.rule_ips_hint), onValueChange = { text -> onEdit { it.copy(ips = text) } },
            )
            FormTextField(
                label = stringResource(R.string.rule_port), value = draft.port, placeholder = "80,443,1000-2000",
                onValueChange = { text -> onEdit { it.copy(port = text) } },
            )
            FormDropdownField(
                label = stringResource(R.string.rule_network), value = draft.network, options = RuleDraft.NETWORKS,
                onValueChange = { text -> onEdit { it.copy(network = text) } },
            )
            Chips(R.string.rule_protocol, RuleDraft.PROTOCOLS, draft.protocols) { list -> onEdit { it.copy(protocols = list) } }
            FormTextField(
                label = stringResource(R.string.rule_apps), value = draft.processes, maxLines = 8,
                supportingText = stringResource(R.string.rule_apps_hint), onValueChange = { text -> onEdit { it.copy(processes = text) } },
            )
            OutlinedButton(onClick = onPickApps, modifier = Modifier.padding(horizontal = 16.dp)) { Text(stringResource(R.string.rule_pick_apps)) }

            PreferenceGroupHeader(stringResource(R.string.rule_advanced))
            SettingsListItem(
                title = stringResource(R.string.rule_type),
                entries = listOf(stringResource(R.string.rule_type_all), stringResource(R.string.rule_type_routing), stringResource(R.string.rule_type_dns)),
                values = listOf(RuleType.ALL, RuleType.ROUTING, RuleType.DNS).map { it.toString() },
                selectedValue = draft.ruleType.toString(),
                onSelected = { value -> onEdit { it.copy(ruleType = value.toIntOrNull() ?: RuleType.ALL) } },
            )
            Chips(R.string.rule_inbound, (listOf(Tags.TUN, Tags.SOCKS, Tags.DNS_MODULE) + draft.inboundTags).distinct(), draft.inboundTags) { list ->
                onEdit { it.copy(inboundTags = list) }
            }
            NavigationBarsSpacer()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(title: Int, options: List<String>, selected: List<String>, onChange: (List<String>) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { option ->
                val on = option in selected
                FilterChip(selected = on, onClick = { onChange(if (on) selected - option else selected + option) }, label = { Text(option) })
            }
        }
    }
}
