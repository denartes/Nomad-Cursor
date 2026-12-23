package com.denartes.nomad.cursor

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.trinadhthatakula.wadb.Wadb
import java.util.concurrent.Executors

// Follows Nomad DEX's notification reply service lifecycle; pairing is local through WADB.
class PairingReplyService : Service() {
    private val worker = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(
            PairingNotification.NOTIFICATION_ID,
            PairingNotification.progress(this, "Submitting wireless debugging pairing code…"),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        )
        val code = intent?.let(PairingNotification::readCode)
        val port = intent?.getIntExtra(PairingNotification.EXTRA_PORT, -1) ?: -1
        val discoveredAt = intent?.getLongExtra(PairingNotification.EXTRA_DISCOVERED_AT, 0) ?: 0
        if (intent?.action != PairingNotification.ACTION_PAIR ||
            code == null || !code.matches(Regex("\\d{6}")) ||
            port !in 1..65535 || discoveredAt <= 0 ||
            System.currentTimeMillis() - discoveredAt !in 0..120_000L
        ) {
            fail(startId, "Pairing reply expired. Reopen Android's pairing dialog and request a new code.")
            return START_NOT_STICKY
        }
        worker.execute {
            runCatching {
                Wadb.pair(port = port, pairingCode = code, identityName = IDENTITY, displayName = "Nomad Cursor")
            }.onSuccess {
                DiagnosticLog.add(this, "Wireless debugging paired through notification input; code omitted.")
                PairingNotification.cancel(this)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                )
            }.onFailure { failure ->
                val detail = DiagnosticLog.throwable(failure).replace(code, "[redacted]")
                DiagnosticLog.add(this, "Wireless debugging pairing failed: $detail")
                fail(startId, "Pairing failed. Open Nomad Cursor and retry with a fresh code.")
            }
        }
        return START_NOT_STICKY
    }

    private fun fail(startId: Int, text: String) {
        PairingNotification.cancel(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        DiagnosticLog.add(this, text)
        stopSelf(startId)
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val IDENTITY = "nomad-cursor"
    }
}
