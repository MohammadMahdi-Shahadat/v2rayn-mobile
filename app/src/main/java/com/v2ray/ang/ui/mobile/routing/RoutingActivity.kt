package com.v2ray.ang.ui.mobile.routing

import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.extension.toastSuccess
import com.v2ray.ang.ui.mobile.AppPickerActivity
import com.v2ray.ang.ui.mobile.base.HelperBaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.ConfirmDialog
import com.v2ray.ang.ui.mobile.compose.InputDialog
import com.v2ray.ang.ui.mobile.compose.InputField
import com.v2ray.ang.ui.mobile.compose.SelectListDialog
import com.v2ray.ang.util.Utils
import com.v2ray.ang.vm.RoutingViewModel

/** Where rules come from or go to. */
internal enum class TransferWay(val labelRes: Int) {
    CLIPBOARD(R.string.routing_way_clipboard),
    FILE(R.string.routing_way_file),
    QR_CODE(R.string.routing_way_qr),
    URL(R.string.routing_way_url),
}

private enum class Page { SETS, RULES, EDITOR }

/** Rule sets, the rules of one set and the editor of one rule, as in v2rayN. */
class RoutingActivity : HelperBaseComponentActivity() {
    private val viewModel: RoutingViewModel by viewModels()

    private val appPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val packages = AppPickerActivity.getSelectedPackages(result.data)
        viewModel.editDraft { it?.copy(processes = packages.joinToString("\n")) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    @Composable
    override fun ScreenContent() {
        val state by viewModel.uiState.collectAsStateWithLifecycle()
        val loading by viewModel.isLoading.collectAsStateWithLifecycle()
        var confirmLeave by rememberSaveable { mutableStateOf(false) }
        var importing by rememberSaveable { mutableStateOf(false) }
        var exporting by rememberSaveable { mutableStateOf(false) }
        // How the rules that are about to be imported get into the open set.
        var pendingWay by rememberSaveable { mutableStateOf<TransferWay?>(null) }
        var urlReplace by rememberSaveable { mutableStateOf<Boolean?>(null) }

        val page = if (state.draft != null) Page.EDITOR else if (state.openSet != null) Page.RULES else Page.SETS
        val back: () -> Unit = {
            when (page) {
                Page.EDITOR -> if (viewModel.draftChanged) confirmLeave = true else viewModel.closeRule()
                Page.RULES -> viewModel.openSet(null)
                Page.SETS -> finish()
            }
        }
        BackHandler(onBack = back)

        val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                val side = if (targetState > initialState) direction else -direction
                (slideInHorizontally { it / 4 * side } + fadeIn()) togetherWith (slideOutHorizontally { -it / 4 * side } + fadeOut())
            },
            label = "page",
        ) { shown ->
            when (shown) {
                Page.SETS -> RoutingSetsScreen(state.sets, loading, back, viewModel, onImport = { importing = true }, onExport = { exporting = true })
                Page.RULES -> state.openSet?.let { set ->
                    RoutingRulesScreen(set, state.serverNames, loading, back, viewModel, onImport = { importing = true }, onExport = { exporting = true })
                }
                Page.EDITOR -> state.draft?.let { draft ->
                    RuleEditorScreen(
                        draft = draft, serverNames = state.serverNames, onBackClick = back,
                        onEdit = { change -> viewModel.editDraft { it?.let(change) } },
                        onPickApps = {
                            appPicker.launch(AppPickerActivity.createIntent(this@RoutingActivity, draft.toRule().process.orEmpty(), getString(R.string.rule_apps)))
                        },
                        onSave = { viewModel.saveRule() },
                    )
                }
            }
        }

        if (importing) SelectListDialog(
            options = TransferWay.entries, optionText = { stringResource(it.labelRes) }, title = stringResource(R.string.routing_import),
            onSelected = { way ->
                importing = false
                if (page == Page.RULES) pendingWay = way else startImport(way, replace = false) { urlReplace = false }
            },
            onDismiss = { importing = false },
        )
        pendingWay?.let { way ->
            SelectListDialog(
                options = listOf(false, true), title = stringResource(R.string.routing_import),
                optionText = { replace -> stringResource(if (replace) R.string.routing_replace else R.string.routing_append) },
                onSelected = { replace ->
                    pendingWay = null
                    startImport(way, replace) { urlReplace = replace }
                },
                onDismiss = { pendingWay = null },
            )
        }
        urlReplace?.let { replace ->
            UrlDialog(onDismiss = { urlReplace = null }) { url ->
                urlReplace = null
                viewModel.importUrl(url, replace)
            }
        }
        if (exporting) SelectListDialog(
            options = listOf(TransferWay.CLIPBOARD, TransferWay.FILE), optionText = { stringResource(it.labelRes) },
            title = stringResource(R.string.routing_export), onSelected = { exporting = false; startExport(it) }, onDismiss = { exporting = false },
        )
        if (confirmLeave) ConfirmDialog(
            message = stringResource(R.string.confirm_discard_changes),
            onConfirm = { confirmLeave = false; viewModel.closeRule() }, onDismiss = { confirmLeave = false },
        )
    }

    private fun startImport(way: TransferWay, replace: Boolean, askForUrl: () -> Unit) {
        when (way) {
            TransferWay.CLIPBOARD -> viewModel.import(Utils.getClipboard(this), replace)
            TransferWay.FILE -> launchFileChooser { uri: Uri? -> if (uri != null) viewModel.importFile(uri, replace) }
            TransferWay.QR_CODE -> launchQRCodeScanner { text -> if (text != null) viewModel.import(text, replace) }
            TransferWay.URL -> askForUrl()
        }
    }

    private fun startExport(way: TransferWay) {
        if (way == TransferWay.FILE) {
            launchCreateDocument("v2rayn_routing.json") { uri -> if (uri != null) viewModel.exportFile(uri) }
        } else {
            Utils.setClipboard(this, viewModel.exportText())
            toastSuccess(R.string.toast_success)
        }
    }
}

@Composable
private fun UrlDialog(onDismiss: () -> Unit, onUrl: (String) -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    InputDialog(
        title = stringResource(R.string.routing_way_url),
        fields = listOf(InputField(label = stringResource(R.string.title_url), value = url)),
        onFieldChange = { _, text -> url = text },
        confirmText = stringResource(R.string.action_ok), dismissText = stringResource(R.string.action_cancel),
        onConfirm = { onUrl(url) }, onDismiss = onDismiss,
    )
}
