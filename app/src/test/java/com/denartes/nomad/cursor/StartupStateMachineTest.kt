package com.denartes.nomad.cursor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupStateMachineTest {
    @Test
    fun startupEvaluationCannotRestartAnActiveOperationOrSession() {
        assertTrue(StartupStateMachine.canEvaluateStartup(StartupStage.CONNECTING, false))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.CONNECTING, true))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.STARTING_PRIVILEGED_SERVICE, false))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.STARTING_DESKTOP_STREAM, false))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.RUNNING, false))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.STOPPING, false))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.FAILED, false))
        assertTrue(StartupStateMachine.canEvaluateStartup(StartupStage.CHECKING_PREREQUISITES, false))
    }

    @Test
    fun pairingReplyIsAcceptedOnlyWhileAwaitingPairingOrAfterColdStart() {
        val allowed = setOf(
            StartupStage.IDLE,
            StartupStage.WAITING_FOR_PAIRING_SERVICE,
            StartupStage.WAITING_FOR_PAIRING_CODE
        )
        StartupStage.entries.forEach { assertEquals(it in allowed, StartupStateMachine.canAcceptPairingCode(it)) }
    }

    @Test
    fun pairingCodeNotificationAlertsOnlyWhenPairingServiceAppears() {
        assertTrue(
            StartupStateMachine.shouldAlertPairingCodeNotification(
                StartupStage.WAITING_FOR_PAIRING_SERVICE,
                StartupStage.WAITING_FOR_PAIRING_CODE
            )
        )
        assertFalse(
            StartupStateMachine.shouldAlertPairingCodeNotification(
                StartupStage.WAITING_FOR_PAIRING_CODE,
                StartupStage.WAITING_FOR_PAIRING_CODE
            )
        )
    }

    @Test
    fun eachStartupEventHasAnExplicitDestination() {
        val expected = mapOf(
            StartupEvent.START to StartupStage.CHECKING_PREREQUISITES,
            StartupEvent.RETRY to StartupStage.CHECKING_PREREQUISITES,
            StartupEvent.LOCAL_NETWORK_PERMISSION_REQUIRED to StartupStage.WAITING_FOR_LOCAL_NETWORK_PERMISSION,
            StartupEvent.LOCAL_NETWORK_PERMISSION_GRANTED to StartupStage.CHECKING_PREREQUISITES,
            StartupEvent.NOTIFICATION_PERMISSION_REQUIRED to StartupStage.WAITING_FOR_NOTIFICATION_PERMISSION,
            StartupEvent.NOTIFICATION_PERMISSION_GRANTED to StartupStage.CHECKING_PREREQUISITES,
            StartupEvent.WIRELESS_DEBUGGING_DISABLED to StartupStage.WAITING_FOR_WIRELESS_DEBUGGING,
            StartupEvent.WIRELESS_DEBUGGING_ENABLED to StartupStage.CHECKING_PREREQUISITES,
            StartupEvent.PAIRING_REQUIRED to StartupStage.WAITING_FOR_PAIRING_SERVICE,
            StartupEvent.PAIRING_SERVICE_FOUND to StartupStage.WAITING_FOR_PAIRING_CODE,
            StartupEvent.PAIRING_CODE_SUBMITTED to StartupStage.PAIRING,
            StartupEvent.PAIRING_SUCCEEDED to StartupStage.CONNECTING,
            StartupEvent.PAIRING_FAILED to StartupStage.FAILED,
            StartupEvent.CONNECTING_STARTED to StartupStage.CONNECTING,
            StartupEvent.SHELL_CONNECTED to StartupStage.STARTING_PRIVILEGED_SERVICE,
            StartupEvent.CONNECTION_SUCCEEDED to StartupStage.CONNECTING,
            StartupEvent.CONNECTION_FAILED to StartupStage.FAILED,
            StartupEvent.CONNECTION_LOST to StartupStage.CONNECTING,
            StartupEvent.SERVICE_STARTING to StartupStage.STARTING_PRIVILEGED_SERVICE,
            StartupEvent.SERVICE_STARTED to StartupStage.STARTING_DESKTOP_STREAM,
            StartupEvent.STREAM_STARTED to StartupStage.STARTING_DESKTOP_STREAM,
            StartupEvent.SESSION_STARTED to StartupStage.RUNNING,
            StartupEvent.STOP_REQUESTED to StartupStage.STOPPING,
            StartupEvent.STOP_SUCCEEDED to StartupStage.IDLE,
            StartupEvent.FAILURE to StartupStage.FAILED
        )
        assertEquals(StartupEvent.entries.toSet(), expected.keys)
        expected.forEach { (event, stage) ->
            assertEquals(stage, StartupStateMachine.transition(StartupState(), event).stage)
        }
    }

    @Test
    fun failedStageIsRetainedForRetryGuidance() {
        val failed = StartupStateMachine.transition(
            StartupState(StartupStage.PAIRING),
            StartupEvent.PAIRING_FAILED
        )
        assertEquals(StartupStage.FAILED, failed.stage)
        assertEquals(StartupStage.PAIRING, failed.failedStage)
        assertEquals(
            "Wireless debugging setup failed during pairing.",
            StartupStateMachine.progressMessage(failed)
        )
        assertEquals(
            StartupStage.CHECKING_PREREQUISITES,
            StartupStateMachine.transition(failed, StartupEvent.RETRY).stage
        )
    }
}
