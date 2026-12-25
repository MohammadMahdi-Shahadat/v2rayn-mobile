package com.v2ray.ang.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.ConfirmDialog
import com.v2ray.ang.ui.mobile.main.MainActivity
import com.v2ray.ang.vm.UrlSchemeViewModel
import kotlinx.coroutines.launch

class UrlSchemeActivity : BaseComponentActivity() {

    private val viewModel: UrlSchemeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observeViewModel()
        if (savedInstanceState == null) viewModel.ask(intent)
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.viewModelEvent.collect { event ->
                    when (event) {
                        is UrlSchemeViewModel.UrlSchemeViewModelEvent.ImportFinished -> {
                            startActivity(Intent(this@UrlSchemeActivity, MainActivity::class.java).apply {
                                if (event.imported) putExtra(AppConfig.EXTRA_REFRESH_AFTER_IMPORT, true)
                            })
                            finish()
                        }
                    }
                }
            }
        }
    }

    @Composable
    override fun ScreenContent() {
        val question by viewModel.question.collectAsStateWithLifecycle()
        question?.let { address ->
            ConfirmDialog(
                title = stringResource(R.string.import_confirm),
                message = address + "\n\n" + stringResource(R.string.import_confirm_source),
                onConfirm = { viewModel.importFromIntent(intent) },
                onDismiss = { viewModel.decline() },
            )
        }
    }
}
