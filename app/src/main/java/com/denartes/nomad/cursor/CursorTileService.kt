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
        val cursorState = CursorModeService.runtimeState(this)
        val readyToStart = prerequisitesReady()
        qsTile?.apply {
            label = getString(R.string.app_name)
            state = if (cursorState.tileActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            subtitle = when {
                cursorState == CursorRuntimeState.ENABLED -> "Cursor enabled · tap to disable"
                cursorState == CursorRuntimeState.DISABLING -> "Disabling…"
                cursorState == CursorRuntimeState.ENABLING -> "Enabling…"
                readyToStart -> "Tap to enable"
                else -> "Open Nomad Cursor to set up"
            }
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        when (CursorModeService.runtimeState(this)) {
            CursorRuntimeState.ENABLED -> {
                CursorModeService.requestStop(this)
                refresh(this)
                return
            }
            CursorRuntimeState.ENABLING, CursorRuntimeState.DISABLING -> return
            CursorRuntimeState.DISABLED -> Unit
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
