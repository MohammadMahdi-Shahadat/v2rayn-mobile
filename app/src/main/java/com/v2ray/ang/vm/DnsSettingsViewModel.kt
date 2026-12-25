package com.v2ray.ang.vm

import android.app.Application
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.V2rayNSettings
import com.v2ray.ang.v2rayn.DnsInput
import com.v2ray.ang.v2rayn.DnsProblem
import com.v2ray.ang.v2rayn.SimpleDnsItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class DnsDraft(val item: SimpleDnsItem, val customEnabled: Boolean, val custom: String)

class DnsSettingsViewModel(application: Application) : BaseViewModel(application) {
    private var stored = load()
    private val _draft = MutableStateFlow(stored)
    val draft: StateFlow<DnsDraft> = _draft.asStateFlow()

    private fun load() = DnsDraft(
        item = V2rayNSettings.dns(),
        customEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_DNS_ENABLED, false),
        custom = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_DNS).orEmpty(),
    )

    val isChanged: Boolean get() = _draft.value != stored

    fun edit(change: (SimpleDnsItem) -> SimpleDnsItem) = _draft.update { it.copy(item = change(it.item)) }

    fun editCustom(enabled: Boolean, text: String) = _draft.update { it.copy(customEnabled = enabled, custom = text) }

    /** Fills in v2rayN's own defaults; nothing is stored before the user saves. */
    fun reset() = _draft.update { it.copy(item = SimpleDnsItem(), customEnabled = false) }

    fun save(): Boolean {
        val draft = _draft.value
        val problem = DnsInput.check(draft.item, if (draft.customEnabled) draft.custom else null)
        if (problem != null) {
            toastError(
                when (problem) {
                    DnsProblem.BAD_ADDRESS -> R.string.dns_bad_address
                    DnsProblem.BAD_RANGE -> R.string.dns_bad_range
                    DnsProblem.BAD_HOSTS -> R.string.dns_bad_hosts
                    DnsProblem.BAD_JSON -> R.string.dns_bad_json
                }
            )
            return false
        }
        V2rayNSettings.saveDns(draft.item)
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DNS, draft.custom)
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DNS_ENABLED, draft.customEnabled)
        stored = draft
        SettingsChangeManager.makeRestartService()
        toastSuccess(R.string.toast_success)
        return true
    }
}
