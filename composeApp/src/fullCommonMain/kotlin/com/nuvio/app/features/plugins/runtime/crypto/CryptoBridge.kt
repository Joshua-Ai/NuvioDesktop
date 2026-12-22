package com.nuvio.app.features.plugins.runtime.crypto

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import com.nuvio.app.features.plugins.runtime.host.HostModule
import com.nuvio.app.features.plugins.pluginDigestHex
import com.nuvio.app.features.plugins.pluginHmacHex
import com.nuvio.app.features.plugins.pluginBase64Encode
import com.nuvio.app.features.plugins.pluginBase64Decode
import com.nuvio.app.features.plugins.pluginUtf8ToHex
import com.nuvio.app.features.plugins.pluginHexToUtf8
import com.nuvio.app.features.plugins.pluginHexToByteArray
import com.nuvio.app.features.plugins.pluginGetRandomValues
import com.nuvio.app.features.plugins.pluginDigest
import com.nuvio.app.features.plugins.pluginHmac
import com.nuvio.app.features.plugins.pluginPbkdf2
import com.nuvio.app.features.plugins.pluginAesDecrypt
import com.nuvio.app.features.plugins.pluginAesEncrypt
import com.nuvio.app.features.plugins.pluginSign
import com.nuvio.app.features.plugins.pluginVerify

// Host crypto is callable in a tight JS loop; cap work/input sizes so one
// scraper cannot pin a plugin thread or OOM the app (Surface Go 2).
private const val MAX_RANDOM_BYTES = 64 * 1024
private const val MAX_PBKDF2_ITERATIONS = 600_000
private const val MAX_PBKDF2_KEY_BITS = 1024
private const val MAX_CRYPTO_INPUT_BYTES = 4 * 1024 * 1024
private const val MAX_CRYPTO_KEY_BYTES = 64 * 1024

private fun boundedHexBytes(hex: String, maxBytes: Int): ByteArray {
    require(hex.length <= maxBytes * 2 + 2) { "Plugin crypto input too large" }
    return pluginHexToByteArray(hex)
}

internal class CryptoBridge : HostModule {
    override fun register(runtime: QuickJs) {
        // Hex transport keeps binary data stable across the QuickJS/native bridge.
        runtime.function("__crypto_get_random_values_hex") { args ->
            val length = ((args.getOrNull(0) as? Number)?.toInt() ?: 0)
                .coerceIn(0, MAX_RANDOM_BYTES)
            pluginGetRandomValues(length).toHexString()
        }

        runtime.function("__crypto_digest_hex_raw") { args ->
            val algorithm = args.getOrNull(0)?.toString() ?: "SHA256"
            val data = boundedHexBytes(args.getOrNull(1)?.toString() ?: "", MAX_CRYPTO_INPUT_BYTES)
            pluginDigest(algorithm, data).toHexString()
        }

        runtime.function("__crypto_hmac_hex_raw") { args ->
            val algorithm = args.getOrNull(0)?.toString() ?: "SHA256"
            val key = boundedHexBytes(args.getOrNull(1)?.toString() ?: "", MAX_CRYPTO_KEY_BYTES)
            val data = boundedHexBytes(args.getOrNull(2)?.toString() ?: "", MAX_CRYPTO_INPUT_BYTES)
            pluginHmac(algorithm, key, data).toHexString()
        }

        runtime.function("__crypto_pbkdf2_hex") { args ->
            val password = boundedHexBytes(args.getOrNull(0)?.toString() ?: "", MAX_CRYPTO_KEY_BYTES)
            val salt = boundedHexBytes(args.getOrNull(1)?.toString() ?: "", MAX_CRYPTO_KEY_BYTES)
            val iterations = ((args.getOrNull(2) as? Number)?.toInt() ?: 1000)
                .coerceIn(1, MAX_PBKDF2_ITERATIONS)
            val keySizeBits = ((args.getOrNull(3) as? Number)?.toInt() ?: 256)
                .coerceIn(8, MAX_PBKDF2_KEY_BITS)
            val algorithm = args.getOrNull(4)?.toString() ?: "SHA256"
            pluginPbkdf2(password, salt, iterations, keySizeBits, algorithm).toHexString()
        }

        runtime.function("__crypto_aes_encrypt_hex") { args ->
            val mode = args.getOrNull(0)?.toString() ?: "AES-CBC"
            val key = boundedHexBytes(args.getOrNull(1)?.toString() ?: "", MAX_CRYPTO_KEY_BYTES)
            val iv = boundedHexBytes(args.getOrNull(2)?.toString() ?: "", MAX_CRYPTO_KEY_BYTES)
            val data = boundedHexBytes(args.getOrNull(3)?.toString() ?: "", MAX_CRYPTO_INPUT_BYTES)
            pluginAesEncrypt(mode, key, iv, data).toHexString()
        }

        runtime.function("__crypto_aes_decrypt_hex") { args ->
            val mode = args.getOrNull(0)?.toString() ?: "AES-CBC"
            val key = boundedHexBytes(args.getOrNull(1)?.toString() ?: "", MAX_CRYPTO_KEY_BYTES)
            val iv = boundedHexBytes(args.getOrNull(2)?.toString() ?: "", MAX_CRYPTO_KEY_BYTES)
            val data = boundedHexBytes(args.getOrNull(3)?.toString() ?: "", MAX_CRYPTO_INPUT_BYTES)
            pluginAesDecrypt(mode, key, iv, data).toHexString()
        }

        runtime.function("__crypto_sign_hex") { args ->
            val algorithm = args.getOrNull(0)?.toString() ?: ""
            val privateKey = boundedHexBytes(args.getOrNull(1)?.toString() ?: "", MAX_CRYPTO_KEY_BYTES)
            val data = boundedHexBytes(args.getOrNull(2)?.toString() ?: "", MAX_CRYPTO_INPUT_BYTES)
            pluginSign(algorithm, privateKey, data).toHexString()
        }

        runtime.function("__crypto_verify_hex") { args ->
            val algorithm = args.getOrNull(0)?.toString() ?: ""
            val publicKey = boundedHexBytes(args.getOrNull(1)?.toString() ?: "", MAX_CRYPTO_KEY_BYTES)
            val signature = boundedHexBytes(args.getOrNull(2)?.toString() ?: "", MAX_CRYPTO_KEY_BYTES)
            val data = boundedHexBytes(args.getOrNull(3)?.toString() ?: "", MAX_CRYPTO_INPUT_BYTES)
            pluginVerify(algorithm, publicKey, signature, data)
        }

        // --- Legacy Hex/String Bridges (Backward Compatibility) ---

        runtime.function("__crypto_digest_hex") { args ->
            val algorithm = args.getOrNull(0)?.toString() ?: "SHA256"
            val data = args.getOrNull(1)?.toString() ?: ""
            runCatching {
                require(data.length <= MAX_CRYPTO_INPUT_BYTES) { "Plugin crypto input too large" }; pluginDigestHex(algorithm, data)
            }.getOrDefault("")
        }

        runtime.function("__crypto_hmac_hex") { args ->
            val algorithm = args.getOrNull(0)?.toString() ?: "SHA256"
            val key = args.getOrNull(1)?.toString() ?: ""
            val data = args.getOrNull(2)?.toString() ?: ""
            runCatching {
                require(data.length <= MAX_CRYPTO_INPUT_BYTES) { "Plugin crypto input too large" }; pluginHmacHex(algorithm, key, data)
            }.getOrDefault("")
        }

        runtime.function("__crypto_base64_encode") { args ->
            val data = args.getOrNull(0)?.toString() ?: ""
            runCatching {
                require(data.length <= MAX_CRYPTO_INPUT_BYTES) { "Plugin crypto input too large" }; pluginBase64Encode(data)
            }.getOrDefault("")
        }

        runtime.function("__crypto_base64_decode") { args ->
            val data = args.getOrNull(0)?.toString() ?: ""
            runCatching {
                require(data.length <= MAX_CRYPTO_INPUT_BYTES) { "Plugin crypto input too large" }; pluginBase64Decode(data)
            }.getOrDefault("")
        }

        runtime.function("__crypto_utf8_to_hex") { args ->
            val data = args.getOrNull(0)?.toString() ?: ""
            runCatching {
                require(data.length <= MAX_CRYPTO_INPUT_BYTES) { "Plugin crypto input too large" }; pluginUtf8ToHex(data)
            }.getOrDefault("")
        }

        runtime.function("__crypto_hex_to_utf8") { args ->
            val data = args.getOrNull(0)?.toString() ?: ""
            runCatching {
                require(data.length <= MAX_CRYPTO_INPUT_BYTES) { "Plugin crypto input too large" }; pluginHexToUtf8(data)
            }.getOrDefault("")
        }
    }
}

private fun ByteArray.toHexString(): String =
    joinToString(separator = "") { byte ->
        byte.toUByte().toString(16).padStart(2, '0')
    }
