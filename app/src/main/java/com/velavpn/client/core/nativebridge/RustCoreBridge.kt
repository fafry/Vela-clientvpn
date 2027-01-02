package com.velavpn.client.core.nativebridge

import android.util.Log
import com.velavpn.client.core.connections.ConnectionEvent
import com.velavpn.client.core.subscription.ParsedSubscription
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.subscription.SubscriptionMeta
import com.velavpn.client.core.vpn.BuildConfigOptions
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.XrayBuildOptions
import com.velavpn.client.data.db.RoutingRuleEntity
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Panic-safe JNI bridge to the native Rust crate `vela_core` (`libvela_core.so`).
 *
 * When the native library is unavailable (e.g. JVM unit tests on desktop) or if
 * JNI / Rust returns `{"ok":false,...}`, wrappers return `null` / [NativeCallOutcome.Failure]
 * so callers seamlessly fall back to pure-Kotlin logic.
 */
object RustCoreBridge {

    @Volatile
    var isNativeAvailable: Boolean = false
        private set

    @Volatile
    var loadStatusMessage: String = ""
        private set

    init {
        try {
            System.loadLibrary("vela_core")
            isNativeAvailable = true
            loadStatusMessage = "[RustCore] loaded"
        } catch (t: Throwable) {
            isNativeAvailable = false
            loadStatusMessage = "[RustCore] fallback: ${t::class.java.simpleName}: ${t.message}"
        }
        runCatching { Log.i("RustCore", loadStatusMessage) }
        runCatching { VpnRuntimeState.appendLog(loadStatusMessage) }
    }

    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Serializable
    private data class NativeEnvelope<T>(
        val ok: Boolean,
        val data: T? = null,
        val error: String? = null,
    )

    @Serializable
    private data class NativeMetaDto(
        val title: String? = null,
        val uploadBytes: Long = 0L,
        val downloadBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val expireEpochSec: Long = 0L,
        val updateIntervalHours: Int = 12,
        val supportUrl: String? = null,
        val webPageUrl: String? = null,
        val announce: String? = null,
        val isEncrypted: Boolean = false,
    )

    @Serializable
    private data class NativeProxySpecDto(
        val protocol: String = "VLESS",
        val name: String = "",
        val host: String = "",
        val port: Int = 443,
        val uuidOrPassword: String = "",
        val flow: String? = null,
        val network: String = "tcp",
        val tlsEnabled: Boolean = false,
        val sni: String? = null,
        val insecure: Boolean = false,
        val pinnedPeerCertSha256: String? = null,
        val verifyPeerCertByName: String? = null,
        val fingerprint: String? = null,
        val alpn: List<String> = emptyList(),
        val realityPublicKey: String? = null,
        val realityShortId: String? = null,
        val realitySpiderX: String? = null,
        val transportPath: String? = null,
        val transportHost: String? = null,
        val grpcServiceName: String? = null,
        val grpcAuthority: String? = null,
        val xhttpMode: String? = null,
        val xhttpExtraJson: String? = null,
        val hy2ObfsType: String? = null,
        val hy2ObfsPassword: String? = null,
        val hy2UpMbps: Int? = null,
        val hy2DownMbps: Int? = null,
        val hy2PortHopping: String? = null,
        val hy2PinSha256: String? = null,
        val ssMethod: String? = null,
        val vmessAlterId: Int = 0,
        val vmessSecurity: String = "auto",
        val vmessHeaderType: String? = null,
        val rawFullConfigJson: String? = null,
        val rawUri: String = "",
        val flagEmoji: String = "\uD83C\uDF10",
        val countryCode: String = "XX",
        val displayProtocol: String? = null,
    )

    @Serializable
    private data class NativeParsedBodyDto(
        val nodes: List<NativeProxySpecDto> = emptyList(),
        val detectedFormat: String = "",
        val isHappEncrypted: Boolean = false,
    )

    @Serializable
    private data class NativeFlagDto(
        val flagEmoji: String = "",
        val countryCode: String = "",
    )

    @Serializable
    private data class NativeConnectionEventDto(
        val id: Long = 0L,
        val host: String = "",
        val port: Int = 0,
        val network: String = "TCP",
        val outbound: String = "PROXY",
        val rawTag: String = "",
        val core: String = "",
        val timestamp: Long = 0L,
        val hitCount: Int = 1,
    )

    @Serializable
    private data class NativeClashConnItemDto(
        val connId: String = "",
        val event: NativeConnectionEventDto = NativeConnectionEventDto(),
    )

    @Serializable
    data class NativeParsedRoutingProfileDto(
        val name: String = "",
        val rules: List<NativeRoutingRuleDto> = emptyList(),
        val directCount: Int = 0,
        val proxyCount: Int = 0,
        val blockCount: Int = 0,
        val remoteUrl: String? = null,
    )

    @Serializable
    data class NativeRoutingRuleDto(
        val id: Long = 0L,
        val pattern: String = "",
        val matchType: String = "DOMAIN_SUFFIX",
        val action: String = "DIRECT",
        val enabled: Boolean = true,
    )

    @Serializable
    private data class NativeXrayBuildOptionsDto(
        val socksPort: Int = 0,
        val httpPort: Int = 0,
        val enableSocksInbound: Boolean = false,
        val enableHttpInbound: Boolean = false,
        val socksUsername: String? = null,
        val socksPassword: String? = null,
        val httpUsername: String? = null,
        val httpPassword: String? = null,
        val preset: String = "ALL_VPN",
        val bypassCountryCode: String = "ru",
        val dnsMode: String = "DOH",
        val dnsPreset: String = "DEFAULT",
        val fakeDnsEnabled: Boolean = false,
        val tlsFragmentEnabled: Boolean = false,
        val fragmentPackets: String = "tlshello",
        val fragmentLength: String = "10-20",
        val fragmentInterval: String = "10-20",
        val customRules: List<NativeRoutingRuleDto> = emptyList(),
        val geoFilesAvailable: Boolean = true,
        val preResolvedHosts: Map<String, String> = emptyMap(),
        val routingProfilesEnabled: Boolean = true,
        val muxEnabled: Boolean = false,
        val ipType: String = "IPV4",
        val customDnsEnabled: Boolean = false,
        val customDnsUrl: String = "",
        val blockQuicEnabled: Boolean = false,
        val applyRoutingToRawJson: Boolean = false,
    )

    @Serializable
    private data class NativeSingBoxBuildOptionsDto(
        val socksPort: Int = 0,
        val httpPort: Int = 0,
        val enableSocksInbound: Boolean = false,
        val enableHttpInbound: Boolean = false,
        val localProxyUsername: String? = null,
        val localProxyPassword: String? = null,
        val preset: String = "ALL_VPN",
        val bypassCountryCode: String = "ru",
        val dnsMode: String = "DOH",
        val dnsPreset: String = "DEFAULT",
        val fakeIpEnabled: Boolean = false,
        val hy2DefaultUpMbps: Int = 50,
        val hy2DefaultDownMbps: Int = 150,
        val customRules: List<NativeRoutingRuleDto> = emptyList(),
        val ruleSetPaths: Map<String, String> = emptyMap(),
        val tunnelMode: String = "TUN_AND_PROXY",
        val routingProfilesEnabled: Boolean = true,
        val muxEnabled: Boolean = false,
        val ipType: String = "IPV4",
        val customDnsEnabled: Boolean = false,
        val customDnsUrl: String = "",
        val blockQuicEnabled: Boolean = false,
        val applyRoutingToRawJson: Boolean = false,
    )

    sealed interface NativeCallOutcome<out T> {
        data class Success<out T>(val value: T?) : NativeCallOutcome<T>
        data class Failure(val error: String?) : NativeCallOutcome<Nothing>
    }

    @JvmStatic
    external fun nativeParseSubscriptionBody(body: String): String

    @JvmStatic
    external fun nativeParseSubscriptionHeaders(headersJson: String, fallbackTitle: String): String

    @JvmStatic
    external fun nativeParseUri(uri: String): String

    @JvmStatic
    external fun nativeDetectBodyFormat(body: String): String

    @JvmStatic
    external fun nativeResolveCountryFlag(name: String): String

    @JvmStatic
    external fun nativeNormalizeXrayJson(rawJson: String, optionsJson: String): String

    @JvmStatic
    external fun nativeBuildXrayConfig(nodeJson: String, optionsJson: String): String

    @JvmStatic
    external fun nativeBuildSingBoxConfig(nodeJson: String, optionsJson: String): String

    @JvmStatic
    external fun nativeParseXrayLogLine(line: String, timestampMs: Long): String

    @JvmStatic
    external fun nativeParseSingBoxConnections(json: String, timestampMs: Long): String

    @JvmStatic
    external fun nativeExtractRootDomain(host: String): String

    @JvmStatic
    external fun nativeBuildXrayChainConfig(
        entryJson: String,
        exitJson: String,
        optionsJson: String,
    ): String

    @JvmStatic
    external fun nativeBuildSingBoxChainConfig(
        entryJson: String,
        exitJson: String,
        optionsJson: String,
    ): String

    @JvmStatic
    external fun nativeParseRoutingProfile(input: String): String

    @JvmStatic
    external fun nativeEncodeRoutingProfile(
        name: String,
        rulesJson: String,
        scheme: String,
    ): String

    private fun <T : Any> decodeEnvelope(
        raw: String,
        dataSerializer: KSerializer<T>,
    ): NativeCallOutcome<T>? {
        if (raw.isBlank()) return null
        return try {
            val envelope = json.decodeFromString(
                NativeEnvelope.serializer(dataSerializer.nullable),
                raw,
            )
            if (!envelope.ok) {
                NativeCallOutcome.Failure(envelope.error)
            } else {
                NativeCallOutcome.Success(envelope.data)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun RoutingRuleEntity.toDto(): NativeRoutingRuleDto = NativeRoutingRuleDto(
        id = id,
        pattern = pattern,
        matchType = matchType,
        action = action,
        enabled = enabled,
    )

    private fun XrayBuildOptions.toDto(): NativeXrayBuildOptionsDto = NativeXrayBuildOptionsDto(
        socksPort = socksPort,
        httpPort = httpPort,
        enableSocksInbound = enableSocksInbound,
        enableHttpInbound = enableHttpInbound,
        socksUsername = socksUsername,
        socksPassword = socksPassword,
        httpUsername = httpUsername,
        httpPassword = httpPassword,
        preset = preset.name,
        bypassCountryCode = bypassCountryCode,
        dnsMode = dnsMode.name,
        dnsPreset = dnsPreset.name,
        fakeDnsEnabled = fakeDnsEnabled,
        tlsFragmentEnabled = tlsFragmentEnabled,
        fragmentPackets = fragmentPackets,
        fragmentLength = fragmentLength,
        fragmentInterval = fragmentInterval,
        customRules = customRules.map { it.toDto() },
        geoFilesAvailable = geoFilesAvailable,
        preResolvedHosts = preResolvedHosts,
        routingProfilesEnabled = routingProfilesEnabled,
        muxEnabled = muxEnabled,
        ipType = ipType.name,
        customDnsEnabled = customDnsEnabled,
        customDnsUrl = customDnsUrl,
        blockQuicEnabled = blockQuicEnabled,
        applyRoutingToRawJson = applyRoutingToRawJson,
    )

    private fun BuildConfigOptions.toDto(): NativeSingBoxBuildOptionsDto = NativeSingBoxBuildOptionsDto(
        socksPort = socksPort,
        httpPort = httpPort,
        enableSocksInbound = enableSocksInbound,
        enableHttpInbound = enableHttpInbound,
        localProxyUsername = localProxyUsername,
        localProxyPassword = localProxyPassword,
        preset = preset.name,
        bypassCountryCode = bypassCountryCode,
        dnsMode = dnsMode.name,
        dnsPreset = dnsPreset.name,
        fakeIpEnabled = fakeIpEnabled,
        hy2DefaultUpMbps = hy2DefaultUpMbps,
        hy2DefaultDownMbps = hy2DefaultDownMbps,
        customRules = customRules.map { it.toDto() },
        ruleSetPaths = ruleSetPaths,
        tunnelMode = tunnelMode.name,
        routingProfilesEnabled = routingProfilesEnabled,
        muxEnabled = muxEnabled,
        ipType = ipType.name,
        customDnsEnabled = customDnsEnabled,
        customDnsUrl = customDnsUrl,
        blockQuicEnabled = blockQuicEnabled,
        applyRoutingToRawJson = applyRoutingToRawJson,
    )

    private fun NativeProxySpecDto.toSpec(): ProxyOutboundSpec {
        val proto = runCatching { ProxyProtocol.valueOf(protocol.uppercase()) }
            .getOrDefault(ProxyProtocol.VLESS)
        return ProxyOutboundSpec(
            protocol = proto,
            name = name,
            host = host,
            port = port,
            uuidOrPassword = uuidOrPassword,
            flow = flow,
            network = network,
            tlsEnabled = tlsEnabled,
            sni = sni,
            insecure = insecure,
            pinnedPeerCertSha256 = pinnedPeerCertSha256,
            verifyPeerCertByName = verifyPeerCertByName,
            fingerprint = fingerprint,
            alpn = alpn,
            realityPublicKey = realityPublicKey,
            realityShortId = realityShortId,
            realitySpiderX = realitySpiderX,
            transportPath = transportPath,
            transportHost = transportHost,
            grpcServiceName = grpcServiceName,
            grpcAuthority = grpcAuthority,
            xhttpMode = xhttpMode,
            xhttpExtraJson = xhttpExtraJson,
            hy2ObfsType = hy2ObfsType,
            hy2ObfsPassword = hy2ObfsPassword,
            hy2UpMbps = hy2UpMbps,
            hy2DownMbps = hy2DownMbps,
            hy2PortHopping = hy2PortHopping,
            hy2PinSha256 = hy2PinSha256,
            ssMethod = ssMethod,
            vmessAlterId = vmessAlterId,
            vmessSecurity = vmessSecurity,
            vmessHeaderType = vmessHeaderType,
            rawFullConfigJson = rawFullConfigJson,
            rawUri = rawUri,
            flagEmoji = flagEmoji,
            countryCode = countryCode,
            displayProtocol = displayProtocol,
        )
    }

    private fun NativeConnectionEventDto.toEvent(): ConnectionEvent = ConnectionEvent(
        id = id,
        host = host,
        port = port,
        network = network,
        outbound = outbound,
        rawTag = rawTag,
        core = core,
        timestamp = timestamp,
        hitCount = hitCount,
    )

    fun parseSubscriptionBodyOrNull(
        decryptedBody: String,
        baseMeta: SubscriptionMeta,
    ): ParsedSubscription? {
        if (!isNativeAvailable) return null
        return try {
            val outcome = decodeEnvelope(
                nativeParseSubscriptionBody(decryptedBody),
                NativeParsedBodyDto.serializer(),
            ) ?: return null
            val parsed = (outcome as? NativeCallOutcome.Success)?.value ?: return null
            ParsedSubscription(
                meta = baseMeta,
                nodes = parsed.nodes.map { it.toSpec() },
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun parseSubscriptionHeadersOrNull(
        rawHeaders: Map<String, String>,
        fallbackTitle: String?,
    ): SubscriptionMeta? {
        if (!isNativeAvailable) return null
        return try {
            val headersJson = json.encodeToString(
                MapSerializer(String.serializer(), String.serializer()),
                rawHeaders,
            )
            val outcome = decodeEnvelope(
                nativeParseSubscriptionHeaders(headersJson, fallbackTitle ?: ""),
                NativeMetaDto.serializer(),
            ) ?: return null
            val dto = (outcome as? NativeCallOutcome.Success)?.value ?: return null
            SubscriptionMeta(
                title = dto.title?.takeIf { it.isNotBlank() }
                    ?: fallbackTitle?.takeIf { it.isNotBlank() },
                uploadBytes = dto.uploadBytes,
                downloadBytes = dto.downloadBytes,
                totalBytes = dto.totalBytes,
                expireEpochSec = dto.expireEpochSec,
                updateIntervalHours = dto.updateIntervalHours,
                supportUrl = dto.supportUrl,
                webPageUrl = dto.webPageUrl,
                announce = dto.announce,
                isEncrypted = dto.isEncrypted,
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun parseUriOutcome(rawUri: String): NativeCallOutcome<ProxyOutboundSpec?>? {
        if (!isNativeAvailable) return null
        return try {
            val outcome = decodeEnvelope(
                nativeParseUri(rawUri),
                NativeProxySpecDto.serializer(),
            ) ?: return null
            when (outcome) {
                is NativeCallOutcome.Failure -> NativeCallOutcome.Failure(outcome.error)
                is NativeCallOutcome.Success -> NativeCallOutcome.Success(outcome.value?.toSpec())
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun detectBodyFormatOrNull(rawBody: String): String? {
        if (!isNativeAvailable) return null
        return try {
            val outcome = decodeEnvelope(nativeDetectBodyFormat(rawBody), String.serializer())
                ?: return null
            (outcome as? NativeCallOutcome.Success)?.value?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    fun resolveCountryFlagOrNull(name: String): Pair<String, String>? {
        if (!isNativeAvailable) return null
        return try {
            val outcome = decodeEnvelope(
                nativeResolveCountryFlag(name),
                NativeFlagDto.serializer(),
            ) ?: return null
            val dto = (outcome as? NativeCallOutcome.Success)?.value ?: return null
            if (dto.flagEmoji.isBlank() || dto.countryCode.isBlank()) null
            else dto.flagEmoji to dto.countryCode
        } catch (_: Throwable) {
            null
        }
    }

    fun normalizeXrayJsonOrNull(rawJson: String, options: XrayBuildOptions): String? {
        if (!isNativeAvailable) return null
        return try {
            val optionsJson = json.encodeToString(NativeXrayBuildOptionsDto.serializer(), options.toDto())
            val outcome = decodeEnvelope(
                nativeNormalizeXrayJson(rawJson, optionsJson),
                String.serializer(),
            ) ?: return null
            (outcome as? NativeCallOutcome.Success)?.value?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    fun buildXrayConfigOutcome(
        spec: ProxyOutboundSpec,
        options: XrayBuildOptions,
    ): NativeCallOutcome<String?>? {
        if (!isNativeAvailable) return null
        return try {
            val nodeJson = json.encodeToString(spec)
            val optionsJson = json.encodeToString(NativeXrayBuildOptionsDto.serializer(), options.toDto())
            decodeEnvelope(
                nativeBuildXrayConfig(nodeJson, optionsJson),
                String.serializer(),
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun buildXrayConfigOrNull(
        spec: ProxyOutboundSpec,
        options: XrayBuildOptions,
    ): String? {
        return (buildXrayConfigOutcome(spec, options) as? NativeCallOutcome.Success)
            ?.value
            ?.takeIf { it.isNotBlank() }
    }

    fun buildSingBoxConfigOutcome(
        spec: ProxyOutboundSpec,
        options: BuildConfigOptions,
    ): NativeCallOutcome<String?>? {
        if (!isNativeAvailable) return null
        return try {
            val nodeJson = json.encodeToString(spec)
            val optionsJson = json.encodeToString(NativeSingBoxBuildOptionsDto.serializer(), options.toDto())
            decodeEnvelope(
                nativeBuildSingBoxConfig(nodeJson, optionsJson),
                String.serializer(),
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun buildSingBoxConfigOrNull(
        spec: ProxyOutboundSpec,
        options: BuildConfigOptions,
    ): String? {
        return (buildSingBoxConfigOutcome(spec, options) as? NativeCallOutcome.Success)
            ?.value
            ?.takeIf { it.isNotBlank() }
    }

    fun parseXrayLogLineOutcome(
        line: String,
        timestampMs: Long,
    ): NativeCallOutcome<ConnectionEvent?>? {
        if (!isNativeAvailable) return null
        return try {
            val outcome = decodeEnvelope(
                nativeParseXrayLogLine(line, timestampMs),
                NativeConnectionEventDto.serializer(),
            ) ?: return null
            when (outcome) {
                is NativeCallOutcome.Failure -> NativeCallOutcome.Failure(outcome.error)
                is NativeCallOutcome.Success -> NativeCallOutcome.Success(outcome.value?.toEvent())
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun parseSingBoxConnectionsOrNull(
        jsonStr: String,
        timestampMs: Long,
    ): List<Pair<String, ConnectionEvent>>? {
        if (!isNativeAvailable) return null
        return try {
            val outcome = decodeEnvelope(
                nativeParseSingBoxConnections(jsonStr, timestampMs),
                ListSerializer(NativeClashConnItemDto.serializer()),
            ) ?: return null
            val items = (outcome as? NativeCallOutcome.Success)?.value ?: return null
            items.map { it.connId to it.event.toEvent() }
        } catch (_: Throwable) {
            null
        }
    }

    fun extractRootDomainOrNull(host: String): String? {
        if (!isNativeAvailable) return null
        return try {
            val outcome = decodeEnvelope(nativeExtractRootDomain(host), String.serializer())
                ?: return null
            (outcome as? NativeCallOutcome.Success)?.value
        } catch (_: Throwable) {
            null
        }
    }

    fun buildXrayChainConfigOutcome(
        entrySpec: ProxyOutboundSpec,
        exitSpec: ProxyOutboundSpec,
        options: XrayBuildOptions,
    ): NativeCallOutcome<String?>? {
        if (!isNativeAvailable) return null
        return try {
            val entryJson = json.encodeToString(entrySpec)
            val exitJson = json.encodeToString(exitSpec)
            val optionsJson = json.encodeToString(NativeXrayBuildOptionsDto.serializer(), options.toDto())
            decodeEnvelope(
                nativeBuildXrayChainConfig(entryJson, exitJson, optionsJson),
                String.serializer(),
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun buildXrayChainConfigOrNull(
        entrySpec: ProxyOutboundSpec,
        exitSpec: ProxyOutboundSpec,
        options: XrayBuildOptions,
    ): String? {
        return (buildXrayChainConfigOutcome(entrySpec, exitSpec, options) as? NativeCallOutcome.Success)
            ?.value
            ?.takeIf { it.isNotBlank() }
    }

    fun buildSingBoxChainConfigOutcome(
        entrySpec: ProxyOutboundSpec,
        exitSpec: ProxyOutboundSpec,
        options: BuildConfigOptions,
    ): NativeCallOutcome<String?>? {
        if (!isNativeAvailable) return null
        return try {
            val entryJson = json.encodeToString(entrySpec)
            val exitJson = json.encodeToString(exitSpec)
            val optionsJson = json.encodeToString(NativeSingBoxBuildOptionsDto.serializer(), options.toDto())
            decodeEnvelope(
                nativeBuildSingBoxChainConfig(entryJson, exitJson, optionsJson),
                String.serializer(),
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun buildSingBoxChainConfigOrNull(
        entrySpec: ProxyOutboundSpec,
        exitSpec: ProxyOutboundSpec,
        options: BuildConfigOptions,
    ): String? {
        return (buildSingBoxChainConfigOutcome(entrySpec, exitSpec, options) as? NativeCallOutcome.Success)
            ?.value
            ?.takeIf { it.isNotBlank() }
    }

    fun parseRoutingProfileOutcome(input: String): NativeCallOutcome<NativeParsedRoutingProfileDto?>? {
        if (!isNativeAvailable) return null
        return try {
            decodeEnvelope(
                nativeParseRoutingProfile(input),
                NativeParsedRoutingProfileDto.serializer(),
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun encodeRoutingProfileOrNull(
        name: String,
        rules: List<RoutingRuleEntity>,
        scheme: String = "vela",
    ): String? {
        if (!isNativeAvailable) return null
        return try {
            val rulesJson = json.encodeToString(
                ListSerializer(NativeRoutingRuleDto.serializer()),
                rules.map { it.toDto() },
            )
            val outcome = decodeEnvelope(
                nativeEncodeRoutingProfile(name, rulesJson, scheme),
                String.serializer(),
            ) ?: return null
            (outcome as? NativeCallOutcome.Success)?.value?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }
}
