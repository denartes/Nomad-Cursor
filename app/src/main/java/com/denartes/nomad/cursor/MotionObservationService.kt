package com.denartes.nomad.cursor

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import com.trinadhthatakula.wadb.Wadb
import java.util.concurrent.TimeUnit

class MotionObservationService : AccessibilityService() {
    private val watchdogThread = HandlerThread("cursor-observation-watchdog")
    private lateinit var watchdog: Handler
    private var deadline = 0L
    private var lastMoveLogAt = 0L
    private lateinit var stopWatchdog: Runnable
    private val emergencyHandler = Handler(android.os.Looper.getMainLooper())
    private val emergencyChord = VolumeKeyChord(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN)
    private val emergencyStop = Runnable {
        if (emergencyChord.isActive) {
            DiagnosticLog.add(this, "Emergency hardware shortcut activated; stopping system cursor test.")
            runCatching {
                startService(android.content.Intent(this, CursorModeService::class.java)
                    .setAction(CursorModeService.ACTION_STOP))
            }.onFailure { DiagnosticLog.add(this, "Emergency stop request failed: ${DiagnosticLog.throwable(it)}") }
            val port = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
                .getInt(CursorModeService.KEY_PORT, 0)
            if (port in 1..65535) Thread({
                runCatching {
                    AdbPrivilegedConnection.requireUsableIdentity(this)
                    Wadb.connect(port, identityName = AdbPrivilegedConnection.IDENTITY).use { session ->
                        check(session.shell("id -u").stdout.trim() == "2000") {
                            "Wireless debugging did not provide the Android shell identity."
                        }
                        session.shell(
                            "for p in $(pgrep -f '[c]om.denartes.nomad.cursor.UhidShellMain'); do kill \"\$p\"; done"
                        )
                    }
                    DiagnosticLog.add(this, "Independent volume-key recovery terminated the privileged cursor input process.")
                }.onFailure {
                    DiagnosticLog.add(this, "Independent volume-key recovery could not reach ADB; the capture watchdog remains active: ${DiagnosticLog.throwable(it)}")
                }
            }, "nomad-cursor-hardware-emergency-stop").apply {
                isDaemon = true
                start()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        stopWatchdog = Runnable {
            if (deadline != 0L && SystemClock.elapsedRealtime() >= deadline) {
                deadline = 0L
                updateSources(0)
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putLong(KEY_DEADLINE, 0).apply()
                DiagnosticLog.add(this, "Timed motion observation ended by watchdog.")
            } else if (deadline != 0L) {
                watchdog.postDelayed(stopWatchdog, 250)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (!watchdogThread.isAlive) watchdogThread.start()
        watchdog = Handler(watchdogThread.looper)
        val savedPrefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val saved = savedPrefs.getLong(KEY_DEADLINE, 0)
        if (ExperimentWindow.isActive(
                SystemClock.elapsedRealtime(),
                saved,
                savedPrefs.getInt(KEY_BOOT_COUNT, -2),
                bootCount(this)
            )
        ) {
            startObservation(saved)
        } else {
            savedPrefs.edit().putLong(KEY_DEADLINE, 0).apply()
            updateSources(0)
        }
        DiagnosticLog.add(this, "Accessibility service connected; API=${android.os.Build.VERSION.SDK_INT}. Motion observation does not consume events.")
    }

    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            deadline = 0L
            if (::watchdog.isInitialized) watchdog.removeCallbacks(stopWatchdog)
            updateSources(0)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putLong(KEY_DEADLINE, 0).apply()
        } else if (::watchdog.isInitialized) {
            val savedPrefs = getSharedPreferences(PREFS, MODE_PRIVATE)
            val saved = savedPrefs.getLong(KEY_DEADLINE, 0)
            if (ExperimentWindow.isActive(
                    SystemClock.elapsedRealtime(),
                    saved,
                    savedPrefs.getInt(KEY_BOOT_COUNT, -2),
                    bootCount(this)
                )
            ) {
                startObservation(saved)
            }
        }
        return START_NOT_STICKY
    }

    override fun onMotionEvent(event: MotionEvent) {
        val source = event.source
        if (source and InputDevice.SOURCE_TOUCHSCREEN == InputDevice.SOURCE_TOUCHSCREEN ||
            source and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE
        ) {
            val now = System.currentTimeMillis()
            if (event.actionMasked != MotionEvent.ACTION_MOVE || now - lastMoveLogAt >= 1000) {
                lastMoveLogAt = now
                DiagnosticLog.add(this, "Motion source=0x${source.toString(16)} action=${event.actionMasked} pointers=${event.pointerCount}; callback is observe-only.")
            }
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_UP && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false
        }
        val wasLatched = emergencyChord.isActive
        val isLatched = emergencyChord.update(event.keyCode, event.action == KeyEvent.ACTION_DOWN)
        if (isLatched && !wasLatched) {
            emergencyHandler.removeCallbacks(emergencyStop)
            emergencyHandler.postDelayed(emergencyStop, EMERGENCY_HOLD_MS)
        }
        if (!isLatched && wasLatched) {
            emergencyHandler.removeCallbacks(emergencyStop)
        }
        return wasLatched || isLatched
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() {
        DiagnosticLog.add(this, "Accessibility service interrupted.")
        updateSources(0)
    }

    override fun onDestroy() {
        emergencyHandler.removeCallbacks(emergencyStop)
        if (::watchdog.isInitialized) watchdog.removeCallbacks(stopWatchdog)
        if (watchdogThread.isAlive) watchdogThread.quitSafely()
        super.onDestroy()
    }

    private fun startObservation(expiry: Long) {
        deadline = expiry
        val sources = InputDevice.SOURCE_TOUCHSCREEN or InputDevice.SOURCE_MOUSE
        updateSources(sources)
        watchdog.removeCallbacks(stopWatchdog)
        watchdog.post(stopWatchdog)
        DiagnosticLog.add(this, "Started time-limited accessibility motion observation; expires in ${TimeUnit.MILLISECONDS.toSeconds((expiry - SystemClock.elapsedRealtime()).coerceAtLeast(0))}s.")
    }

    private fun updateSources(sources: Int) {
        if (android.os.Build.VERSION.SDK_INT < 34) {
            DiagnosticLog.add(this, "Accessibility motion source API unavailable before Android 14 (API 34).")
            return
        }
        runCatching {
            val info = serviceInfo ?: AccessibilityServiceInfo()
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS
            info.setMotionEventSources(sources)
            serviceInfo = info
        }.onFailure { DiagnosticLog.add(this, "setMotionEventSources($sources) failed: ${DiagnosticLog.throwable(it)}") }
    }

    companion object {
        const val PREFS = "cursor_experiment"
        const val KEY_DEADLINE = "observation_deadline"
        const val KEY_BOOT_COUNT = "observation_boot_count"
        const val ACTION_START = "com.denartes.nomad.cursor.START_OBSERVATION"
        private const val EMERGENCY_HOLD_MS = 1_000L
        fun start(context: android.content.Context, seconds: Int) {
            val until = ExperimentWindow.deadline(SystemClock.elapsedRealtime(), seconds, 120)
            context.getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putLong(KEY_DEADLINE, until)
                .putInt(KEY_BOOT_COUNT, bootCount(context))
                .apply()
            val enabled = runCatching {
                val manager = context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
                val expected = "${context.packageName}/${MotionObservationService::class.java.name}"
                manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    .any { it.id == expected }
            }.getOrDefault(false)
            if (enabled) runCatching {
                context.startService(android.content.Intent(context, MotionObservationService::class.java).setAction(ACTION_START))
            }.onFailure { DiagnosticLog.add(context, "Could not start timed observation service: ${DiagnosticLog.throwable(it)}") }
            DiagnosticLog.add(context, "Observation requested until $until; ensure Nomad Cursor diagnostics accessibility service is enabled.")
        }
        fun bootCount(context: android.content.Context): Int =
            runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
        fun isRecoveryEnabled(context: android.content.Context): Boolean = runCatching {
            val manager = context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE)
                as android.view.accessibility.AccessibilityManager
            val expected = "${context.packageName}/${MotionObservationService::class.java.name}"
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.id == expected }
        }.getOrDefault(false)
        fun stop(context: android.content.Context) {
            context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putLong(KEY_DEADLINE, 0).apply()
            runCatching {
                context.startService(android.content.Intent(context, MotionObservationService::class.java).setAction("STOP"))
            }
            DiagnosticLog.add(context, "Observation stop requested. Disable the accessibility service in Settings if the callback has stopped.")
        }
    }
}
