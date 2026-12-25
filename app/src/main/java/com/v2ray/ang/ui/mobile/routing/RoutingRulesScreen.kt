package com.v2ray.ang.ui.mobile.routing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.DeleteConfirmDialog
import com.v2ray.ang.ui.mobile.compose.InputDialog
import com.v2ray.ang.ui.mobile.compose.InputField
import com.v2ray.ang.ui.mobile.compose.ItemDivider
import com.v2ray.ang.ui.mobile.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.mobile.compose.PreferenceGroupHeader
import com.v2ray.ang.ui.mobile.compose.ReorderableListItem
import com.v2ray.ang.ui.mobile.compose.SettingsListItem
import com.v2ray.ang.ui.mobile.compose.SettingsMenuItem
import com.v2ray.ang.ui.mobile.compose.colorPing
import com.v2ray.ang.ui.mobile.compose.colorPingRed
import com.v2ray.ang.v2rayn.RoutingItem
import com.v2ray.ang.v2rayn.RoutingRuleUtils
import com.v2ray.ang.v2rayn.RulesItem
import com.v2ray.ang.v2rayn.Tags
import com.v2ray.ang.vm.RoutingViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
internal fun RoutingRulesScreen(
    set: RoutingItem,
    serverNames: List<String>,
    loading: Boolean,
    onBackClick: () -> Unit,
    viewModel: RoutingViewModel,
    onImport: () -> Unit,
    onExport: () -> Unit,
) {
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        val fromId = from.key as? String
        val toId = to.key as? String
        if (fromId != null && toId != null) viewModel.moveRule(fromId, toId)
    }
    val outbounds = Tags.BUILTIN_OUTBOUNDS + serverNames
    val final = RoutingRuleUtils.finalOutboundTag(set)

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(title = set.remarks, onBackClick = onBackClick, isLoading = loading, actions = {
                IconButton(onClick = onImport) { Icon(painterResource(R.drawable.ic_cloud_download_24dp), stringResource(R.string.routing_import)) }
                IconButton(onClick = onExport) { Icon(painterResource(R.drawable.ic_share_24dp), stringResource(R.string.routing_export)) }
            })
        },
        floatingActionButton = {
            Column {
                FloatingActionButton(onClick = { viewModel.openRule(null) }) { Icon(painterResource(R.drawable.ic_add_24dp), stringResource(R.string.rule_add)) }
                NavigationBarsSpacer()
            }
        },
    ) { innerPadding ->
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding).imePadding()) {
            item {
                SettingsMenuItem(title = stringResource(R.string.routing_set_name), subtitle = set.remarks, onClick = { renaming = set.remarks })
                SettingsListItem(
                    title = stringResource(R.string.routing_domain_strategy),
                    entries = listOf(stringResource(R.string.routing_strategy_default)) + Tags.DOMAIN_STRATEGIES,
                    values = listOf("") + Tags.DOMAIN_STRATEGIES,
                    selectedValue = set.domainStrategy,
                    onSelected = { value -> viewModel.changeSet { it.copy(domainStrategy = value) } },
                )
                SettingsListItem(
                    title = stringResource(R.string.routing_final),
                    // A server that was deleted meanwhile stays visible until another one is chosen.
                    entries = (outbounds + final).distinct().map { outboundLabel(it) },
                    values = (outbounds + final).distinct(),
                    selectedValue = final,
                    onSelected = { value -> viewModel.changeSet { it.copy(finalOutboundTag = value) } },
                )
                PreferenceGroupHeader(stringResource(R.string.routing_rules))
                if (set.rules.isEmpty()) Text(
                    stringResource(R.string.routing_no_rules), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp),
                )
            }
            items(set.rules, key = { it.id }) { rule ->
                ReorderableItem(reorder, key = rule.id) { isDragging ->
                    val scope = this
                    Column {
                        ReorderableListItem(scope = scope, isDragging = isDragging) {
                            RuleRow(
                                rule = rule,
                                onClick = { viewModel.openRule(rule) },
                                onEnabled = { viewModel.enableRule(rule.id, it) },
                                onDelete = { deletingId = rule.id },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        ItemDivider()
                    }
                }
            }
            item { Column(Modifier.padding(bottom = 88.dp)) { NavigationBarsSpacer() } }
        }
    }

    renaming?.let { name ->
        InputDialog(
            title = stringResource(R.string.routing_set_name),
            fields = listOf(InputField(label = stringResource(R.string.routing_set_name), value = name)),
            onFieldChange = { _, text -> renaming = text },
            confirmText = stringResource(R.string.action_ok), dismissText = stringResource(R.string.action_cancel),
            onConfirm = { if (name.isNotBlank()) { renaming = null; viewModel.changeSet { it.copy(remarks = name.trim()) } } },
            onDismiss = { renaming = null },
        )
    }
    set.rules.firstOrNull { it.id == deletingId }?.let { rule ->
        DeleteConfirmDialog(
            message = stringResource(R.string.rule_delete), itemName = ruleTitle(rule),
            onConfirm = { deletingId = null; viewModel.removeRule(rule.id) }, onDismiss = { deletingId = null },
        )
    }
}

private fun conditions(rule: RulesItem): String = listOfNotNull(
    rule.domain?.takeIf { it.isNotEmpty() }?.let { it.take(3).joinToString(", ") + if (it.size > 3) " +${it.size - 3}" else "" },
    rule.ip?.takeIf { it.isNotEmpty() }?.let { it.take(3).joinToString(", ") + if (it.size > 3) " +${it.size - 3}" else "" },
    rule.port?.ifBlank { null }?.let { "port $it" },
    rule.network?.ifBlank { null },
    rule.protocol?.takeIf { it.isNotEmpty() }?.joinToString(", "),
    rule.process?.takeIf { it.isNotEmpty() }?.let { it.take(2).joinToString(", ") + if (it.size > 2) " +${it.size - 2}" else "" },
).joinToString(" · ")

private fun ruleTitle(rule: RulesItem): String = rule.remarks?.ifBlank { null } ?: conditions(rule)

@Composable
private fun RuleRow(rule: RulesItem, onClick: () -> Unit, onEnabled: (Boolean) -> Unit, onDelete: () -> Unit, modifier: Modifier) {
    Row(
        modifier.clickable(onClick = onClick).alpha(if (rule.enabled) 1f else 0.55f).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(ruleTitle(rule), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                conditions(rule), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text("→ " + outboundLabel(rule.outboundTag), style = MaterialTheme.typography.labelMedium, color = outboundColor(rule.outboundTag))
        }
        IconButton(onClick = onDelete) { Icon(painterResource(R.drawable.ic_delete_24dp), stringResource(R.string.acc_delete)) }
        Switch(checked = rule.enabled, onCheckedChange = onEnabled, modifier = Modifier.padding(horizontal = 6.dp))
    }
}

@Composable
private fun outboundColor(tag: String?): Color = when (tag) {
    Tags.DIRECT -> Color(0xFF3D9BFF)
    Tags.BLOCK -> colorPingRed
    else -> colorPing
}
