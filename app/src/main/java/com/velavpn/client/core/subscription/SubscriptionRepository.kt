package com.velavpn.client.core.subscription

import android.content.Context
import android.os.Build
import android.util.Base64
import androidx.room.withTransaction
import com.velavpn.client.BuildConfig
import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.backup.BackupManualNodeDto
import com.velavpn.client.core.backup.BackupRestoreMode
import com.velavpn.client.core.backup.BackupRestoreSummary
import com.velavpn.client.core.backup.BackupSubscriptionDto
import com.velavpn.client.core.backup.VelaBackupDto
import com.velavpn.client.core.nativebridge.RustCoreBridge
import com.velavpn.client.core.nativebridge.RustCoreBridge.NativeCallOutcome
import com.velavpn.client.core.routing.RoutingProfile
import com.velavpn.client.core.routing.RoutingProfileCodec
import com.velavpn.client.core.routing.RoutingProfileTemplateKind
import com.velavpn.client.core.vpn.VpnProxyClientFactory
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.data.db.AppDatabase
import com.velavpn.client.data.db.ProxyChainDao
import com.velavpn.client.data.db.ProxyChainEntity
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleDao
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.db.ServerNodeDao
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.db.SubscriptionDao
import com.velavpn.client.data.db.SubscriptionEntity
import com.velavpn.client.data.db.SubscriptionWithNodes
import com.velavpn.client.data.prefs.AppPrefsStore
import com.velavpn.client.data.prefs.RoutingPreset
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SubscriptionRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val subscriptionDao: SubscriptionDao,
    private val serverNodeDao: ServerNodeDao,
    private val routingRuleDao: RoutingRuleDao,
    private val proxyChainDao: ProxyChainDao,
    private val okHttpClient: OkHttpClient,
    private val prefsStore: AppPrefsStore,
    private val json: Json,
) {
    private fun activeHttpClients(): List<OkHttpClient> = VpnProxyClientFactory.selectClients(
        baseClient = okHttpClient,
        isVpnConnected = VpnRuntimeState.status.value == VpnStatus.CONNECTED,
        updateViaVpnEnabled = prefsStore.updateViaVpnEnabled,
        tunnelMode = prefsStore.tunnelMode,
        localProxyConfig = VpnRuntimeState.localProxyConfig,
    )

    private fun activeHttpClient(): OkHttpClient = activeHttpClients().first()

    fun observeSubscriptionsWithNodes(): Flow<List<SubscriptionWithNodes>> =
        subscriptionDao.observeSubscriptionsWithNodes()

    fun observeRoutingRules(): Flow<List<RoutingRuleEntity>> = routingRuleDao.observeAll()

    suspend fun getEnabledRulesOnce(): List<RoutingRuleEntity> = routingRuleDao.getEnabledRulesOnce()

    suspend fun getAllRoutingRulesOnce(): List<RoutingRuleEntity> = routingRuleDao.getAllOnce()

    suspend fun getSubscriptionsWithNodesOnce(): List<SubscriptionWithNodes> =
        subscriptionDao.getSubscriptionsWithNodesOnce()

    fun observeProxyChains(): Flow<List<ProxyChainEntity>> = proxyChainDao.observeAll()

    suspend fun getAllProxyChainsOnce(): List<ProxyChainEntity> = proxyChainDao.getAllOnce()

    suspend fun getProxyChainById(chainId: Long): ProxyChainEntity? = proxyChainDao.findById(chainId)

    suspend fun saveProxyChain(name: String, entryNodeId: Long, exitNodeId: Long): Long {
        val cleanName = name.trim().ifBlank { "Chain" }
        return proxyChainDao.insert(
            ProxyChainEntity(
                name = cleanName,
                entryNodeId = entryNodeId,
                exitNodeId = exitNodeId,
            ),
        )
    }

    suspend fun deleteProxyChain(chain: ProxyChainEntity) {
        if (prefsStore.activeChainId == chain.id) {
            prefsStore.activeChainId = null
        }
        proxyChainDao.delete(chain)
    }

    suspend fun getAllNodes(): List<ServerNodeEntity> {
        return subscriptionDao.getSubscriptionsWithNodesOnce().flatMap { it.nodes }
    }

    suspend fun getNodeById(nodeId: Long): ServerNodeEntity? = serverNodeDao.findById(nodeId)

    suspend fun updateNodeLatency(nodeId: Long, latencyMs: Int?) {
        serverNodeDao.updateLatency(nodeId, latencyMs)
    }

    suspend fun updateNodeLatenciesBatch(updates: Map<Long, Int?>) {
        if (updates.isEmpty()) return
        serverNodeDao.updateLatenciesBatch(updates)
    }

    suspend fun ensureRoutingProfilesInitialized(): Pair<List<RoutingProfile>, String> {
        val currentRules = routingRuleDao.getAllOnce()
        val existing = prefsStore.getRoutingProfiles()
        val (profiles, activeId) = RoutingProfile.migrateIfEmpty(
            existingProfiles = existing,
            existingActiveId = prefsStore.activeRoutingProfileId,
            legacyPreset = prefsStore.routingPreset,
            legacyCountryCode = prefsStore.bypassCountryCode,
            legacyRules = currentRules,
        )
        if (existing.isEmpty() || prefsStore.activeRoutingProfileId != activeId) {
            prefsStore.saveRoutingProfiles(profiles)
            prefsStore.activeRoutingProfileId = activeId
        }
        return profiles to activeId
    }

    suspend fun syncActiveRoutingProfileFromDb(
        presetOverride: RoutingPreset? = null,
        countryCodeOverride: String? = null,
    ): Pair<List<RoutingProfile>, String> {
        val (profiles, activeId) = ensureRoutingProfilesInitialized()
        val currentRules = routingRuleDao.getAllOnce()
        val preset = presetOverride ?: prefsStore.routingPreset
        val country = (countryCodeOverride ?: prefsStore.bypassCountryCode).trim().lowercase().ifBlank { "ru" }
        val updated = profiles.map { p ->
            if (p.id == activeId) {
                RoutingProfile.fromRules(
                    id = p.id,
                    name = p.name,
                    preset = preset,
                    bypassCountryCode = country,
                    rules = currentRules,
                )
            } else {
                p
            }
        }
        prefsStore.saveRoutingProfiles(updated)
        return updated to activeId
    }

    private suspend fun applyProfileRulesToDb(profile: RoutingProfile) {
        val entities = profile.toRuleEntities()
        db.withTransaction {
            routingRuleDao.deleteAll()
            if (entities.isNotEmpty()) {
                routingRuleDao.insertAll(entities)
            }
        }
        prefsStore.routingPreset = profile.resolvedPreset
        prefsStore.bypassCountryCode = profile.bypassCountryCode
    }

    suspend fun switchRoutingProfile(targetProfileId: String): Pair<List<RoutingProfile>, String>? {
        val (synced, currentActiveId) = syncActiveRoutingProfileFromDb()
        val target = synced.firstOrNull { it.id == targetProfileId } ?: return null
        if (target.id == currentActiveId) return synced to currentActiveId
        applyProfileRulesToDb(target)
        prefsStore.activeRoutingProfileId = target.id
        return synced to target.id
    }

    suspend fun createRoutingProfile(
        name: String,
        template: RoutingProfileTemplateKind?,
        copyCurrent: Boolean,
    ): Pair<List<RoutingProfile>, String> {
        val (synced, currentActiveId) = syncActiveRoutingProfileFromDb()
        val cleanName = name.trim().take(RoutingProfileCodec.MAX_PROFILE_NAME_LENGTH)
            .ifBlank { template?.title ?: "Новый профиль" }
        val newId = "prof-${java.util.UUID.randomUUID().toString().take(8)}"
        val created = when {
            copyCurrent -> {
                val base = synced.firstOrNull { it.id == currentActiveId }
                    ?: RoutingProfile.fromTemplate(RoutingProfileTemplateKind.EMPTY, newId, cleanName)
                base.copy(id = newId, name = cleanName, updatedAtMs = System.currentTimeMillis())
            }
            template != null -> RoutingProfile.fromTemplate(template, newId, cleanName)
            else -> RoutingProfile.fromTemplate(RoutingProfileTemplateKind.EMPTY, newId, cleanName)
        }
        val next = synced + created
        prefsStore.saveRoutingProfiles(next)
        applyProfileRulesToDb(created)
        prefsStore.activeRoutingProfileId = created.id
        return next to created.id
    }

    suspend fun renameRoutingProfile(
        profileId: String,
        newName: String,
    ): Pair<List<RoutingProfile>, String>? {
        val cleanName = newName.trim().take(RoutingProfileCodec.MAX_PROFILE_NAME_LENGTH)
        if (cleanName.isEmpty()) return null
        val (profiles, activeId) = ensureRoutingProfilesInitialized()
        if (profiles.none { it.id == profileId }) return null
        val updated = profiles.map { p ->
            if (p.id == profileId) p.copy(name = cleanName, updatedAtMs = System.currentTimeMillis()) else p
        }
        prefsStore.saveRoutingProfiles(updated)
        return updated to activeId
    }

    suspend fun deleteRoutingProfile(
        profileId: String,
    ): Result<Pair<List<RoutingProfile>, String>> {
        val (profiles, activeId) = ensureRoutingProfilesInitialized()
        if (profiles.size <= 1) {
            return Result.failure(IllegalStateException("Нельзя удалить последний оставшийся профиль"))
        }
        val remaining = profiles.filterNot { it.id == profileId }
        if (remaining.size == profiles.size) {
            return Result.failure(IllegalArgumentException("Профиль не найден"))
        }
        prefsStore.saveRoutingProfiles(remaining)
        val nextActiveId = if (activeId == profileId) {
            val fallback = remaining.first()
            applyProfileRulesToDb(fallback)
            prefsStore.activeRoutingProfileId = fallback.id
            fallback.id
        } else {
            activeId
        }
        return Result.success(remaining to nextActiveId)
    }

    suspend fun saveAndActivateRoutingProfile(profile: RoutingProfile): Pair<List<RoutingProfile>, String> {
        val (synced, _) = syncActiveRoutingProfileFromDb()
        val uniqueId = if (synced.any { it.id == profile.id }) {
            "imp-${java.util.UUID.randomUUID().toString().take(8)}"
        } else {
            profile.id
        }
        val stored = profile.copy(id = uniqueId, updatedAtMs = System.currentTimeMillis())
        val next = synced + stored
        prefsStore.saveRoutingProfiles(next)
        applyProfileRulesToDb(stored)
        prefsStore.activeRoutingProfileId = stored.id
        prefsStore.routingProfilesEnabled = true
        return next to stored.id
    }

    suspend fun addRoutingRule(rule: RoutingRuleEntity) {
        val cleanPattern = rule.pattern.trim()
        if (cleanPattern.isEmpty()) return
        val existing = routingRuleDao.findByPatternAndType(cleanPattern, rule.matchType)
        if (existing != null) {
            routingRuleDao.update(
                existing.copy(
                    pattern = cleanPattern,
                    action = rule.action,
                    enabled = true,
                )
            )
        } else {
            routingRuleDao.insert(rule.copy(pattern = cleanPattern))
        }
        syncActiveRoutingProfileFromDb()
    }

    /**
     * Adds or moves [rawTarget] into [action], deleting any conflicting duplicate rules
     * matching the same normalized pattern across other match types/actions.
     */
    suspend fun addOrMoveQuickRoutingRule(
        rawTarget: String,
        action: com.velavpn.client.core.connections.QuickRuleAction,
    ): com.velavpn.client.core.connections.QuickRoutingRuleHelper.NormalizedTarget? {
        val normalized = com.velavpn.client.core.connections.QuickRoutingRuleHelper.normalizeTarget(rawTarget)
            ?: return null
        val allRules = routingRuleDao.getAllOnce()
        val (updatedList, toDelete) = com.velavpn.client.core.connections.QuickRoutingRuleHelper.applyQuickRule(
            existingRules = allRules,
            rawTarget = normalized.pattern,
            action = action,
        ) ?: return null
        val targetRule = updatedList.firstOrNull() ?: return null
        for (dup in toDelete) {
            routingRuleDao.delete(dup)
        }
        if (targetRule.id > 0L) {
            routingRuleDao.update(targetRule)
        } else {
            routingRuleDao.insert(targetRule)
        }
        syncActiveRoutingProfileFromDb()
        return normalized
    }

    suspend fun toggleRoutingRule(rule: RoutingRuleEntity) {
        routingRuleDao.update(rule.copy(enabled = !rule.enabled))
        syncActiveRoutingProfileFromDb()
    }

    suspend fun deleteRoutingRule(rule: RoutingRuleEntity) {
        routingRuleDao.delete(rule)
        syncActiveRoutingProfileFromDb()
    }

    suspend fun deleteSubscription(sub: SubscriptionEntity) {
        SubscriptionSyncWorker.cancelForSubscription(context, sub.id)
        val removedNodeIds = serverNodeDao.getIdsBySubscription(sub.id).toSet()
        val affectedChains = if (removedNodeIds.isNotEmpty()) {
            proxyChainDao.findByNodeIds(removedNodeIds.toList())
        } else {
            emptyList()
        }
        val plan = SubscriptionCleanupPlanner.plan(
            removedNodeIds = removedNodeIds,
            existingChains = affectedChains,
            selectedNodeId = prefsStore.selectedNodeId,
            activeChainId = prefsStore.activeChainId,
            favoriteNodeIds = prefsStore.favoriteNodeIds,
        )
        db.withTransaction {
            if (removedNodeIds.isNotEmpty()) {
                proxyChainDao.deleteByNodeIds(removedNodeIds.toList())
            }
            subscriptionDao.delete(sub)
        }
        // Only remove decryption key and mutate prefs AFTER the DB transaction commits.
        prefsStore.removeSubscriptionDecryptionKey(sub.id)
        if (prefsStore.selectedNodeId != plan.nextSelectedNodeId) {
            prefsStore.selectedNodeId = plan.nextSelectedNodeId
        }
        if (prefsStore.activeChainId != plan.nextActiveChainId) {
            prefsStore.activeChainId = plan.nextActiveChainId
        }
        if (prefsStore.favoriteNodeIds != plan.nextFavoriteNodeIds) {
            prefsStore.favoriteNodeIds = plan.nextFavoriteNodeIds
        }
    }

    suspend fun setSubscriptionSendHwid(subscriptionId: Long, sendHwid: Boolean?) {
        val existing = subscriptionDao.findById(subscriptionId) ?: return
        subscriptionDao.update(existing.copy(sendHwid = sendHwid))
    }

    suspend fun importWireGuardConf(
        rawConfText: String,
        fileName: String? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val nodes = WireGuardConfCodec.parseConfStrict(rawConfText, fileName).getOrThrow()
            saveManualNodes(nodes, groupTitle = "WireGuard / AWG")
            val first = nodes.first()
            val label = if (first.hasAmneziaWgParams) "AmneziaWG" else "WireGuard"
            val suffix = if (first.hasAmneziaWgParams) {
                " (обфускация AWG сохранена, экспорт в .conf/QR доступен)"
            } else {
                ""
            }
            Result.success("Импортирован $label: ${nodes.size} узел(ов)$suffix")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    suspend fun updateWireGuardNode(
        nodeId: Long,
        newName: String,
        newEndpoint: String,
        newMtu: Int?,
        newKeepAlive: Int?,
        newDns: List<String>,
        jc: Int? = null,
        jmin: Int? = null,
        jmax: Int? = null,
        s1: Int? = null,
        s2: Int? = null,
        h1: Long? = null,
        h2: Long? = null,
        h3: Long? = null,
        h4: Long? = null,
        updateAwgParams: Boolean = false,
    ): Result<ServerNodeEntity> = withContext(Dispatchers.IO) {
        try {
            val existing = serverNodeDao.findById(nodeId)
                ?: throw IllegalArgumentException("Узел не найден")
            val spec = json.decodeFromString(ProxyOutboundSpec.serializer(), existing.outboundSpecJson)
            require(spec.protocol == ProxyProtocol.WIREGUARD) { "Узел не является WireGuard/AWG" }

            val cleanName = newName.trim().ifBlank { existing.name }
            val (host, port) = WireGuardConfCodec.parseEndpoint(newEndpoint, spec.port)
                ?: throw IllegalArgumentException("Некорректный Endpoint (ожидается host:port или [ipv6]:port)")
            if (newMtu != null && newMtu !in 576..9000) {
                throw IllegalArgumentException("MTU должен быть в диапазоне 576..9000")
            }
            if (newKeepAlive != null && newKeepAlive !in 0..65535) {
                throw IllegalArgumentException("PersistentKeepalive должен быть в диапазоне 0..65535")
            }
            val cleanDns = newDns.map { it.trim() }.filter { it.isNotEmpty() }
            val (flag, country) = CountryFlagResolver.resolve(cleanName)
            val baseUpdated = spec.copy(
                name = cleanName,
                host = host,
                port = port,
                wgMtu = newMtu,
                wgKeepAlive = newKeepAlive,
                wgDns = cleanDns,
                flagEmoji = flag,
                countryCode = country,
            )
            val updatedSpec = if (updateAwgParams) {
                baseUpdated.copy(
                    wgJc = jc,
                    wgJmin = jmin,
                    wgJmax = jmax,
                    wgS1 = s1,
                    wgS2 = s2,
                    wgH1 = h1,
                    wgH2 = h2,
                    wgH3 = h3,
                    wgH4 = h4,
                )
            } else {
                baseUpdated
            }
            val finalBadge = if (updatedSpec.hasAmneziaWgParams) "AWG" else "WIREGUARD"
            val finalSpec = updatedSpec.copy(displayProtocol = finalBadge)
            if (finalSpec.hasAmneziaWgParams) {
                com.velavpn.client.core.vpn.AmneziaWgConfigBuilder.validate(finalSpec).getOrThrow()
            }
            val exportedConf = WireGuardConfCodec.exportConf(finalSpec)
            val updatedEntity = existing.copy(
                name = cleanName,
                flagEmoji = flag,
                countryCode = country,
                protocol = finalBadge,
                host = host,
                port = port,
                outboundSpecJson = json.encodeToString(finalSpec),
                rawUri = exportedConf,
            )
            serverNodeDao.update(updatedEntity)
            Result.success(updatedEntity)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    suspend fun importFromUserInput(
        rawInput: String,
        decryptionKey: String? = null,
        sendHwid: Boolean? = null,
        depth: Int = 0,
    ): Result<String> {
        return try {
            require(depth < 4) { "Encrypted subscription nesting limit exceeded" }
            val msg = when (val parsedInput = DeepLinkParser.parseInput(rawInput)) {
                is ImportInput.SubscriptionUrl -> {
                    val summary = addOrUpdateSubscriptionUrl(
                        url = parsedInput.url,
                        isEncrypted = parsedInput.isEncrypted,
                        decryptionKey = decryptionKey,
                        sendHwid = sendHwid,
                    )
                    "Imported $summary"
                }
                is ImportInput.DirectLinks -> {
                    val parsed = ProxyUriParser.parseSubscriptionBody(parsedInput.rawText)
                    require(parsed.nodes.isNotEmpty()) { "No valid proxy links found" }
                    saveManualNodes(parsed.nodes, groupTitle = "Imported Links")
                    "Imported ${parsed.nodes.size} server(s)"
                }
                is ImportInput.RawSingBoxJson -> {
                    val parsed = ProxyUriParser.parseSubscriptionBody(parsedInput.jsonText)
                    require(parsed.nodes.isNotEmpty()) { "Invalid sing-box JSON profile" }
                    saveManualNodes(parsed.nodes, groupTitle = "sing-box JSON")
                    "Imported sing-box JSON (${parsed.nodes.size} node(s))"
                }
                is ImportInput.EncryptedPayload -> {
                    val decrypted = SubscriptionDecryptor.decryptPayload(parsedInput.rawPayload, decryptionKey)
                    return importFromUserInput(decrypted, decryptionKey, sendHwid, depth + 1)
                }
                is ImportInput.RoutingProfile -> {
                    return importRoutingProfile(parsedInput.rawUriOrJson)
                }
                is ImportInput.Unknown -> {
                    throw IllegalArgumentException(parsedInput.reason)
                }
            }
            Result.success(msg)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    private fun readBodyLimited(resp: okhttp3.Response, maxBytes: Long = 10L * 1024L * 1024L): String =
        com.velavpn.client.core.vpn.BoundedHttpReader.readResponseTextLimited(
            response = resp,
            maxBytes = maxBytes,
            label = "subscription",
        )

    private fun executeWithoutCrossOriginDeviceHeaders(
        client: okhttp3.OkHttpClient,
        initialRequest: Request,
        maxRedirects: Int = 5,
    ): okhttp3.Response {
        val noRedirectClient = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
        val initialUrl = initialRequest.url
        var currentReq = initialRequest
        var redirects = 0
        while (true) {
            val resp = noRedirectClient.newCall(currentReq).execute()
            val location = resp.header("Location")
            val isRedirect = resp.code in listOf(301, 302, 303, 307, 308) && !location.isNullOrBlank()
            if (!isRedirect || redirects >= maxRedirects) {
                return resp
            }
            val nextUrl = currentReq.url.resolve(location!!) ?: return resp
            resp.close()
            redirects++
            val sameOrigin = nextUrl.scheme == initialUrl.scheme &&
                nextUrl.host.equals(initialUrl.host, ignoreCase = true) &&
                nextUrl.port == initialUrl.port
            val nextBuilder = currentReq.newBuilder().url(nextUrl)
            if (!sameOrigin) {
                nextBuilder.removeHeader("x-hwid")
                nextBuilder.removeHeader("x-device-os")
                nextBuilder.removeHeader("x-ver-os")
                nextBuilder.removeHeader("x-device-model")
            }
            currentReq = nextBuilder.build()
        }
    }

    private fun parseRoutingProfileFallbackKotlin(rawInput: String): RustCoreBridge.NativeParsedRoutingProfileDto {
        val trimmed = rawInput.trim()
        val lower = trimmed.lowercase()
        val jsonText = when {
            lower.startsWith("vela://routing/add/") || lower.startsWith("happ://routing/add/") -> {
                val payload = trimmed.substringAfter("/add/").trim()
                val decoded = runCatching {
                    String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
                }.getOrElse {
                    runCatching {
                        String(Base64.decode(payload, Base64.DEFAULT), Charsets.UTF_8)
                    }.getOrElse { throw IllegalArgumentException("Invalid base64 routing profile") }
                }
                decoded
            }
            lower.startsWith("https://") -> {
                return RustCoreBridge.NativeParsedRoutingProfileDto(remoteUrl = trimmed)
            }
            lower.startsWith("http://") -> {
                throw IllegalArgumentException("Remote routing profile URL must use https://")
            }
            else -> trimmed
        }
        val obj = runCatching { json.parseToJsonElement(jsonText) as? kotlinx.serialization.json.JsonObject }.getOrNull()
            ?: throw IllegalArgumentException("Invalid routing profile JSON")
        val name = (obj["name"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: "Routing Profile"
        val rules = mutableListOf<RustCoreBridge.NativeRoutingRuleDto>()
        var directCount = 0
        var proxyCount = 0
        var blockCount = 0
        fun addList(key: String, action: String) {
            val arr = obj[key] as? kotlinx.serialization.json.JsonArray ?: return
            for (elem in arr) {
                val pattern = (elem as? JsonPrimitive)?.content?.trim().orEmpty()
                if (pattern.isEmpty()) continue
                val matchType = when {
                    pattern.contains('/') && pattern.any { it.isDigit() } -> RoutingMatchType.IP_CIDR.name
                    else -> RoutingMatchType.DOMAIN_SUFFIX.name
                }
                rules.add(
                    RustCoreBridge.NativeRoutingRuleDto(
                        pattern = pattern,
                        matchType = matchType,
                        action = action,
                        enabled = true,
                    ),
                )
                when (action) {
                    RoutingAction.DIRECT.name -> directCount++
                    RoutingAction.PROXY.name -> proxyCount++
                    RoutingAction.BLOCK.name -> blockCount++
                }
            }
        }
        addList("direct", RoutingAction.DIRECT.name)
        addList("proxy", RoutingAction.PROXY.name)
        addList("block", RoutingAction.BLOCK.name)
        return RustCoreBridge.NativeParsedRoutingProfileDto(
            name = name,
            rules = rules,
            directCount = directCount,
            proxyCount = proxyCount,
            blockCount = blockCount,
        )
    }

    suspend fun importRoutingProfile(rawInput: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            if (RoutingProfileCodec.isVelaRoutingDataUri(rawInput) || RoutingProfileCodec.isVelaRoutingJson(rawInput)) {
                val decodedProfile = RoutingProfileCodec.decode(rawInput).getOrThrow()
                saveAndActivateRoutingProfile(decodedProfile)
                return@withContext Result.success(
                    "Импортирован профиль «${decodedProfile.name}» (Direct ${decodedProfile.directCount}, Proxy ${decodedProfile.proxyCount}, Block ${decodedProfile.blockCount})"
                )
            }
            val outcome = RustCoreBridge.parseRoutingProfileOutcome(rawInput)
            val profile = when (outcome) {
                is NativeCallOutcome.Success -> outcome.value
                    ?: throw IllegalArgumentException("Empty routing profile")
                is NativeCallOutcome.Failure -> throw IllegalArgumentException(outcome.error ?: "Invalid routing profile")
                null -> parseRoutingProfileFallbackKotlin(rawInput)
            }

            val finalProfile = if (!profile.remoteUrl.isNullOrBlank()) {
                val remoteUrl = profile.remoteUrl.trim()
                require(remoteUrl.startsWith("https://", ignoreCase = true)) {
                    "Удалённый URL профиля маршрутизации должен использовать https://"
                }
                val req = Request.Builder().url(remoteUrl).build()
                var body: String? = null
                var lastErr: Throwable? = null
                for (client in activeHttpClients()) {
                    try {
                        client.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                throw IllegalStateException("HTTP ${resp.code} fetching routing profile")
                            }
                            body = readBodyLimited(resp, maxBytes = 2 * 1024 * 1024)
                        }
                        break
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        lastErr = t
                    }
                }
                val resolvedBody = body ?: throw (lastErr ?: IllegalStateException("Failed to fetch routing profile"))
                when (val inner = RustCoreBridge.parseRoutingProfileOutcome(resolvedBody)) {
                    is NativeCallOutcome.Success -> inner.value
                        ?: throw IllegalArgumentException("Empty remote routing profile")
                    is NativeCallOutcome.Failure -> throw IllegalArgumentException(inner.error ?: "Invalid remote routing profile")
                    null -> parseRoutingProfileFallbackKotlin(resolvedBody)
                }
            } else {
                profile
            }

            require(finalProfile.rules.isNotEmpty()) { "Профиль маршрутизации не содержит правил" }
            val added = finalProfile.rules.size
            db.withTransaction {
                val existingByKey = routingRuleDao.getAllOnce().associateBy {
                    it.pattern.lowercase() to it.matchType
                }.toMutableMap()
                val pendingInserts = LinkedHashMap<Pair<String, String>, RoutingRuleEntity>()
                val toUpdate = LinkedHashMap<Long, RoutingRuleEntity>()
                for (dto in finalProfile.rules) {
                    val key = dto.pattern.lowercase() to dto.matchType
                    val existing = existingByKey[key]
                    if (existing != null) {
                        val updated = existing.copy(action = dto.action, enabled = dto.enabled)
                        existingByKey[key] = updated
                        toUpdate[updated.id] = updated
                    } else {
                        pendingInserts[key] = RoutingRuleEntity(
                            pattern = dto.pattern,
                            matchType = dto.matchType,
                            action = dto.action,
                            enabled = dto.enabled,
                        )
                    }
                }
                if (toUpdate.isNotEmpty()) routingRuleDao.updateAll(toUpdate.values.toList())
                if (pendingInserts.isNotEmpty()) routingRuleDao.insertAll(pendingInserts.values.toList())
            }
            syncActiveRoutingProfileFromDb()
            prefsStore.routingProfilesEnabled = true
            Result.success(
                "Профиль «${finalProfile.name}»: $added правил (Direct ${finalProfile.directCount}, Proxy ${finalProfile.proxyCount}, Block ${finalProfile.blockCount})"
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    suspend fun exportRoutingProfileUri(
        name: String = "Vela Профиль",
        rules: List<RoutingRuleEntity>? = null,
    ): String {
        val list = rules ?: routingRuleDao.getEnabledRulesOnce()
        RustCoreBridge.encodeRoutingProfileOrNull(name, list, "vela")?.let { return it }
        val direct = list.filter { it.enabled && it.action == RoutingAction.DIRECT.name }.map { it.pattern }
        val proxy = list.filter { it.enabled && it.action == RoutingAction.PROXY.name }.map { it.pattern }
        val block = list.filter { it.enabled && it.action == RoutingAction.BLOCK.name }.map { it.pattern }
        val payload = json.encodeToString(
            buildJsonObject {
                put("name", name)
                put("direct", buildJsonArray { direct.forEach { add(JsonPrimitive(it)) } })
                put("proxy", buildJsonArray { proxy.forEach { add(JsonPrimitive(it)) } })
                put("block", buildJsonArray { block.forEach { add(JsonPrimitive(it)) } })
            }
        )
        val b64 = Base64.encodeToString(
            payload.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        return "vela://routing/add/$b64"
    }

    private data class PreparedBackupSub(
        val dto: BackupSubscriptionDto,
        val fetched: ParsedSubscription?,
    )

    suspend fun applyBackupRestore(
        dto: VelaBackupDto,
        mode: BackupRestoreMode,
    ): BackupRestoreSummary {
        val existingSubs = subscriptionDao.getSubscriptionsWithNodesOnce()
        val existingRules = routingRuleDao.getAllOnce()

        if (mode == BackupRestoreMode.REPLACE) {
            val hasAnyContent = dto.subscriptions.isNotEmpty() ||
                dto.manualNodes.isNotEmpty() ||
                dto.routingRules.isNotEmpty() ||
                dto.routingProfiles.isNotEmpty() ||
                dto.chains.isNotEmpty()
            require(hasAnyContent) { "Резервная копия не содержит данных для восстановления" }
        }

        val subsToAdd = if (mode == BackupRestoreMode.REPLACE) {
            dto.subscriptions.filter { !it.isManualGroup && it.url.startsWith("http", ignoreCase = true) }
        } else {
            BackupCodec.filterNewSubscriptions(
                existingSubs.map { it.subscription.url }.toSet(),
                dto.subscriptions,
            ).filter { !it.isManualGroup && it.url.startsWith("http", ignoreCase = true) }
        }

        val existingNodes = existingSubs.flatMap { it.nodes }
        val manualToAdd = if (mode == BackupRestoreMode.REPLACE) {
            dto.manualNodes
        } else {
            BackupCodec.filterNewManualNodes(existingNodes, dto.manualNodes)
        }

        val rulesToAdd = if (mode == BackupRestoreMode.REPLACE) {
            dto.routingRules
        } else {
            BackupCodec.filterNewRoutingRules(existingRules, dto.routingRules)
        }

        // Prepare/fetch remote subscriptions BEFORE modifying the database so REPLACE never wipes data on failure.
        val preparedSubs = subsToAdd.map { subDto ->
            val fetched = try {
                fetchAndParseSubscriptionWithDiag(
                    url = subDto.url,
                    fallbackTitle = subDto.title.ifBlank { hostFromUrl(subDto.url) },
                    decryptionKey = subDto.encryptionKey,
                    sendHwidOverride = subDto.sendHwid,
                ).first
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            PreparedBackupSub(subDto, fetched)
        }

        if (mode == BackupRestoreMode.REPLACE &&
            subsToAdd.isNotEmpty() &&
            preparedSubs.all { it.fetched == null } &&
            manualToAdd.isEmpty()
        ) {
            throw IllegalStateException("Не удалось загрузить подписки из резервной копии; текущие данные сохранены")
        }

        val oldSubIdsToCancel = if (mode == BackupRestoreMode.REPLACE) {
            existingSubs.map { it.subscription.id }
        } else {
            emptyList()
        }

        var subsRestored = 0
        var manualNodesRestored = 0
        var rulesRestored = 0
        var chainsRestored = 0
        val scheduledWorkers = mutableListOf<Pair<Long, Int>>()
        val restoredSubKeys = mutableListOf<Pair<Long, String>>()
        var restoredFavorites: Set<Long> = emptySet()
        var firstRestoredNodeId: Long? = null

        db.withTransaction {
            if (mode == BackupRestoreMode.REPLACE) {
                proxyChainDao.deleteAll()
                routingRuleDao.deleteAll()
                subscriptionDao.deleteAll()
            }

            val now = System.currentTimeMillis()
            for (prep in preparedSubs) {
                val subDto = prep.dto
                val fetched = prep.fetched
                val interval = fetched?.meta?.updateIntervalHours ?: subDto.updateIntervalHours
                val subEntity = SubscriptionEntity(
                    url = subDto.url,
                    title = fetched?.meta?.title?.ifBlank { null }
                        ?: subDto.title.ifBlank { hostFromUrl(subDto.url) },
                    uploadBytes = fetched?.meta?.uploadBytes ?: 0L,
                    downloadBytes = fetched?.meta?.downloadBytes ?: 0L,
                    totalBytes = fetched?.meta?.totalBytes ?: 0L,
                    expireEpochSec = fetched?.meta?.expireEpochSec ?: 0L,
                    updateIntervalHours = interval,
                    supportUrl = fetched?.meta?.supportUrl,
                    webPageUrl = fetched?.meta?.webPageUrl,
                    announce = fetched?.meta?.announce,
                    lastUpdatedMs = if (fetched != null) now else 0L,
                    isEncrypted = subDto.isEncrypted || (fetched?.meta?.isEncrypted == true),
                    isManualGroup = false,
                    sendHwid = subDto.sendHwid,
                )
                val insertedId = subscriptionDao.insert(subEntity)
                if (!subDto.encryptionKey.isNullOrBlank()) {
                    restoredSubKeys.add(insertedId to subDto.encryptionKey)
                }
                if (fetched != null && fetched.nodes.isNotEmpty()) {
                    val entities = fetched.nodes.mapIndexed { idx, spec ->
                        specToEntity(insertedId, idx, spec)
                    }
                    serverNodeDao.insertAll(entities)
                }
                scheduledWorkers.add(insertedId to interval)
                subsRestored++
            }

            if (manualToAdd.isNotEmpty()) {
                val grouped = manualToAdd.groupBy { it.groupTitle.ifBlank { "Imported Links" } }
                var groupIndex = 0
                for ((groupTitle, nodes) in grouped) {
                    val groupUrl = if (groupIndex == 0) {
                        "local://manual"
                    } else {
                        val slug = groupTitle.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty {
                            groupIndex.toString()
                        }
                        "local://manual/$slug"
                    }
                    groupIndex++
                    val existingManual = subscriptionDao.findByUrl(groupUrl)
                    val manualSubId = existingManual?.id ?: subscriptionDao.insert(
                        SubscriptionEntity(
                            url = groupUrl,
                            title = groupTitle,
                            isManualGroup = true,
                        ),
                    )
                    val baseOrder = serverNodeDao.countBySubscription(manualSubId)
                    val entities = nodes.mapIndexed { idx, n ->
                        ServerNodeEntity(
                            subscriptionId = manualSubId,
                            name = n.name,
                            flagEmoji = n.flagEmoji,
                            countryCode = n.countryCode,
                            protocol = n.protocol,
                            host = n.host,
                            port = n.port,
                            outboundSpecJson = n.outboundSpecJson,
                            rawUri = n.rawUri,
                            sortOrder = baseOrder + idx,
                            rawFullSingBoxJson = n.rawFullSingBoxJson,
                            rawFormat = n.rawFormat,
                            preferredCore = n.preferredCore,
                        )
                    }
                    serverNodeDao.insertAll(entities)
                    manualNodesRestored += entities.size
                }
            }

            for (r in rulesToAdd) {
                val cleanPattern = r.pattern.trim()
                if (cleanPattern.isEmpty()) continue
                val existingRule = routingRuleDao.findByPatternAndType(cleanPattern, r.matchType)
                if (existingRule != null) {
                    routingRuleDao.update(
                        existingRule.copy(
                            pattern = cleanPattern,
                            action = r.action,
                            enabled = r.enabled,
                        ),
                    )
                } else {
                    routingRuleDao.insert(
                        RoutingRuleEntity(
                            pattern = cleanPattern,
                            matchType = r.matchType,
                            action = r.action,
                            enabled = r.enabled,
                        ),
                    )
                }
                rulesRestored++
            }

            val allNodes = subscriptionDao.getSubscriptionsWithNodesOnce().flatMap { it.nodes }
            firstRestoredNodeId = allNodes.firstOrNull()?.id
            val existingChains = proxyChainDao.getAllOnce()
            val existingChainSigs = existingChains.mapNotNull { ch ->
                val e = allNodes.firstOrNull { it.id == ch.entryNodeId } ?: return@mapNotNull null
                val x = allNodes.firstOrNull { it.id == ch.exitNodeId } ?: return@mapNotNull null
                BackupCodec.chainSignature(
                    ch.name,
                    BackupCodec.nodeKey(e.name, e.host, e.port),
                    BackupCodec.nodeKey(x.name, x.host, x.port),
                )
            }.toSet()
            val chainsToAdd = if (mode == BackupRestoreMode.REPLACE) {
                dto.chains
            } else {
                BackupCodec.filterNewChains(existingChainSigs, dto.chains)
            }
            for (ch in chainsToAdd) {
                val entryId = BackupCodec.resolveNodeIdByKey(ch.entryKey, allNodes)
                val exitId = BackupCodec.resolveNodeIdByKey(ch.exitKey, allNodes)
                if (entryId != null && exitId != null) {
                    proxyChainDao.insert(
                        ProxyChainEntity(name = ch.name, entryNodeId = entryId, exitNodeId = exitId),
                    )
                    chainsRestored++
                }
            }

            restoredFavorites = dto.favoriteNodeKeys.mapNotNull {
                BackupCodec.resolveNodeIdByKey(it, allNodes)
            }.toSet()
        }

        oldSubIdsToCancel.forEach { SubscriptionSyncWorker.cancelForSubscription(context, it) }
        if (mode == BackupRestoreMode.REPLACE) {
            prefsStore.removeSubscriptionDecryptionKeys(oldSubIdsToCancel)
        }
        restoredSubKeys.forEach { (subId, key) ->
            prefsStore.saveSubscriptionDecryptionKey(subId, key)
        }
        scheduledWorkers.forEach { (subId, interval) ->
            SubscriptionSyncWorker.schedulePeriodicForSubscription(
                context = context,
                subscriptionId = subId,
                intervalHours = interval,
            )
        }

        if (mode == BackupRestoreMode.REPLACE) {
            prefsStore.selectedNodeId = firstRestoredNodeId
            prefsStore.activeChainId = null
            prefsStore.favoriteNodeIds = restoredFavorites
        } else {
            if (prefsStore.selectedNodeId == null) {
                prefsStore.selectedNodeId = firstRestoredNodeId
            }
            prefsStore.favoriteNodeIds = prefsStore.favoriteNodeIds + restoredFavorites
        }

        if (dto.routingProfiles.isNotEmpty()) {
            val existingProfiles = prefsStore.getRoutingProfiles()
            val mergedProfiles = if (mode == BackupRestoreMode.REPLACE) {
                dto.routingProfiles
            } else {
                val byId = linkedMapOf<String, RoutingProfile>()
                existingProfiles.forEach { byId[it.id] = it }
                dto.routingProfiles.forEach { byId[it.id] = it }
                byId.values.toList()
            }
            val nextActiveId = dto.activeRoutingProfileId
                ?.takeIf { id -> mergedProfiles.any { it.id == id } }
                ?: prefsStore.activeRoutingProfileId.takeIf { id -> mergedProfiles.any { it.id == id } }
                ?: mergedProfiles.first().id
            prefsStore.saveRoutingProfiles(mergedProfiles)
            prefsStore.activeRoutingProfileId = nextActiveId
            if (rulesToAdd.isEmpty()) {
                mergedProfiles.firstOrNull { it.id == nextActiveId }?.let { activeProfile ->
                    applyProfileRulesToDb(activeProfile)
                }
            }
        } else {
            val restoredPreset = runCatching { RoutingPreset.valueOf(dto.routingPreset) }
                .getOrDefault(prefsStore.routingPreset)
            syncActiveRoutingProfileFromDb(
                presetOverride = restoredPreset,
                countryCodeOverride = dto.bypassCountryCode,
            )
        }

        return BackupRestoreSummary(
            subscriptionsRestored = subsRestored,
            rulesRestored = rulesRestored,
            chainsRestored = chainsRestored,
            favoritesRestored = restoredFavorites.size,
            manualNodesRestored = manualNodesRestored,
        )
    }

    suspend fun addOrUpdateSubscriptionUrl(
        url: String,
        isEncrypted: Boolean = false,
        decryptionKey: String? = null,
        sendHwid: Boolean? = null,
    ): String {
        val existing = subscriptionDao.findByUrl(url)
        val effectiveSendHwid = sendHwid ?: existing?.sendHwid
        val effectiveKey = decryptionKey?.trim()?.takeIf { it.isNotEmpty() }
            ?: existing?.id?.let { prefsStore.getSubscriptionDecryptionKey(it) }
        val (fetched, formatHint) = fetchAndParseSubscriptionWithDiag(
            url = url,
            fallbackTitle = existing?.title ?: hostFromUrl(url),
            decryptionKey = effectiveKey,
            sendHwidOverride = effectiveSendHwid,
        )
        val now = System.currentTimeMillis()
        val finalSub = SubscriptionEntity(
            id = existing?.id ?: 0L,
            url = url,
            title = fetched.meta.title?.ifBlank { null } ?: existing?.title ?: hostFromUrl(url),
            uploadBytes = fetched.meta.uploadBytes,
            downloadBytes = fetched.meta.downloadBytes,
            totalBytes = fetched.meta.totalBytes,
            expireEpochSec = fetched.meta.expireEpochSec,
            updateIntervalHours = fetched.meta.updateIntervalHours,
            supportUrl = fetched.meta.supportUrl,
            webPageUrl = fetched.meta.webPageUrl,
            announce = fetched.meta.announce,
            lastUpdatedMs = now,
            isEncrypted = isEncrypted || fetched.meta.isEncrypted,
            isManualGroup = false,
            sendHwid = effectiveSendHwid,
        )

        val (savedId, cleanupPlan) = db.withTransaction {
            val id = if (existing == null) {
                subscriptionDao.insert(finalSub)
            } else {
                subscriptionDao.update(finalSub)
                existing.id
            }
            val plan = syncSubscriptionNodes(id, fetched.nodes)
            id to plan
        }
        applyCleanupPlanToPrefs(cleanupPlan)

        if (!decryptionKey.isNullOrBlank()) {
            prefsStore.saveSubscriptionDecryptionKey(savedId, decryptionKey)
        }

        if (prefsStore.selectedNodeId == null) {
            serverNodeDao.getBySubscription(savedId).firstOrNull()?.let {
                prefsStore.selectedNodeId = it.id
            }
        }

        SubscriptionSyncWorker.schedulePeriodicForSubscription(
            context = context,
            subscriptionId = savedId,
            intervalHours = finalSub.updateIntervalHours,
        )
        return if (fetched.nodes.isNotEmpty()) {
            "${finalSub.title} (${fetched.nodes.size} server(s))"
        } else {
            "${finalSub.title}: 0 servers ($formatHint — check Logs in Settings)"
        }
    }

    suspend fun refreshSubscription(subscriptionId: Long): Result<Int> = try {
        val sub = subscriptionDao.findById(subscriptionId)
            ?: throw IllegalArgumentException("Subscription not found")
        if (sub.isManualGroup || !sub.url.startsWith("http", ignoreCase = true)) {
            Result.success(serverNodeDao.countBySubscription(sub.id))
        } else {
            val storedKey = prefsStore.getSubscriptionDecryptionKey(sub.id)
            val (fetched, _) = fetchAndParseSubscriptionWithDiag(
                url = sub.url,
                fallbackTitle = sub.title,
                decryptionKey = storedKey,
                sendHwidOverride = sub.sendHwid,
            )
            val updated = sub.copy(
                title = fetched.meta.title?.ifBlank { null } ?: sub.title,
                uploadBytes = fetched.meta.uploadBytes,
                downloadBytes = fetched.meta.downloadBytes,
                totalBytes = fetched.meta.totalBytes,
                expireEpochSec = fetched.meta.expireEpochSec,
                updateIntervalHours = fetched.meta.updateIntervalHours,
                supportUrl = fetched.meta.supportUrl,
                webPageUrl = fetched.meta.webPageUrl,
                announce = fetched.meta.announce,
                lastUpdatedMs = System.currentTimeMillis(),
                isEncrypted = sub.isEncrypted || fetched.meta.isEncrypted,
            )

            val cleanupPlan = db.withTransaction {
                subscriptionDao.update(updated)
                syncSubscriptionNodes(sub.id, fetched.nodes)
            }
            applyCleanupPlanToPrefs(cleanupPlan)
            Result.success(fetched.nodes.size)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    suspend fun refreshAllSubscriptions() {
        val all = subscriptionDao.getSubscriptionsWithNodesOnce()
        all.filter { !it.subscription.isManualGroup }.forEach { item ->
            try {
                refreshSubscription(item.subscription.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
        }
    }

    suspend fun refreshAllSubscriptionsStrict(): Result<Unit> {
        val remoteSubs = subscriptionDao.getSubscriptionsWithNodesOnce()
            .filter { !it.subscription.isManualGroup && it.subscription.url.startsWith("http", ignoreCase = true) }
        var firstFailure: Throwable? = null
        for (item in remoteSubs) {
            val res = refreshSubscription(item.subscription.id)
            if (res.isFailure && firstFailure == null) {
                firstFailure = res.exceptionOrNull()
            }
        }
        return if (firstFailure != null) Result.failure(firstFailure) else Result.success(Unit)
    }

    private suspend fun saveManualNodes(
        nodes: List<ProxyOutboundSpec>,
        groupTitle: String,
    ) {
        val manualUrl = "local://manual"
        val existing = subscriptionDao.findByUrl(manualUrl)
        val subId = db.withTransaction {
            val id = if (existing == null) {
                subscriptionDao.insert(
                    SubscriptionEntity(
                        url = manualUrl,
                        title = groupTitle,
                        isManualGroup = true,
                    )
                )
            } else {
                existing.id
            }
            val currentCount = serverNodeDao.countBySubscription(id)
            val newEntities = nodes.mapIndexed { idx, spec ->
                specToEntity(id, currentCount + idx, spec)
            }
            serverNodeDao.insertAll(newEntities)
            id
        }
        if (prefsStore.selectedNodeId == null) {
            serverNodeDao.getBySubscription(subId).firstOrNull()?.let {
                prefsStore.selectedNodeId = it.id
            }
        }
    }

    private suspend fun fetchAndParseSubscriptionWithDiag(
        url: String,
        fallbackTitle: String?,
        decryptionKey: String? = null,
        sendHwidOverride: Boolean? = null,
    ): Pair<ParsedSubscription, String> = withContext(Dispatchers.IO) {
        val candidates = listOf(
            prefsStore.userAgent,
            "Vela/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})",
            "v2rayNG/1.9.10",
            "sing-box/1.11.0",
            "ClashMeta/1.18.0",
        ).distinct()

        val effectiveSendHwid = resolveEffectiveSendHwid(
            globalEnabled = prefsStore.sendDeviceHeaders,
            perSubscription = sendHwidOverride,
        )
        val hwid = if (effectiveSendHwid) prefsStore.getOrCreateHwid() else ""
        val osVersion = Build.VERSION.RELEASE ?: "14"
        val deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

        var bestResult: ParsedSubscription? = null
        var lastFormat = "empty"
        var lastHttpError: Int? = null

        for (ua in candidates) {
            val request = buildSubscriptionRequest(
                url = url,
                userAgent = ua,
                sendHwid = effectiveSendHwid,
                hwid = hwid,
                osVersion = osVersion,
                deviceModel = deviceModel,
            )

            val clients = activeHttpClients()
            for (client in clients) {
                var gotHttpResponse = false
                try {
                    executeWithoutCrossOriginDeviceHeaders(client, request).use { resp ->
                        gotHttpResponse = true
                        if (!resp.isSuccessful) {
                            lastHttpError = resp.code
                            VpnRuntimeState.appendLog("Sub fetch UA=$ua -> HTTP ${resp.code}")
                            return@use
                        }
                        val body = readBodyLimited(resp)
                        val headerMap = mutableMapOf<String, String>()
                        for (i in 0 until resp.headers.size) {
                            headerMap[resp.headers.name(i)] = resp.headers.value(i)
                        }
                        val fmt = ProxyUriParser.detectBodyFormat(body)
                        val parsed = ProxyUriParser.parseSubscriptionBody(
                            rawBody = body,
                            headers = headerMap,
                            fallbackTitle = fallbackTitle,
                            decryptionKey = decryptionKey,
                        )
                        VpnRuntimeState.appendLog(
                            "Sub fetch UA=$ua -> HTTP ${resp.code}, fmt=$fmt, bytes=${body.length}, nodes=${parsed.nodes.size}"
                        )
                        if (bestResult == null) {
                            bestResult = parsed
                        }
                        lastFormat = fmt
                        if (parsed.nodes.isNotEmpty()) {
                            return@withContext parsed to fmt
                        }
                    }
                    if (gotHttpResponse) break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    VpnRuntimeState.appendLog("Sub fetch UA=$ua error: ${e.message}")
                }
            }
        }

        val finalSub = bestResult
            ?: throw IllegalStateException(
                lastHttpError?.let { "Subscription server returned HTTP $it" }
                    ?: "Failed to fetch subscription"
            )
        finalSub to lastFormat
    }

    private fun applyCleanupPlanToPrefs(plan: SubscriptionCleanupPlan?) {
        if (plan == null) return
        if (prefsStore.selectedNodeId != plan.nextSelectedNodeId) {
            prefsStore.selectedNodeId = plan.nextSelectedNodeId
        }
        if (prefsStore.activeChainId != plan.nextActiveChainId) {
            prefsStore.activeChainId = plan.nextActiveChainId
        }
        if (prefsStore.favoriteNodeIds != plan.nextFavoriteNodeIds) {
            prefsStore.favoriteNodeIds = plan.nextFavoriteNodeIds
        }
    }

    private suspend fun syncSubscriptionNodes(
        subId: Long,
        incoming: List<ProxyOutboundSpec>,
    ): SubscriptionCleanupPlan? {
        val existing = serverNodeDao.getBySubscription(subId)
        if (incoming.isEmpty()) {
            if (existing.isNotEmpty()) {
                VpnRuntimeState.appendLog(
                    "Subscription refresh returned 0 nodes; keeping ${existing.size} existing node(s)",
                )
            }
            return null
        }

        val byUri = mutableMapOf<String, ArrayDeque<ServerNodeEntity>>()
        val byKey = mutableMapOf<String, ArrayDeque<ServerNodeEntity>>()
        for (node in existing) {
            val uriKey = node.rawUri.trim()
            if (uriKey.isNotEmpty()) {
                byUri.getOrPut(uriKey) { ArrayDeque() }.addLast(node)
            }
            val nameKey = BackupCodec.nodeKey(node.name, node.host, node.port)
            byKey.getOrPut(nameKey) { ArrayDeque() }.addLast(node)
        }

        val consumedIds = HashSet<Long>(existing.size)
        val toUpdate = ArrayList<ServerNodeEntity>(incoming.size)
        val toInsert = ArrayList<ServerNodeEntity>(incoming.size)

        incoming.forEachIndexed { idx, spec ->
            val fresh = specToEntity(subId, idx, spec)
            val uriKey = fresh.rawUri.trim()
            val nameKey = BackupCodec.nodeKey(fresh.name, fresh.host, fresh.port)

            val matched = (if (uriKey.isNotEmpty()) {
                byUri[uriKey]?.firstOrNull { it.id !in consumedIds }
            } else {
                null
            }) ?: byKey[nameKey]?.firstOrNull { it.id !in consumedIds }

            if (matched != null) {
                consumedIds.add(matched.id)
                toUpdate.add(
                    fresh.copy(
                        id = matched.id,
                        latencyMs = matched.latencyMs,
                        preferredCore = matched.preferredCore,
                    ),
                )
            } else {
                toInsert.add(fresh)
            }
        }

        if (toUpdate.isNotEmpty()) serverNodeDao.updateAll(toUpdate)
        if (toInsert.isNotEmpty()) serverNodeDao.insertAll(toInsert)

        val staleIds = existing.filter { it.id !in consumedIds }.map { it.id }
        if (staleIds.isNotEmpty()) {
            val staleSet = staleIds.toSet()
            val affectedChains = proxyChainDao.findByNodeIds(staleIds)
            val plan = SubscriptionCleanupPlanner.plan(
                removedNodeIds = staleSet,
                existingChains = affectedChains,
                selectedNodeId = prefsStore.selectedNodeId,
                activeChainId = prefsStore.activeChainId,
                favoriteNodeIds = prefsStore.favoriteNodeIds,
            )
            if (affectedChains.isNotEmpty()) {
                proxyChainDao.deleteByNodeIds(staleIds)
            }
            serverNodeDao.deleteByIds(staleIds)
            return plan
        }
        return null
    }

    private fun specToEntity(
        subId: Long,
        sortOrder: Int,
        spec: ProxyOutboundSpec,
    ): ServerNodeEntity {
        val rawFmt = when (spec.protocol) {
            ProxyProtocol.RAW_SINGBOX -> "SING_BOX"
            ProxyProtocol.RAW_XRAY -> "XRAY"
            else -> null
        }
        return ServerNodeEntity(
            subscriptionId = subId,
            name = spec.name,
            flagEmoji = spec.flagEmoji,
            countryCode = spec.countryCode,
            protocol = spec.displayProtocol ?: spec.protocol.name,
            host = spec.host,
            port = spec.port,
            outboundSpecJson = json.encodeToString(spec),
            rawUri = spec.rawUri,
            sortOrder = sortOrder,
            rawFullSingBoxJson = spec.rawFullConfigJson,
            rawFormat = rawFmt,
        )
    }

    private fun hostFromUrl(url: String): String {
        return runCatching { URI(url).host }.getOrNull()?.ifBlank { null } ?: "Subscription"
    }

    companion object {
        fun resolveEffectiveSendHwid(
            globalEnabled: Boolean,
            perSubscription: Boolean?,
        ): Boolean = perSubscription ?: globalEnabled

        fun buildSubscriptionRequest(
            url: String,
            userAgent: String,
            sendHwid: Boolean,
            hwid: String,
            osVersion: String = "14",
            deviceModel: String = "Android",
        ): Request {
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
            if (sendHwid) {
                builder
                    .header("x-hwid", hwid)
                    .header("x-device-os", "Android")
                    .header("x-ver-os", osVersion)
                    .header("x-device-model", deviceModel)
            }
            return builder.build()
        }
    }
}

data class SubscriptionCleanupPlan(
    val removedChainIds: Set<Long>,
    val nextSelectedNodeId: Long?,
    val nextActiveChainId: Long?,
    val nextFavoriteNodeIds: Set<Long>,
)

object SubscriptionCleanupPlanner {
    fun plan(
        removedNodeIds: Set<Long>,
        existingChains: List<ProxyChainEntity>,
        selectedNodeId: Long?,
        activeChainId: Long?,
        favoriteNodeIds: Set<Long>,
    ): SubscriptionCleanupPlan {
        if (removedNodeIds.isEmpty()) {
            return SubscriptionCleanupPlan(
                removedChainIds = emptySet(),
                nextSelectedNodeId = selectedNodeId,
                nextActiveChainId = activeChainId,
                nextFavoriteNodeIds = favoriteNodeIds,
            )
        }
        val removedChainIds = existingChains
            .filter { it.entryNodeId in removedNodeIds || it.exitNodeId in removedNodeIds }
            .map { it.id }
            .toSet()
        return SubscriptionCleanupPlan(
            removedChainIds = removedChainIds,
            nextSelectedNodeId = selectedNodeId?.takeIf { it !in removedNodeIds },
            nextActiveChainId = activeChainId?.takeIf { it !in removedChainIds },
            nextFavoriteNodeIds = favoriteNodeIds - removedNodeIds,
        )
    }
}
