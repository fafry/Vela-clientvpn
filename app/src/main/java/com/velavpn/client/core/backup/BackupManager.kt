package com.velavpn.client.core.backup

import com.velavpn.client.core.routing.RoutingProfile
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.prefs.XrayTunEngine
import java.net.URI
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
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
    /** Only populated inside password-encrypted backups when URL export is enabled. */
    val encryptionKey: String? = null,
    val sendHwid: Boolean? = null,
)

@Serializable
data class VelaEncryptedBackupDto(
    val format: String = BackupCodec.ENCRYPTED_FORMAT,
    val kdf: String = BackupCodec.ENCRYPTED_KDF,
    val iterations: Int = BackupCodec.DEFAULT_KDF_ITERATIONS,
    val salt: String,
    val iv: String,
    val ciphertext: String,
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
    val dnsPreset: String = "DEFAULT",
    val fakeIpEnabled: Boolean = false,
    val autoFailoverEnabled: Boolean = true,
    val xrayTunEngine: String = "VELA_TUN",
    val velaTunStackMode: String = "GVISOR",
    val blockQuicEnabled: Boolean = false,
    val localProxyShareEnabled: Boolean = false,
    val killSwitchEnabled: Boolean = false,
    val applyRoutingToRawJson: Boolean = false,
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
    val routingProfiles: List<RoutingProfile> = emptyList(),
    val activeRoutingProfileId: String? = null,
    val splitTunnelMode: String = "EXCLUDE_SELECTED",
    val splitTunnelPackages: List<String> = emptyList(),
    val tunnelSettings: BackupTunnelSettingsDto = BackupTunnelSettingsDto(),
    val chains: List<BackupChainDto> = emptyList(),
    val favoriteNodeKeys: List<String> = emptyList(),
    val routingPreset: String = "ALL_VPN",
    val bypassCountryCode: String = "ru",
    val geoSource: String = "RUNETFREEDOM",
    val updateViaVpnEnabled: Boolean = true,
    val showTechnicalDetails: Boolean = false,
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

    const val ENCRYPTED_FORMAT = "vela-encrypted-backup-v1"
    const val ENCRYPTED_KDF = "PBKDF2WithHmacSHA256"
    const val DEFAULT_KDF_ITERATIONS = 150_000
    const val MIN_KDF_ITERATIONS = 100_000
    const val MAX_KDF_ITERATIONS = 2_000_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val KEY_BITS = 256
    private const val MIN_SCHEMA_VERSION = 1
    private const val MAX_SCHEMA_VERSION = 10
    private val rng = SecureRandom()

    private fun headerAad(format: String, kdf: String, iterations: Int): ByteArray =
        "$format|$kdf|$iterations".toByteArray(Charsets.UTF_8)

    private fun deriveAesKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(ENCRYPTED_KDF)
            val keyBytes = factory.generateSecret(spec).encoded
            SecretKeySpec(keyBytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    fun isEncryptedBackup(rawJson: String, json: Json): Boolean = runCatching {
        val obj = json.parseToJsonElement(rawJson) as? JsonObject ?: return false
        (obj["format"] as? JsonPrimitive)?.contentOrNull == ENCRYPTED_FORMAT
    }.getOrDefault(false)

    fun encryptBackup(
        plainJson: String,
        password: String,
        json: Json,
        iterations: Int = DEFAULT_KDF_ITERATIONS,
    ): String {
        require(password.isNotEmpty()) { "Пароль не может быть пустым" }
        require(iterations >= MIN_KDF_ITERATIONS) { "Число итераций KDF должно быть не меньше $MIN_KDF_ITERATIONS" }
        val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
        val key = deriveAesKey(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(headerAad(ENCRYPTED_FORMAT, ENCRYPTED_KDF, iterations))
        val ciphertext = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))
        val b64 = Base64.getEncoder()
        val envelope = VelaEncryptedBackupDto(
            format = ENCRYPTED_FORMAT,
            kdf = ENCRYPTED_KDF,
            iterations = iterations,
            salt = b64.encodeToString(salt),
            iv = b64.encodeToString(iv),
            ciphertext = b64.encodeToString(ciphertext),
        )
        return json.encodeToString(VelaEncryptedBackupDto.serializer(), envelope)
    }

    fun decryptBackup(
        rawJson: String,
        password: String,
        json: Json,
    ): Result<String> {
        if (password.isEmpty()) {
            return Result.failure(IllegalArgumentException("Введите пароль для расшифровки резервной копии"))
        }
        val envelope = try {
            json.decodeFromString(VelaEncryptedBackupDto.serializer(), rawJson)
        } catch (e: SerializationException) {
            return Result.failure(IllegalArgumentException("Повреждённый зашифрованный файл резервной копии", e))
        } catch (e: IllegalArgumentException) {
            return Result.failure(IllegalArgumentException("Повреждённый зашифрованный файл резервной копии", e))
        }
        if (envelope.format != ENCRYPTED_FORMAT) {
            return Result.failure(IllegalArgumentException("Неподдерживаемый формат зашифрованной копии: ${envelope.format}"))
        }
        if (envelope.kdf != ENCRYPTED_KDF) {
            return Result.failure(IllegalArgumentException("Неподдерживаемый алгоритм KDF: ${envelope.kdf}"))
        }
        if (envelope.iterations !in MIN_KDF_ITERATIONS..MAX_KDF_ITERATIONS) {
            return Result.failure(
                IllegalArgumentException(
                    "Небезопасное число итераций KDF: ${envelope.iterations} (допустимо $MIN_KDF_ITERATIONS..$MAX_KDF_ITERATIONS)",
                ),
            )
        }
        return try {
            val decoder = Base64.getDecoder()
            val salt = decoder.decode(envelope.salt)
            val iv = decoder.decode(envelope.iv)
            val ciphertext = decoder.decode(envelope.ciphertext)
            if (salt.size != SALT_BYTES || iv.size != IV_BYTES || ciphertext.size < 16) {
                return Result.failure(IllegalArgumentException("Повреждённый зашифрованный файл резервной копии"))
            }
            val key = deriveAesKey(password, salt, envelope.iterations)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(headerAad(envelope.format, envelope.kdf, envelope.iterations))
            val plainBytes = cipher.doFinal(ciphertext)
            Result.success(String(plainBytes, Charsets.UTF_8))
        } catch (e: GeneralSecurityException) {
            Result.failure(IllegalArgumentException("Неверный пароль или повреждённый файл резервной копии", e))
        } catch (e: IllegalArgumentException) {
            Result.failure(IllegalArgumentException("Неверный пароль или повреждённый файл резервной копии", e))
        }
    }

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
        val rawDto: VelaBackupDto = try {
            json.decodeFromString(VelaBackupDto.serializer(), rawJson)
        } catch (e: SerializationException) {
            return Result.failure(e)
        } catch (e: IllegalArgumentException) {
            return Result.failure(e)
        }
        val normalizedEngine = XrayTunEngine.normalize(rawDto.tunnelSettings.xrayTunEngine).name
        val dto = if (rawDto.tunnelSettings.xrayTunEngine == normalizedEngine) {
            rawDto
        } else {
            rawDto.copy(
                tunnelSettings = rawDto.tunnelSettings.copy(xrayTunEngine = normalizedEngine),
            )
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