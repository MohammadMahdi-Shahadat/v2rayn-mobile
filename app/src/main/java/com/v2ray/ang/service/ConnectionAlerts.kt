package com.v2ray.ang.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.ui.mobile.main.MainActivity
import com.v2ray.ang.util.LogUtil

/** Tells the user, loudly, when protection changed without them asking for it. */
object ConnectionAlerts {
    private const val CHANNEL_ID = "connection_alert_channel"
    private const val NOTIFICATION_ID = 14

    /**
     * Call when a service instance starts. If the last run never ended properly, the process was
     * killed, and until this moment the phone was online without the VPN.
     */
    fun onServiceStart(service: Service) {
        if (!MmkvManager.decodeSettingsBool(AppConfig.PREF_WAS_CONNECTED, false)) return
        val text = AppLocaleManager.localizedContext(service)
        show(service, text.getString(R.string.alert_restarted_title), text.getString(R.string.alert_restarted_text), actions = false)
    }

    fun onConnected(service: Service) {
        MmkvManager.encodeSettings(AppConfig.PREF_WAS_CONNECTED, true)
        RestartGuardService.watch(service)
        MessageHelper.sendMsg2UI(service, AppConfig.MSG_CONNECTION_PROBLEM, "")
    }

    fun onDisconnected(service: Service) {
        MmkvManager.encodeSettings(AppConfig.PREF_WAS_CONNECTED, false)
        RestartGuardService.release(service)
    }

    /** Another VPN app was started, or the permission was taken away in the system settings. */
    fun onRevoked(service: Service) {
        val text = AppLocaleManager.localizedContext(service)
        show(service, text.getString(R.string.alert_revoked_title), text.getString(R.string.alert_revoked_text), actions = false)
    }

    /** The core is gone, but the VPN interface still holds the traffic back. */
    fun onCoreLost(service: Service, reason: String) {
        LogUtil.e(AppConfig.TAG, "The core stopped unexpectedly, traffic is blocked")
        val text = AppLocaleManager.localizedContext(service)
        val detail = if (reason.isBlank()) text.getString(R.string.alert_core_lost_text)
        else text.getString(R.string.alert_core_lost_text) + "\n" + reason.take(200)
        show(service, text.getString(R.string.alert_core_lost_title), detail, actions = true)
        MessageHelper.sendMsg2UI(service, AppConfig.MSG_CONNECTION_PROBLEM, text.getString(R.string.alert_core_lost_title))
    }

    fun onServersDown(service: Service, down: Boolean) {
        if (!down) {
            manager(service).cancel(NOTIFICATION_ID)
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_CONNECTION_PROBLEM, "")
            return
        }
        val text = AppLocaleManager.localizedContext(service)
        show(service, text.getString(R.string.alert_servers_down_title), text.getString(R.string.alert_servers_down_text), actions = true)
        MessageHelper.sendMsg2UI(service, AppConfig.MSG_CONNECTION_PROBLEM, text.getString(R.string.alert_servers_down_title))
    }

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    private fun show(service: Service, title: String, message: String, actions: Boolean) {
        val text = AppLocaleManager.localizedContext(service)
        manager(service).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, text.getString(R.string.notification_channel_alerts), NotificationManager.IMPORTANCE_HIGH)
        )
        if (ContextCompat.checkSelfPermission(service, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
        ) return
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(service, 40, Intent(service, MainActivity::class.java), flags)
        val builder = NotificationCompat.Builder(service, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setContentIntent(open)
            .setAutoCancel(true)
        if (actions) {
            builder.addAction(R.drawable.ic_restore_24dp, text.getString(R.string.title_service_restart), command(service, AppConfig.MSG_STATE_RESTART, flags))
            builder.addAction(R.drawable.ic_stop_24dp, text.getString(R.string.notification_action_stop_v2ray), command(service, AppConfig.MSG_STATE_STOP, flags))
        }
        manager(service).notify(NOTIFICATION_ID, builder.build())
    }

    private fun command(context: Context, message: Int, flags: Int): PendingIntent {
        val intent = Intent(AppConfig.BROADCAST_ACTION_SERVICE).setPackage(AppConfig.ANG_PACKAGE).putExtra("key", message)
        return PendingIntent.getBroadcast(context, 40 + message, intent, flags)
    }
}
