package com.denartes.nomad.cursor

data class AdbEndpoint(val port: Int, val discoveredAtMillis: Long) {
    init {
        require(port in 1..65535)
    }
}
