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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.EditText
import android.widget.Toast
import java.util.concurrent.Executors

class DeveloperDiagnosticsActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var connection: AdbPrivilegedConnection
    private var discoveryStarted = false
    private lateinit var status: TextView
    private lateinit var diagnostics: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            setBackgroundColor(getColor(R.color.nomad_background))
        }
        content.addView(TextView(this).apply {
            text = "Developer diagnostics"
            textSize = 24f
            setTextColor(getColor(R.color.nomad_text))
        })
        content.addView(TextView(this).apply {
            text = "Runtime reports and input-capture failures appear below. Main screen starts a 30-second system-wide cursor test."
            textSize = 14f
            setTextColor(getColor(R.color.nomad_secondary_text))
        })
        status = TextView(this).apply {
            textSize = 17f
            text = "Wireless debugging: discovering…"
            setTextColor(getColor(R.color.nomad_text))
        }
        connection = AdbPrivilegedConnection(this) { message ->
            runOnUiThread {
                when (message) {
                    "CONNECTION_ENDPOINT" -> status.text =
                        "Wireless debugging connection endpoint ${connection.connectionPort ?: "unavailable"}."
                    "CONNECTION_ENDPOINT_LOST" -> status.text = "Wireless debugging connection endpoint unavailable."
                    "PAIRING_ENDPOINT" -> status.text =
                        "Wireless debugging pairing endpoint ${connection.pairingPort ?: "unavailable"}."
                    else -> status.text = message
                }
            }
        }
        diagnostics = TextView(this).apply { textSize = 12f }
        content.addView(status)
        button(content, "Connect and probe capabilities") { probe() }
        button(content, "Re-pair Wireless debugging") {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_FORCE_PAIRING, true)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
        button(content, "Configure Wireless debugging port fallbacks") { editPortFallbacks() }
        button(content, "Open trackpad gesture test") { startActivity(Intent(this, TrackpadActivity::class.java)) }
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
        button(content, "Clear diagnostics") {
            DiagnosticLog.clear(this)
            refreshDiagnostics()
            status.text = "Diagnostics cleared."
        }
        button(content, "Refresh diagnostics") { refreshDiagnostics() }
        content.addView(TextView(this).apply {
            text = """
                Trackpad test attempts native UHID mouse output on display 0 through the paired ADB shell.
                Accessibility motion events (API 34+) are observe-only here: Android gives onMotionEvent no consume result. Do not treat this mode as system-wide interception.
                The explicitly started overlay prototype consumes touch events and covers the screen. Mouse pass-through is unverified; use it only for the 10-second test. The Quick Settings tile stops it.
                The main-screen timed test uses InputManagerGlobal.monitorGestureInput on display 0 and InputMonitor.pilferPointers for touchscreen-source events; mouse-source events are left alone. InputManagerService checks MONITOR_INPUT for monitor creation and pointer pilfering. Samsung permission denials are logged with the thrown exception.
                The cursor test is opt-in and limited to 30 seconds. Enable this accessibility service first; holding Volume Up and Volume Down together for one second requests an independent ADB shell-process stop. If that path is unavailable, the shell-side timeout destroys the UHID device and closes its input monitor.
            """.trimIndent()
            textSize = 14f
        })
        content.addView(diagnostics, ViewGroup.LayoutParams.MATCH_PARENT, 500)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.nomad_background))
            addView(content)
        }
        UiInsets.apply(this, scroll, (24 * resources.displayMetrics.density).toInt(), (24 * resources.displayMetrics.density).toInt())
        setContentView(scroll)
        refreshDiagnostics()
    }

    override fun onResume() {
        super.onResume()
        if (!discoveryStarted) {
            discoveryStarted = true
            connection.startDiscovery()
        }
        refreshDiagnostics()
    }

    override fun onDestroy() {
        connection.close()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun button(parent: LinearLayout, label: String, action: () -> Unit) {
        parent.addView(Button(this).apply { text = label; setOnClickListener { action() } })
    }

    private fun probe() {
        if (connection.connectionPort == null) {
            status.text = "No Wireless debugging connection endpoint. Turn Wireless debugging on and refresh."
            return
        }
        status.text = "Connecting and running local capability probes…"
        connection.connectAsync { connected ->
            connected.onFailure {
                runOnUiThread {
                    status.text = "Wireless debugging connection failed: ${FailureDetails.describe("ADB probe", it)}"
                }
            }.onSuccess {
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
                            val manager = Class.forName("android.hardware.input.InputManagerGlobal")
                            val monitor = manager.getMethod(
                                "monitorGestureInput",
                                String::class.java,
                                Int::class.javaPrimitiveType
                            )
                            val inputMonitor = Class.forName("android.view.InputMonitor")
                            val pilfer = inputMonitor.getMethod("pilferPointers")
                            val receiver = Class.forName("android.view.InputEventReceiver")
                                .getConstructor(Class.forName("android.view.InputChannel"), android.os.Looper::class.java)
                            appendLine("Runtime capture API: ${monitor.toGenericString()}")
                            appendLine("Runtime pilfer API: ${pilfer.toGenericString()}")
                            appendLine("Runtime receiver constructor: ${receiver.toGenericString()}")
                        }.onFailure { appendLine("Runtime system input capture API probe failed: ${DiagnosticLog.throwable(it)}") }
                        runCatching {
                            val display = (getSystemService(DISPLAY_SERVICE) as DisplayManager)
                                .getDisplay(android.view.Display.DEFAULT_DISPLAY)
                            appendLine("Primary display=${display?.displayId} size=${display?.mode?.physicalWidth}x${display?.mode?.physicalHeight}")
                        }.onFailure { appendLine("Primary display probe failed: ${DiagnosticLog.throwable(it)}") }
                        appendLine("Enabled Nomad accessibility service=${isAccessibilityEnabled()}")
                        appendLine("WADB supported=${connection.isSupported}")
                        runCatching {
                            appendLine(
                                connection.runShellProbe(
                                    "id; id -u; getprop ro.build.version.release; getprop ro.build.version.sdk; " +
                                        "getprop ro.build.fingerprint; ls -l /dev/uhid 2>&1; " +
                                        "test -r /dev/uhid && echo UHID_READABLE || echo UHID_NOT_READABLE; " +
                                        "test -w /dev/uhid && echo UHID_WRITABLE || echo UHID_NOT_WRITABLE; " +
                                        "cmd input help 2>&1; cmd package check-permission android.permission.MONITOR_INPUT com.android.shell 2>&1; " +
                                        "cmd package check-permission android.permission.INJECT_EVENTS com.android.shell 2>&1; " +
                                        "dumpsys input | grep -i -A4 -B2 'Nomad Cursor' 2>&1; service list | grep -i input"
                                )
                            )
                        }.onFailure { appendLine("ADB connection/probe exception:\n${DiagnosticLog.throwable(it)}") }
                    }
                    DiagnosticLog.add(this, "Capability probe completed:\n$report")
                    runOnUiThread {
                        status.text = "Probe complete. Review or copy diagnostics."
                        refreshDiagnostics()
                    }
                }
            }
        }
    }

    private fun editPortFallbacks() {
        val prefs = getSharedPreferences(AdbPrivilegedConnection.PORT_PREFERENCES, MODE_PRIVATE)
        val inputs = listOf(
            EditText(this).apply {
                hint = "Manual pairing port (blank for automatic)"
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(prefs.getInt(AdbPrivilegedConnection.MANUAL_PAIRING_PORT, 0).takeIf { it > 0 }?.toString().orEmpty())
            },
            EditText(this).apply {
                hint = "Manual connection port (blank for automatic)"
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(prefs.getInt(AdbPrivilegedConnection.MANUAL_CONNECTION_PORT, 0).takeIf { it > 0 }?.toString().orEmpty())
            }
        )
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 0)
            inputs.forEach(::addView)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Wireless debugging port fallbacks")
            .setMessage("Blank uses mDNS discovery. Manual pairing ports are recorded for parity with Nomad DEX but interactive pairing requires an advertised pairing service.")
            .setView(container)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val parsed = inputs.map {
                    val value = it.text.toString().trim()
                    if (value.isEmpty()) 0 else value.toIntOrNull()?.takeIf { port -> port in 1..65535 } ?: -1
                }
                if (parsed.any { it < 0 }) {
                    Toast.makeText(this, "Ports must be 1–65535 or blank.", Toast.LENGTH_LONG).show()
                } else {
                    prefs.edit()
                        .putInt(AdbPrivilegedConnection.MANUAL_PAIRING_PORT, parsed[0])
                        .putInt(AdbPrivilegedConnection.MANUAL_CONNECTION_PORT, parsed[1])
                        .apply()
                    connection.refreshManualPorts()
                    connection.startDiscovery()
                    status.text = "Port fallbacks saved. Refreshing mDNS discovery."
                }
            }
            .show()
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

}
