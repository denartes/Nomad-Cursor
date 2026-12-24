package com.denartes.nomad.cursor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbEndpointTest {
    @Test
    fun discoveredEndpointTakesPrecedenceOverManualFallback() {
        val endpoint = AdbEndpoint.select(37123, 40000, 1234)
        assertEquals(37123, endpoint?.port)
        assertEquals(false, endpoint?.manualFallback)
    }

    @Test
    fun manualConnectionFallbackIsMarked() {
        val endpoint = AdbEndpoint.select(null, 40000, 1234)
        assertEquals(40000, endpoint?.port)
        assertTrue(endpoint?.manualFallback == true)
    }

    @Test
    fun invalidOrMissingEndpointsAreRejected() {
        assertNull(AdbEndpoint.select(null, null, 1234))
        assertNull(AdbEndpoint.select(0, 0, 1234))
    }
}
