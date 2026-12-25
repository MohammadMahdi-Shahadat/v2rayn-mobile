package com.v2ray.ang.vm

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLDecoder

class UrlSchemeViewModel(application: Application) : BaseViewModel(application) {

    /** Host of the link that waits for a yes, or null. Any web page can open this activity. */
    private val _question = MutableStateFlow<String?>(null)
    val question: StateFlow<String?> = _question.asStateFlow()

    fun ask(source: Intent) {
        val text = source.getStringExtra(Intent.EXTRA_TEXT) ?: source.data?.getQueryParameterOrNull("url")
        _question.value = text?.trim()?.lineSequence()?.firstOrNull()?.let { line ->
            val scheme = line.substringBefore("://", "")
            // Only the kind and the address are shown; the rest of a link is a secret.
            val host = line.substringAfter("://").substringAfterLast('@').substringBefore('/').substringBefore('?').substringBefore('#')
            if (scheme.isEmpty()) line.take(60) else "$scheme://${host.take(60)}"
        } ?: ""
    }

    fun decline() {
        viewModelScope.launch { _viewModelEvent.send(UrlSchemeViewModelEvent.ImportFinished(false)) }
    }

    private fun Uri.getQueryParameterOrNull(name: String): String? = if (isHierarchical) getQueryParameter(name) else null

    sealed interface UrlSchemeViewModelEvent : ViewModelEvent {
        data class ImportFinished(val imported: Boolean) : UrlSchemeViewModelEvent
    }

    fun importFromIntent(source: Intent) {
        _question.value = null
        viewModelScope.launch {
            val uri = source.data
            val text = when (source.action) {
                Intent.ACTION_SEND -> source.getStringExtra(Intent.EXTRA_TEXT).takeIf { source.type == "text/plain" }
                Intent.ACTION_VIEW -> when (uri?.host) {
                    "install-config", "install-sub" -> uri.getQueryParameter("url")
                    else -> {
                        toastError(R.string.toast_failure)
                        _viewModelEvent.send(UrlSchemeViewModelEvent.ImportFinished(false))
                        return@launch
                    }
                }

                else -> null
            }
            if (text.isNullOrEmpty()) {
                _viewModelEvent.send(UrlSchemeViewModelEvent.ImportFinished(false))
                return@launch
            }

            val imported = withContext(Dispatchers.IO) {
                val decoded = try {
                    URLDecoder.decode(text, "UTF-8")
                } catch (e: IllegalArgumentException) {
                    LogUtil.e(AppConfig.TAG, "Malformed encoding in external import", e)
                    return@withContext false
                }
                val fragment = uri?.fragment.takeIf { source.action == Intent.ACTION_VIEW }
                val config = if (!fragment.isNullOrEmpty() && Uri.parse(decoded).fragment.isNullOrEmpty()) {
                    "$decoded#$fragment"
                } else decoded
                val (profiles, subscriptions) = AngConfigManager.importBatchConfig(config, "", false)
                profiles > 0 || subscriptions > 0
            }
            toast(if (imported) R.string.import_subscription_success else R.string.import_subscription_failure)
            _viewModelEvent.send(UrlSchemeViewModelEvent.ImportFinished(imported))
        }
    }
}
