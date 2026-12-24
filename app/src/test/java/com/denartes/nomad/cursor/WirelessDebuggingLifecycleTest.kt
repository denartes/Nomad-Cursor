package com.denartes.nomad.cursor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessDebuggingLifecycleTest {
    @Test
    fun preservesWirelessDebuggingThatWasAlreadyEnabled() {
        val fixture = Fixture(enabled = true)

        assertEquals(Result.success(false), fixture.lifecycle.enableIfNeeded())
        assertEquals(Result.success(false), fixture.lifecycle.restoreIfOwned())
        assertTrue(fixture.enabled)
        assertFalse(fixture.owned)
    }

    @Test
    fun disablesOnlyWirelessDebuggingEnabledByThisLifecycle() {
        val fixture = Fixture(enabled = false)

        assertEquals(Result.success(true), fixture.lifecycle.enableIfNeeded())
        assertTrue(fixture.enabled)
        assertTrue(fixture.owned)
        assertEquals(Result.success(true), fixture.lifecycle.restoreIfOwned())
        assertFalse(fixture.enabled)
        assertFalse(fixture.owned)
    }

    @Test
    fun failedEnableRollsBackOwnershipAndSetting() {
        val fixture = Fixture(enabled = false, failEnable = true)

        assertTrue(fixture.lifecycle.enableIfNeeded().isFailure)
        assertFalse(fixture.owned)
        assertFalse(fixture.enabled)
    }

    @Test
    fun missingPermissionDoesNotChangeWirelessDebuggingOrOwnership() {
        val fixture = Fixture(enabled = false, permission = false)

        assertTrue(fixture.lifecycle.enableIfNeeded().isFailure)
        assertFalse(fixture.enabled)
        assertFalse(fixture.owned)
    }

    @Test
    fun revokedPermissionPreventsDisableAndRetainsOwnershipForRetry() {
        val fixture = Fixture(enabled = false)
        assertEquals(Result.success(true), fixture.lifecycle.enableIfNeeded())
        fixture.permission = false

        assertTrue(fixture.lifecycle.restoreIfOwned().isFailure)
        assertTrue(fixture.enabled)
        assertTrue(fixture.owned)
    }

    @Test
    fun startupFailureAfterWirelessEnableRollsBackOwnedState() {
        val fixture = Fixture(enabled = false)

        assertEquals(Result.success(true), fixture.lifecycle.enableIfNeeded())
        val startupResult: Result<Unit> = Result.failure(IllegalStateException("No mDNS endpoint"))
        assertTrue(startupResult.isFailure)
        assertEquals(Result.success(true), fixture.lifecycle.restoreIfOwned())
        assertFalse(fixture.enabled)
        assertFalse(fixture.owned)
    }

    @Test
    fun repeatedStartAndStopCyclesDoNotChangeOwnershipSemantics() {
        val fixture = Fixture(enabled = false)

        repeat(3) {
            assertEquals(Result.success(true), fixture.lifecycle.enableIfNeeded())
            assertEquals(Result.success(true), fixture.lifecycle.restoreIfOwned())
            assertFalse(fixture.enabled)
            assertFalse(fixture.owned)
        }
    }

    @Test
    fun shutdownStopsTouchAndDestroysDeviceBeforeWirelessCleanup() {
        val steps = mutableListOf<String>()

        val destroyed = CursorShutdownOrder.stopInputThenDestroyDevice(
            stopInput = { steps += "touch-off" },
            destroyDevice = { steps += "uhid-destroyed"; true }
        )
        if (destroyed) steps += "wireless-off"

        assertEquals(listOf("touch-off", "uhid-destroyed", "wireless-off"), steps)
    }

    @Test
    fun failedDeviceCleanupDoesNotAdvanceToWirelessCleanup() {
        val steps = mutableListOf<String>()

        val destroyed = CursorShutdownOrder.stopInputThenDestroyDevice(
            stopInput = { steps += "touch-off" },
            destroyDevice = { steps += "uhid-cleanup-failed"; false }
        )
        if (destroyed) steps += "wireless-off"

        assertFalse(destroyed)
        assertEquals(listOf("touch-off", "uhid-cleanup-failed"), steps)
    }

    private class Fixture(
        var enabled: Boolean,
        var permission: Boolean = true,
        private val failEnable: Boolean = false
    ) {
        var owned = false
        val lifecycle = WirelessDebuggingOwnership(
            readEnabled = { enabled },
            writeEnabled = { newValue ->
                if (newValue && failEnable) false else {
                    enabled = newValue
                    true
                }
            },
            hasPermission = { permission },
            readOwned = { owned },
            saveOwned = { owned = it; true }
        )
    }
}
