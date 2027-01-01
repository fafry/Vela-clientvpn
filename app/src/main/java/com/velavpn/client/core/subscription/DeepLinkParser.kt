package com.velavpn.client.core.subscription

import com.velavpn.client.core.routing.RoutingProfileCodec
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

    private val DIRECT_PROXY_SCHEMES = listOf("vless://", "hy2://", "hysteria2://", "trojan://", "vmess://", "ss://", "wg://", "wireguard://", "amneziawg://", "awg://")

    private const val MAX_RECURSION_DEPTH = 4

    fun parseInput(raw: String, depth: Int = 0): ImportInput {
        if (depth >= MAX_RECURSION_DEPTH) {
            return ImportInput.Unknown("Link nesting limit exceeded")
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ImportInput.Unknown("Empty input")

        if (trimmed.startsWith("vela://routing", ignoreCase = true) ||
            trimmed.startsWith("happ://routing", ignoreCase = true) ||
            RoutingProfileCodec.isVelaRoutingJson(trimmed)
        ) {
            return ImportInput.RoutingProfile(trimmed)
        }

        if (trimmed.startsWith("myvpn://", ignoreCase = true)) {
            return parseMyVpnScheme(trimmed, depth)
        }

        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return ImportInput.RawSingBoxJson(trimmed)
        }

        if (ProxyUriParser.hasWireGuardConfBlock(trimmed)) {
            return ImportInput.DirectLinks(trimmed)
        }

        if (trimmed.startsWith("http://", ignoreCase = true)) {
            return ImportInput.Unknown("Поддерживается только HTTPS")
        }
        if (trimmed.startsWith("https://", ignoreCase = true)) {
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
            if (decoded.startsWith("http://", ignoreCase = true)) {
                return ImportInput.Unknown("Поддерживается только HTTPS")
            }
            if (decoded.startsWith("https://", ignoreCase = true)) {
                return ImportInput.SubscriptionUrl(decoded)
            }
        }

        return ImportInput.Unknown("Unsupported link or payload format")
    }

    data class ImportPreview(
        val typeLabel: String,
        val preview: String,
        val warning: String? = null,
    )

    fun describeForConfirmation(raw: String): ImportPreview {
        val trimmed = raw.trim()
        return when (val parsed = parseInput(trimmed)) {
            is ImportInput.RoutingProfile -> {
                val lower = trimmed.lowercase()
                if (RoutingProfileCodec.isVelaRoutingDataUri(trimmed) || RoutingProfileCodec.isVelaRoutingJson(trimmed)) {
                    val decoded = RoutingProfileCodec.decode(trimmed)
                    return decoded.fold(
                        onSuccess = { profile ->
                            ImportPreview(
                                typeLabel = "Профиль маршрутизации Vela",
                                preview = RoutingProfileCodec.formatPreview(profile),
                                warning = "Правила маршрутизации могут направлять трафик в обход VPN (Direct) или блокировать домены.",
                            )
                        },
                        onFailure = { err ->
                            ImportPreview(
                                typeLabel = "Ошибка профиля маршрутизации",
                                preview = err.message ?: "Некорректный формат профиля",
                                warning = "Импорт будет отклонён из-за ошибки валидации.",
                            )
                        },
                    )
                }
                val preview = when {
                    lower.startsWith("vela://routing/add/") || lower.startsWith("happ://routing/add/") -> {
                        val payload = trimmed.substringAfter("/add/").trim()
                        val decoded = runCatching {
                            String(SubscriptionDecryptor.decodeBase64Flexible(payload), Charsets.UTF_8)
                        }.getOrNull()
                        if (!decoded.isNullOrBlank()) {
                            decoded.take(220) + if (decoded.length > 220) "…" else ""
                        } else {
                            trimmed.take(220)
                        }
                    }
                    else -> trimmed.take(220) + if (trimmed.length > 220) "…" else ""
                }
                ImportPreview(
                    typeLabel = "Профиль маршрутизации",
                    preview = preview,
                    warning = "Правила маршрутизации могут направлять трафик в обход VPN (Direct) или блокировать домены.",
                )
            }
            is ImportInput.SubscriptionUrl -> ImportPreview(
                typeLabel = if (parsed.isEncrypted) "Зашифрованная подписка" else "Подписка по URL",
                preview = parsed.url.take(220) + if (parsed.url.length > 220) "…" else "",
                warning = "Приложение выполнит запрос по указанному адресу для загрузки серверов.",
            )
            is ImportInput.EncryptedPayload -> ImportPreview(
                typeLabel = "Зашифрованная подписка",
                preview = parsed.rawPayload.take(160) + if (parsed.rawPayload.length > 160) "…" else "",
            )
            is ImportInput.DirectLinks -> {
                val lines = parsed.rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val first = lines.firstOrNull().orEmpty().take(120)
                val preview = if (lines.size > 1) "$first\n(+ ещё ${lines.size - 1})" else first
                ImportPreview(
                    typeLabel = "Прокси-узлы (${lines.size})",
                    preview = preview,
                )
            }
            is ImportInput.RawSingBoxJson -> ImportPreview(
                typeLabel = "JSON-профиль",
                preview = parsed.jsonText.take(200) + if (parsed.jsonText.length > 200) "…" else "",
            )
            is ImportInput.Unknown -> ImportPreview(
                typeLabel = "Неизвестная ссылка",
                preview = "${parsed.reason}\n${trimmed.take(140)}",
            )
        }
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
            val decoded = runCatching { URLDecoder.decode(afterPrefix.replace("+", "%2B"), "UTF-8") }.getOrDefault(afterPrefix).trim()
            return when {
                decoded.startsWith("http://", true) -> ImportInput.Unknown("Поддерживается только HTTPS")
                decoded.startsWith("https://", true) -> ImportInput.SubscriptionUrl(decoded)
                else -> parseInput(decoded, depth + 1)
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
            ?.let { runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrNull() }
            ?.trim()

        if (!urlParam.isNullOrBlank()) {
            return parseInput(urlParam, depth + 1)
        }

        return ImportInput.Unknown("Unrecognized myvpn:// link: $uriStr")
    }
}
