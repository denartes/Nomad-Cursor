package com.denartes.nomad.cursor

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.provider.Settings

enum class RecoveryStatus { DISABLED, CONNECTING, READY, UNAVAILABLE }

object RecoveryReadiness {
    fun classify(enabled: Boolean, connected: Boolean, keyFiltering: Boolean): RecoveryStatus = when {
        !enabled -> RecoveryStatus.DISABLED
        !connected || !keyFiltering -> RecoveryStatus.CONNECTING
        else -> RecoveryStatus.READY
    }

    fun check(context: Context, logFailure: Boolean = false): RecoveryStatus {
        val expected = ComponentName(context, MotionObservationService::class.java)
        var details = "component=${expected.flattenToShortString()}"
        val status = try {
            val enabled = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty().split(':').any { ComponentName.unflattenFromString(it) == expected }
            details += ", enabledInSettings=$enabled"
            if (!enabled) {
                RecoveryStatus.DISABLED
            } else {
                val response = context.contentResolver.call(
                    Uri.parse("content://${context.packageName}.recovery-status"),
                    RecoveryStatusProvider.METHOD_STATUS, null, null
                ) ?: error("Recovery status provider returned no response")
                val connected = response.getBoolean(RecoveryStatusProvider.KEY_CONNECTED)
                val keyFiltering = response.getBoolean(RecoveryStatusProvider.KEY_KEY_FILTERING)
                details += ", connected=$connected, keyFiltering=$keyFiltering"
                classify(enabled, connected, keyFiltering)
            }
        } catch (error: Exception) {
            details += ", error=${DiagnosticLog.throwable(error)}"
            RecoveryStatus.UNAVAILABLE
        }
        if (logFailure && status != RecoveryStatus.READY) {
            DiagnosticLog.add(context, "Recovery readiness=$status: $details")
        }
        return status
    }
}
