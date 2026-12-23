package com.denartes.nomad.cursor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExperimentWindowTest {
    @Test
    fun deadlineIsClampedAndExpires() {
        assertEquals(6_000L, ExperimentWindow.deadline(1_000L, 1, 120))
        assertEquals(121_000L, ExperimentWindow.deadline(1_000L, 1000, 120))
        assertTrue(ExperimentWindow.isActive(5_999L, 6_000L, 4, 4))
        assertFalse(ExperimentWindow.isActive(6_000L, 6_000L, 4, 4))
    }

    @Test
    fun experimentDoesNotResumeAcrossRebootOrUnknownBootState() {
        assertFalse(ExperimentWindow.isActive(1_000L, 20_000L, 10, 11))
        assertFalse(ExperimentWindow.isActive(1_000L, 20_000L, -1, -1))
    }
}
