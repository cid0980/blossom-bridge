package com.cid0980.workspacechat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Starts the bridge again after the phone was switched off or the app was updated, when it was running
 * before and the switch under Keep running is on. It starts the bridge and nothing else.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (!shouldStart(intent.action, prefs.getBoolean(KEY, true), prefs.getBoolean(KEY_WANTED, false))) return
        try {
            context.startForegroundService(Intent(context, ChatService::class.java))
        } catch (_: Exception) {
            // Android did not allow a start from the background. Say so, so the user knows to open the app.
            notifyNotStarted(context)
        }
    }

    companion object {
        /** Setting: start again by itself after a restart. */
        const val KEY = "start_on_boot"
        /** True while the user wants the bridge on: set when it starts, cleared when it is stopped. */
        const val KEY_WANTED = "bridge_wanted"
        const val NOT_STARTED_NOTIFICATION = 6

        fun shouldStart(action: String?, enabled: Boolean, wasOn: Boolean): Boolean =
            enabled && wasOn && (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED)

        fun notifyNotStarted(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel("address", "Bridge address", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, 12, Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = Notification.Builder(context, "address")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("The bridge is off")
                .setContentText("Android did not let it start by itself. Tap to open the app and start it.")
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            try { manager.notify(NOT_STARTED_NOTIFICATION, notification) } catch (_: SecurityException) {
                // Notifications are declined; the bridge starts the next time the app is opened.
            }
        }
    }
}
