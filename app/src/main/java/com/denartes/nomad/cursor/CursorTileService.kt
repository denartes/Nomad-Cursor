package com.denartes.nomad.cursor

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.provider.Settings
import android.app.NotificationManager
import android.widget.Toast

class CursorTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val mode = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
        val active = modeActive()
        val port = mode.getInt(CursorModeService.KEY_PORT, 0)
        val canStart = hasIdentity() && port in 1..65535 &&
            RecoveryReadiness.check(this) == RecoveryStatus.READY && notificationsAllowed()
        qsTile?.apply {
            state = when {
                active -> Tile.STATE_ACTIVE
                canStart -> Tile.STATE_INACTIVE
                else -> Tile.STATE_UNAVAILABLE
            }
            label = when {
                active -> "Stop Cursor test"
                canStart -> "Enable Cursor (30s)"
                else -> "Nomad Cursor"
            }
            subtitle = if (active) "Tap to stop" else if (canStart) "Emergency key chord ready" else "Pair and enable recovery"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val mode = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
        if (modeActive()) {
            startService(Intent(this, CursorModeService::class.java).setAction(CursorModeService.ACTION_STOP))
            stopExperiments()
            updateTile(false, false)
            return
        }

        if (!hasIdentity() || mode.getInt(CursorModeService.KEY_PORT, 0) !in 1..65535) {
            openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            return
        }
        when (RecoveryReadiness.check(this, logFailure = true)) {
            RecoveryStatus.DISABLED -> {
                openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                return
            }
            RecoveryStatus.CONNECTING, RecoveryStatus.UNAVAILABLE -> {
                Toast.makeText(this, "Nomad Cursor recovery is not ready. Check diagnostics.", Toast.LENGTH_LONG).show()
                return
            }
            RecoveryStatus.READY -> Unit
        }
        if (!notificationsAllowed()) {
            openSettings(Settings.ACTION_APP_NOTIFICATION_SETTINGS, appNotifications = true)
            return
        }

        val intent = Intent(this, CursorModeService::class.java)
            .setAction(CursorModeService.ACTION_START)
            .putExtra(CursorModeService.EXTRA_PORT, mode.getInt(CursorModeService.KEY_PORT, 0))
            .putExtra(CursorModeService.EXTRA_SECONDS, 30)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        updateTile(true, true)
    }

    private fun modeActive(): Boolean {
        val prefs = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
        if (!prefs.getBoolean(CursorModeService.KEY_ACTIVE, false)) return false
        val stale = prefs.getInt(CursorModeService.KEY_BOOT_COUNT, -1) != MotionObservationService.bootCount(this) ||
            prefs.getLong(CursorModeService.KEY_DEADLINE, 0) <= android.os.SystemClock.elapsedRealtime()
        if (stale) {
            prefs.edit()
                .putBoolean(CursorModeService.KEY_ACTIVE, false)
                .putBoolean(CursorModeService.KEY_READY, false)
                .putLong(CursorModeService.KEY_DEADLINE, 0)
                .apply()
        }

        return !stale
    }

    private fun hasIdentity() = AdbPrivilegedConnection.hasIdentity(this) &&
        AdbPrivilegedConnection.pairingEvidence(this).canAttemptConnection

    private fun stopExperiments() {
        MotionObservationService.stop(this)
        stopService(Intent(this, OverlayCaptureService::class.java))
        val port = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
            .getInt(CursorModeService.KEY_PORT, 0)
        if (port > 0) Thread({
            runCatching {
                AdbPrivilegedConnection.requireUsableIdentity(this)
                com.trinadhthatakula.wadb.Wadb.connect(
                    port,
                    identityName = AdbPrivilegedConnection.IDENTITY
                ).use { session ->
                    val uid = session.shell("id -u").stdout.trim()
                    check(uid == "2000") { "Expected shell UID 2000, got $uid." }
                    session.shell("for p in $(pgrep -f '[c]om.denartes.nomad.cursor.UhidShellMain'); do kill \"\$p\"; done")
                }
                getSharedPreferences(UhidBridge.PREFS, MODE_PRIVATE).edit()
                    .putLong(UhidBridge.KEY_ACTIVE_UNTIL, 0).apply()
                DiagnosticLog.add(this, "Quick Settings requested stop of the experimental UHID shell process.")
            }.onFailure {
                DiagnosticLog.add(this, "Quick Settings could not stop UHID process (watchdog remains active): ${DiagnosticLog.throwable(it)}")
            }
        }, "nomad-cursor-tile-stop").apply { isDaemon = true; start() }
    }

    private fun notificationsAllowed(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return false
        val manager = getSystemService(NotificationManager::class.java)
        val channel = manager.getNotificationChannel("cursor_test")
        return manager.areNotificationsEnabled() &&
            (channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE)
    }

    private fun openSettings(action: String, appNotifications: Boolean = false) {
        val intent = Intent(action).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (appNotifications) putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val pending = PendingIntent.getActivity(
                this,
                300,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile(active: Boolean, available: Boolean) {
        qsTile?.apply {
            state = if (active) Tile.STATE_ACTIVE else if (available) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
            label = if (active) "Stop Cursor test" else "Enable Cursor (30s)"
            subtitle = if (active) "Tap to stop" else "Emergency key chord ready"
            updateTile()
        }
    }

}
