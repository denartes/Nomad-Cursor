package com.denartes.nomad.cursor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build

object PairingNotification {
    const val ACTION_PAIR = "com.denartes.nomad.cursor.action.PAIR"
    const val ACTION_RESUME = "com.denartes.nomad.cursor.action.RESUME"
    private const val CHANNEL_ID = "wireless_pairing_heads_up_v2"
    const val NOTIFICATION_ID = 1001
    private const val REMOTE_INPUT_KEY = "pairing_code"
    const val EXTRA_PAIRING_PORT = "pairing_port"
    const val EXTRA_PAIRING_DISCOVERED_AT = "pairing_discovered_at"

    fun notificationsEnabled(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            return manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        }
        return true
    }

    fun show(
        context: Context,
        stage: StartupStage,
        includePairingInput: Boolean = stage == StartupStage.WAITING_FOR_PAIRING_CODE,
        alertAgain: Boolean = false,
        endpoint: AdbEndpoint? = null,
        message: String? = null
    ) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        if (!notificationsEnabled(context)) return

        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Wireless debugging pairing",
                NotificationManager.IMPORTANCE_HIGH
            )
        )
        val resumeIntent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_RESUME
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val resumePendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID + 1,
            resumeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("Nomad Cursor")
            .setContentText(message ?: notificationMessage(stage))
            .setCategory(Notification.CATEGORY_STATUS)
            .setOnlyAlertOnce(!alertAgain)
            .setOngoing(true)
            .setContentIntent(resumePendingIntent)
        if (includePairingInput && endpoint != null) {
            val pairingIntent = Intent(context, PairingReplyService::class.java).apply {
                action = ACTION_PAIR
                putExtra(EXTRA_PAIRING_PORT, endpoint.port)
                putExtra(EXTRA_PAIRING_DISCOVERED_AT, endpoint.discoveredAtMillis)
                data = Uri.parse("nomadcursor://pair/${endpoint.port}/${endpoint.discoveredAtMillis}")
            }
            val pairingPendingIntent = PendingIntent.getForegroundService(
                context,
                NOTIFICATION_ID,
                pairingIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            val input = RemoteInput.Builder(REMOTE_INPUT_KEY).setLabel("6-digit pairing code").build()
            val action = Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_menu_send),
                "Enter pairing code",
                pairingPendingIntent
            ).addRemoteInput(input).build()
            builder.addAction(action)
        } else {
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, android.R.drawable.ic_media_play),
                    "Resume Nomad Cursor setup",
                    resumePendingIntent
                ).build()
            )
        }
        if (alertAgain) manager.cancel(NOTIFICATION_ID)
        manager.notify(NOTIFICATION_ID, builder.build())
    }

    private fun notificationMessage(stage: StartupStage): String = when (stage) {
        StartupStage.WAITING_FOR_LOCAL_NETWORK_PERMISSION ->
            "Allow local network access so Nomad Cursor can discover Wireless debugging."
        StartupStage.WAITING_FOR_NOTIFICATION_PERMISSION ->
            "Allow notifications to enter the Wireless debugging pairing code."
        StartupStage.WAITING_FOR_WIRELESS_DEBUGGING ->
            "Enable Wireless debugging in Android Developer options."
        StartupStage.WAITING_FOR_PAIRING_SERVICE ->
            "Waiting for Android's pairing service…"
        StartupStage.WAITING_FOR_PAIRING_CODE ->
            "Enter the six-digit code from the Wireless debugging dialog."
        StartupStage.PAIRING -> "Pairing with Wireless debugging…"
        StartupStage.CONNECTING -> "Connecting to Wireless debugging…"
        else -> StartupStateMachine.progressMessage(StartupState(stage))
    }

    fun readCode(intent: Intent): String? =
        RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(REMOTE_INPUT_KEY)
            ?.toString()
            ?.trim()

    fun foregroundNotification(context: Context, message: String): Notification =
        Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("Nomad Cursor")
            .setContentText(message)
            .setCategory(Notification.CATEGORY_STATUS)
            .setOngoing(true)
            .build()

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }
}
