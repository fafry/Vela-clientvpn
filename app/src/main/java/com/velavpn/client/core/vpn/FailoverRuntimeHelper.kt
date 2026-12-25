package com.velavpn.client.core.vpn

import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.prefs.CoreStrategy
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.data.prefs.DnsMode
import com.velavpn.client.data.prefs.DnsPreset
import com.velavpn.client.data.prefs.IpType
import com.velavpn.client.data.prefs.RoutingPreset
import com.velavpn.client.data.prefs.TunnelMode
import com.velavpn.client.data.prefs.VelaTunStackMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

@Serializable
data class FailoverCandidatePayload(
    val id: Long,
    val name: String,
    val latencyMs: Int? = null,
    val sortOrder: Int = 0,
    val outboundSpecJson: String,
    val rawFullConfigJson: String? = null,
    val rawFormat: String? = null,
)

@Serializable
data class FailoverRuleDto(
    val id: Long = 0,
    val pattern: String,
    val matchType: String,
    val action: String,
    val enabled: Boolean = true,
)

@Serializable
data class FailoverContextPayload(
    val isAutoSelectMode: Boolean = false,
    val autoFailoverEnabled: Boolean = true,
    val coreStrategy: String = "AUTO",
    val tunnelMode: String = "TUN_AND_PROXY",
    val routingPreset: String = "ALL_VPN",
    val bypassCountryCode: String = "ru",
    val dnsMode: String = "DOH",
    val dnsPreset: String = "DEFAULT",
    val fakeIpEnabled: Boolean = false,
    val routingProfilesEnabled: Boolean = true,
    val muxEnabled: Boolean = false,
    val ipType: String = "IPV4",
    val customDnsEnabled: Boolean = false,
    val customDnsUrl: String = "",
    val tlsFragmentEnabled: Boolean = false,
    val tlsFragmentPackets: String = "tlshello",
    val tlsFragmentLength: String = "10-20",
    val tlsFragmentInterval: String = "10-20",
    val hy2DefaultUpMbps: Int = 50,
    val hy2DefaultDownMbps: Int = 150,
    val xrayTunEngine: String = "VELA_TUN",
    val velaTunStackMode: String = "GVISOR",
    val blockQuicEnabled: Boolean = false,
    val updateViaVpnEnabled: Boolean = true,
    val localProxyShareEnabled: Boolean = false,
    val killSwitchEnabled: Boolean = false,
    val applyRoutingToRawJson: Boolean = false,
    val customRules: List<FailoverRuleDto> = emptyList(),
    val candidates: List<FailoverCandidatePayload> = emptyList(),
)

object FailoverRuntimeHelper {

    private val probeBaseClient: OkHttpClient = OkHttpClient()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        explicitNulls = false
    }

    fun encodeContext(ctx: FailoverContextPayload): String =
        json.encodeToString(FailoverContextPayload.serializer(), ctx)

    fun decodeContext(raw: String?): FailoverContextPayload? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "null") return null
        return runCatching {
            json.decodeFromString(FailoverContextPayload.serializer(), text)
        }.getOrNull()
    }

    fun toSelectorCandidates(payload: FailoverContextPayload): List<AutoFailoverSelector.CandidateNode> =
        payload.candidates
            .sortedWith(compareBy({ it.sortOrder }, { it.id }))
            .map { candidate ->
                AutoFailoverSelector.CandidateNode(
                    id = candidate.id,
                    name = candidate.name,
                    latencyMs = candidate.latencyMs,
                    sortOrder = candidate.sortOrder,
                )
            }

    private fun resolveStrategy(name: String?): CoreStrategy =
        runCatching { CoreStrategy.valueOf(name?.trim()?.uppercase() ?: "AUTO") }
            .getOrDefault(CoreStrategy.AUTO)

    private fun resolveTunnelMode(name: String?): TunnelMode =
        runCatching { TunnelMode.valueOf(name?.trim()?.uppercase() ?: "TUN_AND_PROXY") }
            .getOrDefault(TunnelMode.TUN_AND_PROXY)

    private fun resolvePreset(name: String?): RoutingPreset =
        runCatching { RoutingPreset.valueOf(name?.trim()?.uppercase() ?: "ALL_VPN") }
            .getOrDefault(RoutingPreset.ALL_VPN)

    private fun resolveDnsMode(name: String?): DnsMode =
        runCatching { DnsMode.valueOf(name?.trim()?.uppercase() ?: "DOH") }
            .getOrDefault(DnsMode.DOH)

    private fun resolveDnsPreset(name: String?): DnsPreset =
        runCatching { DnsPreset.valueOf(name?.trim()?.uppercase() ?: "DEFAULT") }
            .getOrDefault(DnsPreset.DEFAULT)

    private fun resolveIpType(name: String?): IpType =
        runCatching { IpType.valueOf(name?.trim()?.uppercase() ?: "IPV4") }
            .getOrDefault(IpType.IPV4)

    suspend fun buildConfigForCandidate(
        candidate: FailoverCandidatePayload,
        ctx: FailoverContextPayload,
        xrayAssetManager: XrayAssetManager,
        ruleSetManager: RuleSetManager,
        localProxyConfig: LocalProxyConfig? = null,
    ): Pair<CoreType, String> {
        val spec = json.decodeFromString<ProxyOutboundSpec>(candidate.outboundSpecJson)
            .copy(rawFullConfigJson = candidate.rawFullConfigJson)

        val selection = CoreSelector.selectCore(
            spec = spec,
            strategy = resolveStrategy(ctx.coreStrategy),
            rawFormat = candidate.rawFormat,
        )

        val preset = resolvePreset(ctx.routingPreset)
        val tunnelMode = resolveTunnelMode(ctx.tunnelMode)
        val dnsMode = resolveDnsMode(ctx.dnsMode)
        val dnsPreset = resolveDnsPreset(ctx.dnsPreset)
        val ipType = resolveIpType(ctx.ipType)
        val country = ctx.bypassCountryCode.trim().lowercase().ifBlank { "ru" }
        val rules = ctx.customRules.map {
            RoutingRuleEntity(
                id = it.id,
                pattern = it.pattern,
                matchType = it.matchType,
                action = it.action,
                enabled = it.enabled,
            )
        }

        val proxyCfg = localProxyConfig ?: LocalProxySession.createForSession(
            shareEnabled = ctx.localProxyShareEnabled,
            needsSocks = (selection.core == CoreType.XRAY && tunnelMode == TunnelMode.PROXY_ONLY) ||
                ctx.localProxyShareEnabled,
            needsHttp = (tunnelMode != TunnelMode.TUN_ONLY && ctx.updateViaVpnEnabled) ||
                ctx.localProxyShareEnabled ||
                (selection.core == CoreType.SING_BOX && ctx.updateViaVpnEnabled),
        )
        val configJson = if (spec.hasAmneziaWgParams) {
            if (tunnelMode == TunnelMode.PROXY_ONLY) {
                throw IllegalStateException("AmneziaWG requires TUN mode during failover")
            }
            return CoreType.XRAY to AmneziaWgConfigBuilder.buildJson(spec).getOrThrow()
        } else when (selection.core) {
            CoreType.XRAY -> {
                val hasGeo = runCatching { xrayAssetManager.hasGeoAssets() }.getOrDefault(false)
                XrayConfigBuilder.buildXrayConfigJson(
                    spec = spec,
                    options = XrayBuildOptions(
                        socksPort = proxyCfg.socksPort,
                        httpPort = proxyCfg.httpPort,
                        enableSocksInbound = proxyCfg.hasSocks,
                        enableHttpInbound = proxyCfg.hasHttp,
                        socksUsername = proxyCfg.username,
                        socksPassword = proxyCfg.password,
                        httpUsername = proxyCfg.username,
                        httpPassword = proxyCfg.password,
                        preset = preset,
                        bypassCountryCode = country,
                        dnsMode = dnsMode,
                        dnsPreset = dnsPreset,
                        fakeDnsEnabled = ctx.fakeIpEnabled,
                        tlsFragmentEnabled = ctx.tlsFragmentEnabled,
                        fragmentPackets = ctx.tlsFragmentPackets,
                        fragmentLength = ctx.tlsFragmentLength,
                        fragmentInterval = ctx.tlsFragmentInterval,
                        customRules = rules,
                        geoFilesAvailable = hasGeo,
                        routingProfilesEnabled = ctx.routingProfilesEnabled,
                        muxEnabled = ctx.muxEnabled,
                        ipType = ipType,
                        customDnsEnabled = ctx.customDnsEnabled,
                        customDnsUrl = ctx.customDnsUrl,
                        blockQuicEnabled = ctx.blockQuicEnabled,
                        applyRoutingToRawJson = ctx.applyRoutingToRawJson,
                    ),
                )
            }
            CoreType.SING_BOX -> {
                val neededTags = RuleSetManager.collectNeededRuleSetTags(
                    routingProfilesEnabled = ctx.routingProfilesEnabled,
                    preset = preset,
                    bypassCountryCode = country,
                    customRules = rules,
                )
                val ruleSetPaths = ruleSetManager.ensureRuleSetsCachedParallel(neededTags)
                ConfigBuilder.buildSingBoxConfigJson(
                    spec = spec,
                    options = BuildConfigOptions(
                        preset = preset,
                        bypassCountryCode = country,
                        dnsMode = dnsMode,
                        dnsPreset = dnsPreset,
                        fakeIpEnabled = ctx.fakeIpEnabled,
                        hy2DefaultUpMbps = ctx.hy2DefaultUpMbps,
                        hy2DefaultDownMbps = ctx.hy2DefaultDownMbps,
                        customRules = rules,
                        ruleSetPaths = ruleSetPaths,
                        tunnelMode = tunnelMode,
                        routingProfilesEnabled = ctx.routingProfilesEnabled,
                        muxEnabled = ctx.muxEnabled,
                        ipType = ipType,
                        customDnsEnabled = ctx.customDnsEnabled,
                        customDnsUrl = ctx.customDnsUrl,
                        blockQuicEnabled = ctx.blockQuicEnabled,
                        socksPort = proxyCfg.socksPort,
                        httpPort = proxyCfg.httpPort,
                        enableSocksInbound = proxyCfg.hasSocks,
                        enableHttpInbound = proxyCfg.hasHttp,
                        localProxyUsername = proxyCfg.username,
                        localProxyPassword = proxyCfg.password,
                        applyRoutingToRawJson = ctx.applyRoutingToRawJson,
                    ),
                )
            }
        }

        return selection.core to configJson
    }

    fun probeThroughLocalProxy(
        tunnelMode: TunnelMode,
        url: String = "https://www.gstatic.com/generate_204",
        timeoutMs: Int = 4000,
        localProxyConfig: LocalProxyConfig? = VpnRuntimeState.localProxyConfig,
    ): Boolean {
        val candidates = VpnProxyClientFactory.resolveProxyCandidates(
            isVpnConnected = true,
            updateViaVpnEnabled = true,
            tunnelMode = tunnelMode,
            localProxyConfig = localProxyConfig,
        )
        if (candidates.isEmpty()) return false
        val auth = localProxyConfig?.takeIf { it.hasAuth }?.let {
            VpnProxyClientFactory.buildProxyAuthenticator(it.username!!, it.password!!)
        }
        for (proxy in candidates) {
            val ok = runCatching {
                val client = probeBaseClient.newBuilder()
                    .proxy(proxy)
                    .apply {
                        if (auth != null && proxy.type() == java.net.Proxy.Type.HTTP) {
                            proxyAuthenticator(auth)
                        }
                    }
                    .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    .build()
                client.newCall(
                    Request.Builder().url(url).get().build(),
                ).execute().use { resp ->
                    resp.code == 204 || resp.isSuccessful
                }
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }
}
