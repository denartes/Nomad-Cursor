package com.denartes.nomad.cursor

import android.content.Context
import com.trinadhthatakula.wadb.Wadb
import com.trinadhthatakula.wadb.WadbSession
import com.trinadhthatakula.wadb.WadbTerminal
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

class UhidBridge(context: Context, private val onDiagnostic: (String) -> Unit) : AutoCloseable {
    private val appContext = context.applicationContext
    private val connectionExecutor = Executors.newSingleThreadExecutor()
    private val commandExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var terminal: WadbTerminal? = null
    @Volatile private var session: WadbSession? = null
    private val starting = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val movementQueued = AtomicBoolean(false)
    private val pendingX = AtomicInteger()
    private val pendingY = AtomicInteger()
    @Volatile var ready = false
        private set
    private var lastX = 540
    private var lastY = 1170

    fun start(port: Int) {
        if (!starting.compareAndSet(false, true)) return
        if (closed.get()) return
        connectionExecutor.execute {
            try {
                val connected = Wadb.connect(port, identityName = IDENTITY)
                session = connected
                val shellUid = connected.shell("id -u").stdout.trim()
                check(shellUid == "2000") { "Expected paired Android shell UID 2000, got $shellUid." }
                val opened = connected.openTerminal()
                if (closed.get()) {
                    opened.close()
                    connected.close()
                    session = null
                    starting.set(false)
                    return@execute
                }
                terminal = opened
                appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_ACTIVE_UNTIL, System.currentTimeMillis() + 120_000L).apply()
                val apkPath = appContext.applicationInfo.sourceDir
                val quotedPath = "'" + apkPath.replace("'", "'\\''") + "'"
                opened.sendLine(
                    "CLASSPATH=$quotedPath app_process /system/bin " +
                        "com.denartes.nomad.cursor.UhidShellMain 2>&1; " +
                        "status=\$?; echo UHID_PROCESS_EXIT:\$status"
                )
                onDiagnostic("Started experimental primary-display UHID service; awaiting readiness.")
                Thread({
                    runCatching {
                        opened.output.bufferedReader().useLines { lines ->
                            lines.forEach { line ->
                                onDiagnostic("UHID shell: ${line.take(1000)}")
                                when {
                                    line.contains("UHID_READY") -> {
                                        ready = true
                                        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                                            .putLong(KEY_ACTIVE_UNTIL, System.currentTimeMillis() + 120_000L).apply()
                                    }
                                    line.contains("UHID_STOPPED") || line.contains("UHID_ERROR") -> {
                                        ready = false
                                        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                                            .putLong(KEY_ACTIVE_UNTIL, 0).apply()
                                    }
                                    line.contains("UHID_PROCESS_EXIT") -> {
                                        ready = false
                                        runCatching { opened.close() }
                                        runCatching { connected.close() }
                                    }
                                }
                            }
                        }
                    }.onFailure { onDiagnostic("UHID terminal reader failed: ${DiagnosticLog.throwable(it)}") }
                    ready = false
                    starting.set(false)
                    if (terminal === opened) terminal = null
                    if (session === connected) session = null
                    runCatching { opened.close() }
                    runCatching { connected.close() }
                    appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putLong(KEY_ACTIVE_UNTIL, 0).apply()
                }, "nomad-cursor-uhid-output").apply { isDaemon = true; start() }
            } catch (failure: Throwable) {
                ready = false
                starting.set(false)
                val opened = terminal
                terminal = null
                runCatching { opened?.close() }
                val connected = session
                session = null
                runCatching { connected?.close() }
                appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_ACTIVE_UNTIL, 0).apply()
                onDiagnostic("Could not start UHID service: ${DiagnosticLog.throwable(failure)}")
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
        runCatching { commandExecutor.submit { terminal?.sendLine("STOP") }.get(250, TimeUnit.MILLISECONDS) }
        runCatching { terminal?.close() }
        runCatching { session?.close() }
        terminal = null
        session = null
        ready = false
        starting.set(false)
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_ACTIVE_UNTIL, 0).apply()
        connectionExecutor.shutdownNow()
        commandExecutor.shutdownNow()
    }

    companion object {
        const val PREFS = "uhid_experiment"
        const val KEY_ACTIVE_UNTIL = "active_until"
        private const val IDENTITY = "nomad-cursor"
    }
}
