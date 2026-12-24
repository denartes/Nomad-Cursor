package com.denartes.nomad.cursor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingEvidenceTest {
    @Test
    fun identityEvidenceDistinguishesMissingChangedAndConfirmed() {
        assertEquals(PairingEvidence.NO_IDENTITY, PairingEvidence.from(false, null, null, false))
        assertEquals(PairingEvidence.UNKNOWN, PairingEvidence.from(true, "new", null, false))
        assertEquals(PairingEvidence.CONFIRMED, PairingEvidence.from(true, "same", "same", false))
        assertEquals(PairingEvidence.IDENTITY_CHANGED, PairingEvidence.from(true, "new", "old", false))
        assertEquals(PairingEvidence.PAIRING_FAILED, PairingEvidence.from(true, "same", "same", true))
        assertTrue(PairingEvidence.UNKNOWN.canAttemptConnection)
        assertTrue(PairingEvidence.CONFIRMED.canAttemptConnection)
    }

    @Test
    fun failureDescriptionIncludesCausesAndRedactsPairingCode() {
        val failure = IllegalStateException("outer", IllegalArgumentException("bad code 123456"))
        val description = FailureDetails.describe("Pairing", failure, "123456")
        assertTrue(description.contains("IllegalStateException"))
        assertTrue(description.contains("IllegalArgumentException"))
        assertTrue(description.contains("[redacted]"))
        assertTrue(!description.contains("123456"))
    }
}
