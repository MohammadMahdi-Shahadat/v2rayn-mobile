package com.v2ray.ang.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil

/**
 * Brings the VPN back after Android killed its process.
 *
 * Android does not always restart a killed VpnService itself: the VPN interface disappears before
 * the death of the process is noticed, the system then unbinds the dead service, and with that it
 * drops the service from the list of things to restart. This plain service lives in the same
 * process and has no such binding, so Android does restart it, without an intent.
 */
class RestartGuardService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            // The user may have pressed stop while the process was gone.
            if (!MmkvManager.decodeSettingsBool(AppConfig.PREF_WAS_CONNECTED, false) || LauncherManager.isStopRequested()) {
                stopSelf()
                return START_NOT_STICKY
            }
            if (!CoreServiceManager.isRunning()) {
                LogUtil.w(AppConfig.TAG, "RestartGuard: The process was killed, connecting again")
                ConnectionAlerts.onServiceStart(this)
                LauncherManager.startService(this)
            }
        }
        return START_STICKY
    }

    companion object {
        fun watch(context: Context) {
            try {
                context.startService(Intent(context, RestartGuardService::class.java))
            } catch (e: IllegalStateException) {
                LogUtil.w(AppConfig.TAG, "RestartGuard: Not allowed to start now", e)
            }
        }

        fun release(context: Context) {
            context.stopService(Intent(context, RestartGuardService::class.java))
        }
    }
}
