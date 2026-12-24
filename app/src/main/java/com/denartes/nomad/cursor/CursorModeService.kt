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
import com.trinadhthatakula.wadb.Wadb
import java.util.concurrent.Executors
import android.content.ComponentName
import android.service.quicksettings.TileService

class CursorModeService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var bridge: UhidBridge? = null
    private var wirelessConnection: AdbPrivilegedConnection? = null
    private var startWatchdog: Runnable? = null
    private var startupGeneration = 0
    private var starting = false
    private var connectionAttemptRunning = false
    private var connectingPort = 0
    private var activePort = 0
    private var restartRequested = false
    private var awaitingWirelessShutdown = false
    private var pendingStopReason: String? = null
    private var wirelessShutdownWatchdog: Runnable? = null
    private val recoveryWatchdog = object : Runnable {
        override fun run() {
            val wirelessLifecycle = WirelessDebuggingLifecycle(this@CursorModeService)
            if (RecoveryReadiness.check(this@CursorModeService, logFailure = true) != RecoveryStatus.READY) {
                stopMode("Cursor mode stopped: recovery service is no longer ready.")
            } else if (wirelessLifecycle.isOwnedByApp() && !wirelessLifecycle.canManage()) {
                stopMode("Cursor mode stopped: Wireless debugging management permission was revoked.")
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
            ACTION_STOP -> {
                restartRequested = false
                stopMode("Cursor mode stopped.")
            }
            ACTION_START -> {
                if (stopping) restartRequested = true else startMode()
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun killPrivilegedCapture(port: Int): Boolean =
        runCatching {
            AdbPrivilegedConnection.requireUsableIdentity(this)
            Wadb.connect(port, identityName = AdbPrivilegedConnection.IDENTITY).use { session ->
                val uid = session.shell("id -u").stdout.trim()
                check(uid == "2000") { "Expected Android shell UID 2000, received $uid." }
                val result = session.shell(
                    "for p in $(pgrep -f '[c]om.denartes.nomad.cursor.UhidShellMain'); do kill \"\$p\"; done"
                )
                check(result.exitCode == 0) {
                    "Shell could not terminate the privileged cursor process: ${result.stderr.take(400)}"
                }
            }
            true
        }.onFailure {
            DiagnosticLog.add(this, "Independent emergency stop could not reach the shell process: ${DiagnosticLog.throwable(it)}")
        }.getOrDefault(false)

    private fun startMode() {
        if (bridge != null || starting) return
        if (RecoveryReadiness.check(this, logFailure = true) != RecoveryStatus.READY) {
            failStart("Cursor mode could not start: accessibility recovery is not ready.")
            return
        }
        if (!AdbPrivilegedConnection.hasIdentity(this) ||
            !AdbPrivilegedConnection.pairingEvidence(this).canAttemptConnection
        ) {
            failStart("Cursor mode could not start: complete Wireless debugging pairing in Nomad Cursor.")
            return
        }
        val wirelessLifecycle = WirelessDebuggingLifecycle(this)
        if (!wirelessLifecycle.canManage() && wirelessLifecycle.isEnabled() != true) {
            failStart("Automatic Wireless debugging is unavailable; enable Wireless debugging manually.")
            return
        }
        if (!wirelessLifecycle.canManage() && !wirelessLifecycle.relinquishOwnership()) {
            failStart("Cursor mode could not record the manual Wireless debugging fallback.")
            return
        }
        starting = true
        stopping = false
        connectionAttemptRunning = false
        connectingPort = 0
        val generation = ++startupGeneration
        val prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        val saved = prefs.edit()
            .putBoolean(KEY_ACTIVE, true)
            .putBoolean(KEY_READY, false)
            .putString(KEY_PHASE, PHASE_STARTING)
            .putString(KEY_STATUS, "Starting Wireless debugging…")
            .putInt(KEY_PORT, 0)
            .putInt(KEY_BOOT_COUNT, MotionObservationService.bootCount(this))
            .commit()
        if (!saved) {
            starting = false
            failStart("Cursor mode could not start: recovery state could not be saved.")
            return
        }
        refreshTile()
        startForegroundCompat(notification("Starting Wireless debugging…"))
        handler.postDelayed(recoveryWatchdog, 1_000L)
        startWatchdog = Runnable {
            if (starting && generation == startupGeneration) {
                stopMode("Cursor startup timed out waiting for Wireless debugging and UHID readiness.")
            }
        }.also { handler.postDelayed(it, START_TIMEOUT_MS) }
        val enabled = wirelessLifecycle.enableIfNeeded()
        if (enabled.isFailure) {
            stopMode("Could not enable Wireless debugging: ${FailureDetails.describe("Wireless debugging control", enabled.exceptionOrNull()!!)}")
            return
        }
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification("Waiting for the Wireless debugging connection…"))
        prefs.edit().putString(KEY_STATUS, "Waiting for Wireless debugging service…").apply()
        val discovery = AdbPrivilegedConnection(this) { message ->
            handler.post {
                if (stopping) {
                    if (awaitingWirelessShutdown && message == "CONNECTION_ENDPOINT_LOST") {
                        confirmWirelessShutdown()
                    }
                    return@post
                }
                if (generation != startupGeneration) return@post
                when (message) {
                    "CONNECTION_ENDPOINT" -> {
                        val endpoint = wirelessConnection?.connectionEndpoint ?: return@post
                        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                            .putInt(KEY_PORT, endpoint.port).apply()
                        if (bridge == null && !connectionAttemptRunning) {
                            connectAndStartCursor(discovery = wirelessConnection, endpoint = endpoint, generation = generation)
                        } else if (bridge != null && activePort != endpoint.port) {
                            stopMode("Wireless debugging connection endpoint changed during cursor operation.")
                        }
                    }
                    "CONNECTION_ENDPOINT_LOST" -> {
                        if (bridge != null) stopMode("Wireless debugging connection was lost.")
                    }
                    else -> {
                        if (starting) {
                            getSystemService(NotificationManager::class.java)
                                .notify(NOTIFICATION_ID, notification("Waiting for Wireless debugging service discovery…"))
                        }
                    }
                }
            }
        }
        wirelessConnection = discovery
        discovery.startDiscovery(allowManualFallback = false)
        DiagnosticLog.add(this, "Wireless debugging startup requested; discovery will use the current advertised mDNS connection endpoint.")
    }

    private fun connectAndStartCursor(
        discovery: AdbPrivilegedConnection?,
        endpoint: AdbEndpoint,
        generation: Int
    ) {
        if (discovery == null || generation != startupGeneration || stopping || bridge != null) return
        if (connectionAttemptRunning && connectingPort == endpoint.port) return
        connectionAttemptRunning = true
        connectingPort = endpoint.port
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification("Verifying the Wireless debugging shell…"))
        getSharedPreferences(PREFERENCES, MODE_PRIVATE)
            .edit().putString(KEY_STATUS, "Verifying Wireless debugging connection…").apply()
        discovery.connectAsync(endpoint) { result ->
            handler.post {
                if (generation != startupGeneration || stopping) return@post
                connectionAttemptRunning = false
                if (connectingPort == endpoint.port) connectingPort = 0
                val currentEndpoint = discovery.connectionEndpoint ?: return@post
                if (currentEndpoint.port != endpoint.port) {
                    connectAndStartCursor(discovery, currentEndpoint, generation)
                    return@post
                }
                result.onFailure {
                    DiagnosticLog.add(this, "Wireless debugging endpoint ${endpoint.port} could not be authenticated: ${DiagnosticLog.throwable(it)}")
                    handler.postDelayed({
                        val current = discovery.connectionEndpoint
                        if (starting && current != null && current.port == endpoint.port) {
                            connectionAttemptRunning = false
                            connectAndStartCursor(discovery, current, generation)
                        }
                    }, ENDPOINT_RETRY_MS)
                }.onSuccess {
                    activePort = endpoint.port
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIFICATION_ID, notification("Starting the cursor device…"))
                    getSharedPreferences(PREFERENCES, MODE_PRIVATE)
                        .edit().putString(KEY_STATUS, "Starting cursor device…").apply()
                    val activeBridge = UhidBridge(
                        this,
                        onDiagnostic = { message -> DiagnosticLog.add(this, message) },
                        onCaptureState = { shellReady, detail ->
                            if (!shellReady) {
                                handler.post {
                                    if (!stopping) stopMode(
                                        detail?.let { "Cursor mode stopped: ${it.take(400)}" }
                                            ?: "Cursor mode stopped."
                                    )
                                }
                            } else {
                                MotionObservationService.activateCursorCapture { activated ->
                                    handler.post {
                                        if (stopping || generation != startupGeneration) return@post
                                        activated.onFailure {
                                            DiagnosticLog.add(this, "Accessibility input capture failed after UHID initialization: ${DiagnosticLog.throwable(it)}")
                                            stopMode("Touchscreen input capture failed: ${FailureDetails.describe("Accessibility capture", it)}")
                                        }.onSuccess {
                                            starting = false
                                            startWatchdog?.let(handler::removeCallbacks)
                                            startWatchdog = null
                                            runtimeActive = true
                                            getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
                                                .putBoolean(KEY_READY, true)
                                                .putString(KEY_PHASE, PHASE_ACTIVE)
                                                .putString(KEY_STATUS, "Cursor enabled.")
                                                .apply()
                                            getSystemService(NotificationManager::class.java)
                                                .notify(
                                                    NOTIFICATION_ID,
                                                    notification("Cursor active · tap Disable Cursor or use the emergency button gesture to stop.")
                                                )
                                            refreshTile()
                                        }
                                    }
                                }
                            }
                        }
                    )
                    bridge = activeBridge
                    UhidBridge.setActive(activeBridge)
                    activeBridge.start(endpoint.port)
                }
            }
        }
    }

    private fun stopMode(reason: String) {
        if (stopping) return
        stopping = true
        val wasStarting = starting
        starting = false
        startupGeneration++
        runtimeActive = false
        refreshTile()
        startWatchdog?.let(handler::removeCallbacks)
        handler.removeCallbacks(recoveryWatchdog)
        startWatchdog = null
        val oldBridge = bridge
        bridge = null
        val prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        val wasActive = prefs.getBoolean(KEY_ACTIVE, false)
        val storedPort = activePort.takeIf { it in 1..65535 }
            ?: prefs.getInt(KEY_PORT, 0)
        prefs.edit()
            .putBoolean(KEY_READY, false)
            .putString(KEY_PHASE, PHASE_STOPPING)
            .putString(KEY_STATUS, "Stopping cursor and restoring input…")
            .apply()
        val processStopped = CursorShutdownOrder.stopInputThenDestroyDevice(
            stopInput = { MotionObservationService.deactivateCursorCapture(reason) },
            destroyDevice = {
                UhidBridge.setActive(null)
                oldBridge?.closeAndAwait() ?: (!wasActive || (wasStarting && activePort == 0))
            }
        )
        if (!processStopped && storedPort in 1..65535) {
            emergencyWorker.execute {
                val killed = killPrivilegedCapture(storedPort)
                handler.post {
                    if (killed) finishStopAndRestore(reason)
                    else finishStopWithoutWirelessRestore(
                        "$reason Wireless debugging was left enabled because UHID cleanup could not be confirmed."
                    )
                }
            }
            return
        }
        if (!processStopped) {
            finishStopWithoutWirelessRestore(
                "$reason Wireless debugging was left enabled because UHID cleanup could not be confirmed."
            )
            return
        }
        finishStopAndRestore(reason)
    }

    private fun finishStopAndRestore(reason: String) {
        val wirelessLifecycle = WirelessDebuggingLifecycle(this)
        val wasOwned = wirelessLifecycle.isOwnedByApp()
        val restoreResult = wirelessLifecycle.restoreIfOwned()
        restoreResult.onFailure {
            DiagnosticLog.add(this, "Wireless debugging state could not be restored after cursor shutdown: ${DiagnosticLog.throwable(it)}")
        }
        if (wasOwned && wirelessLifecycle.isEnabled() == false &&
            wirelessConnection?.connectionEndpoint != null
        ) {
            awaitingWirelessShutdown = true
            pendingStopReason = reason
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, notification("Waiting for Wireless debugging to stop…"))
            wirelessShutdownWatchdog = Runnable {
                if (awaitingWirelessShutdown) {
                    DiagnosticLog.add(this, "Wireless debugging setting was disabled, but endpoint shutdown was not observed.")
                    confirmWirelessShutdown(unverified = true)
                }
            }.also { handler.postDelayed(it, WIRELESS_SHUTDOWN_TIMEOUT_MS) }
            return
        }
        completeStop(
            if (restoreResult.isFailure) "$reason Wireless debugging may remain enabled."
            else reason
        )
    }

    private fun confirmWirelessShutdown(unverified: Boolean = false) {
        val reason = pendingStopReason ?: "Cursor mode stopped."
        wirelessShutdownWatchdog?.let(handler::removeCallbacks)
        wirelessShutdownWatchdog = null
        awaitingWirelessShutdown = false
        pendingStopReason = null
        completeStop(
            if (unverified) "$reason Wireless debugging service shutdown could not be confirmed."
            else reason
        )
    }

    private fun completeStop(reason: String) {
        wirelessConnection?.close()
        wirelessConnection = null
        activePort = 0
        connectionAttemptRunning = false
        finishStop(reason)
    }

    private fun finishStopWithoutWirelessRestore(reason: String) {
        wirelessConnection?.close()
        wirelessConnection = null
        activePort = 0
        connectionAttemptRunning = false
        finishStop(reason)
    }

    private fun finishStop(reason: String) {
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
            .putBoolean(KEY_ACTIVE, false)
            .putBoolean(KEY_READY, false)
            .putString(KEY_PHASE, PHASE_IDLE)
            .putString(KEY_STATUS, reason.take(180))
            .apply()
        runtimeActive = false
        refreshTile()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        DiagnosticLog.add(this, reason)
        if (restartRequested) {
            restartRequested = false
            stopping = false
            startMode()
        } else {
            stopSelf()
        }
    }

    private fun failStart(reason: String) {
        DiagnosticLog.add(this, reason)
        stopMode(reason)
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
        handler.removeCallbacks(recoveryWatchdog)
        wirelessShutdownWatchdog?.let(handler::removeCallbacks)
        wirelessShutdownWatchdog = null
        MotionObservationService.deactivateCursorCapture("Cursor mode service destroyed.")
        UhidBridge.setActive(null)
        val prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        val wasActive = prefs.getBoolean(KEY_ACTIVE, false)
        val processStopped = bridge?.closeAndAwait() ?: !wasActive
        bridge = null
        var safeToDisableWireless = processStopped
        if (!processStopped) {
            val port = activePort.takeIf { it in 1..65535 }
                ?: prefs.getInt(KEY_PORT, 0)
            safeToDisableWireless = port in 1..65535 && killPrivilegedCapture(port)
        }
        wirelessConnection?.close()
        wirelessConnection = null
        if (safeToDisableWireless) WirelessDebuggingLifecycle(this).restoreIfOwned()
        else DiagnosticLog.add(this, "Wireless debugging left enabled because UHID cleanup could not be confirmed during service destruction.")
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
            .putBoolean(KEY_ACTIVE, false)
            .putBoolean(KEY_READY, false)
            .putString(KEY_PHASE, PHASE_IDLE)
            .apply()
        runtimeActive = false
        refreshTile()
        emergencyWorker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.denartes.nomad.cursor.action.START_CURSOR_TEST"
        const val ACTION_STOP = "com.denartes.nomad.cursor.action.STOP_CURSOR_TEST"
        const val PREFERENCES = "cursor_mode"
        const val KEY_ACTIVE = "active"
        const val KEY_READY = "ready"
        const val KEY_PHASE = "phase"
        const val KEY_STATUS = "status"
        const val KEY_PORT = "connection_port"
        const val KEY_BOOT_COUNT = "boot_count"
        const val NOTIFICATION_ID = 202
        const val PHASE_IDLE = "idle"
        const val PHASE_STARTING = "starting"
        const val PHASE_ACTIVE = "active"
        const val PHASE_STOPPING = "stopping"
        private const val CHANNEL_ID = "cursor_test"
        private const val START_TIMEOUT_MS = 60_000L
        private const val ENDPOINT_RETRY_MS = 1_500L
        private const val WIRELESS_SHUTDOWN_TIMEOUT_MS = 10_000L
        @Volatile internal var runtimeActive = false

        fun requestStart(context: android.content.Context) {
            val intent = Intent(context, CursorModeService::class.java)
                .setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun requestStop(context: android.content.Context) {
            context.startService(Intent(context, CursorModeService::class.java).setAction(ACTION_STOP))
        }

        fun isActive(context: android.content.Context): Boolean {
            val prefs = context.getSharedPreferences(PREFERENCES, Service.MODE_PRIVATE)
            if (!prefs.getBoolean(KEY_ACTIVE, false)) return false
            val stale = prefs.getInt(KEY_BOOT_COUNT, -1) != MotionObservationService.bootCount(context)
            if (stale) {
                prefs.edit().putBoolean(KEY_ACTIVE, false).putBoolean(KEY_READY, false)
                    .apply()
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
                prefs.edit().putBoolean(KEY_ACTIVE, false).putBoolean(KEY_READY, false).apply()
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
