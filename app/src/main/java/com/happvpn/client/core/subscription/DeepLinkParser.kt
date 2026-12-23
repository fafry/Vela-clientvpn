package com.happvpn.client.core.subscription

import java.net.URI
import java.net.URLDecoder

sealed interface ImportInput {
    data class SubscriptionUrl(val url: String, val isEncrypted: Boolean = false) : ImportInput
    data class EncryptedPayload(val rawPayload: String) : ImportInput
    data class DirectLinks(val rawText: String) : ImportInput
    data class RawSingBoxJson(val jsonText: String) : ImportInput
    data class RoutingProfile(val rawUriOrJson: String) : ImportInput
    data class Unknown(val reason: String) : ImportInput
}

object DeepLinkParser {

    private val DIRECT_PROXY_SCHEMES = listOf("vless://", "hy2://", "hysteria2://", "trojan://", "vmess://", "ss://")

    private const val MAX_RECURSION_DEPTH = 4

    fun parseInput(raw: String, depth: Int = 0): ImportInput {
        if (depth >= MAX_RECURSION_DEPTH) {
            return ImportInput.Unknown("Link nesting limit exceeded")
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ImportInput.Unknown("Empty input")

        if (trimmed.startsWith("vela://routing", ignoreCase = true) ||
            trimmed.startsWith("happ://routing", ignoreCase = true)
        ) {
            return ImportInput.RoutingProfile(trimmed)
        }

        if (trimmed.startsWith("myvpn://", ignoreCase = true)) {
            return parseMyVpnScheme(trimmed, depth)
        }

        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return ImportInput.RawSingBoxJson(trimmed)
        }

        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return ImportInput.SubscriptionUrl(trimmed)
        }

        if (DIRECT_PROXY_SCHEMES.any { trimmed.lowercase().startsWith(it) } ||
            trimmed.lines().any { line ->
                val l = line.trim().lowercase()
                DIRECT_PROXY_SCHEMES.any { l.startsWith(it) }
            }
        ) {
            return ImportInput.DirectLinks(trimmed)
        }

        // Try base64-decoded proxy links or URL
        val decoded = runCatching {
            String(SubscriptionDecryptor.decodeBase64Flexible(trimmed), Charsets.UTF_8).trim()
        }.getOrNull()

        if (!decoded.isNullOrBlank()) {
            if (decoded.startsWith("{")) return ImportInput.RawSingBoxJson(decoded)
            if (DIRECT_PROXY_SCHEMES.any { decoded.lowercase().contains(it) }) {
                return ImportInput.DirectLinks(decoded)
            }
            if (decoded.startsWith("http://", ignoreCase = true) || decoded.startsWith("https://", ignoreCase = true)) {
                return ImportInput.SubscriptionUrl(decoded)
            }
        }

        return ImportInput.Unknown("Unsupported link or payload format")
    }

    private fun parseMyVpnScheme(uriStr: String, depth: Int): ImportInput {
        val lower = uriStr.lowercase()
        if (lower.startsWith("myvpn://crypt/")) {
            val decrypted = runCatching { SubscriptionDecryptor.decryptReference(uriStr) }.getOrNull()
            if (!decrypted.isNullOrBlank()) {
                return when (val inner = parseInput(decrypted, depth + 1)) {
                    is ImportInput.SubscriptionUrl -> inner.copy(isEncrypted = true)
                    else -> inner
                }
            }
            return ImportInput.EncryptedPayload(uriStr)
        }

        if (lower.startsWith("myvpn://add/")) {
            val afterPrefix = uriStr.substring("myvpn://add/".length)
            val decoded = runCatching { URLDecoder.decode(afterPrefix, "UTF-8") }.getOrDefault(afterPrefix).trim()
            return if (decoded.startsWith("http://", true) || decoded.startsWith("https://", true)) {
                ImportInput.SubscriptionUrl(decoded)
            } else {
                parseInput(decoded, depth + 1)
            }
        }

        // Also support myvpn://import?url=<encoded> (manual rawQuery fallback if URI rejects unencoded chars)
        val uri = runCatching { URI(uriStr) }.getOrNull()
        val rawQuery = uri?.rawQuery ?: uriStr.substringAfter('?', missingDelimiterValue = "")
            .substringBefore('#')
            .takeIf { it.isNotEmpty() }
        val urlParam = rawQuery
            ?.split("&")
            ?.firstOrNull { it.startsWith("url=", ignoreCase = true) }
            ?.substringAfter("=")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
            ?.trim()

        if (!urlParam.isNullOrBlank()) {
            return parseInput(urlParam, depth + 1)
        }

        return ImportInput.Unknown("Unrecognized myvpn:// link: $uriStr")
    }
}
