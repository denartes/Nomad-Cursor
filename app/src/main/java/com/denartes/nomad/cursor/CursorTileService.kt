package com.denartes.nomad.cursor

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class CursorTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val active = CursorModeService.isActive(this)
        val starting = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
            .getBoolean(CursorModeService.KEY_ACTIVE, false) && !active
        val phase = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
            .getString(CursorModeService.KEY_PHASE, CursorModeService.PHASE_IDLE)
        val readyToStart = prerequisitesReady()
        qsTile?.apply {
            label = getString(R.string.app_name)
            state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            subtitle = when {
                active -> "Cursor enabled · tap to disable"
                phase == CursorModeService.PHASE_STOPPING -> "Stopping…"
                starting -> "Starting…"
                readyToStart -> "Tap to enable"
                else -> "Open Nomad Cursor to set up"
            }
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val prefs = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
        if (prefs.getBoolean(CursorModeService.KEY_ACTIVE, false)) {
            CursorModeService.requestStop(this)
            refresh(this)
            return
        }
        val wirelessLifecycle = WirelessDebuggingLifecycle(this)
        if ((!wirelessLifecycle.canManage() && wirelessLifecycle.isEnabled() != true) || !hasIdentity() ||
            RecoveryReadiness.check(this, logFailure = true) != RecoveryStatus.READY
        ) {
            openMain()
            return
        }

        runCatching { CursorModeService.requestStart(this) }
            .onFailure {
                DiagnosticLog.add(this, "Quick Settings cursor start request failed: ${DiagnosticLog.throwable(it)}")
                openMain()
            }
        refresh(this)
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refresh(this)
    }

    private fun prerequisitesReady(): Boolean {
        val wirelessLifecycle = WirelessDebuggingLifecycle(this)
        return (wirelessLifecycle.canManage() || wirelessLifecycle.isEnabled() == true) && hasIdentity() &&
            RecoveryReadiness.check(this) == RecoveryStatus.READY
    }

    private fun hasIdentity() = AdbPrivilegedConnection.hasIdentity(this) &&
        AdbPrivilegedConnection.pairingEvidence(this).canAttemptConnection

    private fun openMain() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(
                    this,
                    410,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        fun refresh(context: android.content.Context) {
            if (Build.VERSION.SDK_INT >= 24) {
                runCatching {
                    TileService.requestListeningState(
                        context,
                        ComponentName(context, CursorTileService::class.java)
                    )
                }
            }
        }
    }
}
