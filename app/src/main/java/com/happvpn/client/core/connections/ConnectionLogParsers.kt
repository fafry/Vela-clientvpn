package com.happvpn.client.core.connections

import com.happvpn.client.core.nativebridge.RustCoreBridge
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

fun isLoopbackHost(host: String): Boolean {
    val h = host.trim().lowercase()
    return h == "127.0.0.1" ||
        h == "localhost" ||
        h == "::1" ||
        h == "[::1]" ||
        h == "0.0.0.0"
}

/**
 * Classifies Xray / sing-box outbound tags strictly without misclassifying proxy tags
 * that contain substrings like `proxy-ankpwsqenz-liberty-nodes-online-direct`.
 */
fun classifyOutboundTag(rawTag: String, rejected: Boolean = false): String {
    if (rejected) return "BLOCK"
    val lower = rawTag.trim().lowercase()
    if (lower.isEmpty()) return "PROXY"
    return when {
        lower == "dns" || lower == "dns-out" || lower == "hijack-dns" -> "DNS"
        lower == "direct" || lower == "direct-out" || lower == "freedom" || lower == "bypass" -> "DIRECT"
        lower == "block" || lower == "block-out" || lower == "blackhole" || lower == "reject" -> "BLOCK"
        else -> "PROXY"
    }
}

private fun stripBrackets(host: String): String {
    val trimmed = host.trim()
    return if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
        trimmed.substring(1, trimmed.length - 1)
    } else {
        trimmed
    }
}

private fun extractLastChainTag(bracketContent: String): String {
    return bracketContent.split("->", ">>", "=>")
        .lastOrNull()
        ?.trim()
        ?.trim('[', ']', '<', '>')
        .orEmpty()
}

object XrayAccessLogParser {

    // Examples:
    //   2026/12/07 21:00:00 from 127.0.0.1:51234 accepted tcp:youtube.com:443 [socks-in -> proxy]
    //   [21:00:00] [Xray] accepted udp:1.1.1.1:53 [socks-in >> dns-out]
    //   2026/12/07 21:00:00 rejected tcp:ads.example.com:443 [socks-in -> block]
    private val ACCESS_RE = Regex(
        """(accepted|rejected)\s+(tcp|udp):\s*(\[[^\]]+\]|[^\s:\[\]]+)(?::(\d+))?\s*(?:\[([^\]]*)\])?""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(line: String, timestamp: Long = System.currentTimeMillis()): ConnectionEvent? {
        val native = RustCoreBridge.parseXrayLogLineOutcome(line, timestamp)
        if (native is RustCoreBridge.NativeCallOutcome.Success) {
            return native.value
        }
        val m = ACCESS_RE.find(line) ?: return null
        val rejected = m.groupValues[1].equals("rejected", ignoreCase = true)
        val network = m.groupValues[2].uppercase()
        val host = stripBrackets(m.groupValues[3])
        if (host.isEmpty() || isLoopbackHost(host)) return null

        val port = m.groupValues[4].toIntOrNull() ?: 0
        val bracket = m.groupValues[5].trim()
        val rawTag = if (bracket.isNotEmpty()) extractLastChainTag(bracket) else ""

        return ConnectionEvent(
            id = 0L,
            host = host,
            port = port,
            network = network,
            outbound = classifyOutboundTag(rawTag, rejected),
            rawTag = rawTag.ifBlank { if (rejected) "block" else "proxy" },
            core = "Xray",
            timestamp = timestamp,
        )
    }
}

object SingBoxConnectionLogParser {

    private val TO_RE = Regex(
        """\bto\s+(\[[^\]]+\]|[^\s:\[\]]+):(\d+)""",
        RegexOption.IGNORE_CASE,
    )
    private val FALLBACK_HOST_PORT_RE = Regex(
        """(\[[^\]]+\]|[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}|(?:\d{1,3}\.){3}\d{1,3}):(\d+)""",
    )
    private val BRACKET_TAG_RE = Regex("""\[([^\]]+)\]""")
    private val ARROW_TAG_RE = Regex("""=>\s*([A-Za-z0-9_.\-]+)""")
    private val IGNORED_LOG_BRACKETS = setOf("sing-box", "xray", "app", "tun2socks")
    private val TIME_RE = Regex("""^\d{2}:\d{2}:\d{2}$|^\d+$""")

    fun parse(line: String, timestamp: Long = System.currentTimeMillis()): ConnectionEvent? {
        if (line.isBlank()) return null
        val lower = line.lowercase()
        val isConnectionLine = lower.contains("outbound connection") ||
            lower.contains("outbound packet connection") ||
            lower.contains("rejected") ||
            lower.contains("hijack-dns") ||
            lower.contains("connection to ")
        if (!isConnectionLine) return null

        val rejected = lower.contains("rejected") || lower.contains("reject")
        val rawTag = extractSingBoxTag(line).ifBlank {
            if (rejected) "block-out" else ""
        }
        if (rawTag.isEmpty()) return null

        val match = TO_RE.find(line) ?: FALLBACK_HOST_PORT_RE.find(line) ?: return null
        val host = stripBrackets(match.groupValues[1])
        if (host.isEmpty() || isLoopbackHost(host)) return null

        val port = match.groupValues[2].toIntOrNull() ?: 0
        val network = if (lower.contains("udp") || lower.contains("packet")) "UDP" else "TCP"

        return ConnectionEvent(
            id = 0L,
            host = host,
            port = port,
            network = network,
            outbound = classifyOutboundTag(rawTag, rejected),
            rawTag = rawTag,
            core = "sing-box",
            timestamp = timestamp,
        )
    }

    private fun extractSingBoxTag(line: String): String {
        ARROW_TAG_RE.find(line)?.let { return it.groupValues[1].trim() }
        val candidates = BRACKET_TAG_RE.findAll(line)
            .map { it.groupValues[1].trim() }
            .filter { tag ->
                tag.isNotEmpty() &&
                    tag.lowercase() !in IGNORED_LOG_BRACKETS &&
                    !TIME_RE.matches(tag) &&
                    !tag.equals("tun-in", ignoreCase = true)
            }
            .toList()
        return candidates.lastOrNull().orEmpty()
    }
}

object ClashConnectionsParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseConnectionsJson(
        jsonStr: String,
        timestamp: Long = System.currentTimeMillis(),
    ): List<ConnectionEvent> = parseConnectionsWithIds(jsonStr, timestamp).map { it.second }

    fun parseConnectionsWithIds(
        jsonStr: String,
        timestamp: Long = System.currentTimeMillis(),
    ): List<Pair<String, ConnectionEvent>> {
        RustCoreBridge.parseSingBoxConnectionsOrNull(jsonStr, timestamp)?.let { return it }
        if (jsonStr.isBlank()) return emptyList()
        val root = runCatching { json.parseToJsonElement(jsonStr).jsonObject }.getOrNull() ?: return emptyList()
        val connections = root["connections"] as? JsonArray ?: return emptyList()

        val result = ArrayList<Pair<String, ConnectionEvent>>(connections.size)
        for (elem in connections) {
            val obj = elem as? JsonObject ?: continue
            val connId = (obj["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val meta = obj["metadata"] as? JsonObject ?: continue

            val hostRaw = (meta["host"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
            val ipRaw = (meta["destinationIP"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
            val host = stripBrackets(if (hostRaw.isNotBlank()) hostRaw else ipRaw)
            if (host.isEmpty() || isLoopbackHost(host)) continue

            val port = (meta["destinationPort"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                ?: (meta["port"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                ?: 0
            val network = ((meta["network"] as? JsonPrimitive)?.contentOrNull ?: "tcp").uppercase()
            val chains = obj["chains"] as? JsonArray
            val rawTag = (chains?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.trim()
                ?: (chains?.lastOrNull() as? JsonPrimitive)?.contentOrNull?.trim()
                ?: (obj["rule"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: "proxy-out"

            val event = ConnectionEvent(
                id = 0L,
                host = host,
                port = port,
                network = network,
                outbound = classifyOutboundTag(rawTag),
                rawTag = rawTag,
                core = "sing-box",
                timestamp = timestamp,
            )
            result.add(connId to event)
        }
        return result
    }
}
