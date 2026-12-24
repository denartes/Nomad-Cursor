package com.denartes.nomad.cursor

internal enum class CursorRuntimeState(
    val phase: String,
    val buttonLabel: String,
    val tileActive: Boolean
) {
    DISABLED(CursorModeService.PHASE_IDLE, "Enable Cursor", false),
    ENABLING(CursorModeService.PHASE_STARTING, "Enabling…", false),
    ENABLED(CursorModeService.PHASE_ACTIVE, "Disable Cursor", true),
    DISABLING(CursorModeService.PHASE_STOPPING, "Disabling…", false);

    val canToggle: Boolean
        get() = this == DISABLED || this == ENABLED

    companion object {
        fun fromPhase(phase: String?): CursorRuntimeState =
            entries.firstOrNull { it.phase == phase } ?: DISABLED
    }
}

internal data class CursorRuntimeSnapshot(
    val state: CursorRuntimeState,
    val status: String
)
