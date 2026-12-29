package com.denartes.nomad.cursor

enum class PairingEvidence {
    NO_IDENTITY,
    UNKNOWN,
    PAIRING_FAILED,
    IDENTITY_CHANGED,
    CONFIRMED;

    val canAttemptConnection: Boolean
        get() = this == UNKNOWN || this == CONFIRMED

    companion object {
        fun from(
            identityPresent: Boolean,
            identityFingerprint: String?,
            recordedFingerprint: String?,
            failed: Boolean
        ): PairingEvidence = when {
            failed -> PAIRING_FAILED
            !identityPresent -> NO_IDENTITY
            identityFingerprint != null && recordedFingerprint == identityFingerprint -> CONFIRMED
            identityFingerprint != null && recordedFingerprint != null -> IDENTITY_CHANGED
            else -> UNKNOWN
        }
    }
}

object FailureDetails {
    fun describe(stage: String, failure: Throwable, redact: String? = null): String {
        val seen = mutableSetOf<Throwable>()
        val causes = mutableListOf<String>()
        var current: Throwable? = failure
        while (current != null && seen.add(current) && causes.size < 8) {
            val message = current.message?.let {
                if (redact.isNullOrEmpty()) it else it.replace(redact, "[redacted]")
            }
            causes.add(current.javaClass.simpleName + (message?.let { ": $it" } ?: ""))
            current = current.cause
        }
        return "$stage: ${causes.joinToString(" → ")}"
    }
}
