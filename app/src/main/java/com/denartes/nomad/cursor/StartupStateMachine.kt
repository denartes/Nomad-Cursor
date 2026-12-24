package com.denartes.nomad.cursor

enum class StartupStage {
    IDLE,
    CHECKING_PREREQUISITES,
    WAITING_FOR_LOCAL_NETWORK_PERMISSION,
    WAITING_FOR_NOTIFICATION_PERMISSION,
    WAITING_FOR_WIRELESS_DEBUGGING,
    WAITING_FOR_PAIRING_SERVICE,
    WAITING_FOR_PAIRING_CODE,
    PAIRING,
    CONNECTING,
    STARTING_PRIVILEGED_SERVICE,
    STARTING_DESKTOP_STREAM,
    RUNNING,
    STOPPING,
    FAILED
}

enum class StartupEvent {
    START,
    LOCAL_NETWORK_PERMISSION_REQUIRED,
    LOCAL_NETWORK_PERMISSION_GRANTED,
    NOTIFICATION_PERMISSION_REQUIRED,
    NOTIFICATION_PERMISSION_GRANTED,
    WIRELESS_DEBUGGING_DISABLED,
    WIRELESS_DEBUGGING_ENABLED,
    PAIRING_REQUIRED,
    PAIRING_SERVICE_FOUND,
    PAIRING_CODE_SUBMITTED,
    PAIRING_SUCCEEDED,
    PAIRING_FAILED,
    CONNECTING_STARTED,
    SHELL_CONNECTED,
    CONNECTION_SUCCEEDED,
    CONNECTION_FAILED,
    CONNECTION_LOST,
    SERVICE_STARTING,
    SERVICE_STARTED,
    STREAM_STARTED,
    SESSION_STARTED,
    STOP_REQUESTED,
    STOP_SUCCEEDED,
    FAILURE,
    RETRY
}

data class StartupState(
    val stage: StartupStage = StartupStage.IDLE,
    val failedStage: StartupStage? = null
)

object StartupStateMachine {
    fun canEvaluateStartup(stage: StartupStage, operationRunning: Boolean): Boolean =
        !operationRunning && stage !in setOf(
            StartupStage.IDLE, StartupStage.FAILED, StartupStage.RUNNING, StartupStage.STOPPING,
            StartupStage.STARTING_PRIVILEGED_SERVICE, StartupStage.STARTING_DESKTOP_STREAM
        )

    fun canAcceptPairingCode(stage: StartupStage): Boolean =
        stage == StartupStage.IDLE ||
            stage == StartupStage.WAITING_FOR_PAIRING_SERVICE ||
            stage == StartupStage.WAITING_FOR_PAIRING_CODE

    fun shouldAlertPairingCodeNotification(previous: StartupStage, next: StartupStage): Boolean =
        previous != StartupStage.WAITING_FOR_PAIRING_CODE &&
            next == StartupStage.WAITING_FOR_PAIRING_CODE

    fun transition(state: StartupState, event: StartupEvent): StartupState = when (event) {
        StartupEvent.START, StartupEvent.RETRY ->
            StartupState(StartupStage.CHECKING_PREREQUISITES)
        StartupEvent.LOCAL_NETWORK_PERMISSION_REQUIRED ->
            StartupState(StartupStage.WAITING_FOR_LOCAL_NETWORK_PERMISSION)
        StartupEvent.LOCAL_NETWORK_PERMISSION_GRANTED,
        StartupEvent.NOTIFICATION_PERMISSION_GRANTED,
        StartupEvent.WIRELESS_DEBUGGING_ENABLED ->
            StartupState(StartupStage.CHECKING_PREREQUISITES)
        StartupEvent.NOTIFICATION_PERMISSION_REQUIRED ->
            StartupState(StartupStage.WAITING_FOR_NOTIFICATION_PERMISSION)
        StartupEvent.WIRELESS_DEBUGGING_DISABLED ->
            StartupState(StartupStage.WAITING_FOR_WIRELESS_DEBUGGING)
        StartupEvent.PAIRING_REQUIRED ->
            StartupState(StartupStage.WAITING_FOR_PAIRING_SERVICE)
        StartupEvent.PAIRING_SERVICE_FOUND ->
            StartupState(StartupStage.WAITING_FOR_PAIRING_CODE)
        StartupEvent.PAIRING_CODE_SUBMITTED ->
            StartupState(StartupStage.PAIRING)
        StartupEvent.PAIRING_SUCCEEDED,
        StartupEvent.CONNECTING_STARTED,
        StartupEvent.CONNECTION_LOST,
        StartupEvent.CONNECTION_SUCCEEDED ->
            StartupState(StartupStage.CONNECTING)
        StartupEvent.SHELL_CONNECTED,
        StartupEvent.SERVICE_STARTING ->
            StartupState(StartupStage.STARTING_PRIVILEGED_SERVICE)
        StartupEvent.CONNECTION_FAILED,
        StartupEvent.PAIRING_FAILED ->
            StartupState(StartupStage.FAILED, state.stage)
        StartupEvent.SERVICE_STARTED,
        StartupEvent.STREAM_STARTED ->
            StartupState(StartupStage.STARTING_DESKTOP_STREAM)
        StartupEvent.SESSION_STARTED ->
            StartupState(StartupStage.RUNNING)
        StartupEvent.STOP_REQUESTED ->
            StartupState(StartupStage.STOPPING)
        StartupEvent.STOP_SUCCEEDED ->
            StartupState(StartupStage.IDLE)
        StartupEvent.FAILURE ->
            StartupState(StartupStage.FAILED, state.stage)
    }

    fun progressMessage(state: StartupState): String = when (state.stage) {
        StartupStage.IDLE -> "Ready when you are."
        StartupStage.CHECKING_PREREQUISITES -> "Checking permissions and wireless debugging…"
        StartupStage.WAITING_FOR_LOCAL_NETWORK_PERMISSION -> "Allow local network access to discover Wireless debugging."
        StartupStage.WAITING_FOR_NOTIFICATION_PERMISSION -> "Allow notifications to enter the pairing code."
        StartupStage.WAITING_FOR_WIRELESS_DEBUGGING -> "Enable Wireless debugging in Android Settings."
        StartupStage.WAITING_FOR_PAIRING_SERVICE -> "Waiting for Android's pairing service…"
        StartupStage.WAITING_FOR_PAIRING_CODE -> "Enter the six-digit code in the Nomad Cursor notification."
        StartupStage.PAIRING -> "Pairing with Wireless debugging…"
        StartupStage.CONNECTING -> "Connecting to Wireless debugging…"
        StartupStage.STARTING_PRIVILEGED_SERVICE -> "Connecting to the Nomad Cursor shell service…"
        StartupStage.STARTING_DESKTOP_STREAM -> "Preparing Nomad Cursor…"
        StartupStage.RUNNING -> "Nomad Cursor is connected."
        StartupStage.STOPPING -> "Disconnecting from Wireless debugging…"
        StartupStage.FAILED -> "Wireless debugging setup failed during ${state.failedStage?.name?.lowercase()?.replace('_', ' ') ?: "startup"}."
    }
}
