package com.denartes.nomad.cursor

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class UhidShellOutputTest {
    @Test
    fun echoedLaunchCommandIsNotAProcessExit() {
        val command = "CLASSPATH='/data/app/base.apk' app_process /system/bin " +
            "com.denartes.nomad.cursor.UhidShellMain 2>&1; status=\$?; echo UHID_PROCESS_EXIT:\$status"
        assertEquals(UhidShellEvent.OTHER, UhidShellOutput.classify(command))
        assertEquals(UhidShellEvent.OTHER, UhidShellOutput.classify("device:/ \$ $command"))
        assertEquals(UhidShellEvent.PROCESS_EXIT, UhidShellOutput.classify("UHID_PROCESS_EXIT:0"))
        assertEquals(UhidShellEvent.PROCESS_EXIT, UhidShellOutput.classify("UHID_PROCESS_EXIT:1"))
    }

    @Test
    fun recognizesOnlyActualProtocolLines() {
        assertEquals(UhidShellEvent.READY, UhidShellOutput.classify("UHID_READY|pid=123"))
        assertEquals(UhidShellEvent.CURSOR_TIMER_ARMED, UhidShellOutput.classify("CURSOR_TIMER_ARMED|seconds=30"))
        assertEquals(UhidShellEvent.CURSOR_TIMER_ERROR, UhidShellOutput.classify("CURSOR_TIMER_ERROR|invalid"))
        assertEquals(UhidShellEvent.ERROR, UhidShellOutput.classify("UHID_ERROR|denied"))
        assertEquals(UhidShellEvent.STOPPED, UhidShellOutput.classify("UHID_STOPPED"))
        assertEquals(UhidShellEvent.CURSOR_WATCHDOG_EXPIRED, UhidShellOutput.classify("CURSOR_WATCHDOG_EXPIRED"))
        assertEquals(UhidShellEvent.OTHER, UhidShellOutput.classify("output contains UHID_ERROR|denied"))
    }

    @Test
    fun echoedCommandDoesNotEndOutputBeforeActualExitMarker() {
        val output = "shell:/ \$ CLASSPATH=/base.apk app_process /system/bin Main; " +
            "status=\$?; echo UHID_PROCESS_EXIT:\$status\r\n" +
            "UHID_READY|pid=123\r\nUHID_PROCESS_EXIT:0\r\n"
        val events = ByteArrayInputStream(output.toByteArray()).bufferedReader().useLines { lines ->
            lines.map(UhidShellOutput::classify).toList()
        }
        assertEquals(
            listOf(UhidShellEvent.OTHER, UhidShellEvent.READY, UhidShellEvent.PROCESS_EXIT),
            events
        )
    }
}
