package com.denartes.nomad.cursor

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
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
import java.util.concurrent.Executor
import java.util.concurrent.Executors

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
    private var managementGrantRunning = false
    private val diagnosticsExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var connectionPort: Int? = null
    @Volatile private var connectionVerified = false
    @Volatile private var lastFailure: String? = null
    private lateinit var connectionStatus: TextView
    private lateinit var pairingButton: Button
    private lateinit var cursorButton: Button
    private lateinit var diagnosticsButton: Button
    private lateinit var cursorStatus: TextView
    private lateinit var recoveryStatus: TextView
    private lateinit var recoveryButton: Button
    private val refreshUi = object : Runnable {
        override fun run() {
            if (!activityResumed) return
            updateRuntimeUi()
            uiHandler.postDelayed(this, 750)
        }
    }
    private val connectionHealthCheck = object : Runnable {
        override fun run() {
            if (!wirelessDebuggingEnabled() && WirelessDebuggingLifecycle(this@MainActivity).canManage()) {
                if (state.stage != StartupStage.IDLE) {
                    state = StartupState(StartupStage.IDLE)
                    startupOperationRunning = false
                    connectionAttemptRunning = false
                    uiHandler.removeCallbacks(pollStartup)
                }
                setConnectionStatus("Wireless debugging is off · enabling Cursor will start it automatically.")
            } else if (state.stage == StartupStage.IDLE && connection.hasIdentity &&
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
                            ensureWirelessDebuggingManagement()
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
                        if (!wirelessDebuggingEnabled() && WirelessDebuggingLifecycle(this).canManage()) {
                            state = StartupState(StartupStage.IDLE)
                            startupOperationRunning = false
                            connectionAttemptRunning = false
                            uiHandler.removeCallbacks(pollStartup)
                            setConnectionStatus("Wireless debugging is off · enabling Cursor will start it automatically.")
                            return@runOnUiThread
                        }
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
        val wirelessLifecycle = WirelessDebuggingLifecycle(this)
        if (state.stage in WAITING_STAGES && connection.hasIdentity &&
            wirelessLifecycle.canManage() && wirelessLifecycle.isEnabled() == false
        ) {
            state = StartupState(StartupStage.IDLE)
            startupOperationRunning = false
            connectionAttemptRunning = false
            uiHandler.removeCallbacks(pollStartup)
            setConnectionStatus("Wireless debugging is off · enabling Cursor will start it automatically.")
        } else if (state.stage in WAITING_STAGES) evaluateStartup()
        else if (state.stage == StartupStage.IDLE && connection.hasIdentity && !connectionVerified &&
            (wirelessDebuggingEnabled() || !WirelessDebuggingLifecycle(this).canManage())
        ) beginStartup()
        else if (state.stage == StartupStage.IDLE && connection.hasIdentity &&
            wirelessLifecycle.canManage() && wirelessLifecycle.isEnabled() == false
        ) setConnectionStatus("Wireless debugging is off · enabling Cursor will start it automatically.")
        updatePairingButton()
        updateRuntimeUi()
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
            setBackgroundColor(getColor(R.color.nomad_background))
        }
        content.addView(label("Nomad Cursor", 27f, R.color.nomad_text))
        content.addView(label("A virtual trackpad for Android", 14f, R.color.nomad_secondary_text))
        content.addView(space(12))

        connectionStatus = label("Wireless debugging · checking…", 14f, R.color.nomad_text)
        connectionStatus.setOnClickListener {
            if (connection.hasIdentity) beginStartup()
        }
        content.addView(connectionStatus, matchWidth())
        pairingButton = Button(this).apply {
            text = "Set up Wireless debugging"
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

        recoveryStatus = label("", 14f, R.color.nomad_text)
        content.addView(recoveryStatus, matchWidth())
        recoveryButton = Button(this).apply {
            text = "Enable accessibility recovery"
            isAllCaps = false
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        content.addView(recoveryButton, matchWidth())
        content.addView(space(8))

        cursorButton = Button(this).apply {
            text = "Enable Cursor"
            textSize = 17f
            isAllCaps = false
            setOnClickListener { toggleCursorMode() }
        }
        content.addView(cursorButton, matchWidth())
        cursorStatus = label("", 12f, R.color.nomad_secondary_text)
        content.addView(cursorStatus, matchWidth())
        diagnosticsButton = Button(this).apply {
            text = "Run platform diagnostics"
            isAllCaps = false
            setOnClickListener { runPlatformDiagnostics() }
        }
        content.addView(diagnosticsButton, matchWidth())
        content.addView(label(
            "Emergency disable: hold Volume Up + Volume Down for one second.",
            12f,
            R.color.nomad_secondary_text,
        ), matchWidth())
        content.addView(space(8))
        content.addView(sensitivity(PointerSettings.POINTER_SENSITIVITY, "Cursor sensitivity"))
        content.addView(sensitivity(PointerSettings.SCROLL_SENSITIVITY, "Scroll sensitivity"))
        content.addView(space(8))
        content.addView(label(
            "Move · tap to click · double tap · hold and drag\nTwo fingers · right-click or scroll",
            13f, R.color.nomad_text
        ), matchWidth())
        content.addView(TextView(this).apply {
            text = "v${packageManager.getPackageInfo(packageName, 0).versionName}  ·  Apache-2.0  ·  Nomad DEX attribution in app notices"
            textSize = 10f
            setTextColor(getColor(R.color.nomad_secondary_text))
            setPadding(0, dp(12), 0, 0)
        })
        content.addView(TextView(this).apply {
            text = "Add Quick Settings tile"
            textSize = 12f
            setTextColor(getColor(R.color.nomad_primary))
            setPadding(0, dp(8), 0, 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { requestQuickSettingsTile() }
        })
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setBackgroundColor(getColor(R.color.nomad_background))
        }
        UiInsets.apply(this, scroll, dp(24), dp(28))
        return scroll
    }

    private fun sensitivity(key: String, title: String): View {
        val prefs = getSharedPreferences(PointerSettings.PREFERENCES, MODE_PRIVATE)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(2), 0, dp(4))
        }
        val value = label(" ", 13f, R.color.nomad_text)
        val seekBar = SeekBar(this).apply {
            max = 275
            progress = ((prefs.getFloat(key, 1f) - 0.25f) * 100).toInt().coerceIn(0, max)
            value.text = "$title · ${"%.2f".format(progress / 100f + 0.25f)}×"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    val sensitivity = 0.25f + progress / 100f
                    value.text = "$title · ${"%.2f".format(sensitivity)}×"
                    if (fromUser) prefs.edit().putFloat(key, sensitivity).apply()
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
            contentDescription = title
        }
        container.addView(value)
        container.addView(seekBar)
        return container
    }

    private fun onPairAction() {
        if (connection.hasIdentity && connectionVerified) {
            if (!WirelessDebuggingLifecycle(this).canManage()) {
                ensureWirelessDebuggingManagement()
                return
            }
            startActivity(developerSettingsIntent())
            showToast("Already paired. Keep Wireless debugging enabled to reconnect automatically.")
            return
        }
        beginStartup()
    }

    private fun ensureWirelessDebuggingManagement() {
        if (managementGrantRunning || WirelessDebuggingLifecycle(this).canManage()) {
            CursorTileService.refresh(this)
            updatePairingButton()
            return
        }
        if (!connectionVerified || !::connection.isInitialized) return
        managementGrantRunning = true
        setConnectionStatus("Setting up one-tap Wireless debugging control…")
        updatePairingButton()
        connection.grantWirelessDebuggingManagement { result ->
            runOnUiThread {
                managementGrantRunning = false
                result.onSuccess {
                    setConnectionStatus("Connected · one-tap Wireless debugging control is ready.")
                    DiagnosticLog.add(this, "WRITE_SECURE_SETTINGS was granted and verified for automatic Wireless debugging management.")
                }.onFailure {
                    setConnectionStatus(
                        "Automatic Wireless debugging control is unavailable. Enable Wireless debugging manually."
                    )
                    DiagnosticLog.add(this, "Automatic Wireless debugging setup is unavailable; manual setup remains supported: ${DiagnosticLog.throwable(it)}")
                }
                CursorTileService.refresh(this)
                updatePairingButton()
            }
        }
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
                    ensureWirelessDebuggingManagement()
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
        val canManageWireless = WirelessDebuggingLifecycle(this).canManage()
        pairingButton.text = when {
            state.stage in WAITING_STAGES -> StartupStateMachine.progressMessage(state)
            managementGrantRunning -> "Setting up automatic control…"
            connection.hasIdentity && connectionVerified && !canManageWireless -> "Set up one-tap Wireless debugging"
            connection.hasIdentity && connectionVerified -> "Wireless debugging settings"
            connection.hasIdentity -> "Reconnect Wireless debugging"
            connection.pairingPort != null -> "Pair using Android notification"
            else -> "Set up Wireless debugging"
        }
        pairingButton.visibility =
            if (connection.hasIdentity && connectionVerified && canManageWireless) View.GONE else View.VISIBLE
        if (::connectionStatus.isInitialized && connection.hasIdentity && connectionVerified &&
            canManageWireless && !managementGrantRunning
        ) {
            connectionStatus.text = "Connected · Wireless debugging is ready."
        }
    }

    private fun developerSettingsIntent(): Intent =
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).takeIf { it.resolveActivity(packageManager) != null }
            ?: Intent(Settings.ACTION_SETTINGS)

    private fun toggleCursorMode() {
        when (CursorModeService.runtimeState(this)) {
            CursorRuntimeState.ENABLED -> {
                CursorModeService.requestStop(this)
                updateRuntimeUi()
                return
            }
            CursorRuntimeState.ENABLING, CursorRuntimeState.DISABLING -> return
            CursorRuntimeState.DISABLED -> Unit
        }
        when (RecoveryReadiness.check(this, logFailure = true)) {
            RecoveryStatus.DISABLED -> {
                showToast("Enable Nomad Cursor recovery in Accessibility settings before starting.")
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return
            }
            RecoveryStatus.CONNECTING, RecoveryStatus.UNAVAILABLE -> {
                showToast("Nomad Cursor recovery is not ready yet.")
                return
            }
            RecoveryStatus.READY -> Unit
        }
        if (!WirelessDebuggingLifecycle(this).canManage() &&
            WirelessDebuggingLifecycle(this).isEnabled() != true
        ) {
            if (connectionVerified) ensureWirelessDebuggingManagement()
            else beginStartup()
            showToast("Complete one-tap Wireless debugging setup or enable Wireless debugging manually.")
            return
        }
        if (!connection.hasIdentity || !connection.pairingEvidence.canAttemptConnection) {
            showToast("Set up Wireless debugging pairing before enabling Cursor.")
            return
        }
        CursorModeService.requestStart(this)
        updateRuntimeUi()
    }

    private fun runPlatformDiagnostics() {
        if (CursorModeService.runtimeState(this) != CursorRuntimeState.DISABLED) {
            showToast("Disable Cursor before running the temporary UHID diagnostic.")
            return
        }
        if (!connectionVerified) {
            showToast("Connect Wireless debugging first to run shell diagnostics.")
            return
        }
        if (diagnosticsExecutor.isShutdown) return
        AlertDialog.Builder(this)
            .setTitle("Run platform diagnostics?")
            .setMessage(
                "Collect device, network, shell and UHID access details, then create a temporary " +
                    "stationary UHID mouse to test whether its shell process survives Wireless debugging shutdown. " +
                    "It sends no input reports and self-destroys after at most 120 seconds. Cursor must be disabled."
            )
            .setPositiveButton("Run test") { _, _ -> collectPlatformDiagnostics() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun collectPlatformDiagnostics() {
        diagnosticsButton.isEnabled = false
        diagnosticsButton.text = "Collecting diagnostics…"
        diagnosticsExecutor.execute {
            val report = runCatching {
                val appReport = PlatformDiagnostics.appSnapshot(this)
                val shellReport = connection.runShellProbe(PlatformDiagnostics.shellSnapshotCommand())
                val probeReport = if (PlatformDiagnostics.hasPendingProbe(this)) {
                    PlatformDiagnostics.verifyProbe(this, connection)
                } else {
                    PlatformDiagnostics.startProbe(this, connection)
                }
                "Nomad Cursor platform diagnostics\n\n$appReport\nShell access probe:\n$shellReport\n" +
                    "Offline persistence test:\n$probeReport\n\n" +
                    "For the persistence test, turn Wireless debugging off (leave Wi-Fi state as desired), " +
                    "wait several seconds, optionally terminate Nomad Cursor, turn Wireless debugging on, " +
                    "reconnect, then run diagnostics again. Reboot ends the temporary process. " +
                    "The temporary mouse sends no reports and self-destroys after at most 120 seconds."
            }.getOrElse {
                "Diagnostics failed: ${DiagnosticLog.throwable(it)}"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                diagnosticsButton.isEnabled = true
                diagnosticsButton.text = if (PlatformDiagnostics.hasPendingProbe(this)) {
                    "Verify offline probe"
                } else {
                    "Run platform diagnostics"
                }
                showDiagnosticsReport(report)
            }
        }
    }

    private fun showDiagnosticsReport(report: String) {
        AlertDialog.Builder(this)
            .setTitle("Platform diagnostics")
            .setMessage(report)
            .setPositiveButton("Copy report") { _, _ ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(
                    ClipData.newPlainText("Nomad Cursor diagnostics", report)
                )
                showToast("Diagnostic report copied to clipboard.")
            }
            .setNeutralButton(if (PlatformDiagnostics.hasPendingProbe(this)) "Stop probe" else "Done") { _, _ ->
                if (PlatformDiagnostics.hasPendingProbe(this)) stopDiagnosticProbe()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun stopDiagnosticProbe() {
        if (!connectionVerified) {
            showToast("Reconnect Wireless debugging to stop the probe. It self-stops after 120 seconds.")
            return
        }
        diagnosticsButton.isEnabled = false
        diagnosticsExecutor.execute {
            val result = runCatching { PlatformDiagnostics.stopProbe(this, connection) }
                .getOrElse { "Could not stop diagnostic probe: ${DiagnosticLog.throwable(it)}" }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                diagnosticsButton.isEnabled = true
                diagnosticsButton.text = "Run platform diagnostics"
                showDiagnosticsReport(result)
            }
        }
    }

    private fun updateRuntimeUi() {
        if (!::cursorButton.isInitialized) return
        val snapshot = CursorModeService.runtimeSnapshot(this)
        val state = snapshot.state
        cursorButton.text = state.buttonLabel
        cursorButton.isEnabled = state.canToggle
        if (::cursorStatus.isInitialized) {
            cursorStatus.text = snapshot.status
        }
        val readiness = RecoveryReadiness.check(this)
        if (::recoveryStatus.isInitialized) {
            recoveryStatus.text = when (readiness) {
                RecoveryStatus.READY -> "Accessibility recovery · ready"
                RecoveryStatus.DISABLED -> "Accessibility recovery · needs enabling"
                RecoveryStatus.CONNECTING -> "Accessibility recovery · connecting…"
                RecoveryStatus.UNAVAILABLE -> "Accessibility recovery · unavailable"
            }
        }
        if (::recoveryButton.isInitialized) recoveryButton.visibility =
            if (readiness == RecoveryStatus.READY) View.GONE else View.VISIBLE
    }

    private fun requestQuickSettingsTile() {
        if (Build.VERSION.SDK_INT < 33) {
            showToast("Add Nomad Cursor from Quick Settings tile editing.")
            return
        }
        runCatching {
            val manager = getSystemService(StatusBarManager::class.java)
            manager.requestAddTileService(
                ComponentName(this, CursorTileService::class.java),
                getString(R.string.app_name),
                Icon.createWithResource(this, R.drawable.ic_cursor),
                Executor { command -> runOnUiThread(command) }
            ) { result ->
                if (result != StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED &&
                    result != StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
                ) showToast("The Quick Settings tile was not added.")
            }
        }.onFailure { showToast("Open Quick Settings and add Nomad Cursor from tile editing.") }
    }

    private fun setConnectionStatus(text: String) {
        if (::connectionStatus.isInitialized) connectionStatus.text = text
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
        internal const val WIRELESS_DEBUGGING_SETTING = "adb_wifi_enabled"
        private const val LOCAL_NETWORK_REQUEST = 22
        private const val NOTIFICATION_PERMISSION_REQUEST = 20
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
