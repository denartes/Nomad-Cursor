package com.denartes.nomad.cursor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.trinadhthatakula.wadb.Wadb
import java.util.concurrent.Executors
import android.content.ComponentName
import android.service.quicksettings.TileService

class CursorModeService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var bridge: UhidBridge? = null
    private var startWatchdog: Runnable? = null
    private var activeWatchdog: Runnable? = null
    private val recoveryWatchdog = object : Runnable {
        override fun run() {
            if (RecoveryReadiness.check(this@CursorModeService, logFailure = true) != RecoveryStatus.READY) {
                stopMode("Cursor mode stopped: recovery service is no longer ready.")
            } else {
                handler.postDelayed(this, 1_000L)
            }
        }
    }
    private var stopping = false
    private val emergencyWorker = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopMode("Cursor mode stopped.")
            ACTION_START -> startMode(intent)
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun killPrivilegedCapture(port: Int) {
        runCatching {
            AdbPrivilegedConnection.requireUsableIdentity(this)
            Wadb.connect(port, identityName = AdbPrivilegedConnection.IDENTITY).use { session ->
                val uid = session.shell("id -u").stdout.trim()
                check(uid == "2000") { "Expected Android shell UID 2000, received $uid." }
                session.shell(
                    "for p in $(pgrep -f '[c]om.denartes.nomad.cursor.UhidShellMain'); do kill \"\$p\"; done"
                )
            }
        }.onFailure {
            DiagnosticLog.add(this, "Independent emergency stop could not reach the shell process; its 30-second watchdog remains active: ${DiagnosticLog.throwable(it)}")
        }
    }

    private fun startMode(intent: Intent) {
        if (bridge != null) return
        if (RecoveryReadiness.check(this, logFailure = true) != RecoveryStatus.READY) {
            DiagnosticLog.add(this, "Cursor mode refused: recovery service is not ready.")
            stopSelf()
            return
        }
        val port = intent.getIntExtra(EXTRA_PORT, -1)
        val seconds = intent.getIntExtra(EXTRA_SECONDS, 30).coerceIn(5, 30)
        if (port !in 1..65535) {
            DiagnosticLog.add(this, "Cursor mode refused: no valid discovered Wireless debugging port.")
            stopSelf()
            return
        }
        stopping = false
        val prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        val saved = prefs.edit()
            .putBoolean(KEY_ACTIVE, true)
            .putBoolean(KEY_READY, false)
            .putLong(KEY_DEADLINE, SystemClock.elapsedRealtime() + START_TIMEOUT_MS + seconds * 1000L)
            .putInt(KEY_PORT, port)
            .putInt(KEY_BOOT_COUNT, MotionObservationService.bootCount(this))
            .commit()
        if (!saved) {
            DiagnosticLog.add(this, "Cursor mode refused: recovery state could not be saved.")
            stopSelf()
            return
        }
        refreshTile()
        startForegroundCompat(notification("Starting cursor mode…"))
        handler.postDelayed(recoveryWatchdog, 1_000L)
        startWatchdog = Runnable { stopMode("Privileged process readiness timed out before input capture became ready.") }
            .also { handler.postDelayed(it, START_TIMEOUT_MS) }
        val activeBridge = UhidBridge(
            this,
            onDiagnostic = { message -> DiagnosticLog.add(this, message) },
            onCaptureState = { shellReady, detail ->
                if (!shellReady) {
                    handler.post {
                        if (!stopping) stopMode(detail?.let { "Cursor mode stopped: ${it.take(400)}" } ?: "Cursor mode stopped.")
                    }
                } else {
                    MotionObservationService.activateCursorCapture { activated ->
                        handler.post {
                            if (stopping) return@post
                            activated.onFailure {
                                DiagnosticLog.add(this, "Accessibility input capture failed after UHID initialization: ${DiagnosticLog.throwable(it)}")
                                stopMode("Touchscreen input capture failed: ${FailureDetails.describe("Accessibility capture", it)}")
                            }.onSuccess {
                                startWatchdog?.let(handler::removeCallbacks)
                                startWatchdog = null
                                runtimeActive = true
                                prefs.edit()
                                    .putBoolean(KEY_READY, true)
                                    .putLong(KEY_DEADLINE, SystemClock.elapsedRealtime() + seconds * 1000L)
                                    .apply()
                                getSystemService(NotificationManager::class.java)
                                    .notify(NOTIFICATION_ID, notification("Cursor active · safety stop in $seconds seconds."))
                                activeWatchdog = Runnable {
                                    stopMode("Cursor safety timeout expired.")
                                }.also { handler.postDelayed(it, seconds * 1000L) }
                                refreshTile()
                            }
                        }
                    }
                }
            }
        )
        bridge = activeBridge
        UhidBridge.setActive(activeBridge)
        activeBridge.start(port, seconds)
        DiagnosticLog.add(this, "Started privileged UHID startup; accessibility touchscreen capture will activate only after both readiness checks pass. Maximum duration=$seconds seconds.")
    }

    private fun stopMode(reason: String) {
        if (stopping) return
        stopping = true
        runtimeActive = false
        refreshTile()
        startWatchdog?.let(handler::removeCallbacks)
        activeWatchdog?.let(handler::removeCallbacks)
        handler.removeCallbacks(recoveryWatchdog)
        startWatchdog = null
        activeWatchdog = null
        val oldBridge = bridge
        bridge = null
        val prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        val wasActive = prefs.getBoolean(KEY_ACTIVE, false)
        val storedPort = prefs.getInt(KEY_PORT, 0)
        MotionObservationService.deactivateCursorCapture(reason)
        UhidBridge.setActive(null)
        oldBridge?.close()
        if (oldBridge == null && wasActive && storedPort in 1..65535) {
            emergencyWorker.execute {
                killPrivilegedCapture(storedPort)
                handler.post { finishStop(reason) }
            }
            return
        }
        finishStop(reason)
    }

    private fun finishStop(reason: String) {
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
            .putBoolean(KEY_ACTIVE, false)
            .putBoolean(KEY_READY, false)
            .putLong(KEY_DEADLINE, 0)
            .apply()
        runtimeActive = false
        refreshTile()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        DiagnosticLog.add(this, reason)
        stopSelf()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun notification(message: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Nomad Cursor", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = Intent(this, CursorModeService::class.java).setAction(ACTION_STOP)
        val stopAction = PendingIntent.getService(
            this,
            NOTIFICATION_ID,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Nomad Cursor")
            .setContentText(message)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                    "Stop cursor",
                    stopAction
                ).build()
            )
            .build()
    }

    override fun onDestroy() {
        startWatchdog?.let(handler::removeCallbacks)
        activeWatchdog?.let(handler::removeCallbacks)
        handler.removeCallbacks(recoveryWatchdog)
        MotionObservationService.deactivateCursorCapture("Cursor mode service destroyed.")
        UhidBridge.setActive(null)
        bridge?.close()
        bridge = null
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
            .putBoolean(KEY_ACTIVE, false)
            .putBoolean(KEY_READY, false)
            .putLong(KEY_DEADLINE, 0)
            .apply()
        runtimeActive = false
        refreshTile()
        emergencyWorker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.denartes.nomad.cursor.action.START_CURSOR_TEST"
        const val ACTION_STOP = "com.denartes.nomad.cursor.action.STOP_CURSOR_TEST"
        const val EXTRA_PORT = "connection_port"
        const val EXTRA_SECONDS = "capture_seconds"
        const val PREFERENCES = "cursor_mode"
        const val KEY_ACTIVE = "active"
        const val KEY_READY = "ready"
        const val KEY_DEADLINE = "deadline"
        const val KEY_PORT = "connection_port"
        const val KEY_BOOT_COUNT = "boot_count"
        const val NOTIFICATION_ID = 202
        private const val CHANNEL_ID = "cursor_test"
        private const val START_TIMEOUT_MS = 20_000L
        @Volatile internal var runtimeActive = false

        fun requestStart(context: android.content.Context, port: Int) {
            val intent = Intent(context, CursorModeService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_PORT, port)
                .putExtra(EXTRA_SECONDS, 30)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun requestStop(context: android.content.Context) {
            context.startService(Intent(context, CursorModeService::class.java).setAction(ACTION_STOP))
        }

        fun isActive(context: android.content.Context): Boolean {
            val prefs = context.getSharedPreferences(PREFERENCES, Service.MODE_PRIVATE)
            if (!prefs.getBoolean(KEY_ACTIVE, false)) return false
            val stale = prefs.getInt(KEY_BOOT_COUNT, -1) != MotionObservationService.bootCount(context) ||
                prefs.getLong(KEY_DEADLINE, 0) <= SystemClock.elapsedRealtime()
            if (stale) {
                prefs.edit().putBoolean(KEY_ACTIVE, false).putBoolean(KEY_READY, false)
                    .putLong(KEY_DEADLINE, 0).apply()
                CursorTileService.refresh(context)
                return false
            }
            if (!prefs.getBoolean(KEY_READY, false)) return false
            val status = runCatching {
                context.contentResolver.call(
                    android.net.Uri.parse("content://${context.packageName}.recovery-status"),
                    RecoveryStatusProvider.METHOD_STATUS,
                    null,
                    null
                )
            }.getOrNull()
            val isRunning = status?.getBoolean(RecoveryStatusProvider.KEY_CURSOR_ACTIVE) == true
            if (!isRunning) {
                prefs.edit().putBoolean(KEY_ACTIVE, false).putBoolean(KEY_READY, false)
                    .putLong(KEY_DEADLINE, 0).apply()
                CursorTileService.refresh(context)
            }
            return isRunning
        }
    }

    private fun refreshTile() {
        if (Build.VERSION.SDK_INT >= 24) {
            runCatching {
                TileService.requestListeningState(
                    this,
                    ComponentName(this, CursorTileService::class.java)
                )
            }
        }
    }
}
