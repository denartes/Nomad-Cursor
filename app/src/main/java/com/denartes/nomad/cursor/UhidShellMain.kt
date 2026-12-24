package com.denartes.nomad.cursor

// UHID report encoding is adapted and modified from Nomad DEX; see repository NOTICE.
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

/**
 * Experimental app_process entry point. The paired ADB shell runs this process so it can access
 * /dev/uhid. The process has a hard lifetime limit and destroys the UHID device on every exit.
 */
object UhidShellMain {
    private const val DEVICE_NAME = "Nomad Cursor Experimental Mouse"
    private const val MAX_RUNTIME_MS = 120_000L
    private val descriptor = byteArrayOf(
        0x05, 0x01, 0x09, 0x02, 0xa1.toByte(), 0x01, 0x09, 0x01, 0xa1.toByte(), 0x00,
        0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95.toByte(), 0x03,
        0x75, 0x01, 0x81.toByte(), 0x02, 0x95.toByte(), 0x01, 0x75, 0x05, 0x81.toByte(), 0x01,
        0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x15, 0x81.toByte(), 0x25, 0x7f, 0x75, 0x08,
        0x95.toByte(), 0x02, 0x81.toByte(), 0x06, 0x09, 0x38, 0x15, 0x81.toByte(), 0x25,
        0x7f, 0x75, 0x08, 0x95.toByte(), 0x01, 0x81.toByte(), 0x06, 0xc0.toByte(), 0xc0.toByte()
    )

    @JvmStatic
    fun main(args: Array<String>) {
        var device: RandomAccessFile? = null
        val buttons = AtomicInteger()
        val cleaned = AtomicBoolean(false)
        var watchdog: Thread? = null
        var capture: SystemTouchCapture? = null
        var lastX = 0
        var lastY = 0
        try {
            val activeDevice = RandomAccessFile("/dev/uhid", "rw")
            device = activeDevice
            activeDevice.write(createEvent())
            watchdog = Thread({
                Thread.sleep(MAX_RUNTIME_MS)
                if (cleaned.compareAndSet(false, true)) {
                    System.err.println("UHID_WATCHDOG_EXPIRED")
                    runCatching {
                        synchronized(activeDevice) {
                            send(activeDevice, 0, 0, 0, 0)
                            activeDevice.write(ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(1).array())
                            activeDevice.close()
                        }
                    }.onFailure { System.err.println("UHID_WATCHDOG_CLEANUP_ERROR|${it.stackTraceToString()}") }
                    exitProcess(0)
                }
            }, "nomad-cursor-uhid-watchdog").apply {
                isDaemon = true
                start()
            }
            var recognized: android.view.InputDevice? = null
            runCatching {
                for (attempt in 0 until 20) {
                    recognized = android.view.InputDevice.getDeviceIds()
                        .asSequence()
                        .mapNotNull(android.view.InputDevice::getDevice)
                        .firstOrNull { it.name == DEVICE_NAME }
                    if (recognized != null) break
                    Thread.sleep(250)
                }
            }.onFailure { System.err.println("UHID_RECOGNITION_PROBE_ERROR|${it.stackTraceToString()}") }
            val mouse = checkNotNull(recognized) { "Android did not enumerate the created UHID mouse within 5 seconds." }
            check(mouse.sources and android.view.InputDevice.SOURCE_MOUSE == android.view.InputDevice.SOURCE_MOUSE) {
                "The enumerated UHID device does not advertise a mouse input source (sources=${mouse.sources})."
            }
            println(
                "UHID_DEVICE|${mouse.id}|${mouse.sources}|" +
                    "defaultDisplay=${android.view.Display.DEFAULT_DISPLAY}|routing=firmware-managed"
            )
            println("UHID_READY|display-routing-is-firmware-managed|pid=${android.os.Process.myPid()}")
            System.out.flush()
            val reader = System.`in`.bufferedReader()
            while (!cleaned.get()) {
                val line = reader.readLine() ?: break
                val fields = line.trim().split(Regex("\\s+"))
                when (fields.firstOrNull()?.uppercase()) {
                    "MOVE" -> {
                        require(fields.size == 3)
                        send(activeDevice, fields[1].toInt(), fields[2].toInt(), 0, buttons.get())
                    }
                    "BUTTON" -> {
                        require(fields.size == 3)
                        val mask = when (fields[1].uppercase()) {
                            "LEFT" -> 1
                            "RIGHT" -> 2
                            else -> error("Button must be LEFT or RIGHT.")
                        }
                        val state = buttons.updateAndGet { old ->
                            if (fields[2] == "DOWN") old or mask else old and mask.inv()
                        }
                        send(activeDevice, 0, 0, 0, state)
                    }
                    "SCROLL" -> {
                        require(fields.size == 2)
                        send(activeDevice, 0, 0, fields[1].toInt().coerceIn(-127, 127), buttons.get())
                    }
                    "CAPTURE" -> {
                        require(fields.size == 6) {
                            "CAPTURE expects seconds, display width, display height, pointer sensitivity and scroll sensitivity."
                        }
                        check(capture == null) { "Touch capture is already active." }
                        val seconds = fields[1].toInt().coerceIn(5, 30)
                        val width = fields[2].toInt().coerceAtLeast(1)
                        val height = fields[3].toInt().coerceAtLeast(1)
                        val pointerSensitivity = fields[4].toFloat().coerceIn(0.25f, 3f)
                        val scrollSensitivity = fields[5].toFloat().coerceIn(0.25f, 3f)
                        lastX = width / 2
                        lastY = height / 2
                        capture = SystemTouchCapture(
                            width,
                            height,
                            pointerSensitivity,
                            scrollSensitivity,
                            onAction = { action ->
                                when (action.type) {
                                    PointerAction.Type.HOVER, PointerAction.Type.MOVE -> {
                                        val dx = action.x - lastX
                                        val dy = action.y - lastY
                                        lastX = action.x
                                        lastY = action.y
                                        send(activeDevice, dx, dy, 0, buttons.get())
                                    }
                                    PointerAction.Type.DOWN, PointerAction.Type.UP -> {
                                        val mask = if (action.button == MouseButton.SECONDARY) 2 else 1
                                        val state = buttons.updateAndGet { old ->
                                            if (action.type == PointerAction.Type.DOWN) old or mask else old and mask.inv()
                                        }
                                        send(activeDevice, 0, 0, 0, state)
                                    }
                                    PointerAction.Type.SCROLL ->
                                        send(activeDevice, 0, 0, action.scroll.coerceIn(-127, 127), buttons.get())
                                }
                            },
                            onFailure = { failure ->
                                System.err.println("CAPTURE_ERROR|${failure.stackTraceToString()}")
                                System.err.flush()
                            }
                        )
                        System.err.println("CAPTURE_READY|display=0|seconds=$seconds")
                        System.err.flush()
                        Thread({
                            Thread.sleep(seconds * 1000L)
                            if (cleaned.compareAndSet(false, true)) {
                                System.err.println("CAPTURE_WATCHDOG_EXPIRED")
                                runCatching {
                                    capture?.close()
                                    synchronized(activeDevice) {
                                        send(activeDevice, 0, 0, 0, 0)
                                        activeDevice.write(ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(1).array())
                                        activeDevice.close()
                                    }
                                }.onFailure { System.err.println("CAPTURE_WATCHDOG_CLEANUP_ERROR|${it.stackTraceToString()}") }
                                exitProcess(0)
                            }
                        }, "nomad-cursor-capture-watchdog").apply {
                            isDaemon = true
                            start()
                        }
                    }
                    "STOP" -> break
                    else -> error("Unsupported UHID operation.")
                }
            }
        } catch (failure: Throwable) {
            System.err.println("UHID_ERROR|${failure.stackTraceToString()}")
        } finally {
            if (cleaned.compareAndSet(false, true)) {
                watchdog?.interrupt()
                runCatching { capture?.close() }
                runCatching {
                    device?.let {
                        synchronized(it) {
                            send(it, 0, 0, 0, 0)
                            it.write(ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(1).array())
                            it.close()
                        }
                    }
                }.onFailure { System.err.println("UHID_CLEANUP_ERROR|${it.stackTraceToString()}") }
            }
            println("UHID_STOPPED")
            System.out.flush()
        }
    }

    private fun send(device: RandomAccessFile, dx: Int, dy: Int, wheel: Int, buttons: Int) {
        synchronized(device) {
            var x = dx
            var y = dy
            var scroll = wheel
            do {
                val sx = x.coerceIn(-127, 127)
                val sy = y.coerceIn(-127, 127)
                val sw = scroll.coerceIn(-127, 127)
                val report = byteArrayOf(buttons.toByte(), sx.toByte(), sy.toByte(), sw.toByte())
                val event = ByteBuffer.allocate(10).order(ByteOrder.nativeOrder())
                    .putInt(12).putShort(4).put(report).array()
                device.write(event)
                x -= sx
                y -= sy
                scroll -= sw
            } while (x != 0 || y != 0 || scroll != 0)
        }
    }

    private fun createEvent(): ByteArray {
        require(descriptor.size <= 4096)
        val name = DEVICE_NAME.toByteArray(Charsets.UTF_8)
        val port = "nomadcursor:primary".toByteArray(Charsets.US_ASCII)
        return ByteBuffer.allocate(4 + 276 + descriptor.size).order(ByteOrder.nativeOrder()).apply {
            putInt(11)
            put(name)
            position(4 + 128)
            put(port)
            position(4 + 256)
            putShort(descriptor.size.toShort())
            putShort(0x06)
            putInt(0x4e43)
            putInt(0x4355)
            putInt(1)
            putInt(0)
            put(descriptor)
        }.array()
    }
}
