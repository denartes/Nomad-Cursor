package com.denartes.nomad.cursor

internal enum class UhidShellEvent {
    READY, STOPPED, ERROR, PROCESS_EXIT, OTHER
}

internal object UhidShellOutput {
    fun classify(line: String): UhidShellEvent = when {
        line.startsWith("UHID_READY|") -> UhidShellEvent.READY
        line == "UHID_STOPPED" -> UhidShellEvent.STOPPED
        line.startsWith("UHID_ERROR|") -> UhidShellEvent.ERROR
        line.startsWith("UHID_PROCESS_EXIT:") -> UhidShellEvent.PROCESS_EXIT
        else -> UhidShellEvent.OTHER
    }
}
