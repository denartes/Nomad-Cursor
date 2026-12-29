package com.denartes.nomad.cursor

import android.view.InputDevice
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object UhidPersistenceProbeMain {
    private const val DEVICE_PREFIX = "Nomad Cursor Diagnostic "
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
        require(args.size == 3)
        val runId = args[0]
        require(runId.matches(Regex("[0-9a-f]{32}")))
        val reportPath = "/data/local/tmp/nomad_cursor_diag_$runId.report"
        require(args[1] == reportPath)
        val durationSeconds = args[2].toInt().also { require(it in 30..180) }
        val deviceName = DEVICE_PREFIX + runId
        var device: RandomAccessFile? = null
        var outcome = "ERROR"
        var detail = "probe did not complete"
        try {
            device = RandomAccessFile("/dev/uhid", "rw")
            device.write(createEvent(deviceName, runId))
            val detected = waitForDevice(deviceName)
            check(detected) { "Android did not enumerate the temporary UHID mouse." }
            outcome = "READY"
            detail = "UHID device created and enumerated; no input reports were sent."
            writeReport(reportPath, runId, outcome, detail)
            val end = System.nanoTime() + durationSeconds * 1_000_000_000L
            while (System.nanoTime() < end) {
                Thread.sleep(1_000L)
            }
        } catch (failure: Throwable) {
            outcome = "ERROR"
            detail = failure.javaClass.simpleName + ": " + (failure.message ?: "no detail").take(240)
        } finally {
            runCatching {
                device?.let {
                    it.write(ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(1).array())
                    it.close()
                }
            }.onFailure { detail += " · UHID cleanup: ${it.javaClass.simpleName}" }
            writeReport(reportPath, runId, "STOPPED", "$outcome · $detail")
        }
    }

    private fun waitForDevice(name: String): Boolean {
        repeat(20) {
            if (InputDevice.getDeviceIds().asSequence()
                    .mapNotNull(InputDevice::getDevice)
                    .any { it.name == name && it.sources and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE }
            ) return true
            Thread.sleep(250L)
        }
        return false
    }

    private fun writeReport(path: String, runId: String, status: String, detail: String) {
        val safeDetail = detail.replace('\n', ' ').replace('\r', ' ').take(300)
        runCatching {
            FileOutputStream(path).use {
                it.write("run_id=$runId\nstatus=$status\npid=${android.os.Process.myPid()}\ndetail=$safeDetail\n".toByteArray())
                it.fd.sync()
            }
        }
    }

    private fun createEvent(name: String, runId: String): ByteArray =
        ByteBuffer.allocate(4 + 276 + descriptor.size).order(ByteOrder.nativeOrder()).apply {
            putInt(11)
            put(name.toByteArray(Charsets.UTF_8))
            position(4 + 128)
            put("nomadcursor:diag:$runId".toByteArray(Charsets.US_ASCII))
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
