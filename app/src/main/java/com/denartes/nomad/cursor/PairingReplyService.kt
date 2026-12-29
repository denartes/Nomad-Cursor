package com.denartes.nomad.cursor

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper

class PairingReplyService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var processing = false
    private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (processing) return START_NOT_STICKY

        startForeground(
            PairingNotification.NOTIFICATION_ID,
            PairingNotification.foregroundNotification(this, "Submitting Wireless debugging pairing code…")
        )
        if (intent?.action != PairingNotification.ACTION_PAIR) {
            finish()
            return START_NOT_STICKY
        }

        val code = PairingNotification.readCode(intent)
        val port = intent.getIntExtra(PairingNotification.EXTRA_PAIRING_PORT, -1)
        val discoveredAt = intent.getLongExtra(PairingNotification.EXTRA_PAIRING_DISCOVERED_AT, 0L)
        if (code == null || code.length != 6 || code.any { it !in '0'..'9' } ||
            port !in 1..65535 || discoveredAt <= 0L
        ) {
            reportFailure(
                "Pairing reply was incomplete or expired. Keep the Android pairing dialog open and submit its current six-digit code."
            )
            return START_NOT_STICKY
        }

        processing = true
        DiagnosticLog.add(this, "Wireless debugging pairing reply received for local endpoint port=$port.")
        val connection = AdbPrivilegedConnection(this) {}
        connection.pair(code, AdbEndpoint(port, discoveredAt)) { result ->
            connection.close()
            mainHandler.post {
                result.onSuccess {
                    DiagnosticLog.add(this, "Wireless debugging pairing completed; pairing code omitted.")
                    PairingNotification.cancel(this)
                    startActivity(
                        Intent(this, MainActivity::class.java).apply {
                            action = PairingNotification.ACTION_RESUME
                            putExtra(MainActivity.EXTRA_PAIRING_SUCCEEDED, true)
                            addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                            )
                        }
                    )
                    finish()
                }.onFailure { failure ->
                    reportFailure(
                        "Wireless debugging pairing failed: ${FailureDetails.describe("Pairing", failure, code)}. " +
                            "Keep the pairing dialog open, request a fresh code, then retry."
                    )
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun reportFailure(message: String) {
        DiagnosticLog.add(this, "Wireless debugging pairing failed: $message")
        stopForeground(STOP_FOREGROUND_REMOVE)
        PairingNotification.show(
            this,
            StartupStage.FAILED,
            includePairingInput = false,
            alertAgain = true,
            message = "Pairing failed. Open Nomad Cursor to retry with a fresh six-digit code."
        )
        stopSelf(latestStartId)
    }

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(latestStartId)
    }
}
