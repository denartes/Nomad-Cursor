package com.denartes.nomad.cursor

import org.junit.Assert.assertEquals
import org.junit.Test

class RecoveryReadinessTest {
    @Test
    fun requiresEnabledConnectedAndKeyFiltering() {
        assertEquals(RecoveryStatus.DISABLED, RecoveryReadiness.classify(false, false, false))
        assertEquals(RecoveryStatus.DISABLED, RecoveryReadiness.classify(false, true, true))
        assertEquals(RecoveryStatus.CONNECTING, RecoveryReadiness.classify(true, false, false))
        assertEquals(RecoveryStatus.CONNECTING, RecoveryReadiness.classify(true, true, false))
        assertEquals(RecoveryStatus.READY, RecoveryReadiness.classify(true, true, true))
    }
}
