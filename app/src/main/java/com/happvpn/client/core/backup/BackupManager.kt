package com.happvpn.client.core.backup

import com.happvpn.client.data.db.RoutingRuleEntity
import com.happvpn.client.data.db.ServerNodeEntity
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

@Serializable
data class BackupSubscriptionDto(
    val url: String,
    val title: String = "",
    val updateIntervalHours: Int = 12,
    val isEncrypted: Boolean = false,
    val isManualGroup: Boolean = false,
)

@Serializable
data class BackupRoutingRuleDto(
    val pattern: String,
    val matchType: String = "DOMAIN_SUFFIX",
    val action: String = "DIRECT",
    val enabled: Boolean = true,
)

@Serializable
data class BackupTunnelSettingsDto(
    val tunnelMode: String = "TUN_AND_PROXY",
    val routingProfilesEnabled: Boolean = true,
    val showSpeedInNotification: Boolean = false,
    val wakeLockEnabled: Boolean = false,
    val tlsFragmentEnabled: Boolean = false,
    val tlsFragmentPackets: String = "tlshello",
    val tlsFragmentLength: String = "10-20",
    val tlsFragmentInterval: String = "10-20",
    val muxEnabled: Boolean = false,
    val ipType: String = "IPV4",
    val customDnsEnabled: Boolean = false,
    val customDnsUrl: String = "",
    val autoFailoverEnabled: Boolean = true,
    val xrayTunEngine: String = "VELA_TUN",
    val velaTunStackMode: String = "GVISOR",
    val blockQuicEnabled: Boolean = false,
)

@Serializable
data class BackupChainDto(
    val name: String,
    val entryKey: String,
    val exitKey: String,
)

@Serializable
data class BackupManualNodeDto(
    val groupTitle: String = "Imported Links",
    val name: String,
    val flagEmoji: String = "\uD83C\uDF10",
    val countryCode: String = "XX",
    val protocol: String,
    val host: String,
    val port: Int,
    val outboundSpecJson: String,
    val rawUri: String = "",
    val sortOrder: Int = 0,
    val rawFullSingBoxJson: String? = null,
    val rawFormat: String? = null,
    val preferredCore: String? = null,
)

@Serializable
data class VelaBackupDto(
    val schemaVersion: Int = 1,
    val appName: String = "Vela",
    val exportedAtMs: Long = 0L,
    val includeSubscriptionUrls: Boolean = true,
    val subscriptions: List<BackupSubscriptionDto> = emptyList(),
    val manualNodes: List<BackupManualNodeDto> = emptyList(),
    val routingRules: List<BackupRoutingRuleDto> = emptyList(),
    val splitTunnelMode: String = "EXCLUDE_SELECTED",
    val splitTunnelPackages: List<String> = emptyList(),
    val tunnelSettings: BackupTunnelSettingsDto = BackupTunnelSettingsDto(),
    val chains: List<BackupChainDto> = emptyList(),
    val favoriteNodeKeys: List<String> = emptyList(),
    val routingPreset: String = "ALL_VPN",
    val bypassCountryCode: String = "ru",
    val geoSource: String = "RUNETFREEDOM",
    val updateViaVpnEnabled: Boolean = true,
)

enum class BackupRestoreMode { MERGE, REPLACE }

data class BackupRestoreSummary(
    val subscriptionsRestored: Int,
    val rulesRestored: Int,
    val chainsRestored: Int,
    val favoritesRestored: Int,
    val manualNodesRestored: Int = 0,
)

object BackupCodec {

    private const val MIN_SCHEMA_VERSION = 1
    private const val MAX_SCHEMA_VERSION = 10

    private val dateFormatter = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyyMMdd", Locale.US)
    }

    fun defaultFileName(nowMs: Long = System.currentTimeMillis()): String {
        val fmt = dateFormatter.get()!!
        try {
            return "vela-backup-${fmt.format(nowMs)}.json"
        } finally {
            // keep formatter cached in ThreadLocal; nothing to release
        }
    }

    fun nodeKey(name: String, host: String, port: Int): String =
        "${name.trim()}|${host.trim().lowercase()}:$port"

    fun hostPortKey(host: String, port: Int): String =
        "${host.trim().lowercase()}:$port"

    fun chainSignature(name: String, entryKey: String, exitKey: String): String =
        "${name.trim().lowercase()}|${entryKey.trim().lowercase()}|${exitKey.trim().lowercase()}"

    fun routingRuleSignature(pattern: String, matchType: String): Pair<String, String> =
        pattern.trim().lowercase() to matchType.trim().uppercase()

    fun resolveNodeIdByKey(key: String, nodes: List<ServerNodeEntity>): Long? {
        if (key.isBlank()) return null
        val trimmedKey = key.trim()
        val exactMatch = nodes.firstOrNull { nodeKey(it.name, it.host, it.port) == trimmedKey }
        if (exactMatch != null) return exactMatch.id
        val hostPort = trimmedKey.substringAfter('|', trimmedKey)
        return nodes.firstOrNull { hostPortKey(it.host, it.port) == hostPort }?.id
    }

    fun encodeBackup(dto: VelaBackupDto, json: Json): String {
        val baseObj = json.encodeToJsonElement(VelaBackupDto.serializer(), dto) as JsonObject
        val enriched = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>(baseObj.size + 2).apply {
            put("schemaVersion", JsonPrimitive(dto.schemaVersion))
            put("appName", JsonPrimitive(dto.appName))
            putAll(baseObj)
        }
        return json.encodeToString(JsonObject.serializer(), JsonObject(enriched))
    }

    fun decodeBackup(rawJson: String, json: Json): Result<VelaBackupDto> {
        if (rawJson.isBlank()) {
            return Result.failure(IllegalArgumentException("Backup JSON is blank"))
        }
        val obj = try {
            json.parseToJsonElement(rawJson) as? JsonObject
                ?: return Result.failure(IllegalArgumentException("Backup JSON must be an object"))
        } catch (e: SerializationException) {
            return Result.failure(e)
        } catch (e: IllegalArgumentException) {
            return Result.failure(e)
        }
        val appName = (obj["appName"] as? JsonPrimitive)?.contentOrNull
        if (appName != "Vela") {
            return Result.failure(IllegalArgumentException("Invalid backup: missing or mismatched appName (expected \"Vela\")"))
        }
        val schemaVersionRaw = (obj["schemaVersion"] as? JsonPrimitive)?.intOrNull
            ?: return Result.failure(IllegalArgumentException("Invalid backup: missing explicit schemaVersion"))
        if (schemaVersionRaw !in MIN_SCHEMA_VERSION..MAX_SCHEMA_VERSION) {
            return Result.failure(
                IllegalArgumentException(
                    "Unsupported backup schemaVersion: $schemaVersionRaw " +
                        "(expected $MIN_SCHEMA_VERSION..$MAX_SCHEMA_VERSION)",
                ),
            )
        }
        val dto: VelaBackupDto = try {
            json.decodeFromString(VelaBackupDto.serializer(), rawJson)
        } catch (e: SerializationException) {
            return Result.failure(e)
        } catch (e: IllegalArgumentException) {
            return Result.failure(e)
        }
        return Result.success(dto)
    }

    fun normalizeSubscriptionUrlKey(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        if (scheme.isNullOrBlank() || host.isNullOrBlank()) return trimmed
        return buildString {
            append(scheme).append("://")
            uri.rawUserInfo?.takeIf { it.isNotEmpty() }?.let { append(it).append('@') }
            append(host)
            if (uri.port != -1) append(':').append(uri.port)
            append(uri.rawPath.orEmpty())
            uri.rawQuery?.let { append('?').append(it) }
            uri.rawFragment?.let { append('#').append(it) }
        }
    }

    fun filterNewSubscriptions(
        existingUrls: Set<String>,
        incoming: List<BackupSubscriptionDto>,
    ): List<BackupSubscriptionDto> {
        val seen = HashSet<String>(existingUrls.size + incoming.size)
        existingUrls.forEach {
            val k = normalizeSubscriptionUrlKey(it)
            if (k.isNotEmpty()) seen.add(k)
        }
        val result = ArrayList<BackupSubscriptionDto>(incoming.size)
        for (sub in incoming) {
            val url = sub.url.trim()
            if (url.isEmpty()) continue
            val key = normalizeSubscriptionUrlKey(url)
            if (seen.add(key)) result.add(sub)
        }
        return result
    }

    fun filterNewManualNodes(
        existing: List<ServerNodeEntity>,
        incoming: List<BackupManualNodeDto>,
    ): List<BackupManualNodeDto> {
        val seenUris = HashSet<String>(existing.size)
        val seenKeys = HashSet<String>(existing.size)
        for (node in existing) {
            val u = node.rawUri.trim()
            if (u.isNotEmpty()) seenUris.add(u)
            seenKeys.add(nodeKey(node.name, node.host, node.port))
        }
        val result = ArrayList<BackupManualNodeDto>(incoming.size)
        for (node in incoming) {
            val uri = node.rawUri.trim()
            val key = nodeKey(node.name, node.host, node.port)
            if (uri.isNotEmpty() && !seenUris.add(uri)) continue
            if (!seenKeys.add(key)) continue
            result.add(node)
        }
        return result
    }

    fun filterNewRoutingRules(
        existing: List<RoutingRuleEntity>,
        incoming: List<BackupRoutingRuleDto>,
    ): List<BackupRoutingRuleDto> {
        val seen = HashSet<Pair<String, String>>(existing.size + incoming.size)
        existing.forEach { seen.add(routingRuleSignature(it.pattern, it.matchType)) }
        val result = ArrayList<BackupRoutingRuleDto>(incoming.size)
        for (rule in incoming) {
            val signature = routingRuleSignature(rule.pattern, rule.matchType)
            if (signature.first.isEmpty()) continue
            if (seen.add(signature)) result.add(rule)
        }
        return result
    }

    fun filterNewChains(
        existingSignatures: Set<String>,
        incoming: List<BackupChainDto>,
    ): List<BackupChainDto> {
        val seen = HashSet<String>(existingSignatures.size + incoming.size)
        existingSignatures.forEach { seen.add(it.trim().lowercase()) }
        val result = ArrayList<BackupChainDto>(incoming.size)
        for (chain in incoming) {
            if (chain.name.trim().isEmpty()) continue
            val signature = chainSignature(chain.name, chain.entryKey, chain.exitKey)
            if (seen.add(signature)) result.add(chain)
        }
        return result
    }
}