package com.denartes.nomad.cursor

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.InputDevice
import android.hardware.display.DisplayManager
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.trinadhthatakula.wadb.Wadb
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private var pairingPort: Int? = null
    private var connectionPort: Int? = null
    private var autoProbedPort: Int? = null
    private var pairingWatch: java.io.Closeable? = null
    private var connectionWatch: java.io.Closeable? = null
    private lateinit var status: TextView
    private lateinit var diagnostics: TextView
    private lateinit var codeField: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }
        status = TextView(this).apply { textSize = 17f; text = "Wireless debugging: discovering…" }
        diagnostics = TextView(this).apply { textSize = 12f }
        codeField = EditText(this).apply {
            hint = "6-digit pairing code"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
        }
        val settings = getSharedPreferences(PointerSettings.PREFS, MODE_PRIVATE)
        val pointerLabel = TextView(this)
        content.addView(pointerLabel.apply { text = "Cursor sensitivity" })
        content.addView(SeekBar(this).apply {
            max = 275
            progress = ((settings.getFloat(PointerSettings.POINTER_SENSITIVITY, 1f) - 0.25f) * 100).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(sensitivityListener(settings, PointerSettings.POINTER_SENSITIVITY, pointerLabel))
        })
        pointerLabel.text = "Cursor sensitivity: %.2f".format(settings.getFloat(PointerSettings.POINTER_SENSITIVITY, 1f))
        val scrollLabel = TextView(this)
        content.addView(scrollLabel.apply { text = "Scroll sensitivity" })
        content.addView(SeekBar(this).apply {
            max = 275
            progress = ((settings.getFloat(PointerSettings.SCROLL_SENSITIVITY, 1f) - 0.25f) * 100).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(sensitivityListener(settings, PointerSettings.SCROLL_SENSITIVITY, scrollLabel))
        })
        scrollLabel.text = "Scroll sensitivity: %.2f".format(settings.getFloat(PointerSettings.SCROLL_SENSITIVITY, 1f))
        content.addView(TextView(this).apply {
            text = "Nomad Cursor · 0.1.0\nExperimental · intended target: Galaxy S25 / Android 15."
            textSize = 20f
        })
        content.addView(status)
        content.addView(codeField)
        button(content, "Pair with Wireless debugging code") { pair() }
        button(content, "Connect and probe capabilities") { probe() }
        button(content, "Open trackpad gesture test") { startActivity(Intent(this, TrackpadActivity::class.java)) }
        content.addView(TextView(this).apply {
            text = "Quick Settings: use the tile editor to add “Nomad Cursor” as an emergency stop. Version 0.1.0 · Apache-2.0."
            textSize = 14f
        })
        button(content, "Enable timed motion observation (30 s)") {
            MotionObservationService.start(this, 30)
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        button(content, "Stop observation") { MotionObservationService.stop(this) }
        button(content, "Grant overlay test permission") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
        button(content, "Start destructive overlay capture (10 s)") {
            if (Settings.canDrawOverlays(this)) {
                startService(Intent(this, OverlayCaptureService::class.java).putExtra(OverlayCaptureService.EXTRA_SECONDS, 10))
            } else {
                status.text = "Grant overlay permission first. This prototype visibly covers and consumes all touches."
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            }
        }
        button(content, "Stop overlay capture") { stopService(Intent(this, OverlayCaptureService::class.java)) }
        button(content, "Open accessibility settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        button(content, "Copy diagnostics") {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Nomad Cursor diagnostics", diagnostics.text))
            status.text = "Diagnostics copied."
        }
        button(content, "Refresh diagnostics") { refreshDiagnostics() }
        content.addView(TextView(this).apply {
            text = """
                Trackpad test attempts native UHID mouse output on display 0 through the paired ADB shell. Cursor routing and event delivery are unverified until device testing.
                Accessibility motion events (API 34+) are observe-only here: Android gives onMotionEvent no consume result. Do not treat this mode as system-wide interception.
                The explicitly started overlay prototype consumes touch events and covers the screen. Mouse pass-through is unverified; use it only for the 10-second test. The Quick Settings tile stops it.
                The 30-second watchdog disables requested motion sources. Add the Nomad Cursor tile in Quick Settings; it stops experiments and attempts to kill the remote UHID shell.
                Experimental input interception remains disabled by default.
            """.trimIndent()
            textSize = 14f
        })
        content.addView(diagnostics, ViewGroup.LayoutParams.MATCH_PARENT, 500)
        setContentView(ScrollView(this).apply { addView(content) })
        refreshDiagnostics()
    }

    override fun onResume() {
        super.onResume()
        startDiscovery()
        refreshDiagnostics()
    }

    override fun onDestroy() {
        runCatching { pairingWatch?.close() }
        runCatching { connectionWatch?.close() }
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun button(parent: LinearLayout, label: String, action: () -> Unit) {
        parent.addView(Button(this).apply { text = label; setOnClickListener { action() } })
    }

    private fun sensitivityListener(
        settings: android.content.SharedPreferences,
        key: String,
        label: TextView
    ) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
            val value = 0.25f + progress / 100f
            label.text = "${if (key == PointerSettings.POINTER_SENSITIVITY) "Cursor" else "Scroll"} sensitivity: %.2f".format(value)
            if (fromUser) settings.edit().putFloat(key, value).apply()
        }
        override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
    }

    private fun startDiscovery() {
        if (!Wadb.isSupported()) {
            status.text = "Wireless ADB pairing requires Android 12 or later."
            return
        }
        runCatching { pairingWatch?.close() }
        runCatching { connectionWatch?.close() }
        pairingPort = null
        connectionPort = null
        runCatching {
            pairingWatch = Wadb.discoverPairingPort(this, { port ->
                pairingPort = port
                runOnUiThread { status.text = "Pairing endpoint ${port ?: "unavailable"}." }
            }, { error ->
                DiagnosticLog.add(this, "Pairing mDNS discovery failed: ${DiagnosticLog.throwable(error)}")
            })
            connectionWatch = Wadb.discoverConnectionPort(this, { port ->
                connectionPort = port
                if (port != null) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(KEY_CONNECTION_PORT, port).apply()
                    if (Wadb.hasIdentity(IDENTITY) && autoProbedPort != port) {
                        autoProbedPort = port
                        runOnUiThread { probe() }
                    }
                } else {
                    autoProbedPort = null
                }
                runOnUiThread { status.text = "Wireless debugging connection endpoint ${port ?: "unavailable"}." }
            }, { error ->
                DiagnosticLog.add(this, "Connection mDNS discovery failed: ${DiagnosticLog.throwable(error)}")
            })
            DiagnosticLog.add(this, "Started local WADB pairing and connection mDNS discovery.")
        }.onFailure {
            DiagnosticLog.add(this, "Could not start WADB discovery: ${DiagnosticLog.throwable(it)}")
            status.text = "Discovery failed: ${it.message}"
        }
    }

    private fun pair() {
        val port = pairingPort
        val code = codeField.text.toString().trim()
        if (port == null || !code.matches(Regex("\\d{6}"))) {
            status.text = "Keep Android's pairing dialog open and enter its six-digit code."
            return
        }
        status.text = "Pairing locally…"
        worker.execute {
            runCatching {
                Wadb.pair(port = port, pairingCode = code, identityName = IDENTITY, displayName = "Nomad Cursor")
            }.onSuccess {
                DiagnosticLog.add(this, "Wireless debugging pairing succeeded; pairing credentials are not logged.")
                runOnUiThread {
                    status.text = "Paired. Connecting to the available endpoint."
                    connectionPort?.let { autoProbedPort = it; probe() }
                }
            }.onFailure {
                val safeError = DiagnosticLog.throwable(it).replace(code, "[redacted]")
                DiagnosticLog.add(this, "Wireless debugging pairing failed: $safeError")
                runOnUiThread { status.text = "Pairing failed: ${it.message.orEmpty().replace(code, "[redacted]")}" }
            }
        }
    }

    private fun probe() {
        val port = connectionPort
        if (port == null) {
            status.text = "No Wireless debugging connection endpoint. Turn Wireless debugging on and refresh."
            return
        }
        status.text = "Connecting and running local capability probes…"
        worker.execute {
            val report = buildString {
                appendLine("Android API ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
                appendLine("Manufacturer=${Build.MANUFACTURER}; model=${Build.MODEL}; fingerprint=${Build.FINGERPRINT}")
                appendLine("Accessibility setMotionEventSources available=${Build.VERSION.SDK_INT >= 34}")
                appendLine("Touch source=0x${InputDevice.SOURCE_TOUCHSCREEN.toString(16)} mouse source=0x${InputDevice.SOURCE_MOUSE.toString(16)}")
                runCatching {
                    val infoClass = AccessibilityServiceInfo::class.java
                    val motionSetter = infoClass.getMethod("setMotionEventSources", Int::class.javaPrimitiveType)
                    val serviceCallback = android.accessibilityservice.AccessibilityService::class.java
                        .getMethod("onMotionEvent", android.view.MotionEvent::class.java)
                    appendLine("Runtime accessibility APIs: ${motionSetter.name}, ${serviceCallback.name}")
                }.onFailure { appendLine("Runtime accessibility API probe failed: ${DiagnosticLog.throwable(it)}") }
                runCatching {
                    val managerClass = Class.forName("android.hardware.input.InputManager")
                    val monitor = managerClass.methods.firstOrNull { it.name == "monitorGestureInput" }
                    appendLine("Runtime hidden monitorGestureInput reflection=${monitor?.toGenericString() ?: "not exposed"}")
                }.onFailure { appendLine("Hidden InputManager API reflection failed: ${DiagnosticLog.throwable(it)}") }
                runCatching {
                    val display = (getSystemService(DISPLAY_SERVICE) as DisplayManager)
                        .getDisplay(android.view.Display.DEFAULT_DISPLAY)
                    appendLine("Primary display=${display?.displayId} size=${display?.mode?.physicalWidth}x${display?.mode?.physicalHeight}")
                }.onFailure { appendLine("Primary display probe failed: ${DiagnosticLog.throwable(it)}") }
                appendLine("Enabled Nomad accessibility service=${isAccessibilityEnabled()}")
                appendLine("WADB supported=${Wadb.isSupported()}")
                runCatching {
                    Wadb.connect(port, identityName = IDENTITY).use { session ->
                        val result = session.shell(
                            "id; id -u; getprop ro.build.version.release; getprop ro.build.version.sdk; " +
                                "getprop ro.build.fingerprint; ls -l /dev/uhid 2>&1; " +
                                "test -r /dev/uhid && echo UHID_READABLE || echo UHID_NOT_READABLE; " +
                                "test -w /dev/uhid && echo UHID_WRITABLE || echo UHID_NOT_WRITABLE; " +
                                                    "cmd input help 2>&1; cmd package check-permission android.permission.MONITOR_INPUT com.android.shell 2>&1; " +
                                                    "cmd package check-permission android.permission.INJECT_EVENTS com.android.shell 2>&1; " +
                                                    "dumpsys input | grep -i -A4 -B2 'Nomad Cursor' 2>&1; service list | grep -i input"
                        )
                        appendLine("ADB shell exit=${result.exitCode}")
                        appendLine("ADB shell stdout:\n${result.stdout}")
                        appendLine("ADB shell stderr:\n${result.stderr}")
                    }
                }.onFailure { appendLine("ADB connection/probe exception:\n${DiagnosticLog.throwable(it)}") }
            }
            DiagnosticLog.add(this, "Capability probe completed:\n$report")
            runOnUiThread { status.text = "Probe complete. Review or copy diagnostics."; refreshDiagnostics() }
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val manager = getSystemService(ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        val expected = "$packageName/${MotionObservationService::class.java.name}"
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.id == expected }
    }

    private fun refreshDiagnostics() {
        diagnostics.text = DiagnosticLog.get(this)
    }

    companion object {
        const val PREFS = "cursor_connection"
        const val KEY_CONNECTION_PORT = "last_connection_port"
        private const val IDENTITY = "nomad-cursor"
    }
}
