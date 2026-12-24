package com.denartes.nomad.cursor

data class AdbEndpoint(
    val port: Int,
    val discoveredAtMillis: Long,
    val manualFallback: Boolean = false
) {
    init {
        require(port in 1..65535)
    }

    companion object {
        fun select(
            discoveredPort: Int?,
            manualFallbackPort: Int?,
            discoveredAtMillis: Long
        ): AdbEndpoint? = when {
            discoveredPort in 1..65535 -> AdbEndpoint(discoveredPort!!, discoveredAtMillis)
            manualFallbackPort in 1..65535 -> AdbEndpoint(manualFallbackPort!!, discoveredAtMillis, true)
            else -> null
        }
    }
}
