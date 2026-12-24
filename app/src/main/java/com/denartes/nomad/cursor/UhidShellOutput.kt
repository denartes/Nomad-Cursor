package com.denartes.nomad.cursor

internal enum class UhidShellEvent {
    READY, CURSOR_TIMER_ARMED, CURSOR_TIMER_ERROR, CURSOR_WATCHDOG_EXPIRED,
    STOPPED, ERROR, PROCESS_EXIT, OTHER
}

internal object UhidShellOutput {
    fun classify(line: String): UhidShellEvent = when {
        line.startsWith("UHID_READY|") -> UhidShellEvent.READY
        line.startsWith("CURSOR_TIMER_ARMED|") -> UhidShellEvent.CURSOR_TIMER_ARMED
        line.startsWith("CURSOR_TIMER_ERROR|") -> UhidShellEvent.CURSOR_TIMER_ERROR
        line == "CURSOR_WATCHDOG_EXPIRED" -> UhidShellEvent.CURSOR_WATCHDOG_EXPIRED
        line == "UHID_STOPPED" -> UhidShellEvent.STOPPED
        line.startsWith("UHID_ERROR|") -> UhidShellEvent.ERROR
        line.startsWith("UHID_PROCESS_EXIT:") -> UhidShellEvent.PROCESS_EXIT
        else -> UhidShellEvent.OTHER
    }
}
