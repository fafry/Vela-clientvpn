package com.velavpn.client.core.connections

import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity

enum class QuickRuleAction(val routingAction: RoutingAction) {
    DIRECT(RoutingAction.DIRECT),
    PROXY(RoutingAction.PROXY),
    BLOCK(RoutingAction.BLOCK),
}

/**
 * Pure helper for 1-tap routing rule normalization and conflict-free deduplication.
 */
object QuickRoutingRuleHelper {

    data class NormalizedTarget(
        val pattern: String,
        val matchType: RoutingMatchType,
    )

    fun normalizeTarget(rawTarget: String): NormalizedTarget? {
        val cleaned = rawTarget.trim().lowercase()
        if (cleaned.isEmpty()) return null
        val isCidrOrIp = cleaned.contains('/') && cleaned.substringBefore('/').let { DomainUtils.isIpAddress(it) } ||
            DomainUtils.isIpAddress(cleaned)
        val matchType = if (isCidrOrIp) RoutingMatchType.IP_CIDR else RoutingMatchType.DOMAIN_SUFFIX
        return NormalizedTarget(pattern = cleaned, matchType = matchType)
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
