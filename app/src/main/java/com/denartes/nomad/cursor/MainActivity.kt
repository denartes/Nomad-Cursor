package com.denartes.nomad.cursor

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

class MainActivity : Activity() {
    private val uiHandler = Handler(Looper.getMainLooper())
    @Volatile private var activityResumed = false
    private lateinit var connection: AdbPrivilegedConnection
    private var state = StartupState()
    private var forcePairing = false
    private var discoveryStarted = false
    private var settingsOpenedForCurrentWait = false
    private var notifiedPairingEndpoint: AdbEndpoint? = null
    private var connectionAttemptRunning = false
    private var startupOperationRunning = false
    @Volatile private var connectionPort: Int? = null
    @Volatile private var connectionVerified = false
    @Volatile private var lastFailure: String? = null
    private lateinit var connectionStatus: TextView
    private lateinit var pairingButton: Button
    private lateinit var cursorButton: Button
    private lateinit var cursorExplanation: TextView
    private val refreshUi = object : Runnable {
        override fun run() {
            if (!activityResumed) return
            updateCursorButton()
            uiHandler.postDelayed(this, 750)
        }
    }
    private val connectionHealthCheck = object : Runnable {
        override fun run() {
            if (state.stage == StartupStage.IDLE && connection.hasIdentity &&
                connection.connectionEndpoint != null && !connectionAttemptRunning
            ) {
                connection.connectAsync { result ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        result.onSuccess {
                            connectionVerified = true
                            if (state.stage == StartupStage.CONNECTING) {
                                state = StartupState(StartupStage.IDLE)
                                uiHandler.removeCallbacks(pollStartup)
                            }
                            setConnectionStatus("Connected · Wireless debugging is ready.")
                        }.onFailure {
                            connectionVerified = false
                            setConnectionStatus("Wireless debugging disconnected · reconnecting automatically.")
                            if (state.stage == StartupStage.IDLE) {
                                transition(StartupEvent.CONNECTION_LOST)
                                scheduleStartupPoll()
                            }
                        }
                        updatePairingButton()
                    }
                }
            }
            uiHandler.postDelayed(this, CONNECTION_HEALTH_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoreState(savedInstanceState)
        connection = AdbPrivilegedConnection(this) { message ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (message) {
                    "CONNECTION_ENDPOINT_LOST" -> {
                        connectionPort = null
                        connectionVerified = false
                        setConnectionStatus("Wireless debugging connection endpoint is unavailable.")
                        if (state.stage == StartupStage.IDLE && connection.hasIdentity) {
                            transition(StartupEvent.CONNECTION_LOST)
                            scheduleStartupPoll()
                        }
                    }
                    "CONNECTION_ENDPOINT" -> {
                        val port = connection.connectionPort
                        connectionPort = port
                        if (port != null) {
                            getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE).edit()
                                .putInt(CursorModeService.KEY_PORT, port)
                                .apply()
                            if (connection.hasIdentity && state.stage == StartupStage.IDLE) {
                                beginStartup()
                            }
                        }
                    }
                    "PAIRING_ENDPOINT" -> Unit
                    else -> setConnectionStatus(message)
                }
                onDiscoveryUpdate()
                updatePairingButton()
            }
        }
        setContentView(createContent())
        when (intent?.action) {
            PairingNotification.ACTION_PAIR -> handlePairingIntent(intent)
            PairingNotification.ACTION_RESUME -> {
                setIntent(Intent(this, MainActivity::class.java))
                if (intent?.getBooleanExtra(EXTRA_PAIRING_SUCCEEDED, false) == true) forcePairing = false
                beginStartup()
            }
            else -> if (intent?.getBooleanExtra(EXTRA_FORCE_PAIRING, false) == true) {
                beginStartup(forcePairing = true)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        if (state.stage in WAITING_STAGES) evaluateStartup()
        else if (state.stage == StartupStage.IDLE && connection.hasIdentity && !connectionVerified) beginStartup()
        updatePairingButton()
        updateCursorButton()
        uiHandler.removeCallbacks(refreshUi)
        uiHandler.post(refreshUi)
        uiHandler.removeCallbacks(connectionHealthCheck)
        uiHandler.postDelayed(connectionHealthCheck, CONNECTION_HEALTH_INTERVAL_MS)
    }

    override fun onPause() {
        activityResumed = false
        uiHandler.removeCallbacks(refreshUi)
        super.onPause()
    }

    override fun onDestroy() {
        if (::connection.isInitialized) connection.close()
        uiHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        when (requestCode) {
            LOCAL_NETWORK_REQUEST -> {
                if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    transition(StartupEvent.LOCAL_NETWORK_PERMISSION_GRANTED)
                    evaluateStartup()
                } else fail("Local network access is required. Allow it in app settings, then retry.")
            }
            NOTIFICATION_PERMISSION_REQUEST -> {
                if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    transition(StartupEvent.NOTIFICATION_PERMISSION_GRANTED)
                    evaluateStartup()
                } else fail("Notifications are required for Wireless debugging pairing. Allow them, then retry.")
            }
            CURSOR_NOTIFICATION_PERMISSION -> {
                if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) toggleCursorMode()
                else showToast("Allow notifications before starting the timed cursor test so its stop action is available.")
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when (intent.action) {
            PairingNotification.ACTION_PAIR -> handlePairingIntent(intent)
            PairingNotification.ACTION_RESUME -> {
                setIntent(Intent(this, MainActivity::class.java))
                if (intent.getBooleanExtra(EXTRA_PAIRING_SUCCEEDED, false)) forcePairing = false
                if (state.stage == StartupStage.IDLE || state.stage == StartupStage.FAILED) beginStartup()
                else evaluateStartup()
            }
            else -> if (intent.getBooleanExtra(EXTRA_FORCE_PAIRING, false)) {
                setIntent(Intent(this, MainActivity::class.java))
                beginStartup(forcePairing = true)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_STAGE, state.stage.name)
        outState.putString(STATE_FAILED_STAGE, state.failedStage?.name)
        outState.putBoolean(STATE_FORCE_PAIRING, forcePairing)
        outState.putString(STATE_LAST_FAILURE, lastFailure)
        super.onSaveInstanceState(outState)
    }

    private fun createContent(): View {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(getColor(R.color.nomad_background))
        }
        content.addView(label("NOMAD CURSOR", 28f, R.color.nomad_text, Gravity.CENTER))
        content.addView(label("A virtual trackpad for Android", 15f, R.color.nomad_secondary_text, Gravity.CENTER))
        content.addView(space(24))

        val statusPanel = panel()
        statusPanel.addView(label("WIRELESS DEBUGGING", 12f, R.color.nomad_secondary_text))
        connectionStatus = label("Checking local connection…", 16f, R.color.nomad_text)
        connectionStatus.setOnClickListener {
            if (connection.hasIdentity) beginStartup()
        }
        statusPanel.addView(connectionStatus)
        content.addView(statusPanel, matchWidth())

        pairingButton = Button(this).apply {
            text = "Pair Wireless debugging"
            isAllCaps = false
            setOnClickListener { onPairAction() }
            setOnLongClickListener {
                if (!connection.hasIdentity) return@setOnLongClickListener false
                showToast("Starting Wireless debugging re-pairing.")
                beginStartup(forcePairing = true)
                true
            }
        }
        content.addView(pairingButton, matchWidth())
        content.addView(space(18))

        cursorButton = Button(this).apply {
            text = "Enable Cursor (30-second test)"
            textSize = 18f
            isAllCaps = false
            setOnClickListener { toggleCursorMode() }
        }
        content.addView(cursorButton, matchWidth())
        cursorExplanation = label(
            "Emergency stop: hold Volume Up and Volume Down together for one second. The test stops automatically after 30 seconds.",
            13f,
            R.color.nomad_secondary_text,
            Gravity.CENTER
        )
        content.addView(cursorExplanation, matchWidth())
        content.addView(space(20))

        content.addView(label("Cursor sensitivity", 15f, R.color.nomad_text))
        content.addView(sensitivity(PointerSettings.POINTER_SENSITIVITY, "Cursor"))
        content.addView(label("Scroll sensitivity", 15f, R.color.nomad_text))
        content.addView(sensitivity(PointerSettings.SCROLL_SENSITIVITY, "Scroll"))
        content.addView(space(14))

        val gestures = panel()
        gestures.addView(label("GESTURES", 12f, R.color.nomad_secondary_text))
        gestures.addView(label("One finger · move cursor\nTap · left click · double tap · double-click\nHold and move · drag\nTwo-finger tap · right-click\nTwo-finger movement · scroll", 14f, R.color.nomad_text))
        content.addView(gestures, matchWidth())

        content.addView(Button(this).apply {
            text = "Developer diagnostics"
            isAllCaps = false
            setOnClickListener { startActivity(Intent(this@MainActivity, DeveloperDiagnosticsActivity::class.java)) }
        }, matchWidth())
        content.addView(Button(this).apply {
            text = "About · Apache-2.0 · version 0.1.0"
            isAllCaps = false
            setOnClickListener { showToast("Nomad Cursor 0.1.0 · Apache License 2.0") }
        }, matchWidth())
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setBackgroundColor(getColor(R.color.nomad_background))
        }
        UiInsets.apply(this, scroll, dp(24), dp(28))
        return scroll
    }

    private fun sensitivity(key: String, kind: String): View {
        val prefs = getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE)
        return SeekBar(this).apply {
            max = 275
            progress = ((prefs.getFloat(key, 1f) - 0.25f) * 100).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) prefs.edit().putFloat(key, 0.25f + progress / 100f).apply()
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
            contentDescription = "$kind sensitivity"
        }
    }

    private fun onPairAction() {
        if (connection.hasIdentity && connectionVerified) {
            startActivity(developerSettingsIntent())
            showToast("Already paired. Keep Wireless debugging enabled to reconnect automatically.")
            return
        }
        beginStartup()
    }

    private fun restoreState(savedState: Bundle?) {
        if (savedState == null) return
        val restored = savedState.getString(STATE_STAGE)?.let {
            runCatching { StartupStage.valueOf(it) }.getOrNull()
        } ?: return
        val failedStage = savedState.getString(STATE_FAILED_STAGE)?.let {
            runCatching { StartupStage.valueOf(it) }.getOrNull()
        }
        state = when (restored) {
            StartupStage.PAIRING -> StartupStateMachine.transition(
                StartupState(restored),
                StartupEvent.PAIRING_FAILED
            )
            StartupStage.CONNECTING,
            StartupStage.STARTING_PRIVILEGED_SERVICE,
            StartupStage.STARTING_DESKTOP_STREAM,
            StartupStage.RUNNING,
            StartupStage.STOPPING -> StartupState(StartupStage.FAILED, restored)
            else -> StartupState(restored, failedStage)
        }
        forcePairing = savedState.getBoolean(STATE_FORCE_PAIRING)
        lastFailure = savedState.getString(STATE_LAST_FAILURE)
    }

    private fun beginStartup(forcePairing: Boolean? = null) {
        if (state.stage != StartupStage.IDLE && state.stage != StartupStage.FAILED) {
            if (forcePairing == true && !this.forcePairing) {
                showToast("Wait for the current Wireless debugging setup to finish before re-pairing.")
                return
            }
            evaluateStartup()
            return
        }
        if (forcePairing != null) this.forcePairing = forcePairing
        settingsOpenedForCurrentWait = false
        transition(if (state.stage == StartupStage.FAILED) StartupEvent.RETRY else StartupEvent.START)
        evaluateStartup()
    }

    private fun evaluateStartup() {
        if (!StartupStateMachine.canEvaluateStartup(state.stage, startupOperationRunning)) return
        if (!com.trinadhthatakula.wadb.Wadb.isSupported()) {
            fail("Wireless debugging pairing requires Android 12 or later.")
            return
        }
        if (!hasLocalNetworkPermission()) {
            transition(StartupEvent.LOCAL_NETWORK_PERMISSION_REQUIRED)
            requestPermissions(arrayOf(LOCAL_NETWORK_PERMISSION), LOCAL_NETWORK_REQUEST)
            return
        }
        if (!hasNotificationPermission()) {
            transition(StartupEvent.NOTIFICATION_PERMISSION_REQUIRED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION_REQUEST)
            return
        }
        if (!PairingNotification.notificationsEnabled(this)) {
            fail("Notifications are disabled. Enable Nomad Cursor and Wireless debugging pairing notifications, then retry.")
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
            return
        }
        if (!wirelessDebuggingEnabled()) {
            connectionAttemptRunning = false
            if (state.stage != StartupStage.WAITING_FOR_WIRELESS_DEBUGGING) {
                transition(StartupEvent.WIRELESS_DEBUGGING_DISABLED)
                settingsOpenedForCurrentWait = false
            }
            if (!settingsOpenedForCurrentWait) {
                settingsOpenedForCurrentWait = true
                openDeveloperSettings()
            }
            scheduleStartupPoll()
            return
        }
        if (state.stage == StartupStage.WAITING_FOR_WIRELESS_DEBUGGING) {
            transition(StartupEvent.WIRELESS_DEBUGGING_ENABLED)
            settingsOpenedForCurrentWait = false
        }
        ensureDiscovery()
        when {
            needsPairing() -> {
                if (connection.pairingPort != null) {
                    if (state.stage != StartupStage.WAITING_FOR_PAIRING_CODE) {
                        transition(StartupEvent.PAIRING_SERVICE_FOUND)
                    }
                } else {
                    if (state.stage != StartupStage.WAITING_FOR_PAIRING_SERVICE) {
                        transition(StartupEvent.PAIRING_REQUIRED)
                        settingsOpenedForCurrentWait = false
                    }
                    if (!settingsOpenedForCurrentWait) {
                        settingsOpenedForCurrentWait = true
                        openDeveloperSettings()
                    }
                }
                scheduleStartupPoll()
            }
            connection.connectionPort == null -> {
                transitionToConnecting()
                scheduleStartupPoll()
            }
            else -> connectAndStart()
        }
    }

    private fun onDiscoveryUpdate() {
        if (state.stage == StartupStage.WAITING_FOR_PAIRING_SERVICE && connection.pairingPort != null) {
            transition(StartupEvent.PAIRING_SERVICE_FOUND)
        }
        if (state.stage == StartupStage.WAITING_FOR_PAIRING_CODE) {
            val endpoint = connection.pairingEndpoint
            if (endpoint == null && notifiedPairingEndpoint != null) {
                notifiedPairingEndpoint = null
                PairingNotification.show(
                    this,
                    StartupStage.WAITING_FOR_PAIRING_SERVICE,
                    includePairingInput = false
                )
            } else if (endpoint != null && endpoint != notifiedPairingEndpoint) {
                notifiedPairingEndpoint = endpoint
                PairingNotification.show(
                    this,
                    StartupStage.WAITING_FOR_PAIRING_CODE,
                    includePairingInput = true,
                    alertAgain = true,
                    endpoint = endpoint
                )
            }
        }
        if (needsPairing()) return
        if (connection.connectionPort != null && state.stage == StartupStage.CONNECTING) connectAndStart()
    }

    private fun ensureDiscovery() {
        if (discoveryStarted) return
        discoveryStarted = true
        connection.startDiscovery()
    }

    private fun needsPairing() = forcePairing || !connection.pairingEvidence.canAttemptConnection

    private fun transitionToConnecting() {
        if (state.stage != StartupStage.CONNECTING) transition(StartupEvent.CONNECTING_STARTED)
    }

    private fun connectAndStart() {
        if (connectionAttemptRunning ||
            !StartupStateMachine.canEvaluateStartup(state.stage, startupOperationRunning)
        ) return
        if (!wirelessDebuggingEnabled()) {
            evaluateStartup()
            return
        }
        connectionAttemptRunning = true
        startupOperationRunning = true
        val attemptedPort = connection.connectionPort
        uiHandler.removeCallbacks(pollStartup)
        transitionToConnecting()
        connection.connectAsync { connected ->
            runOnUiThread {
                connectionAttemptRunning = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                connected.onFailure {
                    startupOperationRunning = false
                    lastFailure = FailureDetails.describe("Wireless debugging connection (port $attemptedPort)", it)
                    fail("Wireless debugging connection failed. Retry, or choose Re-pair to pair again.")
                }.onSuccess {
                    startupOperationRunning = false
                    connectionVerified = true
                    state = StartupState(StartupStage.IDLE)
                    PairingNotification.cancel(this)
                    setConnectionStatus("Connected · Wireless debugging is ready.")
                    updatePairingButton()
                    DiagnosticLog.add(this, "Wireless debugging connection verified; Android shell UID is 2000.")
                }
            }
        }
    }

    private fun handlePairingIntent(intent: Intent?) {
        if (intent?.action != PairingNotification.ACTION_PAIR) return
        val code = PairingNotification.readCode(intent)
        setIntent(Intent(this, MainActivity::class.java))
        if (!StartupStateMachine.canAcceptPairingCode(state.stage)) return
        PairingNotification.cancel(this)
        val port = intent.getIntExtra(PairingNotification.EXTRA_PAIRING_PORT, -1)
        val discoveredAt = intent.getLongExtra(PairingNotification.EXTRA_PAIRING_DISCOVERED_AT, 0L)
        if (code == null || code.length != 6 || code.any { it !in '0'..'9' } ||
            port !in 1..65535 || discoveredAt <= 0
        ) {
            lastFailure = "Pairing code expired or was not six digits."
            if (connection.pairingPort != null) {
                PairingNotification.show(
                    this,
                    StartupStage.WAITING_FOR_PAIRING_CODE,
                    endpoint = connection.pairingEndpoint
                )
            }
            setConnectionStatus("That pairing code expired or was invalid. Request a fresh code.")
            return
        }
        if (!hasLocalNetworkPermission() || !hasNotificationPermission()) {
            PairingNotification.show(
                this,
                StartupStage.WAITING_FOR_PAIRING_SERVICE,
                includePairingInput = false
            )
            evaluateStartup()
            return
        }
        if (!wirelessDebuggingEnabled()) {
            transition(StartupEvent.WIRELESS_DEBUGGING_DISABLED)
            settingsOpenedForCurrentWait = true
            PairingNotification.show(this, state.stage, includePairingInput = false)
            openDeveloperSettings()
            scheduleStartupPoll()
            return
        }
        if (state.stage == StartupStage.IDLE) {
            transition(StartupEvent.START)
            transition(StartupEvent.PAIRING_REQUIRED)
        }
        transition(StartupEvent.PAIRING_CODE_SUBMITTED)
        ensureDiscovery()
        connection.pair(code, AdbEndpoint(port, discoveredAt)) { result ->
            runOnUiThread {
                result.onFailure {
                    lastFailure = FailureDetails.describe("Wireless ADB pairing", it, code)
                    fail("Wireless debugging pairing failed. Retry with a fresh pairing code.")
                }.onSuccess {
                    forcePairing = false
                    PairingNotification.cancel(this)
                    transition(StartupEvent.PAIRING_SUCCEEDED)
                    setConnectionStatus("Paired. Waiting for the Wireless debugging connection endpoint…")
                    waitForConnectionPort()
                }
            }
        }
    }

    private fun waitForConnectionPort() {
        if (!wirelessDebuggingEnabled()) {
            transition(StartupEvent.WIRELESS_DEBUGGING_DISABLED)
            openDeveloperSettings()
            scheduleStartupPoll()
            return
        }
        ensureDiscovery()
        if (connection.connectionPort != null) connectAndStart()
        else {
            transitionToConnecting()
            scheduleStartupPoll()
        }
    }

    private fun fail(message: String) {
        startupOperationRunning = false
        connectionAttemptRunning = false
        lastFailure = lastFailure ?: message
        uiHandler.removeCallbacks(pollStartup)
        transition(StartupEvent.FAILURE)
        setConnectionStatus(message)
        updatePairingButton()
    }

    private fun transition(event: StartupEvent) {
        val previous = state.stage
        state = StartupStateMachine.transition(state, event)
        DiagnosticLog.add(this, "Wireless debugging startup transition $previous --$event--> ${state.stage}.")
        if (StartupStateMachine.shouldAlertPairingCodeNotification(previous, state.stage)) {
            val endpoint = connection.pairingEndpoint
            notifiedPairingEndpoint = endpoint
            PairingNotification.show(
                this,
                state.stage,
                includePairingInput = endpoint != null,
                alertAgain = true,
                endpoint = endpoint
            )
            return
        }
        when (state.stage) {
            StartupStage.IDLE -> PairingNotification.cancel(this)
            StartupStage.CHECKING_PREREQUISITES,
            StartupStage.WAITING_FOR_LOCAL_NETWORK_PERMISSION,
            StartupStage.WAITING_FOR_NOTIFICATION_PERMISSION,
            StartupStage.WAITING_FOR_WIRELESS_DEBUGGING,
            StartupStage.WAITING_FOR_PAIRING_SERVICE,
            StartupStage.WAITING_FOR_PAIRING_CODE,
            StartupStage.PAIRING,
            StartupStage.CONNECTING,
            StartupStage.STARTING_PRIVILEGED_SERVICE,
            StartupStage.STARTING_DESKTOP_STREAM,
            StartupStage.RUNNING,
            StartupStage.STOPPING,
            StartupStage.FAILED -> PairingNotification.show(this, state.stage)
        }
        updatePairingButton()
    }

    private fun openDeveloperSettings() {
        runCatching { startActivity(developerSettingsIntent()) }.onFailure {
            lastFailure = "Could not open Developer options: ${it.message}"
            setConnectionStatus("Open Settings → Developer options → Wireless debugging. Setup will continue waiting.")
        }
    }

    private fun scheduleStartupPoll() {
        uiHandler.removeCallbacks(pollStartup)
        uiHandler.postDelayed(pollStartup, STARTUP_POLL_INTERVAL_MS)
    }

    private val pollStartup = Runnable {
        if (state.stage in WAITING_STAGES) evaluateStartup()
    }

    private fun wirelessDebuggingEnabled(): Boolean {
        val enabled = runCatching {
            Settings.Global.getString(contentResolver, WIRELESS_DEBUGGING_SETTING)
        }.getOrNull()
        return when (enabled) {
            "1" -> true
            "0" -> false
            else -> connection.wirelessDebuggingAdvertised
        }
    }

    private fun hasLocalNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT < 37 ||
            checkSelfPermission(LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun updatePairingButton() {
        if (!::pairingButton.isInitialized) return
        pairingButton.text = when {
            state.stage in WAITING_STAGES -> StartupStateMachine.progressMessage(state)
            connection.hasIdentity && connectionVerified -> "Wireless debugging settings"
            connection.hasIdentity -> "Reconnect Wireless debugging"
            connection.pairingPort != null -> "Pair using Android notification"
            else -> "Set up Wireless debugging"
        }
        if (::connectionStatus.isInitialized && connection.hasIdentity && connectionVerified) {
            connectionStatus.text = "Connected · Wireless debugging is ready."
        }
    }

    private fun developerSettingsIntent(): Intent =
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).takeIf { it.resolveActivity(packageManager) != null }
            ?: Intent(Settings.ACTION_SETTINGS)

    private fun toggleCursorMode() {
        val prefs = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
        if (prefs.getBoolean(CursorModeService.KEY_ACTIVE, false)) {
            startService(Intent(this, CursorModeService::class.java).setAction(CursorModeService.ACTION_STOP))
            return
        }
        when (RecoveryReadiness.check(this, logFailure = true)) {
            RecoveryStatus.DISABLED -> {
                showToast("Enable Nomad Cursor recovery in Accessibility settings before starting the timed test.")
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return
            }
            RecoveryStatus.CONNECTING, RecoveryStatus.UNAVAILABLE -> {
                showToast("Nomad Cursor recovery is not ready. Check diagnostics and try again.")
                return
            }
            RecoveryStatus.READY -> Unit
        }
        val port = connectionPort
        if (!connection.hasIdentity || port == null) {
            showToast("Pair Nomad Cursor and wait for Wireless debugging to connect.")
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), CURSOR_NOTIFICATION_PERMISSION)
            return
        }
        val serviceIntent = Intent(this, CursorModeService::class.java)
            .setAction(CursorModeService.ACTION_START)
            .putExtra(CursorModeService.EXTRA_PORT, port)
            .putExtra(CursorModeService.EXTRA_SECONDS, 30)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
        cursorButton.isEnabled = false
        cursorButton.text = "Starting timed cursor test…"
    }

    private fun updateCursorButton() {
        if (!::cursorButton.isInitialized) return
        val prefs = getSharedPreferences(CursorModeService.PREFERENCES, MODE_PRIVATE)
        val active = prefs.getBoolean(CursorModeService.KEY_ACTIVE, false)
        val deadline = prefs.getLong(CursorModeService.KEY_DEADLINE, 0)
        val wrongBoot = prefs.getInt(CursorModeService.KEY_BOOT_COUNT, -1) != MotionObservationService.bootCount(this)
        if (active && (wrongBoot || (deadline > 0 && android.os.SystemClock.elapsedRealtime() >= deadline))) {
            prefs.edit()
                .putBoolean(CursorModeService.KEY_ACTIVE, false)
                .putBoolean(CursorModeService.KEY_READY, false)
                .putLong(CursorModeService.KEY_DEADLINE, 0)
                .apply()
        }
        val stillActive = active && !wrongBoot &&
            !(deadline > 0 && android.os.SystemClock.elapsedRealtime() >= deadline)
        cursorButton.text = if (stillActive) "Disable Cursor" else "Enable Cursor (30-second test)"
        cursorButton.isEnabled = true
        cursorExplanation.text = when (RecoveryReadiness.check(this)) {
            RecoveryStatus.READY ->
                "Touchscreen-only interception with native UHID mouse · stops automatically after 30 seconds. Emergency stop: hold Volume Up and Volume Down together for one second."
            RecoveryStatus.DISABLED ->
                "Enable Nomad Cursor recovery in Accessibility settings before starting. Emergency stop: hold Volume Up and Volume Down together for one second."
            RecoveryStatus.CONNECTING ->
                "Nomad Cursor recovery is enabled but not ready. Check diagnostics before starting."
            RecoveryStatus.UNAVAILABLE ->
                "Could not check Nomad Cursor recovery. Check diagnostics before starting."
        }
    }

    private fun setConnectionStatus(text: String) {
        if (::connectionStatus.isInitialized) connectionStatus.text = text
    }

    private fun panel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(14), dp(18), dp(14))
        setBackgroundColor(getColor(R.color.nomad_surface))
    }

    private fun label(text: String, size: Float, color: Int, gravity: Int = Gravity.START) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(getColor(color))
            this.gravity = gravity
            setPadding(0, dp(6), 0, dp(6))
        }

    private fun space(height: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(height))
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        bottomMargin = dp(8)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun showToast(message: String) =
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()

    companion object {
        const val EXTRA_FORCE_PAIRING = "force_wireless_debugging_pairing"
        const val EXTRA_PAIRING_SUCCEEDED = "wireless_debugging_pairing_succeeded"
        private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val WIRELESS_DEBUGGING_SETTING = "adb_wifi_enabled"
        private const val LOCAL_NETWORK_REQUEST = 22
        private const val NOTIFICATION_PERMISSION_REQUEST = 20
        private const val CURSOR_NOTIFICATION_PERMISSION = 21
        private const val STARTUP_POLL_INTERVAL_MS = 1_000L
        private const val CONNECTION_HEALTH_INTERVAL_MS = 30_000L
        private const val STATE_STAGE = "startup_stage"
        private const val STATE_FAILED_STAGE = "startup_failed_stage"
        private const val STATE_FORCE_PAIRING = "startup_force_pairing"
        private const val STATE_LAST_FAILURE = "startup_last_failure"
        private val WAITING_STAGES = setOf(
            StartupStage.WAITING_FOR_LOCAL_NETWORK_PERMISSION,
            StartupStage.WAITING_FOR_NOTIFICATION_PERMISSION,
            StartupStage.WAITING_FOR_WIRELESS_DEBUGGING,
            StartupStage.WAITING_FOR_PAIRING_SERVICE,
            StartupStage.WAITING_FOR_PAIRING_CODE,
            StartupStage.PAIRING,
            StartupStage.CONNECTING,
            StartupStage.STARTING_PRIVILEGED_SERVICE,
            StartupStage.STARTING_DESKTOP_STREAM
        )
    }
}
