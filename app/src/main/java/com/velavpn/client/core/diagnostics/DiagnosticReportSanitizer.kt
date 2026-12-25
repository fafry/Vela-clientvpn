package com.velavpn.client.core.diagnostics

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure sanitizer that redacts secrets, credentials, proxy URIs, UUIDs, auth headers,
 * and subscription URL paths/queries before diagnostic reports are copied or shared.
 */
object DiagnosticReportSanitizer {

    const val REDACTED = "<REDACTED>"

    private val PROXY_URI_REGEX = Regex(
        """\b((?:vless|vmess|trojan|ss|hy2|hysteria2|wg|wireguard|amneziawg|awg|vela|happ)://)[^\s"'<>)\],;]+""",
        setOf(RegexOption.IGNORE_CASE),
    )

    private val AUTH_HEADER_REGEX = Regex(
        """(?i)(\b(?:Proxy-)?Authorization\s*:\s*)(?:Bearer\s+|Basic\s+|Digest\s+)?[^\r\n,;]+""",
    )

    private val UUID_REGEX = Regex(
        """\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""",
    )

    private const val SENSITIVE_KEYS =
        "password|passwd|secret|secretKey|secret_key|token|auth|pbk|sid|spx|privateKey|private_key|presharedkey|presharedKey|preshared_key|pre_shared_key|peer_public_key|publickey|key|hwid|passphrase"

    private val JSON_SECRET_REGEX = Regex(
        """("(?i)(?:$SENSITIVE_KEYS)"\s*:\s*)"(?:\\.|[^"\\])*"""",
    )

    private val KV_SECRET_REGEX = Regex(
        """(?i)(\b(?:$SENSITIVE_KEYS)\s*[=:]\s*)([^\s&"',;}\])]+)""",
    )

    private val HTTP_URL_REGEX = Regex(
        """\b(https?://)([^/\s"'<>?#]+)(/[^\s"'<>)]*|\?[^\s"'<>)]*)""",
        setOf(RegexOption.IGNORE_CASE),
    )

    private val DIAGNOSTIC_SAFE_URL_PATHS = setOf(
        "api.ipify.org" to "/",
        "api6.ipify.org" to "/",
        "cp.cloudflare.com" to "/generate_204",
        "www.gstatic.com" to "/generate_204",
        "1.1.1.1" to "/cdn-cgi/trace",
    )

    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return raw
        var out = raw
        // 1. Redact full proxy/deep-link URIs before generic URL or kv passes.
        out = PROXY_URI_REGEX.replace(out) { m -> "${m.groupValues[1]}$REDACTED" }
        // 2. Redact Authorization / Proxy-Authorization headers (full value to end of line/separator).
        out = AUTH_HEADER_REGEX.replace(out) { m -> "${m.groupValues[1]}$REDACTED" }
        // 3. Redact UUIDs anywhere in the text.
        out = UUID_REGEX.replace(out, REDACTED)
        // 4. Redact JSON-quoted sensitive fields.
        out = JSON_SECRET_REGEX.replace(out) { m -> """${m.groupValues[1]}"$REDACTED"""" }
        // 5. Redact key=value / key: value sensitive parameters (skip already-redacted values).
        out = KV_SECRET_REGEX.replace(out) { m ->
            val value = m.groupValues[2]
            if (value == REDACTED || value == "\"$REDACTED\"") m.value else "${m.groupValues[1]}$REDACTED"
        }
        // 6. Redact HTTP(S) subscription URL paths and query strings, preserving host and safe probe paths.
        out = HTTP_URL_REGEX.replace(out) { m ->
            val scheme = m.groupValues[1]
            val host = m.groupValues[2]
            val pathAndQuery = m.groupValues[3]
            val hasQueryOrFragment = pathAndQuery.contains('?') || pathAndQuery.contains('#')
            val isSafeDiagnosticProbe = !hasQueryOrFragment &&
                DIAGNOSTIC_SAFE_URL_PATHS.contains(host.lowercase() to pathAndQuery)
            when {
                isSafeDiagnosticProbe -> m.value
                pathAndQuery.startsWith("?") -> "$scheme$host/?$REDACTED"
                else -> "$scheme$host/$REDACTED"
            }
        }
        return out
    }

    fun buildReport(
        snapshot: DiagnosticsSnapshot,
        logs: List<String>,
        maxLogLines: Int = 80,
    ): String {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
        val ts = if (snapshot.ranAtMs > 0L) dateFmt.format(Date(snapshot.ranAtMs)) else "not run yet"
        val sb = StringBuilder()
        sb.appendLine("=== Vela VPN Network Diagnostics Report ===")
        sb.appendLine("Generated: $ts")
        sb.appendLine()
        sb.appendLine("[Summary]")
        for ((label, value) in snapshot.summaryLines) {
            sb.appendLine("$label: $value")
        }
        sb.appendLine()
        sb.appendLine("[Checks]")
        for (check in snapshot.checks) {
            val rtt = check.latencyMs?.let { " (${it} ms)" }.orEmpty()
            sb.appendLine("- [${check.status.name}] ${check.title}: ${check.summary}$rtt")
            if (check.detail.isNotBlank()) {
                sb.appendLine("  ${check.detail}")
            }
        }
        sb.appendLine()
        sb.appendLine("[Recent VPN Logs (last $maxLogLines)]")
        val tail = logs.takeLast(maxLogLines)
        if (tail.isEmpty()) {
            sb.appendLine("(no logs)")
        } else {
            for (line in tail) {
                sb.appendLine(line)
            }
        }
        return sanitize(sb.toString())
    }
}
