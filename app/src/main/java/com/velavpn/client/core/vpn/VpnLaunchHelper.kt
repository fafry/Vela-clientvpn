package com.velavpn.client.core.vpn

import android.content.Context
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.data.db.ProxyChainEntity
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.prefs.AppPrefsStore
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.data.prefs.ServerSortMode
import com.velavpn.client.data.prefs.SplitTunnelMode
import com.velavpn.client.data.prefs.TunnelMode
import com.velavpn.client.data.prefs.VelaTunStackMode
import com.velavpn.client.data.prefs.XrayTunEngine
import com.velavpn.client.ui.components.ServerDisplayFormatter
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

data class PreparedVpnLaunch(
    val selection: CoreSelectionResult,
    val configJson: String,
    val nodeId: Long,
    val nodeName: String,
    val splitMode: SplitTunnelMode,
    val splitPackages: Set<String>,
    val tunnelMode: TunnelMode,
    val ipType: com.velavpn.client.data.prefs.IpType,
    val showSpeedInNotification: Boolean,
    val wakeLockEnabled: Boolean,
    val autoFailoverEnabled: Boolean,
    val isAutoSelectMode: Boolean,
    val failoverContextJson: String?,
    val xrayTunEngine: XrayTunEngine,
    val velaTunStackMode: VelaTunStackMode,
    val localProxyConfig: LocalProxyConfig,
    val killSwitchEnabled: Boolean,
)

object VpnLaunchHelper {

    fun buildFailoverContextJson(
        allNodes: List<ServerNodeEntity>,
        prefsStore: AppPrefsStore,
        enabledRules: List<RoutingRuleEntity>,
        isAutoSelectMode: Boolean,
        autoFailoverEnabled: Boolean,
    ): String {
        val sortedCandidates = ServerNodeListFilter.filterAndSort(
            nodes = allNodes,
            sortMode = ServerSortMode.BY_PING,
            hideUnreachable = false,
        ).take(30)
        val ctx = FailoverContextPayload(
            isAutoSelectMode = isAutoSelectMode,
            autoFailoverEnabled = autoFailoverEnabled,
            coreStrategy = prefsStore.coreStrategy.name,
            tunnelMode = prefsStore.tunnelMode.name,
            routingPreset = prefsStore.routingPreset.name,
            bypassCountryCode = prefsStore.bypassCountryCode,
            dnsMode = prefsStore.dnsMode.name,
            dnsPreset = prefsStore.dnsPreset.name,
            fakeIpEnabled = prefsStore.fakeIpEnabled,
            routingProfilesEnabled = prefsStore.routingProfilesEnabled,
            muxEnabled = prefsStore.muxEnabled,
            ipType = prefsStore.ipType.name,
            customDnsEnabled = prefsStore.customDnsEnabled,
            customDnsUrl = prefsStore.customDnsUrl,
            tlsFragmentEnabled = prefsStore.tlsFragmentEnabled,
            tlsFragmentPackets = prefsStore.tlsFragmentPackets,
            tlsFragmentLength = prefsStore.tlsFragmentLength,
            tlsFragmentInterval = prefsStore.tlsFragmentInterval,
            hy2DefaultUpMbps = prefsStore.hy2DefaultUpMbps,
            hy2DefaultDownMbps = prefsStore.hy2DefaultDownMbps,
            xrayTunEngine = prefsStore.xrayTunEngine.name,
            velaTunStackMode = prefsStore.velaTunStackMode.name,
            blockQuicEnabled = prefsStore.blockQuicEnabled,
            updateViaVpnEnabled = prefsStore.updateViaVpnEnabled,
            localProxyShareEnabled = prefsStore.localProxyShareEnabled,
            killSwitchEnabled = prefsStore.killSwitchEnabled,
            applyRoutingToRawJson = prefsStore.applyRoutingToRawJson,
            customRules = enabledRules.map {
                FailoverRuleDto(
                    id = it.id,
                    pattern = it.pattern,
                    matchType = it.matchType,
                    action = it.action,
                    enabled = it.enabled,
                )
            },
            candidates = sortedCandidates.map {
                FailoverCandidatePayload(
                    id = it.id,
                    name = it.name,
                    latencyMs = it.latencyMs,
                    sortOrder = it.sortOrder,
                    outboundSpecJson = it.outboundSpecJson,
                    rawFullConfigJson = it.rawFullSingBoxJson,
                    rawFormat = it.rawFormat,
                )
            },
        )
        return FailoverRuntimeHelper.encodeContext(ctx)
    }

    suspend fun prepareNodeLaunch(
        node: ServerNodeEntity,
        prefsStore: AppPrefsStore,
        xrayAssetManager: XrayAssetManager,
        ruleSetManager: RuleSetManager,
        enabledRules: List<RoutingRuleEntity>,
        json: Json,
        allCandidates: List<ServerNodeEntity> = emptyList(),
        isAutoSelectMode: Boolean = false,
        autoFailoverEnabled: Boolean = prefsStore.autoFailoverEnabled,
    ): PreparedVpnLaunch {
        val spec = json.decodeFromString<ProxyOutboundSpec>(node.outboundSpecJson)
            .copy(rawFullConfigJson = node.rawFullSingBoxJson)

        val tunnelMode = prefsStore.tunnelMode
        if (spec.hasAmneziaWgParams) {
            if (tunnelMode == TunnelMode.PROXY_ONLY) {
                throw IllegalStateException("AmneziaWG работает только в режиме TUN (выберите «Только TUN» или «TUN + Proxy»).")
            }
            val awgJson = AmneziaWgConfigBuilder.buildJson(spec).getOrThrow()
            val awgSelection = CoreSelectionResult(
                core = CoreType.XRAY,
                forcedReason = if (prefsStore.coreStrategy == com.velavpn.client.data.prefs.CoreStrategy.PREFER_SINGBOX) {
                    "AmneziaWG запущен через встроенное ядро amneziawg-go (:xray)"
                } else null,
            )
            val displayName = if (isAutoSelectMode) {
                "🚀 Авто | ${ServerDisplayFormatter.formatNodeWithFlag(node.flagEmoji, node.name)}"
            } else {
                ServerDisplayFormatter.formatNodeWithFlag(node.flagEmoji, node.name)
            }
            val ctxJson = if (allCandidates.size > 1 && autoFailoverEnabled) {
                buildFailoverContextJson(
                    allNodes = allCandidates,
                    prefsStore = prefsStore,
                    enabledRules = enabledRules,
                    isAutoSelectMode = isAutoSelectMode,
                    autoFailoverEnabled = autoFailoverEnabled,
                )
            } else null
            VpnRuntimeState.appendLog(
                "Preparing AmneziaWG (Direct L3 TUN) launch for ${node.name}",
                LogSource.APP,
            )
            return PreparedVpnLaunch(
                selection = awgSelection,
                configJson = awgJson,
                nodeId = node.id,
                nodeName = displayName,
                splitMode = prefsStore.splitTunnelMode,
                splitPackages = prefsStore.splitTunnelPackages,
                tunnelMode = tunnelMode,
                ipType = prefsStore.ipType,
                showSpeedInNotification = prefsStore.showSpeedInNotification,
                wakeLockEnabled = prefsStore.wakeLockEnabled,
                autoFailoverEnabled = autoFailoverEnabled && ctxJson != null,
                isAutoSelectMode = isAutoSelectMode,
                failoverContextJson = ctxJson,
                xrayTunEngine = prefsStore.xrayTunEngine,
                velaTunStackMode = prefsStore.velaTunStackMode,
                localProxyConfig = LocalProxySession.DISABLED,
                killSwitchEnabled = prefsStore.killSwitchEnabled,
            )
        }

        val selection = CoreSelector.selectCore(spec, prefsStore.coreStrategy, node.rawFormat)
        val routingProfilesEnabled = prefsStore.routingProfilesEnabled
        val preset = prefsStore.routingPreset
        val country = prefsStore.bypassCountryCode
        val muxEnabled = prefsStore.muxEnabled
        val ipType = prefsStore.ipType
        val customDnsEnabled = prefsStore.customDnsEnabled
        val customDnsUrl = prefsStore.customDnsUrl

        if (muxEnabled) {
            val muxSafe = when (selection.core) {
                CoreType.XRAY -> XrayConfigBuilder.isMuxSupported(spec)
                CoreType.SING_BOX -> ConfigBuilder.isMuxSupported(spec)
            }
            if (!muxSafe) {
                VpnRuntimeState.appendLog(
                    "Mux skipped for ${node.name} (${node.protocol}${spec.flow?.let { " $it" } ?: ""})",
                    LogSource.APP,
                )
            }
        }

        val proxyCfg = LocalProxySession.createForSession(
            shareEnabled = prefsStore.localProxyShareEnabled,
            needsSocks = prefsStore.localProxyShareEnabled ||
                (selection.core == CoreType.XRAY && tunnelMode == TunnelMode.PROXY_ONLY),
            needsHttp = prefsStore.localProxyShareEnabled ||
                (tunnelMode != TunnelMode.TUN_ONLY && prefsStore.updateViaVpnEnabled) ||
                (selection.core == CoreType.SING_BOX && prefsStore.updateViaVpnEnabled),
        )

        val cfgJson = when (selection.core) {
            CoreType.XRAY -> {
                val hasGeo = xrayAssetManager.hasGeoAssets()
                if (!hasGeo) {
                    VpnRuntimeState.appendLog(
                        "geoip.dat / geosite.dat missing; stripping geo rules before start",
                        LogSource.XRAY,
                    )
                }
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
                        dnsMode = prefsStore.dnsMode,
                        dnsPreset = prefsStore.dnsPreset,
                        fakeDnsEnabled = prefsStore.fakeIpEnabled,
                        tlsFragmentEnabled = prefsStore.tlsFragmentEnabled,
                        fragmentPackets = prefsStore.tlsFragmentPackets,
                        fragmentLength = prefsStore.tlsFragmentLength,
                        fragmentInterval = prefsStore.tlsFragmentInterval,
                        customRules = enabledRules,
                        geoFilesAvailable = hasGeo,
                        routingProfilesEnabled = routingProfilesEnabled,
                        muxEnabled = muxEnabled,
                        ipType = ipType,
                        customDnsEnabled = customDnsEnabled,
                        customDnsUrl = customDnsUrl,
                        blockQuicEnabled = prefsStore.blockQuicEnabled,
                        applyRoutingToRawJson = prefsStore.applyRoutingToRawJson,
                    ),
                )
            }
            CoreType.SING_BOX -> {
                val neededTags = RuleSetManager.collectNeededRuleSetTags(
                    routingProfilesEnabled = routingProfilesEnabled,
                    preset = preset,
                    bypassCountryCode = country,
                    customRules = enabledRules,
                )
                val ruleSetPaths = ruleSetManager.ensureRuleSetsCachedParallel(neededTags)
                ConfigBuilder.buildSingBoxConfigJson(
                    spec = spec,
                    options = BuildConfigOptions(
                        preset = preset,
                        bypassCountryCode = country,
                        dnsMode = prefsStore.dnsMode,
                        dnsPreset = prefsStore.dnsPreset,
                        fakeIpEnabled = prefsStore.fakeIpEnabled,
                        hy2DefaultUpMbps = prefsStore.hy2DefaultUpMbps,
                        hy2DefaultDownMbps = prefsStore.hy2DefaultDownMbps,
                        customRules = enabledRules,
                        ruleSetPaths = ruleSetPaths,
                        tunnelMode = tunnelMode,
                        routingProfilesEnabled = routingProfilesEnabled,
                        muxEnabled = muxEnabled,
                        ipType = ipType,
                        customDnsEnabled = customDnsEnabled,
                        customDnsUrl = customDnsUrl,
                        blockQuicEnabled = prefsStore.blockQuicEnabled,
                        socksPort = proxyCfg.socksPort,
                        httpPort = proxyCfg.httpPort,
                        enableSocksInbound = proxyCfg.hasSocks,
                        enableHttpInbound = proxyCfg.hasHttp,
                        localProxyUsername = proxyCfg.username,
                        localProxyPassword = proxyCfg.password,
                        applyRoutingToRawJson = prefsStore.applyRoutingToRawJson,
                    ),
                )
            }
        }

        val baseTitle = ServerDisplayFormatter.formatNodeWithFlag(node.flagEmoji, node.name)
        val displayName = if (isAutoSelectMode) "🚀 Авто | $baseTitle" else baseTitle
        val ctxJson = if (allCandidates.size > 1 && autoFailoverEnabled) {
            buildFailoverContextJson(
                allNodes = allCandidates,
                prefsStore = prefsStore,
                enabledRules = enabledRules,
                isAutoSelectMode = isAutoSelectMode,
                autoFailoverEnabled = autoFailoverEnabled,
            )
        } else null

        return PreparedVpnLaunch(
            selection = selection,
            configJson = cfgJson,
            nodeId = node.id,
            nodeName = displayName,
            splitMode = prefsStore.splitTunnelMode,
            splitPackages = prefsStore.splitTunnelPackages,
            tunnelMode = tunnelMode,
            ipType = ipType,
            showSpeedInNotification = prefsStore.showSpeedInNotification,
            wakeLockEnabled = prefsStore.wakeLockEnabled,
            autoFailoverEnabled = autoFailoverEnabled && ctxJson != null,
            isAutoSelectMode = isAutoSelectMode,
            failoverContextJson = ctxJson,
            xrayTunEngine = prefsStore.xrayTunEngine,
            velaTunStackMode = prefsStore.velaTunStackMode,
            localProxyConfig = proxyCfg,
            killSwitchEnabled = prefsStore.killSwitchEnabled,
        )
    }

    suspend fun prepareChainLaunch(
        chain: ProxyChainEntity,
        entryNode: ServerNodeEntity,
        exitNode: ServerNodeEntity,
        prefsStore: AppPrefsStore,
        xrayAssetManager: XrayAssetManager,
        ruleSetManager: RuleSetManager,
        enabledRules: List<RoutingRuleEntity>,
        json: Json,
    ): PreparedVpnLaunch {
        val entrySpec = json.decodeFromString<ProxyOutboundSpec>(entryNode.outboundSpecJson)
            .copy(rawFullConfigJson = entryNode.rawFullSingBoxJson)
        val exitSpec = json.decodeFromString<ProxyOutboundSpec>(exitNode.outboundSpecJson)
            .copy(rawFullConfigJson = exitNode.rawFullSingBoxJson)

        if (entrySpec.hasAmneziaWgParams || exitSpec.hasAmneziaWgParams) {
            throw IllegalStateException("AmneziaWG (Direct L3 TUN) не поддерживается внутри цепочек прокси.")
        }

        val selection = CoreSelector.selectChainCore(
            entrySpec = entrySpec,
            exitSpec = exitSpec,
            strategy = prefsStore.coreStrategy,
            entryRawFormat = entryNode.rawFormat,
            exitRawFormat = exitNode.rawFormat,
        )

        val tunnelMode = prefsStore.tunnelMode
        val routingProfilesEnabled = prefsStore.routingProfilesEnabled
        val preset = prefsStore.routingPreset
        val country = prefsStore.bypassCountryCode
        val muxEnabled = prefsStore.muxEnabled
        val ipType = prefsStore.ipType
        val customDnsEnabled = prefsStore.customDnsEnabled
        val customDnsUrl = prefsStore.customDnsUrl

        val chainProxyCfg = LocalProxySession.createForSession(
            shareEnabled = prefsStore.localProxyShareEnabled,
            needsSocks = prefsStore.localProxyShareEnabled ||
                (selection.core == CoreType.XRAY && tunnelMode == TunnelMode.PROXY_ONLY),
            needsHttp = prefsStore.localProxyShareEnabled ||
                (tunnelMode != TunnelMode.TUN_ONLY && prefsStore.updateViaVpnEnabled) ||
                (selection.core == CoreType.SING_BOX && prefsStore.updateViaVpnEnabled),
        )

        val cfgJson = when (selection.core) {
            CoreType.XRAY -> {
                val hasGeo = xrayAssetManager.hasGeoAssets()
                XrayConfigBuilder.buildXrayChainConfigJson(
                    entrySpec = entrySpec,
                    exitSpec = exitSpec,
                    options = XrayBuildOptions(
                        socksPort = chainProxyCfg.socksPort,
                        httpPort = chainProxyCfg.httpPort,
                        enableSocksInbound = chainProxyCfg.hasSocks,
                        enableHttpInbound = chainProxyCfg.hasHttp,
                        socksUsername = chainProxyCfg.username,
                        socksPassword = chainProxyCfg.password,
                        httpUsername = chainProxyCfg.username,
                        httpPassword = chainProxyCfg.password,
                        preset = preset,
                        bypassCountryCode = country,
                        dnsMode = prefsStore.dnsMode,
                        dnsPreset = prefsStore.dnsPreset,
                        fakeDnsEnabled = prefsStore.fakeIpEnabled,
                        tlsFragmentEnabled = prefsStore.tlsFragmentEnabled,
                        fragmentPackets = prefsStore.tlsFragmentPackets,
                        fragmentLength = prefsStore.tlsFragmentLength,
                        fragmentInterval = prefsStore.tlsFragmentInterval,
                        customRules = enabledRules,
                        geoFilesAvailable = hasGeo,
                        routingProfilesEnabled = routingProfilesEnabled,
                        muxEnabled = muxEnabled,
                        ipType = ipType,
                        customDnsEnabled = customDnsEnabled,
                        customDnsUrl = customDnsUrl,
                        blockQuicEnabled = prefsStore.blockQuicEnabled,
                    ),
                )
            }
            CoreType.SING_BOX -> {
                val neededTags = RuleSetManager.collectNeededRuleSetTags(
                    routingProfilesEnabled = routingProfilesEnabled,
                    preset = preset,
                    bypassCountryCode = country,
                    customRules = enabledRules,
                )
                val ruleSetPaths = ruleSetManager.ensureRuleSetsCachedParallel(neededTags)
                ConfigBuilder.buildSingBoxChainConfigJson(
                    entrySpec = entrySpec,
                    exitSpec = exitSpec,
                    options = BuildConfigOptions(
                        preset = preset,
                        bypassCountryCode = country,
                        dnsMode = prefsStore.dnsMode,
                        dnsPreset = prefsStore.dnsPreset,
                        fakeIpEnabled = prefsStore.fakeIpEnabled,
                        hy2DefaultUpMbps = prefsStore.hy2DefaultUpMbps,
                        hy2DefaultDownMbps = prefsStore.hy2DefaultDownMbps,
                        customRules = enabledRules,
                        ruleSetPaths = ruleSetPaths,
                        tunnelMode = tunnelMode,
                        routingProfilesEnabled = routingProfilesEnabled,
                        muxEnabled = muxEnabled,
                        ipType = ipType,
                        customDnsEnabled = customDnsEnabled,
                        customDnsUrl = customDnsUrl,
                        blockQuicEnabled = prefsStore.blockQuicEnabled,
                        socksPort = chainProxyCfg.socksPort,
                        httpPort = chainProxyCfg.httpPort,
                        enableSocksInbound = chainProxyCfg.hasSocks,
                        enableHttpInbound = chainProxyCfg.hasHttp,
                        localProxyUsername = chainProxyCfg.username,
                        localProxyPassword = chainProxyCfg.password,
                    ),
                )
            }
        }

        val displayTitle = "${entryNode.flagEmoji} → ${exitNode.flagEmoji} ${ServerDisplayFormatter.stripLeadingFlagEmoji(exitNode.name)}".trim()
        return PreparedVpnLaunch(
            selection = selection,
            configJson = cfgJson,
            nodeId = exitNode.id,
            nodeName = displayTitle,
            splitMode = prefsStore.splitTunnelMode,
            splitPackages = prefsStore.splitTunnelPackages,
            tunnelMode = tunnelMode,
            ipType = ipType,
            showSpeedInNotification = prefsStore.showSpeedInNotification,
            wakeLockEnabled = prefsStore.wakeLockEnabled,
            autoFailoverEnabled = false,
            isAutoSelectMode = false,
            failoverContextJson = null,
            xrayTunEngine = prefsStore.xrayTunEngine,
            velaTunStackMode = prefsStore.velaTunStackMode,
            localProxyConfig = chainProxyCfg,
            killSwitchEnabled = prefsStore.killSwitchEnabled,
        )
    }

    suspend fun buildAndStartNode(
        context: Context,
        node: ServerNodeEntity,
        prefsStore: AppPrefsStore,
        xrayAssetManager: XrayAssetManager,
        ruleSetManager: RuleSetManager,
        enabledRules: List<RoutingRuleEntity>,
        json: Json,
        allCandidates: List<ServerNodeEntity> = emptyList(),
        isAutoSelectMode: Boolean = false,
        autoFailoverEnabled: Boolean = prefsStore.autoFailoverEnabled,
    ): CoreSelectionResult {
        val prepared = prepareNodeLaunch(
            node = node,
            prefsStore = prefsStore,
            xrayAssetManager = xrayAssetManager,
            ruleSetManager = ruleSetManager,
            enabledRules = enabledRules,
            json = json,
            allCandidates = allCandidates,
            isAutoSelectMode = isAutoSelectMode,
            autoFailoverEnabled = autoFailoverEnabled,
        )
        VelaVpnService.startService(
            context = context,
            coreType = prepared.selection.core,
            configJson = prepared.configJson,
            nodeId = prepared.nodeId,
            nodeName = prepared.nodeName,
            splitMode = prepared.splitMode,
            splitPackages = prepared.splitPackages,
            tunnelMode = prepared.tunnelMode,
            ipType = prepared.ipType,
            showSpeedInNotification = prepared.showSpeedInNotification,
            wakeLockEnabled = prepared.wakeLockEnabled,
            autoFailoverEnabled = prepared.autoFailoverEnabled,
            isAutoSelectMode = prepared.isAutoSelectMode,
            failoverContextJson = prepared.failoverContextJson,
            xrayTunEngine = prepared.xrayTunEngine,
            velaTunStackMode = prepared.velaTunStackMode,
            localProxyConfig = prepared.localProxyConfig,
            killSwitchEnabled = prepared.killSwitchEnabled,
        )
        return prepared.selection
    }

    suspend fun buildAndStartChain(
        context: Context,
        chain: ProxyChainEntity,
        entryNode: ServerNodeEntity,
        exitNode: ServerNodeEntity,
        prefsStore: AppPrefsStore,
        xrayAssetManager: XrayAssetManager,
        ruleSetManager: RuleSetManager,
        enabledRules: List<RoutingRuleEntity>,
        json: Json,
    ): CoreSelectionResult {
        val prepared = prepareChainLaunch(
            chain = chain,
            entryNode = entryNode,
            exitNode = exitNode,
            prefsStore = prefsStore,
            xrayAssetManager = xrayAssetManager,
            ruleSetManager = ruleSetManager,
            enabledRules = enabledRules,
            json = json,
        )
        VelaVpnService.startService(
            context = context,
            coreType = prepared.selection.core,
            configJson = prepared.configJson,
            nodeId = prepared.nodeId,
            nodeName = prepared.nodeName,
            splitMode = prepared.splitMode,
            splitPackages = prepared.splitPackages,
            tunnelMode = prepared.tunnelMode,
            ipType = prepared.ipType,
            showSpeedInNotification = prepared.showSpeedInNotification,
            wakeLockEnabled = prepared.wakeLockEnabled,
            autoFailoverEnabled = prepared.autoFailoverEnabled,
            isAutoSelectMode = prepared.isAutoSelectMode,
            failoverContextJson = prepared.failoverContextJson,
            xrayTunEngine = prepared.xrayTunEngine,
            velaTunStackMode = prepared.velaTunStackMode,
            localProxyConfig = prepared.localProxyConfig,
            killSwitchEnabled = prepared.killSwitchEnabled,
        )
        return prepared.selection
    }
}
