package com.velavpn.client.core.subscription

import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Decryption hook for custom encrypted subscription payloads (`myvpn://crypt/...`
 * or `AES256GCM:` envelope).
 *
 * Supported formats:
 * 1) Plain URL or body inside `myvpn://crypt/base64:<base64_utf8>`
 * 2) Legacy AES-256-GCM envelope: `AES256GCM:<base64(iv_12bytes || ciphertext || gcm_tag_16bytes)>`
 *    (optionally prefixed with `myvpn://crypt/`).
 * 3) Pass-through for standard unencrypted payloads.
 *
 * Legacy key derivation contract (kept unchanged for compatibility with existing
 * encrypted subscriptions and third-party generators):
 * - `keyBytes = SHA-256(UTF-8(passphrase))` (32 bytes / AES-256 key, no salt or stretching).
 * - Cipher: `AES/GCM/NoPadding`, random 12-byte IV, 128-bit authentication tag, no AAD.
 * - Because no slow KDF is applied, callers/providers **must** supply high-entropy keys
 *   (at least 128 bits of randomness, e.g. 22+ Base64URL chars or 32+ hex chars), never
 *   short human-memorized passwords.
 *
 * Security invariant: neither `keySeed` nor the decrypted payload is ever logged by this class.
 */
object SubscriptionDecryptor {

    private const val CRYPT_PREFIX = "myvpn://crypt/"
    private const val AES_PREFIX = "AES256GCM:"

    fun isEncryptedReference(input: String): Boolean {
        val trimmed = input.trim()
        return trimmed.startsWith(CRYPT_PREFIX, ignoreCase = true) ||
            trimmed.startsWith(AES_PREFIX, ignoreCase = true)
    }

    fun decryptReference(input: String, keySeed: String? = null): String {
        val trimmed = input.trim()
        if (!trimmed.startsWith(CRYPT_PREFIX, ignoreCase = true)) {
            return decryptPayload(trimmed, keySeed)
        }
        val payload = trimmed.substring(CRYPT_PREFIX.length).trim()
        if (payload.startsWith("base64:", ignoreCase = true)) {
            val encoded = payload.substringAfter(":")
            return String(decodeBase64Flexible(encoded), Charsets.UTF_8).trim()
        }
        return decryptPayload(payload, keySeed)
    }

    fun decryptPayload(rawBody: String, keySeed: String? = null): String {
        val trimmed = rawBody.trim()
        if (!trimmed.startsWith(AES_PREFIX, ignoreCase = true)) {
            return trimmed
        }
        val secret = keySeed?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Encrypted subscription requires a decryption key")
        val blob = decodeBase64Flexible(trimmed.substring(AES_PREFIX.length).trim())
        require(blob.size > 12) { "Encrypted subscription payload is truncated" }

        val iv = blob.copyOfRange(0, 12)
        val ciphertext = blob.copyOfRange(12, blob.size)
        val keyBytes = MessageDigest.getInstance("SHA-256")
            .digest(secret.toByteArray(Charsets.UTF_8))

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    internal fun decodeBase64Flexible(input: String): ByteArray {
        val cleaned = input
            .replace(Regex("\\s+"), "")
            .replace('-', '+')
            .replace('_', '/')
            .trimEnd('=')
        val padLen = (4 - (cleaned.length % 4)) % 4
        val padded = cleaned + "=".repeat(padLen)
        return Base64.getDecoder().decode(padded)
    }
}
