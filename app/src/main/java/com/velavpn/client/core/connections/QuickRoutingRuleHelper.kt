package com.velavpn.client.core.connections

import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity
import java.net.IDN

enum class QuickRuleAction(val routingAction: RoutingAction) {
    DIRECT(RoutingAction.DIRECT),
    PROXY(RoutingAction.PROXY),
    BLOCK(RoutingAction.BLOCK),
}

/**
 * Pure helper for 1-tap routing rule validation, normalization and conflict-free deduplication.
 * Never performs DNS lookups.
 */
object QuickRoutingRuleHelper {

    const val INVALID_TARGET_ERROR =
        "Некорректный адрес: укажите валидный домен, IPv4/IPv6 или CIDR."

    private const val MAX_DOMAIN_LENGTH = 253
    private const val MAX_LABEL_LENGTH = 63
    private val LABEL_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
    private val DIGITS_ONLY_REGEX = Regex("^\\d+$")
    private val HEX_GROUP_REGEX = Regex("^[0-9a-fA-F]{1,4}$")

    data class NormalizedTarget(
        val pattern: String,
        val matchType: RoutingMatchType,
    )

    /**
     * Strictly validates [rawTarget] as IPv4, IPv6, CIDR (matching family & prefix range),
     * or RFC-1123/IDN hostname (no DNS lookup). Returns `null` for malformed input.
     */
    fun normalizeTarget(rawTarget: String): NormalizedTarget? {
        val trimmed = rawTarget.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null
        if (trimmed.contains("://") || trimmed.contains('\\') || trimmed.contains('?') ||
            trimmed.contains('#') || trimmed.contains('@')
        ) {
            return null
        }

        val lower = trimmed.lowercase()
        if (lower.contains('/')) {
            val parts = lower.split('/')
            if (parts.size != 2) return null
            val addr = parts[0]
            val maskStr = parts[1]
            if (!DIGITS_ONLY_REGEX.matches(maskStr)) return null
            val mask = maskStr.toIntOrNull() ?: return null
            return when {
                isValidIpv4(addr) && mask in 0..32 ->
                    NormalizedTarget(pattern = "$addr/$mask", matchType = RoutingMatchType.IP_CIDR)
                isValidIpv6(addr) && mask in 0..128 ->
                    NormalizedTarget(pattern = "$addr/$mask", matchType = RoutingMatchType.IP_CIDR)
                else -> null
            }
        }

        if (isValidIpv4(lower) || isValidIpv6(lower)) {
            return NormalizedTarget(pattern = lower, matchType = RoutingMatchType.IP_CIDR)
        }

        val asciiDomain = validateAndNormalizeDomain(lower) ?: return null
        return NormalizedTarget(pattern = asciiDomain, matchType = RoutingMatchType.DOMAIN_SUFFIX)
    }

    fun isValidIpv4(input: String): Boolean {
        if (input.isEmpty()) return false
        val octets = input.split('.')
        if (octets.size != 4) return false
        for (octet in octets) {
            if (octet.isEmpty() || octet.length > 3) return false
            if (!DIGITS_ONLY_REGEX.matches(octet)) return false
            if (octet.length > 1 && octet[0] == '0') return false
            val value = octet.toIntOrNull() ?: return false
            if (value !in 0..255) return false
        }
        return true
    }

    fun isValidIpv6(input: String): Boolean {
        if (input.isEmpty() || !input.contains(':')) return false
        if (input.contains('%') || input.contains('[') || input.contains(']')) return false
        if (input.contains(":::")) return false

        val halves = input.split("::")
        if (halves.size > 2) return false

        fun parseGroups(segment: String, allowTrailingIpv4: Boolean): Int? {
            if (segment.isEmpty()) return 0
            val parts = segment.split(':')
            var count = 0
            for (i in parts.indices) {
                val part = parts[i]
                if (part.isEmpty()) return null
                if (part.contains('.')) {
                    if (!allowTrailingIpv4 || i != parts.lastIndex || !isValidIpv4(part)) return null
                    count += 2
                } else {
                    if (!HEX_GROUP_REGEX.matches(part)) return null
                    count += 1
                }
            }
            return count
        }

        return if (halves.size == 2) {
            val left = parseGroups(halves[0], allowTrailingIpv4 = false) ?: return false
            val right = parseGroups(halves[1], allowTrailingIpv4 = true) ?: return false
            left + right < 8
        } else {
            val total = parseGroups(halves[0], allowTrailingIpv4 = true) ?: return false
            total == 8
        }
    }

    fun validateAndNormalizeDomain(input: String): String? {
        if (input.isEmpty() || input.contains(':') || input.contains('/')) return null
        if (input.startsWith('.') || input.endsWith('.') || input.contains("..")) return null
        val ascii = try {
            IDN.toASCII(input, IDN.ALLOW_UNASSIGNED).lowercase()
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (ascii.isEmpty() || ascii.length > MAX_DOMAIN_LENGTH) return null
        if (ascii.startsWith('.') || ascii.endsWith('.') || ascii.contains("..")) return null

        val labels = ascii.split('.')
        if (labels.any { it.isEmpty() || it.length > MAX_LABEL_LENGTH || !LABEL_REGEX.matches(it) }) {
            return null
        }
        if (labels.last().all { it.isDigit() }) {
            return null
        }
        return ascii
    }

    /**
     * Produces the updated rule list after adding or moving [rawTarget] to [action],
     * removing any conflicting duplicates of the same normalized pattern from other rules.
     */
    fun applyQuickRule(
        existingRules: List<RoutingRuleEntity>,
        rawTarget: String,
        action: QuickRuleAction,
    ): Pair<List<RoutingRuleEntity>, List<RoutingRuleEntity>>? {
        val normalized = normalizeTarget(rawTarget) ?: return null
        val duplicates = existingRules.filter {
            it.pattern.trim().lowercase() == normalized.pattern
        }
        val toDelete = if (duplicates.size > 1) duplicates.drop(1) else emptyList()
        val kept = duplicates.firstOrNull()
        val updated = if (kept != null) {
            kept.copy(
                pattern = normalized.pattern,
                matchType = normalized.matchType.name,
                action = action.routingAction.name,
                enabled = true,
            )
        } else {
            RoutingRuleEntity(
                pattern = normalized.pattern,
                matchType = normalized.matchType.name,
                action = action.routingAction.name,
                enabled = true,
            )
        }
        val remaining = existingRules.filter { r ->
            r.pattern.trim().lowercase() != normalized.pattern
        }
        return (listOf(updated) + remaining) to toDelete
    }
}
