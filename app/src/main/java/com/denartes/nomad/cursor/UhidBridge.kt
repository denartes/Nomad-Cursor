package com.denartes.nomad.cursor

import android.content.Context
import android.hardware.display.DisplayManager
import com.trinadhthatakula.wadb.Wadb
import com.trinadhthatakula.wadb.WadbSession
import com.trinadhthatakula.wadb.WadbTerminal
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class UhidBridge(
    context: Context,
    private val onDiagnostic: (String) -> Unit,
    private val onCaptureState: (Boolean, String?) -> Unit = { _, _ -> }
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val connectionExecutor = Executors.newSingleThreadExecutor()
    private val commandExecutor = Executors.newSingleThreadExecutor()
    private val lifecycleLock = Any()
    private val launchCaptureLock = ReentrantLock()
    @Volatile private var terminal: WadbTerminal? = null
    @Volatile private var session: WadbSession? = null
    private val starting = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val movementQueued = AtomicBoolean(false)
    private val pendingX = AtomicInteger()
    private val pendingY = AtomicInteger()
    @Volatile var ready = false
        private set
    @Volatile var captureReady = false
        private set
    @Volatile private var captureSeconds: Int? = null
    private var lastX = 540
    private var lastY = 1170

    fun start(port: Int, captureSeconds: Int? = null) {
        if (!starting.compareAndSet(false, true)) return
        if (closed.get()) return
        this.captureSeconds = captureSeconds?.coerceIn(5, 30)
        connectionExecutor.execute {
            var connectedSession: WadbSession? = null
            var openedTerminal: WadbTerminal? = null
            var readerStarted = false
            try {
                val identityFingerprint = AdbPrivilegedConnection.requireUsableIdentity(appContext)
                val connected = Wadb.connect(port, identityName = AdbPrivilegedConnection.IDENTITY)
                connectedSession = connected
                synchronized(lifecycleLock) {
                    if (closed.get()) {
                        connected.close()
                        starting.set(false)
                        return@execute
                    }
                    session = connected
                }
                check(identityFingerprint == AdbPrivilegedConnection.requireUsableIdentity(appContext)) {
                    "The local ADB identity changed during connection."
                }
                val shellUid = connected.shell("id -u").stdout.trim()
                check(shellUid == "2000") { "Expected paired Android shell UID 2000, got $shellUid." }
                val opened = connected.openTerminal()
                openedTerminal = opened
                synchronized(lifecycleLock) {
                    if (closed.get()) {
                        opened.close()
                        connected.close()
                        session = null
                        starting.set(false)
                        return@execute
                    }
                    terminal = opened
                }
                appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_ACTIVE_UNTIL, System.currentTimeMillis() + 120_000L).apply()
                Thread({
                    var endDetail = "ADB terminal ended before the privileged process exit status was received."
                    var processExitSeen = false
                    runCatching {
                        opened.output.bufferedReader().useLines { lines ->
                            lines.forEach { line ->
                                val outputLine = line.trimEnd('\r')
                                onDiagnostic("UHID shell: ${outputLine.take(1000)}")
                                when (UhidShellOutput.classify(outputLine)) {
                                    UhidShellEvent.READY -> {
                                        ready = true
                                        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                                            .putLong(KEY_ACTIVE_UNTIL, System.currentTimeMillis() + 120_000L).apply()
                                        this.captureSeconds?.let { seconds ->
                                            runCatching {
                                                commandExecutor.execute capture@{
                                                    runCatching {
                                                        if (closed.get() || terminal !== opened) return@capture
                                                        val display = (appContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
                                                            .getDisplay(android.view.Display.DEFAULT_DISPLAY)
                                                            ?: error("Primary display is unavailable.")
                                                        val displaySize = android.graphics.Point()
                                                        display.getRealSize(displaySize)
                                                        val pointer = appContext.getSharedPreferences(
                                                            PointerSettings.PREFERENCES,
                                                            Context.MODE_PRIVATE
                                                        )
                                                        val pointerSensitivity = pointer.getFloat(PointerSettings.POINTER_SENSITIVITY, 1f)
                                                        val scrollSensitivity = pointer.getFloat(PointerSettings.SCROLL_SENSITIVITY, 1f)
                                                        launchCaptureLock.withLock {
                                                            if (closed.get() || terminal !== opened) return@capture
                                                            opened.sendLine(
                                                                "CAPTURE $seconds ${displaySize.x} ${displaySize.y} " +
                                                                    "$pointerSensitivity $scrollSensitivity"
                                                            )
                                                        }
                                                    }.onFailure {
                                                        if (!closed.get() && session === connected) {
                                                            onDiagnostic("Could not request system touch capture: ${DiagnosticLog.throwable(it)}")
                                                            onCaptureState(false, it.message)
                                                        }
                                                    }
                                                }
                                            }.onFailure {
                                                if (!closed.get()) {
                                                    onDiagnostic("Could not schedule system touch capture: ${DiagnosticLog.throwable(it)}")
                                                    onCaptureState(false, it.message)
                                                }
                                            }
                                        }
                                    }
                                    UhidShellEvent.CAPTURE_READY -> {
                                        captureReady = true
                                        onCaptureState(true, null)
                                    }
                                    UhidShellEvent.CAPTURE_ERROR -> {
                                        captureReady = false
                                        onCaptureState(false, "Input capture failed: ${outputLine.substringAfter("CAPTURE_ERROR|").take(1000)}")
                                    }
                                    UhidShellEvent.CAPTURE_EXPIRED -> {
                                        captureReady = false
                                        onCaptureState(false, "Timed input capture expired.")
                                    }
                                    UhidShellEvent.ERROR -> {
                                        ready = false
                                        captureReady = false
                                        onCaptureState(false, "UHID initialization or processing failed: ${outputLine.substringAfter("UHID_ERROR|").take(1000)}")
                                        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                                            .putLong(KEY_ACTIVE_UNTIL, 0).apply()
                                    }
                                    UhidShellEvent.STOPPED -> {
                                        ready = false
                                        captureReady = false
                                    }
                                    UhidShellEvent.PROCESS_EXIT -> {
                                        val status = outputLine.substringAfter(':').trim().toIntOrNull()
                                        endDetail = "Privileged UHID process exited; status=${status ?: "unparseable"}."
                                        processExitSeen = true
                                        throw IllegalStateException(endDetail)
                                    }
                                    UhidShellEvent.OTHER -> Unit
                                }
                            }
                        }
                    }.onFailure {
                        if (!closed.get() && !processExitSeen) {
                            endDetail = "ADB terminal transport/read failure before process exit status: ${it.javaClass.simpleName}: ${it.message ?: "no detail"}."
                            onDiagnostic("$endDetail ${DiagnosticLog.throwable(it)}")
                        }
                    }
                    ready = false
                    captureReady = false
                    if (!closed.get()) {
                        onDiagnostic(endDetail)
                        if (this.captureSeconds != null) onCaptureState(false, endDetail)
                    }
                    synchronized(lifecycleLock) {
                        if (terminal === opened) {
                            terminal = null
                            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                                .putLong(KEY_ACTIVE_UNTIL, 0).apply()
                        }
                        if (session === connected) session = null
                    }
                    runCatching { opened.close() }
                    runCatching { connected.close() }
                    starting.set(false)
                }, "nomad-cursor-uhid-output").apply { isDaemon = true; start() }
                readerStarted = true
                val apkPath = appContext.applicationInfo.sourceDir
                val quotedPath = "'" + apkPath.replace("'", "'\\''") + "'"
                launchCaptureLock.withLock {
                    if (closed.get() || terminal !== opened) return@execute
                    opened.sendLine(
                        "CLASSPATH=$quotedPath app_process /system/bin " +
                            "com.denartes.nomad.cursor.UhidShellMain 2>&1; " +
                            "status=\$?; echo UHID_PROCESS_EXIT:\$status"
                    )
                }
                onDiagnostic("Sent privileged UHID launch command; awaiting process readiness.")
            } catch (failure: Throwable) {
                if (!closed.get() && (!readerStarted || session === connectedSession)) {
                    if (this.captureSeconds != null) onCaptureState(false, DiagnosticLog.throwable(failure))
                    onDiagnostic("Could not start UHID service: ${DiagnosticLog.throwable(failure)}")
                }
                if (!readerStarted) {
                    ready = false
                    captureReady = false
                    synchronized(lifecycleLock) {
                        if (terminal === openedTerminal) terminal = null
                        if (session === connectedSession) session = null
                    }
                    appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putLong(KEY_ACTIVE_UNTIL, 0).apply()
                }
                runCatching { openedTerminal?.close() }
                runCatching { connectedSession?.close() }
                if (!readerStarted) starting.set(false)
            }
        }
    }

    fun perform(action: PointerAction) {
        if (!ready) return
        val command = when (action.type) {
            PointerAction.Type.HOVER, PointerAction.Type.MOVE -> {
                val dx = action.x - lastX
                val dy = action.y - lastY
                lastX = action.x
                lastY = action.y
                if (dx == 0 && dy == 0) return
                pendingX.addAndGet(dx)
                pendingY.addAndGet(dy)
                scheduleMovement()
                return
            }
            PointerAction.Type.DOWN, PointerAction.Type.UP -> {
                val button = if (action.button == MouseButton.SECONDARY) "RIGHT" else "LEFT"
                "BUTTON $button ${if (action.type == PointerAction.Type.DOWN) "DOWN" else "UP"}"
            }
            PointerAction.Type.SCROLL -> "SCROLL ${action.scroll}"
        }
        commandExecutor.execute {
            sendCommand(command)
        }
    }

    private fun scheduleMovement() {
        if (!movementQueued.compareAndSet(false, true)) return
        commandExecutor.execute {
            while (true) {
                val dx = pendingX.getAndSet(0)
                val dy = pendingY.getAndSet(0)
                if (dx != 0 || dy != 0) sendCommand("MOVE $dx $dy")
                movementQueued.set(false)
                if (pendingX.get() == 0 && pendingY.get() == 0 || !movementQueued.compareAndSet(false, true)) break
            }
        }
    }

    private fun sendCommand(command: String) {
        runCatching { terminal?.sendLine(command) }
            .onFailure { onDiagnostic("UHID report send failed: ${DiagnosticLog.throwable(it)}") }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val noLaunchOrCaptureInFlight = launchCaptureLock.tryLock()
        if (noLaunchOrCaptureInFlight) {
            launchCaptureLock.unlock()
            runCatching { commandExecutor.submit { terminal?.sendLine("STOP") }.get(250, TimeUnit.MILLISECONDS) }
        }
        val (opened, connected) = synchronized(lifecycleLock) {
            (terminal to session).also {
                terminal = null
                session = null
            }
        }
        runCatching { opened?.close() }
        runCatching { connected?.close() }
        if (!noLaunchOrCaptureInFlight) {
            onDiagnostic("Closed ADB transport during an in-flight launch or capture write; privileged watchdogs remain active.")
        }
        ready = false
        captureReady = false
        if (captureSeconds != null) onCaptureState(false, "Cursor test stopped.")
        starting.set(false)
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_ACTIVE_UNTIL, 0).apply()
        connectionExecutor.shutdownNow()
        commandExecutor.shutdownNow()
    }

    companion object {
        const val PREFS = "uhid_experiment"
        const val KEY_ACTIVE_UNTIL = "active_until"
    }
}
