package com.denartes.nomad.cursor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CursorRuntimeStateTest {
    @Test
    fun lifecyclePhasesHaveConsistentActivityAndTilePresentation() {
        assertEquals(
            CursorRuntimeState.entries,
            listOf(
                CursorModeService.PHASE_IDLE,
                CursorModeService.PHASE_STARTING,
                CursorModeService.PHASE_ACTIVE,
                CursorModeService.PHASE_STOPPING
            ).map(CursorRuntimeState::fromPhase)
        )
        assertEquals(
            listOf("Enable Cursor", "Enabling…", "Disable Cursor", "Disabling…"),
            CursorRuntimeState.entries.map(CursorRuntimeState::buttonLabel)
        )
        assertEquals(
            listOf(false, false, true, false),
            CursorRuntimeState.entries.map(CursorRuntimeState::tileActive)
        )
    }

    @Test
    fun toggleIsAvailableOnlyWhenLifecycleIsStable() {
        assertTrue(CursorRuntimeState.DISABLED.canToggle)
        assertFalse(CursorRuntimeState.ENABLING.canToggle)
        assertTrue(CursorRuntimeState.ENABLED.canToggle)
        assertFalse(CursorRuntimeState.DISABLING.canToggle)
        assertEquals(CursorRuntimeState.DISABLED, CursorRuntimeState.fromPhase("unknown"))
    }
}
