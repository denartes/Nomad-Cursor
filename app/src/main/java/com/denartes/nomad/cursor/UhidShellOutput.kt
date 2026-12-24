package com.denartes.nomad.cursor

internal enum class UhidShellEvent {
    READY, CAPTURE_READY, CAPTURE_ERROR, CAPTURE_EXPIRED, STOPPED, ERROR, PROCESS_EXIT, OTHER
}

internal object UhidShellOutput {
    fun classify(line: String): UhidShellEvent = when {
        line.startsWith("UHID_READY|") -> UhidShellEvent.READY
        line.startsWith("CAPTURE_READY|") -> UhidShellEvent.CAPTURE_READY
        line.startsWith("CAPTURE_ERROR|") -> UhidShellEvent.CAPTURE_ERROR
        line == "CAPTURE_WATCHDOG_EXPIRED" -> UhidShellEvent.CAPTURE_EXPIRED
        line == "UHID_STOPPED" -> UhidShellEvent.STOPPED
        line.startsWith("UHID_ERROR|") -> UhidShellEvent.ERROR
        line.startsWith("UHID_PROCESS_EXIT:") -> UhidShellEvent.PROCESS_EXIT
        else -> UhidShellEvent.OTHER
    }
}
