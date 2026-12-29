package com.denartes.nomad.cursor

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import java.util.UUID

internal object PlatformDiagnostics {
    private const val PREFERENCES = "platform_diagnostics"
    private const val KEY_RUN_ID = "probe_run_id"
    private const val KEY_PID = "probe_pid"
    private const val PROBE_DURATION_SECONDS = 120
    private val runIdPattern = Regex("[0-9a-f]{32}")

    fun appSnapshot(context: Context): String {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        val networks = connectivity.allNetworks.mapNotNull(connectivity::getNetworkCapabilities)
        val wifiConnected = networks.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
        val cellularConnected = networks.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) }
        val internetValidated = networks.any {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        val wirelessDebugging = runCatching {
            Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) != 0
        }.getOrDefault(false)
        return buildString {
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Build: ${Build.FINGERPRINT}")
            appendLine("Wi-Fi radio enabled: ${runCatching { wifi.isWifiEnabled }.getOrDefault(false)}")
            appendLine("Connected Wi-Fi transport: $wifiConnected")
            appendLine("Connected cellular transport: $cellularConnected")
            appendLine("Any validated Internet connection: $internetValidated")
            appendLine("Wireless debugging setting enabled: $wirelessDebugging")
            appendLine(
                "WRITE_SECURE_SETTINGS granted: ${
                    context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                }"
            )
        }
    }

    fun shellSnapshotCommand(): String =
        "id; printf '\\nSELinux: '; getenforce 2>&1; " +
            "printf '\\nUHID node: '; ls -lZ /dev/uhid 2>&1; " +
            "printf '\\nUHID readable: '; if [ -r /dev/uhid ]; then echo yes; else echo no; fi; " +
            "printf 'UHID writable: '; if [ -w /dev/uhid ]; then echo yes; else echo no; fi; " +
            "printf '\\nuinput node: '; ls -lZ /dev/uinput 2>&1; " +
            "printf '\\nuinput readable: '; if [ -r /dev/uinput ]; then echo yes; else echo no; fi; " +
            "printf 'uinput writable: '; if [ -w /dev/uinput ]; then echo yes; else echo no; fi; " +
            "printf '\\nnohup: '; command -v nohup 2>&1; printf 'setsid: '; command -v setsid 2>&1"

    fun startProbe(context: Context, connection: AdbPrivilegedConnection): String {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        check(preferences.getString(KEY_RUN_ID, null) == null) {
            "A persistence probe is already pending. Verify or stop it first."
        }
        val runId = UUID.randomUUID().toString().replace("-", "")
        val reportPath = "/data/local/tmp/nomad_cursor_diag_$runId.report"
        val command = buildProbeCommand(
            context.applicationInfo.sourceDir,
            runId,
            reportPath,
            PROBE_DURATION_SECONDS
        )
        val output = connection.runShellProbe(command)
        val pid = PID_PATTERN.find(output)?.groupValues?.get(1)?.toIntOrNull()
            ?: error("The device did not return a diagnostic process ID. $output")
        check(preferences.edit().putString(KEY_RUN_ID, runId).putInt(KEY_PID, pid).commit()) {
            "Could not save diagnostic probe state. The probe will self-stop within 120 seconds."
        }
        return "Probe started (PID $pid). A temporary, stationary UHID mouse will exist for at most 120 seconds."
    }

    fun hasPendingProbe(context: Context): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(KEY_RUN_ID, null) != null

    fun verifyProbe(context: Context, connection: AdbPrivilegedConnection): String {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val runId = preferences.getString(KEY_RUN_ID, null) ?: error("No persistence probe is pending.")
        val pid = preferences.getInt(KEY_PID, -1)
        require(runIdPattern.matches(runId) && pid > 0) { "Saved diagnostic probe state is invalid." }
        val reportPath = "/data/local/tmp/nomad_cursor_diag_$runId.report"
        val command =
            "args=\$(tr '\\000' ' ' < /proc/$pid/cmdline 2>/dev/null); " +
                "case \"\$args\" in *UhidPersistenceProbeMain*'$runId'*) " +
                "if kill -0 $pid 2>/dev/null; then echo DIAG_PROCESS_ALIVE; " +
                "else echo DIAG_PROCESS_EXITED; fi ;; " +
                "*) echo DIAG_PROCESS_EXITED ;; esac; " +
                "if [ -f '$reportPath' ]; then cat '$reportPath'; else echo DIAG_REPORT_MISSING; fi; " +
                "if ! kill -0 $pid 2>/dev/null; then rm -f '$reportPath'; fi"
        val output = connection.runShellProbe(command)
        if ("DIAG_PROCESS_EXITED" in output || "status=STOPPED" in output || "status=ERROR" in output
        ) {
            preferences.edit().remove(KEY_RUN_ID).remove(KEY_PID).apply()
        }
        return output
    }

    fun stopProbe(context: Context, connection: AdbPrivilegedConnection): String {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val runId = preferences.getString(KEY_RUN_ID, null) ?: error("No persistence probe is pending.")
        val pid = preferences.getInt(KEY_PID, -1)
        require(runIdPattern.matches(runId) && pid > 0) { "Saved diagnostic probe state is invalid." }
        val reportPath = "/data/local/tmp/nomad_cursor_diag_$runId.report"
        val command =
            "args=\$(tr '\\000' ' ' < /proc/$pid/cmdline 2>/dev/null); " +
                "case \"\$args\" in *UhidPersistenceProbeMain*'$runId'*) " +
                "kill -TERM $pid 2>/dev/null && echo DIAG_STOP_REQUESTED ;; " +
                "*) echo DIAG_PROCESS_NOT_MATCHED ;; esac; rm -f '$reportPath'"
        val output = connection.runShellProbe(command)
        preferences.edit().remove(KEY_RUN_ID).remove(KEY_PID).apply()
        return output
    }

    internal fun buildProbeCommand(
        apkPath: String,
        runId: String,
        reportPath: String,
        durationSeconds: Int
    ): String {
        require(runIdPattern.matches(runId)) { "Invalid diagnostic run ID." }
        require(reportPath == "/data/local/tmp/nomad_cursor_diag_$runId.report") {
            "Invalid diagnostic report path."
        }
        require(durationSeconds in 30..180) { "Diagnostic duration must be between 30 and 180 seconds." }
        val quotedApk = "'" + apkPath.replace("'", "'\\''") + "'"
        return "umask 077; CLASSPATH=$quotedApk nohup app_process /system/bin " +
            "com.denartes.nomad.cursor.UhidPersistenceProbeMain $runId '$reportPath' $durationSeconds " +
            "</dev/null >/dev/null 2>&1 & echo DIAG_PID:\$!"
    }

    private val PID_PATTERN = Regex("DIAG_PID:(\\d+)")
}
