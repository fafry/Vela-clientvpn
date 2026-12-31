package com.velavpn.client.core.vpn

import java.net.URI

/**
 * Strict validator for user-configured DNS endpoints (DoH, DoQ, DoT, or raw IPv4/IPv6).
 * Rejects plain `http://`, localhost/loopback leaks, `*+local` schemes, and malformed strings.
 */
object DnsConfigValidator {

    private val IPV4_RE = Regex(
        """^(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(\.(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)){3}$"""
    )

    private val ALLOWED_SCHEMES = setOf("https", "quic", "tls")

    data class ValidationResult(
        val isValid: Boolean,
        val normalized: String = "",
        val errorMessage: String? = null,
    )

    fun validate(rawInput: String): ValidationResult {
        val value = rawInput.trim()
        if (value.isEmpty()) {
            return ValidationResult(false, errorMessage = "Введите адрес DNS-сервера")
        }
        if (value.any { it.isWhitespace() }) {
            return ValidationResult(false, errorMessage = "Адрес DNS не должен содержать пробелы")
        }
        if (value.equals("localhost", ignoreCase = true) || value.endsWith(".localhost", ignoreCase = true)) {
            return ValidationResult(false, errorMessage = "localhost запрещён во избежание утечки DNS")
        }
        if (value.contains("+local", ignoreCase = true)) {
            return ValidationResult(false, errorMessage = "Схемы +local запрещены (утечка DNS мимо VPN)")
        }
        if (IPV4_RE.matches(value)) {
            if (isDisallowedIpLiteral(value)) {
                return ValidationResult(false, errorMessage = "Loopback и unspecified IP запрещены для DNS")
            }
            return ValidationResult(true, normalized = value)
        }
        if (isValidIpv6Literal(value)) {
            val normalizedV6 = value.removeSurrounding("[", "]")
            if (isDisallowedIpLiteral(normalizedV6)) {
                return ValidationResult(false, errorMessage = "Loopback и unspecified IP запрещены для DNS")
            }
            return ValidationResult(true, normalized = normalizedV6)
        }
        val uri = runCatching { URI(value) }.getOrNull()
            ?: return ValidationResult(false, errorMessage = "Некорректный формат URL DNS")
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme == "http") {
            return ValidationResult(false, errorMessage = "Небезопасный http:// запрещён; используйте https://, quic:// или tls://")
        }
        if (scheme !in ALLOWED_SCHEMES) {
            return ValidationResult(false, errorMessage = "Поддерживаются https://, quic://, tls:// или IPv4/IPv6")
        }
        val host = uri.host?.trim()?.removeSurrounding("[", "]").orEmpty()
        if (
            host.isEmpty() ||
            host.equals("localhost", ignoreCase = true) ||
            host.endsWith(".localhost", ignoreCase = true) ||
            isDisallowedIpLiteral(host)
        ) {
            return ValidationResult(false, errorMessage = "Некорректный хост DNS-сервера")
        }
        if (uri.port != -1 && uri.port !in 1..65535) {
            return ValidationResult(false, errorMessage = "Некорректный порт DNS-сервера")
        }
        return ValidationResult(true, normalized = value)
    }

    fun isValid(rawInput: String): Boolean = validate(rawInput).isValid

    private fun isDisallowedIpLiteral(raw: String): Boolean {
        val clean = raw.trim().removeSurrounding("[", "]")
        if (clean.startsWith("127.") || clean == "0.0.0.0") return true
        if (clean == "::1" || clean == "0:0:0:0:0:0:0:1" || clean == "::" || clean == "0:0:0:0:0:0:0:0") return true
        return false
    }

    private fun isValidIpv6Literal(raw: String): Boolean {
        val clean = raw.removeSurrounding("[", "]")
        if (!clean.contains(':') || clean.count { it == ':' } > 7) return false
        if (clean.contains(":::")) return false
        val hexAndColon = clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
        if (!hexAndColon) return false
        return clean.split(':').filter { it.isNotEmpty() }.all { it.length <= 4 || IPV4_RE.matches(it) }
    }
}
