package com.denartes.nomad.cursor

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.trinadhthatakula.wadb.Wadb
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())
    @Volatile private var activityResumed = false
    private val connectionCheckRunning = AtomicBoolean(false)
    private var pairingDiscovery: Closeable? = null
    private var connectionDiscovery: Closeable? = null
    @Volatile private var reconnectAttempts = 0
    @Volatile private var pairingEndpoint: AdbEndpoint? = null
    @Volatile private var connectionPort: Int? = null
    @Volatile private var checkedPort: Int? = null
    @Volatile private var connectionVerified = false
    private lateinit var connectionStatus: TextView
    private lateinit var pairingButton: Button
    private lateinit var cursorButton: Button
    private lateinit var cursorExplanation: TextView
    private val refreshUi = object : Runnable {
        override fun run() {
            if (!activityResumed) return
            updateCursorButton()
            uiHandler.postDelayed(this, 750)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(createContent())
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        startDiscovery()
        updatePairingButton()
        updateCursorButton()
        uiHandler.removeCallbacks(refreshUi)
        uiHandler.post(refreshUi)
    }

    override fun onPause() {
        activityResumed = false
        uiHandler.removeCallbacks(refreshUi)
        closeDiscovery()
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        uiHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) showPairingNotification()
            else showToast("Allow notifications to enter the pairing code from Android's pairing dialog.")
        } else if (requestCode == CURSOR_NOTIFICATION_PERMISSION) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) toggleCursorMode()
            else showToast("Allow notifications before starting the timed cursor test so its stop action is available.")
        }
    }

    private fun createContent(): View {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(getColor(R.color.nomad_background))
        }
        content.addView(label("NOMAD CURSOR", 28f, R.color.nomad_text, Gravity.CENTER))
        content.addView(label("A virtual trackpad for Android", 15f, R.color.nomad_secondary_text, Gravity.CENTER))
        content.addView(space(24))

        val statusPanel = panel()
        statusPanel.addView(label("WIRELESS DEBUGGING", 12f, R.color.nomad_secondary_text))
        connectionStatus = label("Checking local connection…", 16f, R.color.nomad_text)
        connectionStatus.setOnClickListener {
            connectionPort?.let { port ->
                checkedPort = port
                verifyConnection(port)
            }
        }
        statusPanel.addView(connectionStatus)
        content.addView(statusPanel, matchWidth())

        pairingButton = Button(this).apply {
            text = "Pair Wireless debugging"
            isAllCaps = false
            setOnClickListener { onPairAction() }
        }
        content.addView(pairingButton, matchWidth())
        content.addView(space(18))

        cursorButton = Button(this).apply {
            text = "Enable Cursor (30-second test)"
            textSize = 18f
            isAllCaps = false
            setOnClickListener { toggleCursorMode() }
        }
        content.addView(cursorButton, matchWidth())
        cursorExplanation = label(
            "Emergency stop: hold Volume Up and Volume Down together for one second. The test stops automatically after 30 seconds.",
            13f,
            R.color.nomad_secondary_text,
            Gravity.CENTER
        )
        content.addView(cursorExplanation, matchWidth())
        content.addView(space(20))

        content.addView(label("Cursor sensitivity", 15f, R.color.nomad_text))
        content.addView(sensitivity(PointerSettings.POINTER_SENSITIVITY, "Cursor"))
        content.addView(label("Scroll sensitivity", 15f, R.color.nomad_text))
        content.addView(sensitivity(PointerSettings.SCROLL_SENSITIVITY, "Scroll"))
        content.addView(space(14))

        val gestures = panel()
        gestures.addView(label("GESTURES", 12f, R.color.nomad_secondary_text))
        gestures.addView(label("One finger · move cursor\nTap · left click · double tap · double-click\nHold and move · drag\nTwo-finger tap · right-click\nTwo-finger movement · scroll", 14f, R.color.nomad_text))
        content.addView(gestures, matchWidth())

        content.addView(Button(this).apply {
            text = "Developer diagnostics"
            isAllCaps = false
            setOnClickListener { startActivity(Intent(this@MainActivity, DeveloperDiagnosticsActivity::class.java)) }
        }, matchWidth())
        content.addView(Button(this).apply {
            text = "About · Apache-2.0 · version 0.1.0"
            isAllCaps = false
            setOnClickListener { showToast("Nomad Cursor 0.1.0 · Apache License 2.0") }
        }, matchWidth())
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setBackgroundColor(getColor(R.color.nomad_background))
        }
        UiInsets.apply(this, scroll, dp(24), dp(28))
        return scroll
    }

    private fun sensitivity(key: String, kind: String): View {
        val prefs = getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE)
        return SeekBar(this).apply {
            max = 275
            progress = ((prefs.getFloat(key, 1f) - 0.25f) * 100).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) prefs.edit().putFloat(key, 0.25f + progress / 100f).apply()
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
            contentDescription = "$kind sensitivity"
        }
    }

    private fun onPairAction() {
        if (hasIdentity() && connectionVerified) {
            startActivity(developerSettingsIntent())
            showToast("Already paired. Keep Wireless debugging enabled to reconnect automatically.")
            return
        }
        val endpoint = pairingEndpoint
        if (endpoint == null) {
            startActivity(developerSettingsIntent())
            showToast("Enable Wireless debugging and open Android's “Pair device with pairing code” dialog.")
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION_REQUEST)
        } else {
            showPairingNotification()
        }
    }

    private fun showPairingNotification() {
        val endpoint = pairingEndpoint
        if (endpoint == null) {
            showToast("Pairing endpoint is no longer available. Reopen Android's pairing dialog.")
            return
        }
        if (PairingNotification.show(this, endpoint)) {
            showToast("Enter the six-digit code in the Nomad Cursor notification.")
        } else {
            showToast("Enable Nomad Cursor notifications to use notification-based pairing.")
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    private fun startDiscovery() {
        closeDiscovery()
        if (!Wadb.isSupported()) {
            setConnectionStatus("Wireless debugging pairing requires Android 12 or later.")
            return
        }
        try {
            pairingDiscovery = Wadb.discoverPairingPort(this, { port ->
                pairingEndpoint = port?.let { AdbEndpoint(it, System.currentTimeMillis()) }
                runOnUiThread { updatePairingButton() }
            }, { failure ->
                DiagnosticLog.add(this, "Wireless debugging pairing discovery failed: ${DiagnosticLog.throwable(failure)}")
            })
            connectionDiscovery = Wadb.discoverConnectionPort(this, { port ->
                val previousPort = connectionPort
                connectionPort = port
                if (previousPort != port) reconnectAttempts = 0
                if (port != null) {
                    getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE).edit()
                        .putInt(CursorModeService.KEY_PORT, port)
                        .apply()
                }
                if (port == null) {
                    checkedPort = null
                    connectionVerified = false
                    uiHandler.removeCallbacks(retryConnection)
                    runOnUiThread {
                        setConnectionStatus("Wireless debugging is unavailable.")
                        updatePairingButton()
                    }
                } else if (hasIdentity() && checkedPort != port) {
                    checkedPort = port
                    runOnUiThread { updatePairingButton() }
                    verifyConnection(port)
                } else if (!hasIdentity()) {
                    runOnUiThread {
                        setConnectionStatus("Wireless debugging found · pair once to connect.")
                        updatePairingButton()
                    }
                }
            }, { failure ->
                DiagnosticLog.add(this, "Wireless debugging connection discovery failed: ${DiagnosticLog.throwable(failure)}")
            })
            DiagnosticLog.add(this, "Started local WADB pairing and connection discovery.")
        } catch (failure: Throwable) {
            DiagnosticLog.add(this, "Wireless debugging discovery could not start: ${DiagnosticLog.throwable(failure)}")
            setConnectionStatus("Could not start Wireless debugging discovery.")
        }
    }

    private fun verifyConnection(port: Int) {
        if (!connectionCheckRunning.compareAndSet(false, true)) return
        worker.execute {
            try {
                Wadb.connect(port, identityName = IDENTITY).use { session ->
                    val uid = session.shell("id -u").stdout.trim()
                    check(uid == "2000") { "Expected Android shell UID 2000, received $uid." }
                }
                connectionVerified = true
                runOnUiThread {
                    setConnectionStatus("Connected · Wireless debugging is ready.")
                    updatePairingButton()
                    reconnectAttempts = 0
                }
            } catch (failure: Throwable) {
                connectionVerified = false
                DiagnosticLog.add(this, "Wireless debugging reconnect failed: ${DiagnosticLog.throwable(failure)}")
                runOnUiThread {
                    setConnectionStatus("Paired · reconnecting automatically. Tap to retry.")
                    updatePairingButton()
                    uiHandler.removeCallbacks(retryConnection)
                    val delay = (RECONNECT_DELAY_MS shl reconnectAttempts.coerceAtMost(4)).coerceAtMost(MAX_RECONNECT_DELAY_MS)
                    reconnectAttempts++
                    uiHandler.postDelayed(retryConnection, delay)
                }
            } finally {
                connectionCheckRunning.set(false)
            }
        }
    }

    private val retryConnection = Runnable {
        val port = connectionPort
        if (activityResumed && port != null && hasIdentity()) verifyConnection(port)
    }

    private fun updatePairingButton() {
        if (!::pairingButton.isInitialized) return
        pairingButton.text = when {
            hasIdentity() && connectionVerified -> "Wireless debugging settings"
            hasIdentity() && pairingEndpoint != null -> "Re-pair using Android notification"
            hasIdentity() -> "Re-pair Wireless debugging"
            pairingEndpoint != null -> "Pair using Android notification"
            else -> "Set up Wireless debugging"
        }
    }

    private fun hasIdentity() = runCatching { Wadb.hasIdentity(IDENTITY) }.getOrDefault(false)

    private fun developerSettingsIntent(): Intent =
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).takeIf { it.resolveActivity(packageManager) != null }
            ?: Intent(Settings.ACTION_SETTINGS)

    private fun toggleCursorMode() {
        val prefs = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
        if (prefs.getBoolean(CursorModeService.KEY_ACTIVE, false)) {
            startService(Intent(this, CursorModeService::class.java).setAction(CursorModeService.ACTION_STOP))
            return
        }
        if (!isRecoveryShortcutEnabled()) {
            showToast("Enable Nomad Cursor recovery in Accessibility settings before starting the timed test.")
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        val port = connectionPort
        if (!hasIdentity() || port == null) {
            showToast("Pair Nomad Cursor and wait for Wireless debugging to connect.")
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), CURSOR_NOTIFICATION_PERMISSION)
            return
        }
        val serviceIntent = Intent(this, CursorModeService::class.java)
            .setAction(CursorModeService.ACTION_START)
            .putExtra(CursorModeService.EXTRA_PORT, port)
            .putExtra(CursorModeService.EXTRA_SECONDS, 30)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
        cursorButton.isEnabled = false
        cursorButton.text = "Starting timed cursor test…"
    }

    private fun updateCursorButton() {
        if (!::cursorButton.isInitialized) return
        val prefs = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
        val active = prefs.getBoolean(CursorModeService.KEY_ACTIVE, false)
        val deadline = prefs.getLong(CursorModeService.KEY_DEADLINE, 0)
        val wrongBoot = prefs.getInt(CursorModeService.KEY_BOOT_COUNT, -1) != MotionObservationService.bootCount(this)
        if (active && (wrongBoot || (deadline > 0 && android.os.SystemClock.elapsedRealtime() >= deadline))) {
            prefs.edit()
                .putBoolean(CursorModeService.KEY_ACTIVE, false)
                .putBoolean(CursorModeService.KEY_READY, false)
                .putLong(CursorModeService.KEY_DEADLINE, 0)
                .apply()
        }
        val stillActive = active && !wrongBoot &&
            !(deadline > 0 && android.os.SystemClock.elapsedRealtime() >= deadline)
        cursorButton.text = if (stillActive) "Disable Cursor" else "Enable Cursor (30-second test)"
        cursorButton.isEnabled = true
        cursorExplanation.text = if (isRecoveryShortcutEnabled()) {
            "Experimental system-wide capture · stops automatically after 30 seconds. Emergency stop: hold Volume Up and Volume Down together for one second."
        } else {
            "Enable Nomad Cursor recovery in Accessibility settings before starting. Emergency stop: hold Volume Up and Volume Down together for one second."
        }
    }

    private fun isRecoveryShortcutEnabled(): Boolean {
        return MotionObservationService.isRecoveryEnabled(this)
    }

    private fun closeDiscovery() {
        runCatching { pairingDiscovery?.close() }
        runCatching { connectionDiscovery?.close() }
        pairingDiscovery = null
        connectionDiscovery = null
        pairingEndpoint = null
        connectionPort = null
        connectionVerified = false
        checkedPort = null
        uiHandler.removeCallbacks(retryConnection)
    }

    private fun setConnectionStatus(text: String) {
        if (::connectionStatus.isInitialized) connectionStatus.text = text
    }

    private fun panel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(14), dp(18), dp(14))
        setBackgroundColor(getColor(R.color.nomad_surface))
    }

    private fun label(text: String, size: Float, color: Int, gravity: Int = Gravity.START) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(getColor(color))
            this.gravity = gravity
            setPadding(0, dp(6), 0, dp(6))
        }

    private fun space(height: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(height))
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        bottomMargin = dp(8)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun showToast(message: String) =
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()

    companion object {
        const val PREFS = "cursor_connection"
        const val KEY_CONNECTION_PORT = "last_connection_port"
        private const val IDENTITY = "nomad-cursor"
        private const val NOTIFICATION_PERMISSION_REQUEST = 20
        private const val CURSOR_NOTIFICATION_PERMISSION = 21
        private const val RECONNECT_DELAY_MS = 2_500L
        private const val MAX_RECONNECT_DELAY_MS = 30_000L
    }
}
