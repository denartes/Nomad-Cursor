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
    private val connectionCheckRunning = AtomicBoolean(false)
    private var pairingDiscovery: Closeable? = null
    private var connectionDiscovery: Closeable? = null
    @Volatile private var pairingEndpoint: AdbEndpoint? = null
    @Volatile private var connectionPort: Int? = null
    @Volatile private var checkedPort: Int? = null
    private lateinit var connectionStatus: TextView
    private lateinit var pairingButton: Button
    private lateinit var cursorButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(createContent())
    }

    override fun onResume() {
        super.onResume()
        startDiscovery()
        updatePairingButton()
    }

    override fun onPause() {
        closeDiscovery()
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) showPairingNotification()
            else showToast("Allow notifications to enter the pairing code from Android's pairing dialog.")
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
            text = "Enable Cursor"
            textSize = 18f
            isAllCaps = false
            isEnabled = false
            setOnClickListener { showToast(getString(R.string.cursor_unavailable)) }
        }
        content.addView(cursorButton, matchWidth())
        content.addView(label(
            getString(R.string.cursor_unavailable),
            13f,
            R.color.nomad_secondary_text,
            Gravity.CENTER
        ), matchWidth())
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
        content.addView(label(
            "System-wide touch interception is not yet verified on the target firmware. Cursor mode stays off until a safe capture and independent recovery path are established.",
            12f,
            R.color.nomad_secondary_text,
            Gravity.CENTER
        ), matchWidth())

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
        if (Wadb.hasIdentity(IDENTITY)) {
            startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
            showToast("Already paired. Keep Wireless debugging enabled to reconnect automatically.")
            return
        }
        val endpoint = pairingEndpoint
        if (endpoint == null) {
            startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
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
                connectionPort = port
                if (port == null) {
                    checkedPort = null
                    runOnUiThread { setConnectionStatus("Wireless debugging is unavailable.") }
                } else if (Wadb.hasIdentity(IDENTITY) && checkedPort != port) {
                    checkedPort = port
                    verifyConnection(port)
                } else if (!Wadb.hasIdentity(IDENTITY)) {
                    runOnUiThread { setConnectionStatus("Wireless debugging found · pair once to connect.") }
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
                runOnUiThread { setConnectionStatus("Connected · Wireless debugging is ready.") }
            } catch (failure: Throwable) {
                DiagnosticLog.add(this, "Wireless debugging reconnect failed: ${DiagnosticLog.throwable(failure)}")
                runOnUiThread { setConnectionStatus("Paired, but connection failed · tap to retry.") }
            } finally {
                connectionCheckRunning.set(false)
            }
        }
    }

    private fun updatePairingButton() {
        if (!::pairingButton.isInitialized) return
        pairingButton.text = when {
            Wadb.hasIdentity(IDENTITY) -> "Wireless debugging settings"
            pairingEndpoint != null -> "Pair using Android notification"
            else -> "Set up Wireless debugging"
        }
    }

    private fun closeDiscovery() {
        runCatching { pairingDiscovery?.close() }
        runCatching { connectionDiscovery?.close() }
        pairingDiscovery = null
        connectionDiscovery = null
        checkedPort = null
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
    }
}
