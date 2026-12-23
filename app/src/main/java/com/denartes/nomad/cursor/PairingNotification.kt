package com.denartes.nomad.cursor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build

// Adapted from Nomad DEX's notification-based pairing flow; see NOTICE.
object PairingNotification {
    const val ACTION_PAIR = "com.denartes.nomad.cursor.action.PAIR"
    const val EXTRA_PORT = "pairing_port"
    const val EXTRA_DISCOVERED_AT = "pairing_discovered_at"
    const val NOTIFICATION_ID = 101
    private const val CHANNEL_ID = "wireless_pairing"
    private const val REMOTE_INPUT_KEY = "pairing_code"

    fun show(context: Context, endpoint: AdbEndpoint): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Wireless debugging pairing", NotificationManager.IMPORTANCE_HIGH)
        )
        if (!manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE
        ) return false
        val intent = Intent(context, PairingReplyService::class.java).apply {
            action = ACTION_PAIR
            putExtra(EXTRA_PORT, endpoint.port)
            putExtra(EXTRA_DISCOVERED_AT, endpoint.discoveredAtMillis)
            data = Uri.parse("nomadcursor://pair/${endpoint.port}/${endpoint.discoveredAtMillis}")
        }
        val action = Notification.Action.Builder(
            Icon.createWithResource(context, android.R.drawable.ic_menu_send),
            "Enter pairing code",
            PendingIntent.getForegroundService(
                context,
                NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
        ).addRemoteInput(
            RemoteInput.Builder(REMOTE_INPUT_KEY).setLabel("6-digit pairing code").build()
        ).build()
        val openIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID + 1,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        manager.notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("Pair Nomad Cursor")
                .setContentText("Enter the code from Android's Wireless debugging dialog.")
                .setContentIntent(openIntent)
                .setCategory(Notification.CATEGORY_STATUS)
                .setOngoing(true)
                .addAction(action)
                .build()
        )
        return true
    }

    fun readCode(intent: Intent): String? =
        RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REMOTE_INPUT_KEY)?.toString()?.trim()

    fun progress(context: Context, text: String): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Wireless debugging pairing", NotificationManager.IMPORTANCE_LOW)
        )
        return Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("Nomad Cursor")
            .setContentText(text)
            .setOngoing(true)
            .build()
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }
}
