package com.nuvio.app.features.profiles

internal expect object ProfilePinCrypto {
    fun sha256Hex(value: String): String

    /** [byteCount] cryptographically secure random bytes, hex-encoded. */
    fun secureRandomHex(byteCount: Int): String
}
