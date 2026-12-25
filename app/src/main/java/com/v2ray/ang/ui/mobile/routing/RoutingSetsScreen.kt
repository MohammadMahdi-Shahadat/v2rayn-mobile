package com.v2ray.ang.ui.mobile.routing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.handler.RoutingPreset
import com.v2ray.ang.ui.mobile.compose.AppDropdownMenuItems
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.DeleteConfirmDialog
import com.v2ray.ang.ui.mobile.compose.InputDialog
import com.v2ray.ang.ui.mobile.compose.InputField
import com.v2ray.ang.ui.mobile.compose.ItemDivider
import com.v2ray.ang.ui.mobile.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.mobile.compose.ReorderableListItem
import com.v2ray.ang.ui.mobile.compose.SelectListDialog
import com.v2ray.ang.v2rayn.RoutingItem
import com.v2ray.ang.v2rayn.Tags
import com.v2ray.ang.vm.RoutingViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private enum class AddAction(val labelRes: Int) {
    PRESET(R.string.routing_add_preset),
    EMPTY(R.string.routing_add_empty),
    IMPORT(R.string.routing_import),
}

private enum class SetAction(val labelRes: Int) {
    OPEN(R.string.action_edit),
    DUPLICATE(R.string.routing_duplicate),
    DELETE(R.string.action_delete),
}

/** Name of an outbound for the user. Server names are shown as they are. */
@Composable
internal fun outboundLabel(tag: String?): String = when (tag) {
    null, "", Tags.PROXY -> stringResource(R.string.outbound_proxy)
    Tags.DIRECT -> stringResource(R.string.outbound_direct)
    Tags.BLOCK -> stringResource(R.string.outbound_block)
    else -> tag
}

@Composable
internal fun RoutingSetsScreen(
    sets: List<RoutingItem>,
    loading: Boolean,
    onBackClick: () -> Unit,
    viewModel: RoutingViewModel,
    onImport: () -> Unit,
    onExport: () -> Unit,
) {
    var adding by remember { mutableStateOf(false) }
    var choosingPreset by rememberSaveable { mutableStateOf(false) }
    var newName by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        val fromId = from.key as? String
        val toId = to.key as? String
        if (fromId != null && toId != null) viewModel.moveSet(fromId, toId)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(title = stringResource(R.string.routing_settings_title), onBackClick = onBackClick, isLoading = loading, actions = {
                IconButton(onClick = onExport) { Icon(painterResource(R.drawable.ic_share_24dp), stringResource(R.string.routing_export)) }
                Box {
                    IconButton(onClick = { adding = true }) { Icon(painterResource(R.drawable.ic_add_24dp), stringResource(R.string.acc_add)) }
                    DropdownMenu(expanded = adding, onDismissRequest = { adding = false }, containerColor = MaterialTheme.colorScheme.surface) {
                        AppDropdownMenuItems(items = AddAction.entries, labelRes = { it.labelRes }, onSelected = { action ->
                            adding = false
                            when (action) {
                                AddAction.PRESET -> choosingPreset = true
                                AddAction.EMPTY -> newName = ""
                                AddAction.IMPORT -> onImport()
                            }
                        })
                    }
                }
            })
        },
    ) { innerPadding ->
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            item {
                Text(
                    stringResource(R.string.routing_sets_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp),
                )
            }
            items(sets, key = { it.id }) { set ->
                ReorderableItem(reorder, key = set.id) { isDragging ->
                    val scope = this
                    Column {
                        ReorderableListItem(scope = scope, isDragging = isDragging) {
                            SetRow(
                                set = set,
                                onActivate = { if (!set.isActive) viewModel.activate(set.id) },
                                onAction = { action ->
                                    when (action) {
                                        SetAction.OPEN -> viewModel.openSet(set.id)
                                        SetAction.DUPLICATE -> viewModel.duplicate(set)
                                        SetAction.DELETE -> deletingId = set.id
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        ItemDivider()
                    }
                }
            }
            item { NavigationBarsSpacer() }
        }
    }

    if (choosingPreset) SelectListDialog(
        options = RoutingPreset.entries, optionText = { stringResource(it.titleRes) }, title = stringResource(R.string.routing_add_preset),
        onSelected = { choosingPreset = false; viewModel.addPreset(it) }, onDismiss = { choosingPreset = false },
    )
    newName?.let { name ->
        InputDialog(
            title = stringResource(R.string.routing_add_empty),
            fields = listOf(InputField(label = stringResource(R.string.routing_set_name), value = name)),
            onFieldChange = { _, text -> newName = text },
            confirmText = stringResource(R.string.action_ok), dismissText = stringResource(R.string.action_cancel),
            onConfirm = { if (name.isNotBlank()) { newName = null; viewModel.addSet(name) } },
            onDismiss = { newName = null },
        )
    }
    sets.firstOrNull { it.id == deletingId }?.let { set ->
        DeleteConfirmDialog(
            message = stringResource(R.string.routing_delete_set), itemName = set.remarks,
            onConfirm = { deletingId = null; viewModel.remove(set.id) }, onDismiss = { deletingId = null },
        )
    }
}

@Composable
private fun SetRow(set: RoutingItem, onActivate: () -> Unit, onAction: (SetAction) -> Unit, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    Row(modifier.clickable(onClick = onActivate).padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = set.isActive, onClick = onActivate)
        Column(Modifier.weight(1f)) {
            Text(set.remarks, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(R.string.routing_set_summary, set.rules.count { it.enabled }, set.rules.size, outboundLabel(set.finalOutboundTag)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { onAction(SetAction.OPEN) }) { Icon(painterResource(R.drawable.ic_edit_24dp), stringResource(R.string.acc_edit)) }
        Box {
            IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more_vert_24dp), stringResource(R.string.acc_more)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = MaterialTheme.colorScheme.surface) {
                AppDropdownMenuItems(items = SetAction.entries, labelRes = { it.labelRes }, onSelected = { menu = false; onAction(it) })
            }
        }
    }
}
