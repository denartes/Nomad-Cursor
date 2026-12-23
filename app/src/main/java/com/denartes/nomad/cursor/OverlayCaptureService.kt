package com.denartes.nomad.cursor

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class OverlayCaptureService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlay: TextView? = null
    private var watchdog: ScheduledExecutorService? = null
    private var stopAt = 0L
    private var lastMoveLogAt = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopCapture() else startCapture(intent?.getIntExtra(EXTRA_SECONDS, 10) ?: 10)
        return START_NOT_STICKY
    }

    private fun startCapture(seconds: Int) {
        if (!Settings.canDrawOverlays(this)) {
            DiagnosticLog.add(this, "Overlay experiment refused: draw-over-other-apps permission is not granted.")
            stopSelf()
            return
        }
        runCatching {
            val label = TextView(this).apply {
                text = "EXPERIMENTAL FULL-SCREEN TOUCH CAPTURE\nTouch is consumed here; mouse pass-through is unverified.\nUse Quick Settings to stop.\nAuto-stop in ${seconds.coerceIn(5, 30)}s"
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setBackgroundColor(0xCC202833.toInt())
                setOnTouchListener { _, event ->
                    val now = System.currentTimeMillis()
                    if (event.actionMasked != MotionEvent.ACTION_MOVE || now - lastMoveLogAt >= 1000) {
                        lastMoveLogAt = now
                        DiagnosticLog.add(this@OverlayCaptureService, "Overlay received source=0x${event.source.toString(16)} action=${event.actionMasked}; consumed.")
                    }
                    true
                }
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            getSystemService(WindowManager::class.java).addView(label, params)
            overlay = label
            stopAt = System.currentTimeMillis() + seconds.coerceIn(5, 30) * 1000L
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putLong(KEY_ACTIVE_UNTIL, stopAt).apply()
            watchdog?.shutdownNow()
            watchdog = Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "cursor-overlay-watchdog").apply { isDaemon = true }
            }.also { executor ->
                executor.schedule({ stopCapture() }, seconds.coerceIn(5, 30).toLong(), TimeUnit.SECONDS)
            }
            DiagnosticLog.add(this, "Experimental full-screen overlay capture started; expires=$stopAt. This may block all app input.")
        }.onFailure {
            DiagnosticLog.add(this, "Overlay capture failed: ${DiagnosticLog.throwable(it)}")
            stopSelf()
        }
    }

    private fun stopCapture() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            if (!mainHandler.post { stopCapture() }) {
                DiagnosticLog.add(this, "Overlay watchdog could not post removal to the main looper.")
            }
            return
        }
        runCatching {
            overlay?.let { getSystemService(WindowManager::class.java).removeView(it) }
        }.onFailure { DiagnosticLog.add(this, "Overlay removal failed: ${DiagnosticLog.throwable(it)}") }
        overlay = null
        stopAt = 0L
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putLong(KEY_ACTIVE_UNTIL, 0).apply()
        watchdog?.shutdownNow()
        watchdog = null
        stopSelf()
    }

    override fun onDestroy() {
        runCatching { overlay?.let { getSystemService(WindowManager::class.java).removeView(it) } }
        overlay = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putLong(KEY_ACTIVE_UNTIL, 0).apply()
        watchdog?.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val PREFS = "overlay_experiment"
        const val KEY_ACTIVE_UNTIL = "active_until"
        const val ACTION_STOP = "com.denartes.nomad.cursor.STOP_OVERLAY"
        const val EXTRA_SECONDS = "seconds"
    }
}
