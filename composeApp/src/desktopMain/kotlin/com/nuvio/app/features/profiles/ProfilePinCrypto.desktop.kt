package com.nuvio.app.features.profiles

import java.security.MessageDigest
import java.security.SecureRandom

internal actual object ProfilePinCrypto {
    actual fun sha256Hex(value: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }

    actual fun secureRandomHex(byteCount: Int): String =
        ByteArray(byteCount)
            .also(SecureRandom()::nextBytes)
            .joinToString("") { byte -> "%02x".format(byte) }
}
