package com.velavpn.client.core.subscription

import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Decryption hook for custom encrypted subscription payloads (`myvpn://crypt/...`
 * or `happ://crypt...` / AES-256-GCM envelope).
 *
 * Supported formats:
 * 1) Plain URL inside `myvpn://crypt/base64:<url_or_body>`
 * 2) Custom AES-256-GCM payload: `AES256GCM:<base64(iv_12bytes + ciphertext_with_tag)>`
 *    when a shared key or pass-phrase is provided.
 * 3) Pass-through for standard unencrypted payloads.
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
