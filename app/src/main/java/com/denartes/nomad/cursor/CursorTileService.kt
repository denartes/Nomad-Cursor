package com.denartes.nomad.cursor

import com.trinadhthatakula.wadb.Wadb
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.os.SystemClock

class CursorTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val now = SystemClock.elapsedRealtime()
        val observationUntil = getSharedPreferences(MotionObservationService.PREFS, MODE_PRIVATE)
            .getLong(MotionObservationService.KEY_DEADLINE, 0)
        val observationBoot = getSharedPreferences(MotionObservationService.PREFS, MODE_PRIVATE)
            .getInt(MotionObservationService.KEY_BOOT_COUNT, -2)
        val overlayUntil = getSharedPreferences(OverlayCaptureService.PREFS, MODE_PRIVATE)
            .getLong(OverlayCaptureService.KEY_ACTIVE_UNTIL, 0)
        val uhidUntil = getSharedPreferences(UhidBridge.PREFS, MODE_PRIVATE)
            .getLong(UhidBridge.KEY_ACTIVE_UNTIL, 0)
        val active = ExperimentWindow.isActive(
            now, observationUntil, observationBoot, MotionObservationService.bootCount(this)
        ) ||
            overlayUntil > System.currentTimeMillis() || uhidUntil > System.currentTimeMillis()
        qsTile?.apply {
            state = if (active) Tile.STATE_ACTIVE else Tile.STATE_UNAVAILABLE
            label = if (active) "Stop experiment" else "Cursor unavailable"
            subtitle = if (active) "Tap to stop" else "Input capture not verified"
            updateTile()
        }

    }

    override fun onClick() {
        super.onClick()
        MotionObservationService.stop(this)
        stopService(android.content.Intent(this, OverlayCaptureService::class.java))
        val port = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE)
            .getInt(MainActivity.KEY_CONNECTION_PORT, 0)
        if (port > 0) Thread({
            runCatching {
                Wadb.connect(port, identityName = "nomad-cursor").use { session ->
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
        else {
            DiagnosticLog.add(this, "Quick Settings stopped local experiments; no stored ADB port for remote UHID stop.")
        }
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = "Cursor unavailable"
            subtitle = "Input capture not verified"
            updateTile()
        }
    }
}
