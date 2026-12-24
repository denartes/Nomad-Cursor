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
import android.hardware.display.DisplayManager
import com.trinadhthatakula.wadb.Wadb

class MotionObservationService : AccessibilityService() {
    private val watchdogThread = HandlerThread("cursor-observation-watchdog")
    private lateinit var watchdog: Handler
    private var deadline = 0L
    private lateinit var stopWatchdog: Runnable
    private val mainHandler = Handler(android.os.Looper.getMainLooper())
    private val touchThread = HandlerThread("nomad-cursor-accessibility-touch").apply { start() }
    private val touchHandler = Handler(touchThread.looper)
    @Volatile private var cursorCaptureEnabled = false
    private var gestureProcessor: TouchGestureProcessor? = null
    private val emergencyHandler = Handler(android.os.Looper.getMainLooper())
    private val emergencyChord = VolumeKeyChord(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN)
    private val emergencyStop = Runnable {
        if (emergencyChord.isActive) {
            DiagnosticLog.add(this, "Emergency hardware shortcut activated; stopping system cursor test.")
            runCatching {
                disableCursorCapture("Emergency hardware stop.")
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
        instance = this
        stopWatchdog = Runnable {
            if (deadline != 0L && SystemClock.elapsedRealtime() >= deadline) {
                deadline = 0L
                disableCursorCapture("Timed recovery window expired.")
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
        ) startObservation(saved)
        else savedPrefs.edit().putLong(KEY_DEADLINE, 0).apply()
        updateSources(0)
        val info = serviceInfo
        keyFiltering = info != null &&
            info.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_REQUEST_FILTER_KEY_EVENTS != 0 &&
            info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS != 0
        connected = true
        if (!keyFiltering) {
            DiagnosticLog.add(this, "Recovery key filtering unavailable: serviceInfo=${info != null}, capabilities=${info?.capabilities}, flags=${info?.flags}.")
        }
        DiagnosticLog.add(this, "Recovery accessibility service connected; API=${android.os.Build.VERSION.SDK_INT}; touchscreen capture is inactive.")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        disableCursorCapture("Recovery accessibility service disconnected.")
        connected = false
        keyFiltering = false
        DiagnosticLog.add(this, "Recovery accessibility service disconnected.")
        return super.onUnbind(intent)
    }

    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                val expiry = prefs.getLong(KEY_DEADLINE, 0)
                if (ExperimentWindow.isActive(
                        SystemClock.elapsedRealtime(),
                        expiry,
                        prefs.getInt(KEY_BOOT_COUNT, -2),
                        bootCount(this)
                    )
                ) startObservation(expiry)
                else {
                    deadline = 0L
                    if (::watchdog.isInitialized) watchdog.removeCallbacks(stopWatchdog)
                }
            }
            "STOP" -> {
                deadline = 0L
                if (::watchdog.isInitialized) watchdog.removeCallbacks(stopWatchdog)
                val wasCapturing = cursorCaptureEnabled
                disableCursorCapture("Recovery service stop requested.")
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putLong(KEY_DEADLINE, 0).apply()
                if (wasCapturing) {
                    startService(android.content.Intent(this, CursorModeService::class.java)
                        .setAction(CursorModeService.ACTION_STOP))
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onMotionEvent(event: MotionEvent) {
        if (!cursorCaptureEnabled || !TouchEventSource.isPhysicalTouchscreen(event.source)) return
        val copy = MotionEvent.obtain(event)
        if (!touchHandler.post {
                try {
                    if (cursorCaptureEnabled) gestureProcessor?.accept(copy)
                } catch (failure: Throwable) {
                    DiagnosticLog.add(this, "Accessibility gesture processing failed after UHID initialization: ${DiagnosticLog.throwable(failure)}")
                    mainHandler.post {
                        disableCursorCapture("Gesture processing failed.")
                        startService(android.content.Intent(this, CursorModeService::class.java)
                            .setAction(CursorModeService.ACTION_STOP))
                    }
                } finally {
                    copy.recycle()
                }
            }
        ) copy.recycle()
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
        disableCursorCapture("Accessibility service interrupted.")
        startService(android.content.Intent(this, CursorModeService::class.java)
            .setAction(CursorModeService.ACTION_STOP))
    }

    override fun onDestroy() {
        connected = false
        keyFiltering = false
        disableCursorCapture("Recovery accessibility service destroyed.")
        if (instance === this) instance = null
        emergencyHandler.removeCallbacks(emergencyStop)
        if (::watchdog.isInitialized) watchdog.removeCallbacks(stopWatchdog)
        if (watchdogThread.isAlive) watchdogThread.quitSafely()
        touchHandler.removeCallbacksAndMessages(null)
        touchThread.quitSafely()
        super.onDestroy()
    }

    private fun startObservation(expiry: Long) {
        if (cursorCaptureEnabled) {
            DiagnosticLog.add(this, "Timed recovery observation ignored while cursor interception is active.")
            return
        }
        deadline = expiry
        updateSources(0)
        watchdog.removeCallbacks(stopWatchdog)
        watchdog.post(stopWatchdog)
        DiagnosticLog.add(this, "Timed recovery observation armed; input remains untouched until cursor mode explicitly starts.")
    }

    private fun updateSources(sources: Int): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 34) {
            DiagnosticLog.add(this, "Accessibility motion source API unavailable before Android 14 (API 34).")
            return false
        }
        return runCatching {
            val info = serviceInfo ?: AccessibilityServiceInfo()
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS
            info.setMotionEventSources(sources)
            serviceInfo = info
            true
        }.onFailure { DiagnosticLog.add(this, "setMotionEventSources(0x${sources.toString(16)}) failed: ${DiagnosticLog.throwable(it)}") }
            .getOrDefault(false)
    }

    private fun enableCursorCapture(onComplete: (Result<Unit>) -> Unit) {
        if (!connected || !keyFiltering) {
            onComplete(Result.failure(IllegalStateException("Accessibility recovery service is not connected with key filtering enabled.")))
            return
        }
        val display = (getSystemService(DISPLAY_SERVICE) as DisplayManager)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)
        if (display == null) {
            onComplete(Result.failure(IllegalStateException("Primary display is unavailable.")))
            return
        }
        val size = android.graphics.Point()
        display.getRealSize(size)
        val pointerSettings = getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE)
        val processor = TouchGestureProcessor(
            size.x.coerceAtLeast(1),
            size.y.coerceAtLeast(1),
            pointerSettings.getFloat(PointerSettings.POINTER_SENSITIVITY, 1f),
            pointerSettings.getFloat(PointerSettings.SCROLL_SENSITIVITY, 1f),
            touchHandler,
            UhidBridge::performActive
        )
        val previousProcessor = gestureProcessor
        gestureProcessor = processor
        previousProcessor?.let { touchHandler.post { it.close() } }
        cursorCaptureEnabled = true
        if (!updateSources(InputDevice.SOURCE_TOUCHSCREEN)) {
            cursorCaptureEnabled = false
            gestureProcessor = null
            updateSources(0)
            touchHandler.post { processor.close() }
            onComplete(Result.failure(IllegalStateException("Android refused touchscreen-source capture.")))
            return
        }
        DiagnosticLog.add(this, "Accessibility touchscreen-source interception enabled; mouse source is not requested.")
        onComplete(Result.success(Unit))
    }

    private fun disableCursorCapture(reason: String) {
        cursorCaptureEnabled = false
        updateSources(0)
        val processor = gestureProcessor
        gestureProcessor = null
        processor?.let { touchHandler.post { it.close() } }
        DiagnosticLog.add(this, "Accessibility touchscreen interception disabled: $reason")
    }

    companion object {
        @Volatile private var instance: MotionObservationService? = null
        @Volatile internal var connected = false
        @Volatile internal var keyFiltering = false
        const val PREFS = "cursor_experiment"
        const val KEY_DEADLINE = "observation_deadline"
        const val KEY_BOOT_COUNT = "observation_boot_count"
        const val ACTION_START = "com.denartes.nomad.cursor.START_OBSERVATION"
        private const val EMERGENCY_HOLD_MS = 1_000L
        fun activateCursorCapture(onComplete: (Result<Unit>) -> Unit) {
            val service = instance
            if (service == null) {
                onComplete(Result.failure(IllegalStateException("Recovery accessibility service is unavailable.")))
                return
            }
            service.mainHandler.post {
                try {
                    service.enableCursorCapture(onComplete)
                } catch (failure: Throwable) {
                    DiagnosticLog.add(service, "Accessibility input capture activation failed after UHID initialization: ${DiagnosticLog.throwable(failure)}")
                    service.disableCursorCapture("Accessibility capture activation failed.")
                    onComplete(Result.failure(failure))
                }
            }
        }
        fun deactivateCursorCapture(reason: String) {
            val service = instance ?: return
            if (android.os.Looper.myLooper() == service.mainHandler.looper) {
                service.disableCursorCapture(reason)
            } else {
                service.mainHandler.post { service.disableCursorCapture(reason) }
            }
        }
        fun start(context: android.content.Context, seconds: Int) {
            val until = ExperimentWindow.deadline(SystemClock.elapsedRealtime(), seconds, 120)
            context.getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putLong(KEY_DEADLINE, until)
                .putInt(KEY_BOOT_COUNT, bootCount(context))
                .apply()
            val enabled = RecoveryReadiness.check(context, logFailure = true) == RecoveryStatus.READY
            if (enabled) runCatching {
                context.startService(android.content.Intent(context, MotionObservationService::class.java).setAction(ACTION_START))
            }.onFailure { DiagnosticLog.add(context, "Could not start timed observation service: ${DiagnosticLog.throwable(it)}") }
            DiagnosticLog.add(context, "Observation requested until $until; ensure Nomad Cursor recovery is enabled.")
        }
        fun bootCount(context: android.content.Context): Int =
            runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
        fun stop(context: android.content.Context) {
            context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putLong(KEY_DEADLINE, 0).apply()
            runCatching {
                context.startService(android.content.Intent(context, MotionObservationService::class.java).setAction("STOP"))
            }
            DiagnosticLog.add(context, "Observation stop requested. Disable the accessibility service in Settings if the callback has stopped.")
        }
    }
}
