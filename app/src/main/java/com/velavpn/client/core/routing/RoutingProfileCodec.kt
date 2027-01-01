package com.velavpn.client.core.routing

import com.velavpn.client.core.connections.QuickRoutingRuleHelper
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.prefs.RoutingPreset
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@Serializable
data class RoutingProfileExportDto(
    val schemaVersion: Int = RoutingProfileCodec.CURRENT_SCHEMA_VERSION,
    val name: String = RoutingProfile.DEFAULT_PROFILE_NAME,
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
    val direct: List<String> = emptyList(),
    val proxy: List<String> = emptyList(),
    val block: List<String> = emptyList(),
)

/**
 * Codec for compact, zip-bomb-safe routing profile sharing via
 * `vela://routing?data=<base64url_no_pad(gzip(json))>` or raw JSON.
 */
object RoutingProfileCodec {

    const val CURRENT_SCHEMA_VERSION = 1
    const val MAX_DECOMPRESSED_BYTES = 64 * 1024
    const val MAX_COMPRESSED_BYTES = 64 * 1024
    const val MAX_RULES_COUNT = 2000
    const val MAX_PROFILE_NAME_LENGTH = 64
    const val URI_PREFIX = "vela://routing?data="

    private val COUNTRY_CODE_REGEX = Regex("^[a-z]{2}$")

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        explicitNulls = false
    }

    fun isVelaRoutingDataUri(raw: String): Boolean {
        val trimmed = raw.trim()
        return trimmed.startsWith("vela://routing?", ignoreCase = true) &&
            trimmed.contains("data=", ignoreCase = true)
    }

    fun isVelaRoutingJson(raw: String): Boolean {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return false
        return trimmed.contains("\"directDomains\"") ||
            trimmed.contains("\"proxyDomains\"") ||
            trimmed.contains("\"blockDomains\"") ||
            trimmed.contains("\"directIps\"") ||
            trimmed.contains("\"proxyIps\"") ||
            trimmed.contains("\"blockIps\"") ||
            (trimmed.contains("\"schemaVersion\"") &&
                (trimmed.contains("\"direct\"") || trimmed.contains("\"proxy\"") || trimmed.contains("\"block\"")))
    }

    fun encodeToJson(profile: RoutingProfile): String {
        val dto = RoutingProfileExportDto(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            name = profile.name.trim().take(MAX_PROFILE_NAME_LENGTH).ifBlank { RoutingProfile.DEFAULT_PROFILE_NAME },
            preset = profile.resolvedPreset.name,
            bypassCountryCode = normalizeCountryCode(profile.bypassCountryCode),
            bypassLan = profile.bypassLan,
            bypassRu = profile.bypassRu,
            directDomains = profile.directDomains,
            proxyDomains = profile.proxyDomains,
            blockDomains = profile.blockDomains,
            directIps = profile.directIps,
            proxyIps = profile.proxyIps,
            blockIps = profile.blockIps,
        )
        return json.encodeToString(RoutingProfileExportDto.serializer(), dto)
    }

    fun encodeToUri(profile: RoutingProfile): Result<String> = runCatching {
        val rawJson = encodeToJson(profile)
        val rawBytes = rawJson.toByteArray(Charsets.UTF_8)
        require(rawBytes.size <= MAX_DECOMPRESSED_BYTES) {
            "Профиль слишком большой (${rawBytes.size} > $MAX_DECOMPRESSED_BYTES байт)"
        }
        val compressed = gzipCompress(rawBytes)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(compressed)
        "$URI_PREFIX$encoded"
    }

    fun decode(rawInput: String): Result<RoutingProfile> = runCatching {
        val trimmed = rawInput.trim()
        require(trimmed.isNotEmpty()) { "Пустые данные профиля маршрутизации" }

        val jsonText = if (isVelaRoutingDataUri(trimmed)) {
            val dataParam = extractQueryParam(trimmed, "data")
                ?: throw IllegalArgumentException("Отсутствует параметр data в vela://routing")
            val compressed = try {
                Base64.getUrlDecoder().decode(dataParam)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Некорректный Base64URL в ссылке профиля", e)
            }
            require(compressed.isNotEmpty()) { "Пустой payload профиля" }
            require(compressed.size <= MAX_COMPRESSED_BYTES) {
                "Сжатый профиль превышает лимит ($MAX_COMPRESSED_BYTES байт)"
            }
            String(gzipDecompressWithLimit(compressed, MAX_DECOMPRESSED_BYTES), Charsets.UTF_8)
        } else {
            val rawBytes = trimmed.toByteArray(Charsets.UTF_8)
            require(rawBytes.size <= MAX_DECOMPRESSED_BYTES) {
                "JSON профиля превышает лимит ($MAX_DECOMPRESSED_BYTES байт)"
            }
            trimmed
        }

        val dto = try {
            json.decodeFromString(RoutingProfileExportDto.serializer(), jsonText)
        } catch (e: SerializationException) {
            throw IllegalArgumentException("Некорректный JSON профиля маршрутизации: ${e.message}", e)
        }

        require(dto.schemaVersion == CURRENT_SCHEMA_VERSION) {
            "Неподдерживаемая версия схемы профиля: ${dto.schemaVersion} (ожидалась $CURRENT_SCHEMA_VERSION)"
        }

        val cleanName = dto.name.trim()
        require(cleanName.isNotEmpty()) { "Имя профиля не может быть пустым" }
        require(cleanName.length <= MAX_PROFILE_NAME_LENGTH) {
            "Имя профиля превышает $MAX_PROFILE_NAME_LENGTH символов"
        }

        val totalIncoming = dto.directDomains.size + dto.proxyDomains.size + dto.blockDomains.size +
            dto.directIps.size + dto.proxyIps.size + dto.blockIps.size +
            dto.direct.size + dto.proxy.size + dto.block.size
        require(totalIncoming <= MAX_RULES_COUNT) {
            "Превышен лимит правил ($totalIncoming > $MAX_RULES_COUNT)"
        }

        val directDomains = linkedSetOf<String>()
        val proxyDomains = linkedSetOf<String>()
        val blockDomains = linkedSetOf<String>()
        val directIps = linkedSetOf<String>()
        val proxyIps = linkedSetOf<String>()
        val blockIps = linkedSetOf<String>()

        fun validateAndAddDomain(raw: String, target: MutableSet<String>, label: String) {
            val normalized = QuickRoutingRuleHelper.normalizeTarget(raw)
                ?: throw IllegalArgumentException("Невалидный домен в $label: '$raw'")
            require(normalized.matchType == RoutingMatchType.DOMAIN_SUFFIX) {
                "Ожидался домен в $label, получено: '$raw'"
            }
            target.add(normalized.pattern)
        }

        fun validateAndAddIp(raw: String, target: MutableSet<String>, label: String) {
            val normalized = QuickRoutingRuleHelper.normalizeTarget(raw)
                ?: throw IllegalArgumentException("Невалидный IP/CIDR в $label: '$raw'")
            require(normalized.matchType == RoutingMatchType.IP_CIDR) {
                "Ожидался IP/CIDR в $label, получено: '$raw'"
            }
            target.add(normalized.pattern)
        }

        fun validateAndAddMixed(
            raw: String,
            domainTarget: MutableSet<String>,
            ipTarget: MutableSet<String>,
            label: String,
        ) {
            val normalized = QuickRoutingRuleHelper.normalizeTarget(raw)
                ?: throw IllegalArgumentException("Невалидное правило в $label: '$raw'")
            if (normalized.matchType == RoutingMatchType.IP_CIDR) {
                ipTarget.add(normalized.pattern)
            } else {
                domainTarget.add(normalized.pattern)
            }
        }

        dto.directDomains.forEach { validateAndAddDomain(it, directDomains, "directDomains") }
        dto.proxyDomains.forEach { validateAndAddDomain(it, proxyDomains, "proxyDomains") }
        dto.blockDomains.forEach { validateAndAddDomain(it, blockDomains, "blockDomains") }
        dto.directIps.forEach { validateAndAddIp(it, directIps, "directIps") }
        dto.proxyIps.forEach { validateAndAddIp(it, proxyIps, "proxyIps") }
        dto.blockIps.forEach { validateAndAddIp(it, blockIps, "blockIps") }
        dto.direct.forEach { validateAndAddMixed(it, directDomains, directIps, "direct") }
        dto.proxy.forEach { validateAndAddMixed(it, proxyDomains, proxyIps, "proxy") }
        dto.block.forEach { validateAndAddMixed(it, blockDomains, blockIps, "block") }

        val resolvedPreset = runCatching {
            RoutingPreset.valueOf(dto.preset.trim().uppercase())
        }.getOrDefault(RoutingPreset.ALL_VPN)

        RoutingProfile(
            id = "imp-${UUID.randomUUID().toString().take(8)}",
            name = cleanName,
            preset = resolvedPreset.name,
            bypassCountryCode = normalizeCountryCode(dto.bypassCountryCode),
            bypassLan = dto.bypassLan,
            bypassRu = dto.bypassRu,
            directDomains = directDomains.toList(),
            proxyDomains = proxyDomains.toList(),
            blockDomains = blockDomains.toList(),
            directIps = directIps.toList(),
            proxyIps = proxyIps.toList(),
            blockIps = blockIps.toList(),
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    fun formatPreview(profile: RoutingProfile): String =
        "${profile.name}\nDirect: ${profile.directCount} · Proxy: ${profile.proxyCount} · Block: ${profile.blockCount}"

    private fun normalizeCountryCode(raw: String): String {
        val clean = raw.trim().lowercase()
        return if (COUNTRY_CODE_REGEX.matches(clean)) clean else "ru"
    }

    private fun extractQueryParam(uri: String, key: String): String? {
        val query = uri.substringAfter('?', missingDelimiterValue = "")
            .substringBefore('#')
        if (query.isEmpty()) return null
        val entry = query.split('&').firstOrNull {
            it.substringBefore('=').equals(key, ignoreCase = true)
        } ?: return null
        val rawValue = entry.substringAfter('=', missingDelimiterValue = "")
        if (rawValue.isEmpty()) return null
        return runCatching { URLDecoder.decode(rawValue.replace("+", "%2B"), "UTF-8") }.getOrDefault(rawValue).trim()
    }

    internal fun gzipCompress(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gz ->
            gz.write(bytes)
        }
        return out.toByteArray()
    }

    /**
     * Byte-bounded GZIP decompressor that aborts immediately if output exceeds [maxBytes],
     * protecting against zip-bomb payloads.
     */
    internal fun gzipDecompressWithLimit(compressed: ByteArray, maxBytes: Int): ByteArray {
        require(maxBytes > 0) { "maxBytes must be positive" }
        val out = ByteArrayOutputStream(minOf(compressed.size * 2, maxBytes).coerceAtLeast(64))
        GZIPInputStream(ByteArrayInputStream(compressed)).use { gz ->
            val buf = ByteArray(1024)
            var total = 0
            while (true) {
                val read = gz.read(buf, 0, minOf(buf.size, maxBytes - total + 1))
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException(
                        "Распакованный профиль превышает лимит $maxBytes байт (защита от zip-bomb)",
                    )
                }
                out.write(buf, 0, read)
            }
        }
        return out.toByteArray()
    }
}
