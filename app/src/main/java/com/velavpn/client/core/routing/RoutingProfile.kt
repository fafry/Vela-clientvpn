package com.velavpn.client.core.routing

import androidx.compose.runtime.Immutable
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.prefs.RoutingPreset
import kotlinx.serialization.Serializable

enum class RoutingProfileTemplateKind(
    val id: String,
    val title: String,
    val subtitle: String,
) {
    HOME("tpl_home", "Дом", "Локальная сеть и RU напрямую, реклама в блок"),
    WORK("tpl_work", "Работа", "Корпоративные и рабочие сервисы через VPN"),
    GAMES("tpl_games", "Игры", "Прямой маршрут для популярных лаунчеров"),
    EMPTY("tpl_empty", "Пустой", "Без пользовательских правил"),
}

@Immutable
@Serializable
data class RoutingProfile(
    val id: String = DEFAULT_PROFILE_ID,
    val name: String = DEFAULT_PROFILE_NAME,
    val preset: String = RoutingPreset.ALL_VPN.name,
    val bypassCountryCode: String = "ru",
    val bypassLan: Boolean = true,
    val bypassRu: Boolean = false,
    val directDomains: List<String> = emptyList(),
    val proxyDomains: List<String> = emptyList(),
    val blockDomains: List<String> = emptyList(),
    val directIps: List<String> = emptyList(),
    val proxyIps: List<String> = emptyList(),
    val blockIps: List<String> = emptyList(),
    val disabledPatterns: List<String> = emptyList(),
    val updatedAtMs: Long = 0L,
) {
    val resolvedPreset: RoutingPreset
        get() = runCatching { RoutingPreset.valueOf(preset.trim().uppercase()) }
            .getOrDefault(RoutingPreset.ALL_VPN)

    val directCount: Int get() = directDomains.size + directIps.size
    val proxyCount: Int get() = proxyDomains.size + proxyIps.size
    val blockCount: Int get() = blockDomains.size + blockIps.size
    val totalRuleCount: Int get() = directCount + proxyCount + blockCount

    fun toRuleEntities(): List<RoutingRuleEntity> {
        val disabledSet = disabledPatterns.map { it.trim().lowercase() }.toSet()
        val out = ArrayList<RoutingRuleEntity>(totalRuleCount)
        fun append(items: List<String>, matchType: RoutingMatchType, action: RoutingAction) {
            for (raw in items) {
                val clean = raw.trim()
                if (clean.isEmpty()) continue
                out.add(
                    RoutingRuleEntity(
                        pattern = clean,
                        matchType = matchType.name,
                        action = action.name,
                        enabled = clean.lowercase() !in disabledSet,
                    ),
                )
            }
        }
        append(directDomains, RoutingMatchType.DOMAIN_SUFFIX, RoutingAction.DIRECT)
        append(directIps, RoutingMatchType.IP_CIDR, RoutingAction.DIRECT)
        append(proxyDomains, RoutingMatchType.DOMAIN_SUFFIX, RoutingAction.PROXY)
        append(proxyIps, RoutingMatchType.IP_CIDR, RoutingAction.PROXY)
        append(blockDomains, RoutingMatchType.DOMAIN_SUFFIX, RoutingAction.BLOCK)
        append(blockIps, RoutingMatchType.IP_CIDR, RoutingAction.BLOCK)
        return out
    }

    companion object {
        const val DEFAULT_PROFILE_ID = "default"
        const val DEFAULT_PROFILE_NAME = "По умолчанию"

        fun fromRules(
            id: String,
            name: String,
            preset: RoutingPreset,
            bypassCountryCode: String,
            rules: List<RoutingRuleEntity>,
            updatedAtMs: Long = System.currentTimeMillis(),
        ): RoutingProfile {
            val directDomains = linkedSetOf<String>()
            val proxyDomains = linkedSetOf<String>()
            val blockDomains = linkedSetOf<String>()
            val directIps = linkedSetOf<String>()
            val proxyIps = linkedSetOf<String>()
            val blockIps = linkedSetOf<String>()
            val disabled = linkedSetOf<String>()

            for (r in rules) {
                val pattern = r.pattern.trim()
                if (pattern.isEmpty()) continue
                val isIp = r.matchType.equals(RoutingMatchType.IP_CIDR.name, ignoreCase = true)
                when (r.action.uppercase()) {
                    RoutingAction.DIRECT.name -> if (isIp) directIps.add(pattern) else directDomains.add(pattern)
                    RoutingAction.PROXY.name -> if (isIp) proxyIps.add(pattern) else proxyDomains.add(pattern)
                    RoutingAction.BLOCK.name -> if (isIp) blockIps.add(pattern) else blockDomains.add(pattern)
                }
                if (!r.enabled) {
                    disabled.add(pattern.lowercase())
                }
            }

            val cleanCountry = bypassCountryCode.trim().lowercase().ifBlank { "ru" }
            return RoutingProfile(
                id = id.ifBlank { DEFAULT_PROFILE_ID },
                name = name.trim().ifBlank { DEFAULT_PROFILE_NAME },
                preset = preset.name,
                bypassCountryCode = cleanCountry,
                bypassLan = true,
                bypassRu = preset == RoutingPreset.BYPASS_LOCAL_AND_COUNTRY && cleanCountry == "ru",
                directDomains = directDomains.toList(),
                proxyDomains = proxyDomains.toList(),
                blockDomains = blockDomains.toList(),
                directIps = directIps.toList(),
                proxyIps = proxyIps.toList(),
                blockIps = blockIps.toList(),
                disabledPatterns = disabled.toList(),
                updatedAtMs = updatedAtMs,
            )
        }

        fun fromTemplate(
            kind: RoutingProfileTemplateKind,
            id: String,
            customName: String? = null,
            nowMs: Long = System.currentTimeMillis(),
        ): RoutingProfile {
            val title = customName?.trim()?.takeIf { it.isNotEmpty() } ?: kind.title
            return when (kind) {
                RoutingProfileTemplateKind.HOME -> RoutingProfile(
                    id = id,
                    name = title,
                    preset = RoutingPreset.BYPASS_LOCAL_AND_COUNTRY.name,
                    bypassCountryCode = "ru",
                    bypassLan = true,
                    bypassRu = true,
                    directDomains = listOf("gosuslugi.ru", "sberbank.ru"),
                    directIps = listOf("192.168.0.0/16", "10.0.0.0/8"),
                    blockDomains = listOf("doubleclick.net"),
                    updatedAtMs = nowMs,
                )
                RoutingProfileTemplateKind.WORK -> RoutingProfile(
                    id = id,
                    name = title,
                    preset = RoutingPreset.BYPASS_LOCAL_AND_COUNTRY.name,
                    bypassCountryCode = "ru",
                    bypassLan = true,
                    bypassRu = true,
                    proxyDomains = listOf("github.com", "gitlab.com", "slack.com", "notion.so"),
                    updatedAtMs = nowMs,
                )
                RoutingProfileTemplateKind.GAMES -> RoutingProfile(
                    id = id,
                    name = title,
                    preset = RoutingPreset.BYPASS_LOCAL_AND_COUNTRY.name,
                    bypassCountryCode = "ru",
                    bypassLan = true,
                    bypassRu = true,
                    directDomains = listOf("steampowered.com", "epicgames.com", "battle.net"),
                    updatedAtMs = nowMs,
                )
                RoutingProfileTemplateKind.EMPTY -> RoutingProfile(
                    id = id,
                    name = title,
                    preset = RoutingPreset.ALL_VPN.name,
                    bypassCountryCode = "ru",
                    bypassLan = true,
                    bypassRu = false,
                    updatedAtMs = nowMs,
                )
            }
        }

        fun migrateIfEmpty(
            existingProfiles: List<RoutingProfile>,
            existingActiveId: String?,
            legacyPreset: RoutingPreset,
            legacyCountryCode: String,
            legacyRules: List<RoutingRuleEntity>,
            nowMs: Long = System.currentTimeMillis(),
        ): Pair<List<RoutingProfile>, String> {
            if (existingProfiles.isNotEmpty()) {
                val activeId = existingActiveId
                    ?.takeIf { id -> existingProfiles.any { it.id == id } }
                    ?: existingProfiles.first().id
                return existingProfiles to activeId
            }
            val defaultProfile = fromRules(
                id = DEFAULT_PROFILE_ID,
                name = DEFAULT_PROFILE_NAME,
                preset = legacyPreset,
                bypassCountryCode = legacyCountryCode,
                rules = legacyRules,
                updatedAtMs = nowMs,
            )
            return listOf(defaultProfile) to defaultProfile.id
        }
    }
}
