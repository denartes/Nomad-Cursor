package com.denartes.nomad.cursor

import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import com.trinadhthatakula.wadb.Wadb
import com.trinadhthatakula.wadb.WadbSession
import java.io.Closeable
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Cursor's Wireless debugging lifecycle, adapted from Nomad DEX's
 * AdbPrivilegedConnection. Cursor's UHID shell is started by UhidBridge.
 */
class AdbPrivilegedConnection(
    context: Context,
    private val onStatus: (String) -> Unit
) : Closeable {
    private val appContext = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private val closed = AtomicBoolean(false)
    private val discoveryGeneration = AtomicLong()
    private val pairingPreferences =
        appContext.getSharedPreferences(PAIRING_PREFERENCES, Context.MODE_PRIVATE)
    private var pairingDiscovery: Closeable? = null
    private var connectionDiscovery: Closeable? = null
    @Volatile private var session: WadbSession? = null
    @Volatile private var manualPairingPort: Int? = readManualPort(MANUAL_PAIRING_PORT)
    @Volatile private var manualConnectionPort: Int? = readManualPort(MANUAL_CONNECTION_PORT)
    @Volatile private var pairingServiceAdvertised = false
    @Volatile private var connectionServiceAdvertised = false
    val isSupported: Boolean get() = Wadb.isSupported()
    @Volatile var wirelessDebuggingAdvertised = false
        private set
    @Volatile var pairingEndpoint: AdbEndpoint? = null
        private set
    @Volatile var connectionEndpoint: AdbEndpoint? = null
        private set
    val pairingPort: Int? get() = pairingEndpoint?.port
    val connectionPort: Int? get() = connectionEndpoint?.port
    val hasIdentity: Boolean
        get() = hasIdentity(appContext)
    val pairingEvidence: PairingEvidence
        get() = pairingEvidence(appContext)

    private fun identityFingerprint(): String? {
        if (!Wadb.isSupported() || !Wadb.hasIdentity(IDENTITY)) return null
        val certificate = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            .getCertificate("wadb.$IDENTITY") ?: return null
        return Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded)
        )
    }

    fun startDiscovery(allowManualFallback: Boolean = true) {
        if (closed.get()) return
        if (!Wadb.isSupported()) {
            onStatus("Wireless debugging pairing requires Android 12 or later.")
            return
        }
        manualPairingPort = readManualPort(MANUAL_PAIRING_PORT)
        manualConnectionPort = if (allowManualFallback) readManualPort(MANUAL_CONNECTION_PORT) else null
        val generation = discoveryGeneration.incrementAndGet()
        pairingEndpoint = null
        connectionEndpoint = null
        pairingServiceAdvertised = false
        connectionServiceAdvertised = false
        wirelessDebuggingAdvertised = false
        DiagnosticLog.add(appContext, "Wireless debugging mDNS discovery started generation=$generation.")
        runCatching { pairingDiscovery?.close() }
        runCatching { connectionDiscovery?.close() }
        try {
            pairingDiscovery = Wadb.discoverPairingPort(
                appContext,
                { port ->
                    if (generation != discoveryGeneration.get() || closed.get()) return@discoverPairingPort
                    pairingServiceAdvertised = port != null
                    wirelessDebuggingAdvertised = pairingServiceAdvertised || connectionServiceAdvertised
                    pairingEndpoint = AdbEndpoint.select(port, null, System.currentTimeMillis())
                    onStatus("PAIRING_ENDPOINT")
                },
                { failure ->
                    if (generation == discoveryGeneration.get()) {
                        DiagnosticLog.add(appContext, "Wireless debugging pairing mDNS failed: ${DiagnosticLog.throwable(failure)}")
                        onStatus("Pairing endpoint discovery failed.")
                    }
                },
                { failure ->
                    if (generation == discoveryGeneration.get()) {
                        DiagnosticLog.add(appContext, "Wireless debugging pairing service unresolved: ${DiagnosticLog.throwable(failure)}")
                        onStatus("Android pairing service is not currently advertised.")
                    }
                }
            )
            connectionDiscovery = Wadb.discoverConnectionPort(
                appContext,
                { port ->
                    if (generation != discoveryGeneration.get() || closed.get()) return@discoverConnectionPort
                    connectionServiceAdvertised = port != null
                    wirelessDebuggingAdvertised = pairingServiceAdvertised || connectionServiceAdvertised
                    connectionEndpoint = AdbEndpoint.select(port, manualConnectionPort, System.currentTimeMillis())
                    if (connectionEndpoint == null) {
                        runCatching { session?.close() }
                        session = null
                    }
                    onStatus(if (connectionEndpoint == null) "CONNECTION_ENDPOINT_LOST" else "CONNECTION_ENDPOINT")
                },
                { failure ->
                    if (generation == discoveryGeneration.get()) {
                        DiagnosticLog.add(appContext, "Wireless debugging connection mDNS failed: ${DiagnosticLog.throwable(failure)}")
                        onStatus("Connection endpoint discovery failed.")
                    }
                },
                { failure ->
                    if (generation == discoveryGeneration.get()) {
                        DiagnosticLog.add(appContext, "Wireless debugging connection service unresolved: ${DiagnosticLog.throwable(failure)}")
                        onStatus("Wireless debugging connection service lookup failed.")
                    }
                }
            )
        } catch (failure: Throwable) {
            DiagnosticLog.add(appContext, "Wireless debugging mDNS startup failed: ${DiagnosticLog.throwable(failure)}")
            onStatus("Could not start Wireless debugging discovery.")
        }
    }

    fun refreshManualPorts() {
        manualPairingPort = readManualPort(MANUAL_PAIRING_PORT)
        manualConnectionPort = readManualPort(MANUAL_CONNECTION_PORT)
        pairingEndpoint = null
        connectionEndpoint = null
    }

    fun pair(code: String, endpoint: AdbEndpoint?, onComplete: (Result<Unit>) -> Unit) {
        if (closed.get()) {
            onComplete(Result.failure(IllegalStateException("Wireless debugging connection is closed.")))
            return
        }
        if (!Wadb.isSupported()) {
            onComplete(Result.failure(IllegalStateException("Wireless ADB requires Android 12 or later.")))
            return
        }
        worker.execute {
            val result = runCatching {
                val selected = endpoint ?: error(
                    "No advertised pairing endpoint was attached to the notification. Keep Android's pairing dialog open and retry."
                )
                check(!selected.manualFallback) {
                    "Interactive pairing requires the Android-discovered pairing service."
                }
                DiagnosticLog.add(appContext, "Pairing exchange started on the discovered local endpoint.")
                val priorFingerprint = identityFingerprint()
                check(pairingPreferences.edit().remove(CONFIRMED_IDENTITY)
                    .putBoolean(PAIRING_FAILED, true).commit()) {
                    "Could not save pairing progress."
                }
                val paired = Wadb.pair(selected.port, code, IDENTITY, "Nomad Cursor")
                check(paired.deviceGuid.isNotBlank()) { "Pairing returned no device identity." }
                val fingerprint = identityFingerprint()
                    ?: error("Pairing completed, but the local ADB identity could not be verified.")
                check(priorFingerprint == null || priorFingerprint == fingerprint) {
                    "The local ADB identity changed during pairing. Pair again."
                }
                check(pairingPreferences.edit().putString(CONFIRMED_IDENTITY, fingerprint)
                    .putBoolean(PAIRING_FAILED, false).commit()) {
                    "Could not save confirmed pairing."
                }
                DiagnosticLog.add(appContext, "Wireless debugging pairing protocol confirmed.")
            }
            result.exceptionOrNull()?.let {
                DiagnosticLog.add(appContext, FailureDetails.describe("Wireless debugging pairing", it, code))
            }
            onComplete(result)
        }
    }

    fun connectAsync(endpoint: AdbEndpoint? = connectionEndpoint, onComplete: ((Result<Unit>) -> Unit)? = null) {
        if (closed.get()) {
            onComplete?.invoke(Result.failure(IllegalStateException("Wireless debugging connection is closed.")))
            return
        }

        if (!hasIdentity) {
            onComplete?.invoke(Result.failure(IllegalStateException("Pair Nomad Cursor in Wireless debugging first.")))
            return
        }
        val selected = endpoint ?: run {
            onComplete?.invoke(Result.failure(IllegalStateException("No Wireless debugging connection endpoint is available.")))
            return
        }
        worker.execute {
            val result = runCatching { ensureConnected(selected) }
            result.exceptionOrNull()?.let {
                DiagnosticLog.add(appContext, FailureDetails.describe("Wireless ADB connection at port ${selected.port}", it))
            }
            onComplete?.invoke(result)
        }
    }

    @Synchronized
    fun runShellProbe(command: String): String {
        val active = session ?: error("Wireless ADB shell is not connected.")
        val result = active.shell(command)
        return buildString {
            appendLine("ADB shell exit=${result.exitCode}")
            appendLine("ADB shell stdout:")
            appendLine(result.stdout)
            appendLine("ADB shell stderr:")
            appendLine(result.stderr)
        }
    }

    fun grantWirelessDebuggingManagement(onComplete: (Result<Unit>) -> Unit) {
        if (appContext.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            onComplete(Result.success(Unit))
            return
        }
        if (closed.get()) {
            onComplete(Result.failure(IllegalStateException("Wireless debugging connection is closed.")))
            return
        }
        worker.execute {
            val result = runCatching {
                val active = session ?: error("Wireless ADB shell is not connected.")
                val grant = active.shell(
                    "pm grant ${appContext.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}"
                )
                check(grant.exitCode == 0) {
                    "ADB shell could not grant WRITE_SECURE_SETTINGS: ${grant.stderr.ifBlank { grant.stdout }.take(500)}"
                }
                check(
                    appContext.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
                        PackageManager.PERMISSION_GRANTED
                ) {
                    "WRITE_SECURE_SETTINGS was not granted to Nomad Cursor."
                }
            }
            result.exceptionOrNull()?.let {
                DiagnosticLog.add(appContext, "Wireless debugging management permission setup failed: ${DiagnosticLog.throwable(it)}")
            }
            onComplete(result)
        }
    }

    @Synchronized
    private fun ensureConnected(endpoint: AdbEndpoint) {
        check(!closed.get()) { "Wireless debugging connection is closed." }
        val fingerprint = identityFingerprint() ?: error("The local ADB identity could not be verified.")
        check(pairingEvidence != PairingEvidence.IDENTITY_CHANGED) {
            "The local ADB identity changed since pairing. Pair again."
        }
        val current = session
        if (current != null) {
            runCatching { current.shell("id -u") }.onSuccess {
                if (it.stdout.trim() == "2000") return
            }
            runCatching { current.close() }
            session = null
        }
        DiagnosticLog.add(
            appContext,
            "Wireless ADB TLS connection attempt endpoint=127.0.0.1:${endpoint.port} manualFallback=${endpoint.manualFallback}."
        )
        val connected = Wadb.connect(endpoint.port, IDENTITY)
        try {
            check(fingerprint == identityFingerprint()) { "The local ADB identity changed during connection." }
            val uid = connected.shell("id -u").stdout.trim()
            check(uid == "2000") { "Expected Android shell UID 2000, but received $uid." }
            session = connected
        } catch (failure: Throwable) {
            runCatching { connected.close() }
            throw failure
        }
    }

    private fun readManualPort(key: String): Int? =
        appContext.getSharedPreferences(PORT_PREFERENCES, Context.MODE_PRIVATE)
            .getInt(key, 0)
            .takeIf { it in 1..65535 }

    @Synchronized
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        discoveryGeneration.incrementAndGet()
        worker.shutdownNow()
        runCatching { pairingDiscovery?.close() }
        runCatching { connectionDiscovery?.close() }
        pairingDiscovery = null
        connectionDiscovery = null
        runCatching { session?.close() }
        session = null
    }

    companion object {
        const val IDENTITY = "nomad-cursor"
        const val PAIRING_PREFERENCES = "pairing_evidence"
        const val PORT_PREFERENCES = "troubleshooting_ports"
        const val MANUAL_PAIRING_PORT = "manual_pairing_port"
        const val MANUAL_CONNECTION_PORT = "manual_connection_port"
        private const val CONFIRMED_IDENTITY = "confirmed_identity"
        private const val PAIRING_FAILED = "pairing_failed"

        fun hasIdentity(context: Context): Boolean =
            runCatching { Wadb.isSupported() && Wadb.hasIdentity(IDENTITY) }.getOrDefault(false)

        fun pairingEvidence(context: Context): PairingEvidence {
            val preferences = context.applicationContext.getSharedPreferences(
                PAIRING_PREFERENCES,
                Context.MODE_PRIVATE
            )
            return PairingEvidence.from(
                hasIdentity(context),
                runCatching { identityFingerprint(context) }.getOrNull(),
                preferences.getString(CONFIRMED_IDENTITY, null),
                preferences.getBoolean(PAIRING_FAILED, false)
            )
        }

        fun requireUsableIdentity(context: Context): String {
            check(hasIdentity(context)) { "No persistent Nomad Cursor ADB identity exists." }
            val fingerprint = identityFingerprint(context)
                ?: error("The local ADB identity could not be verified.")
            check(pairingEvidence(context) != PairingEvidence.IDENTITY_CHANGED) {
                "The local ADB identity changed since pairing. Pair again."
            }
            check(pairingEvidence(context) != PairingEvidence.PAIRING_FAILED) {
                "The previous pairing attempt failed. Pair again before connecting."
            }
            return fingerprint
        }

        private fun identityFingerprint(context: Context): String? {
            if (!Wadb.isSupported() || !Wadb.hasIdentity(IDENTITY)) return null
            val certificate = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                .getCertificate("wadb.$IDENTITY") ?: return null
            return Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded)
            )
        }
    }
}
