package com.v2ray.ang.vm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.handler.RoutingPreset
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.V2rayNSettings
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import com.v2ray.ang.v2rayn.RoutingImportException
import com.v2ray.ang.v2rayn.RoutingItem
import com.v2ray.ang.v2rayn.RoutingJson
import com.v2ray.ang.v2rayn.RoutingRuleUtils
import com.v2ray.ang.v2rayn.RoutingSets
import com.v2ray.ang.v2rayn.RuleDraft
import com.v2ray.ang.v2rayn.RuleProblem
import com.v2ray.ang.v2rayn.RulesItem
import com.v2ray.ang.v2rayn.Tags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** The open screen follows from the state: a draft is the editor, an open set is its rule list. */
data class RoutingUiState(
    val sets: List<RoutingItem> = emptyList(),
    val openSetId: String? = null,
    val draft: RuleDraft? = null,
    val serverNames: List<String> = emptyList(),
) {
    val openSet: RoutingItem? get() = sets.firstOrNull { it.id == openSetId }
}

class RoutingViewModel(application: Application, private val saved: SavedStateHandle) : BaseViewModel(application) {
    private val gson = Gson()
    private val _uiState = MutableStateFlow(
        RoutingUiState(
            sets = V2rayNSettings.routingSets(),
            openSetId = saved[KEY_SET],
            draft = saved.get<String>(KEY_DRAFT)?.let { runCatching { gson.fromJson(it, RuleDraft::class.java) }.getOrNull() },
        )
    )
    val uiState: StateFlow<RoutingUiState> = _uiState.asStateFlow()

    /** What the draft looked like when it was opened, to know whether leaving loses something. */
    private var openedDraft: RuleDraft? = _uiState.value.draft

    init {
        viewModelScope.launch {
            val names = withContext(Dispatchers.IO) { SettingsManager.getProfileRemarks() }
            _uiState.update { it.copy(serverNames = names - Tags.BUILTIN_OUTBOUNDS.toSet()) }
        }
    }

    // region navigation

    fun openSet(id: String?) {
        saved[KEY_SET] = id
        _uiState.update { it.copy(openSetId = id) }
    }

    fun openRule(rule: RulesItem?) {
        val setId = _uiState.value.openSetId ?: return
        val draft = if (rule == null) RuleDraft(setId) else RuleDraft.from(setId, rule)
        openedDraft = draft
        editDraft { draft }
    }

    fun closeRule() {
        saved[KEY_DRAFT] = null
        openedDraft = null
        _uiState.update { it.copy(draft = null) }
    }

    val draftChanged: Boolean get() = _uiState.value.draft != openedDraft

    fun editDraft(change: (RuleDraft?) -> RuleDraft?) {
        val draft = change(_uiState.value.draft)
        saved[KEY_DRAFT] = draft?.let(gson::toJson)
        _uiState.update { it.copy(draft = draft) }
    }

    // endregion

    // region rule sets

    private fun update(sets: List<RoutingItem>) {
        if (!V2rayNSettings.saveRoutingSets(sets)) {
            toastError(R.string.toast_failure)
            return
        }
        _uiState.update { it.copy(sets = sets) }
        SettingsChangeManager.makeRestartService()
    }

    private val sets get() = _uiState.value.sets

    fun activate(id: String) = update(RoutingSets.activate(sets, id))

    fun moveSet(fromId: String, toId: String) =
        update(RoutingSets.moveSet(sets, sets.indexOfFirst { it.id == fromId }, sets.indexOfFirst { it.id == toId }))

    fun duplicate(set: RoutingItem) = update(RoutingSets.duplicate(sets, set.id, getString(R.string.routing_copy_name, set.remarks)))

    fun remove(id: String) {
        // Without any set everything would silently go through the proxy, Iranian sites included.
        if (sets.size <= 1) toastError(R.string.routing_last_set) else update(RoutingSets.remove(sets, id))
    }

    fun addSet(name: String) {
        val before = sets.mapTo(HashSet()) { it.id }
        update(RoutingSets.save(sets, RoutingItem(remarks = name.trim())))
        openSet(sets.firstOrNull { it.id !in before }?.id)
    }

    fun addPreset(preset: RoutingPreset) {
        val set = V2rayNSettings.loadPreset(app, preset)
        if (set == null) toastError(R.string.toast_failure) else update(RoutingSets.addAll(sets, listOf(set)))
    }

    fun changeSet(change: (RoutingItem) -> RoutingItem) {
        val set = _uiState.value.openSet ?: return
        update(RoutingSets.save(sets, change(set)))
    }

    // endregion

    // region rules

    fun moveRule(fromId: String, toId: String) = changeSet { set ->
        set.copy(rules = RoutingSets.move(set.rules, set.rules.indexOfFirst { it.id == fromId }, set.rules.indexOfFirst { it.id == toId }))
    }

    fun enableRule(id: String, enabled: Boolean) = changeSet { set ->
        set.copy(rules = set.rules.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    fun removeRule(id: String) = changeSet { set -> set.copy(rules = set.rules.filterNot { it.id == id }) }

    /** @return true when the rule was stored and the editor closed. */
    fun saveRule(): Boolean {
        val draft = _uiState.value.draft ?: return false
        val rule = draft.toRule()
        val problem = RoutingRuleUtils.validate(rule)
        if (problem != null) {
            toastError(
                when (problem) {
                    RuleProblem.NO_MATCHER -> R.string.rule_no_matcher
                    RuleProblem.BAD_PORT -> R.string.rule_bad_port
                    RuleProblem.BAD_NETWORK -> R.string.rule_bad_network
                    RuleProblem.BAD_IP -> R.string.rule_bad_ip
                    RuleProblem.BAD_DOMAIN -> R.string.rule_bad_domain
                }
            )
            return false
        }
        // v2rayN keeps "everything else" outside the list, as the final outbound of the set.
        if (RoutingRuleUtils.isCatchAllRule(rule, ignoreEnabled = true)) {
            toastError(R.string.rule_catch_all)
            return false
        }
        changeSet { set ->
            set.copy(rules = if (draft.isNew) set.rules + rule else set.rules.map { if (it.id == draft.id) rule else it })
        }
        closeRule()
        return true
    }

    // endregion

    // region import and export

    /** @param replace only matters inside a set: true replaces its rules, false adds to them. */
    fun import(text: String?, replace: Boolean) {
        val imported = try {
            RoutingJson.import(text)
        } catch (e: RoutingImportException) {
            LogUtil.w(AppConfig.TAG, "Routing import failed: ${e.message}")
            toastError(R.string.routing_import_failed)
            return
        }
        val open = _uiState.value.openSet
        val count = when (imported) {
            is RoutingJson.Imported.Sets -> {
                update(RoutingSets.addAll(sets, imported.sets.map { it.copy(remarks = it.remarks.ifBlank { getString(R.string.routing_imported_name) }) }))
                imported.sets.sumOf { it.rules.size }
            }
            is RoutingJson.Imported.Rules -> {
                if (open != null) update(RoutingSets.save(sets, RoutingSets.importRules(open, imported.rules, replace)))
                else update(RoutingSets.addAll(sets, listOf(RoutingItem(remarks = getString(R.string.routing_imported_name), rules = imported.rules))))
                imported.rules.size
            }
        }
        toastSuccess(getString(R.string.routing_imported, count))
    }

    fun importFile(uri: Uri, replace: Boolean) = load(replace) {
        app.contentResolver.openInputStream(uri)?.use(::readLimited)
    }

    fun importUrl(url: String, replace: Boolean) {
        if (!Utils.isValidUrl(url)) {
            toastError(R.string.toast_invalid_url)
            return
        }
        load(replace) { download(url.trim()) }
    }

    /** This app is outside the VPN, so a blocked address needs the local proxy of the core. */
    private fun download(url: String): String {
        val proxied = UrlContentRequest(
            url = url, httpPort = SettingsManager.getHttpPort(),
            proxyUsername = SettingsManager.getSocksUsername(), proxyPassword = SettingsManager.getSocksPassword(),
        )
        return try {
            HttpUtil.getUrlContentWithUserAgent(proxied)
        } catch (_: IOException) {
            HttpUtil.getUrlContentWithUserAgent(UrlContentRequest(url = url))
        }
    }

    private fun readLimited(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return output.toString("UTF-8")
            output.write(buffer, 0, count)
            if (output.size() > MAX_IMPORT_BYTES) throw IOException("The file is too large")
        }
    }

    private fun load(replace: Boolean, read: () -> String?) = launchLoading {
        val text = withContext(Dispatchers.IO) {
            try {
                read()
            } catch (e: IOException) {
                LogUtil.w(AppConfig.TAG, "Routing rules could not be read: ${e.javaClass.simpleName}")
                null
            } catch (e: SecurityException) {
                LogUtil.w(AppConfig.TAG, "No permission to read the routing rules", e)
                null
            }
        }
        if (text.isNullOrBlank()) toastError(R.string.routing_read_failed) else import(text, replace)
    }

    /** The rules of the open set, or all sets as a template. Both forms open in v2rayN on Windows. */
    fun exportText(): String {
        val open = _uiState.value.openSet
        return if (open != null) RoutingJson.exportRules(open.rules) else RoutingJson.exportTemplate(sets, "")
    }

    fun exportFile(uri: Uri) = launchLoading {
        val text = exportText()
        val done = withContext(Dispatchers.IO) {
            try {
                app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } != null
            } catch (e: IOException) {
                LogUtil.w(AppConfig.TAG, "Routing rules could not be written", e)
                false
            }
        }
        if (done) toastSuccess(R.string.toast_success) else toastError(R.string.toast_failure)
    }

    // endregion

    private companion object {
        const val KEY_SET = "routing_open_set"
        const val KEY_DRAFT = "routing_draft"
        const val MAX_IMPORT_BYTES = 8 * 1024 * 1024
    }
}
