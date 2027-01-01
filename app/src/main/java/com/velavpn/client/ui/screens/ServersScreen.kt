package com.velavpn.client.ui.screens

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.core.subscription.NodeSharePayload
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.subscription.WireGuardConfCodec
import com.velavpn.client.core.subscription.resolveSharePayload
import com.velavpn.client.core.vpn.CoreSelector
import com.velavpn.client.core.vpn.ServerListFilter
import com.velavpn.client.core.vpn.ServerProtocolFilter
import com.velavpn.client.core.vpn.ServerSortOrder
import com.velavpn.client.data.db.ProxyChainEntity
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.db.SubscriptionEntity
import com.velavpn.client.data.prefs.CoreStrategy
import com.velavpn.client.data.prefs.ServerSortMode
import com.velavpn.client.ui.MainUiState
import com.velavpn.client.ui.components.AutoSelectPickerCard
import com.velavpn.client.ui.components.ChainCreatorDialog
import com.velavpn.client.ui.components.NodeQrBottomSheet
import com.velavpn.client.ui.components.ProxyChainsListSection
import com.velavpn.client.ui.components.ServerBadgeFormatter
import com.velavpn.client.ui.components.VELA_TNUM
import com.velavpn.client.ui.components.VelaCircleIconButton
import com.velavpn.client.ui.components.VelaGroupedCard
import com.velavpn.client.ui.components.VelaGroupedDivider
import com.velavpn.client.ui.components.VelaOledBackground
import com.velavpn.client.ui.components.VelaPillChip
import com.velavpn.client.ui.components.VelaScreenHeader
import com.velavpn.client.ui.components.VelaSearchPillField
import com.velavpn.client.ui.components.VelaServerFlagBadge
import com.velavpn.client.ui.theme.VelaColors
import kotlinx.serialization.json.Json

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ServersScreen(
    state: MainUiState,
    onSelectNode: (Long) -> Unit,
    onSelectAutoMode: () -> Unit,
    onSelectChain: (Long) -> Unit,
    onCreateProxyChain: (name: String, entryNodeId: Long, exitNodeId: Long) -> Unit,
    onDeleteProxyChain: (ProxyChainEntity) -> Unit,
    onCopyNodeUri: (String) -> Unit,
    onToggleFavoriteNode: (Long) -> Unit,
    onRefreshSubscription: (Long) -> Unit,
    onDeleteSubscription: (SubscriptionEntity) -> Unit,
    onSetSubscriptionSendHwid: (Long, Boolean?) -> Unit = { _, _ -> },
    onPingAll: () -> Unit,
    onAutoSelectFastest: () -> Unit,
    onSetSortMode: (ServerSortMode) -> Unit,
    onSetSortOrder: (ServerSortOrder) -> Unit = {},
    onToggleFavoritesFirst: (Boolean) -> Unit = {},
    onToggleHideUnreachable: (Boolean) -> Unit,
    onAddManualUrl: (String, String?) -> Unit,
    onImportFile: () -> Unit,
    onImportWgConf: () -> Unit = {},
    onUpdateWireGuardNode: (
        nodeId: Long,
        name: String,
        endpoint: String,
        mtuRaw: String,
        keepAliveRaw: String,
        dnsRaw: String,
        jcRaw: String,
        jminRaw: String,
        jmaxRaw: String,
        s1Raw: String,
        s2Raw: String,
        h1Raw: String,
        h2Raw: String,
        h3Raw: String,
        h4Raw: String,
    ) -> Unit = { _, _, _, _, _, _, _, _, _, _, _, _, _, _, _ -> },
) {
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var protocolFilter by rememberSaveable { mutableStateOf(ServerProtocolFilter.ALL) }
    var showChainsTab by rememberSaveable { mutableStateOf(false) }
    var showChainDialog by rememberSaveable { mutableStateOf(false) }
    var showManualDialog by rememberSaveable { mutableStateOf(false) }
    var qrTargetNode by remember { mutableStateOf<ServerNodeEntity?>(null) }
    var editWgTarget by remember { mutableStateOf<Pair<ServerNodeEntity, ProxyOutboundSpec>?>(null) }
    var deleteSubTarget by remember { mutableStateOf<SubscriptionEntity?>(null) }
    val wgJson = remember { Json { ignoreUnknownKeys = true } }

    val allNodes = remember(state.subscriptions) { state.subscriptions.flatMap { it.nodes } }
    val protocolCounts = remember(allNodes, state.favoriteNodeIds) {
        ServerListFilter.countByFilter(allNodes, state.favoriteNodeIds)
    }
    val subTitleById = remember(state.subscriptions) {
        state.subscriptions.associate { it.subscription.id to it.subscription.title }
    }

    VelaOledBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            VelaScreenHeader(
                title = "Серверы",
                actions = {
                    VelaCircleIconButton(
                        icon = Icons.Rounded.Speed,
                        contentDescription = "Пинг всех",
                        loading = state.isPinging,
                        enabled = allNodes.isNotEmpty(),
                        onClick = onPingAll,
                    )
                    VelaCircleIconButton(
                        icon = Icons.Rounded.Add,
                        contentDescription = "Добавить",
                        onClick = { showManualDialog = true },
                    )
                },
            )

            VelaSearchPillField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Поиск по имени или стране",
                modifier = Modifier.padding(horizontal = 20.dp),
            )

            Spacer(Modifier.height(12.dp))

            // Horizontal filter chips: Все, Избранные, VLESS, WG, AWG, Цепочки + remaining filters
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VelaPillChip(
                    label = "Все",
                    selected = !showChainsTab && protocolFilter == ServerProtocolFilter.ALL,
                    onClick = {
                        showChainsTab = false
                        protocolFilter = ServerProtocolFilter.ALL
                    },
                )
                VelaPillChip(
                    label = "Избранные",
                    selected = !showChainsTab && protocolFilter == ServerProtocolFilter.FAVORITES,
                    onClick = {
                        showChainsTab = false
                        protocolFilter = ServerProtocolFilter.FAVORITES
                    },
                )
                ServerProtocolFilter.entries
                    .filter { it != ServerProtocolFilter.ALL && it != ServerProtocolFilter.FAVORITES }
                    .forEach { pf ->
                        val count = protocolCounts[pf] ?: 0
                        val alwaysShow = pf.label.equals("VLESS", true) ||
                            pf.label.equals("WG", true) ||
                            pf.label.equals("AWG", true)
                        if (alwaysShow || count > 0) {
                            VelaPillChip(
                                label = pf.label,
                                selected = !showChainsTab && protocolFilter == pf,
                                onClick = {
                                    showChainsTab = false
                                    protocolFilter = pf
                                },
                            )
                        }
                    }
                VelaPillChip(
                    label = "Цепочки",
                    selected = showChainsTab,
                    onClick = { showChainsTab = !showChainsTab },
                )
                VelaPillChip(
                    label = "Избранные сверху",
                    selected = state.favoritesFirst,
                    onClick = { onToggleFavoritesFirst(!state.favoritesFirst) },
                )
                ServerSortOrder.entries.forEach { ord ->
                    VelaPillChip(
                        label = ord.label,
                        selected = state.serverSortOrder == ord,
                        onClick = {
                            onSetSortOrder(ord)
                            onSetSortMode(
                                if (ord == ServerSortOrder.PING_ASC) ServerSortMode.BY_PING
                                else ServerSortMode.SUBSCRIPTION_ORDER,
                            )
                        },
                    )
                }
                VelaPillChip(
                    label = "Только живые",
                    selected = state.hideUnreachableServers,
                    onClick = { onToggleHideUnreachable(!state.hideUnreachableServers) },
                )
                VelaPillChip(
                    label = "Быстрейший",
                    selected = false,
                    enabled = !state.isPinging,
                    leadingIcon = Icons.Rounded.Bolt,
                    onClick = onAutoSelectFastest,
                )
            }

            Spacer(Modifier.height(14.dp))

            if (showChainsTab) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .testTag("servers_list"),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 112.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "chains_section") {
                        ProxyChainsListSection(
                            chains = state.proxyChains,
                            allNodes = allNodes,
                            activeChainId = state.activeChainId,
                            onSelectChain = onSelectChain,
                            onDeleteChain = onDeleteProxyChain,
                            onOpenCreateDialog = { showChainDialog = true },
                        )
                    }
                }
            } else {
                val filteredGroups = remember(
                    state.subscriptions,
                    state.serverSortOrder,
                    state.favoritesFirst,
                    state.hideUnreachableServers,
                    query,
                    protocolFilter,
                    state.favoriteNodeIds,
                    subTitleById,
                ) {
                    state.subscriptions.mapNotNull { group ->
                        val filtered = ServerListFilter.filterAndSort(
                            nodes = group.nodes,
                            query = query,
                            subscriptionTitleBySubId = subTitleById,
                            protocolFilter = protocolFilter,
                            sortOrder = state.serverSortOrder,
                            favoritesFirst = state.favoritesFirst,
                            favoriteIds = state.favoriteNodeIds,
                            hideUnreachable = state.hideUnreachableServers,
                        )
                        if (filtered.isEmpty() && (query.isNotBlank() || protocolFilter != ServerProtocolFilter.ALL || state.hideUnreachableServers)) {
                            null
                        } else {
                            group to filtered
                        }
                    }
                }
                val totalFilteredNodes = remember(filteredGroups) { filteredGroups.sumOf { it.second.size } }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .testTag("servers_list"),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 112.dp),
                    verticalArrangement = Arrangement.Top,
                ) {
                    item(key = "auto_select_virtual") {
                        AutoSelectPickerCard(
                            selected = state.autoSelectModeEnabled && state.activeChainId == null,
                            nodeSummary = state.selectedNode?.name,
                            onClick = onSelectAutoMode,
                        )
                        Spacer(Modifier.height(12.dp))
                    }

                    if (totalFilteredNodes == 0 && allNodes.isNotEmpty()) {
                        item(key = "empty_filter_state") {
                            VelaGroupedCard(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(24.dp),
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "По текущему запросу серверы не найдены",
                                        color = VelaColors.TextSecondary,
                                        fontSize = 14.sp,
                                    )
                                    TextButton(
                                        onClick = {
                                            query = ""
                                            protocolFilter = ServerProtocolFilter.ALL
                                            onToggleHideUnreachable(false)
                                        },
                                    ) {
                                        Text(
                                            "Сбросить фильтры",
                                            color = VelaColors.AccentEmerald,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    filteredGroups.forEach { (group, filtered) ->
                        item(key = "hdr_${group.subscription.id}") {
                            var subMenuOpen by remember { mutableStateOf(false) }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp, bottom = 8.dp, start = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${group.subscription.title.ifBlank { "Подписка" }}, ${filtered.size} серверов",
                                    color = VelaColors.TextSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    style = TextStyle(fontFeatureSettings = VELA_TNUM),
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!group.subscription.isManualGroup) {
                                    VelaCircleIconButton(
                                        icon = Icons.Rounded.Refresh,
                                        contentDescription = "Обновить подписку",
                                        loading = state.isRefreshingSubId == group.subscription.id,
                                        size = 36.dp,
                                        iconSize = 17.dp,
                                        onClick = { onRefreshSubscription(group.subscription.id) },
                                    )
                                }
                                Box {
                                    IconButton(
                                        onClick = { subMenuOpen = true },
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.MoreVert,
                                            "Действия с подпиской",
                                            tint = VelaColors.AccentEmerald,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = subMenuOpen,
                                        onDismissRequest = { subMenuOpen = false },
                                        containerColor = VelaColors.SurfaceElevated,
                                        shape = RoundedCornerShape(16.dp),
                                    ) {
                                        if (!group.subscription.isManualGroup) {
                                            val hwidLabel = when (group.subscription.sendHwid) {
                                                true -> "HWID: включён (выключить)"
                                                false -> "HWID: выключен (сбросить)"
                                                null -> "HWID: авто (включить)"
                                            }
                                            val nextSendHwid = when (group.subscription.sendHwid) {
                                                null -> true
                                                true -> false
                                                false -> null
                                            }
                                            DropdownMenuItem(
                                                text = { Text(hwidLabel, color = VelaColors.TextPrimary) },
                                                onClick = {
                                                    subMenuOpen = false
                                                    onSetSubscriptionSendHwid(group.subscription.id, nextSendHwid)
                                                },
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("Удалить подписку", color = VelaColors.DangerCoral) },
                                            leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = VelaColors.DangerCoral) },
                                            onClick = {
                                                subMenuOpen = false
                                                deleteSubTarget = group.subscription
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        if (filtered.isNotEmpty()) {
                            itemsIndexed(
                                items = filtered,
                                key = { _, node -> "node_${group.subscription.id}_${node.id}" },
                            ) { index, node ->
                                val cardShape = when {
                                    filtered.size == 1 -> RoundedCornerShape(18.dp)
                                    index == 0 -> RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
                                    index == filtered.lastIndex -> RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)
                                    else -> RoundedCornerShape(0.dp)
                                }
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = cardShape,
                                    color = VelaColors.SurfaceCard,
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        val selected = !state.autoSelectModeEnabled &&
                                            state.activeChainId == null &&
                                            node.id == state.selectedNodeId
                                        val isFav = node.id in state.favoriteNodeIds
                                        var menuOpen by remember { mutableStateOf(false) }
                                        val badge = remember(node.name, node.countryCode, node.flagEmoji) {
                                            ServerBadgeFormatter.resolve(node.name, node.countryCode, node.flagEmoji)
                                        }

                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .combinedClickable(
                                                    onClick = {
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        onSelectNode(node.id)
                                                    },
                                                    onLongClick = {
                                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        menuOpen = true
                                                    },
                                                )
                                                .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            VelaServerFlagBadge(
                                                badge = badge,
                                                size = 40.dp,
                                                cornerRadius = 12.dp,
                                            )
                                            Spacer(Modifier.width(12.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text(
                                                        text = badge.cleanTitle,
                                                        color = VelaColors.TextPrimary,
                                                        fontSize = 15.sp,
                                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false),
                                                    )
                                                    if (isFav) {
                                                        Spacer(Modifier.width(5.dp))
                                                        Icon(
                                                            imageVector = Icons.Rounded.Star,
                                                            contentDescription = "В избранном",
                                                            tint = VelaColors.WarningAmber,
                                                            modifier = Modifier.size(13.dp),
                                                        )
                                                    }
                                                }
                                                if (selected) {
                                                    Text(
                                                        text = "Выбран",
                                                        color = VelaColors.AccentEmerald,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 1,
                                                    )
                                                }
                                                if (state.showTechnicalDetails) {
                                                    Text(
                                                        text = serverTechLine(node, state.coreStrategy),
                                                        color = VelaColors.TextSecondary,
                                                        fontSize = 11.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            ServerLatencyText(node.latencyMs)
                                            Box {
                                                IconButton(
                                                    onClick = { menuOpen = true },
                                                    modifier = Modifier.size(34.dp),
                                                ) {
                                                    Icon(
                                                        Icons.Rounded.MoreVert,
                                                        "Меню сервера",
                                                        tint = VelaColors.AccentEmerald,
                                                        modifier = Modifier.size(19.dp),
                                                    )
                                                }
                                                DropdownMenu(
                                                    expanded = menuOpen,
                                                    onDismissRequest = { menuOpen = false },
                                                    containerColor = VelaColors.SurfaceElevated,
                                                    shape = RoundedCornerShape(16.dp),
                                                ) {
                                                    val isWgNode = node.protocol.uppercase() in setOf("WIREGUARD", "WG", "AWG", "AMNEZIAWG")
                                                    if (isWgNode) {
                                                        DropdownMenuItem(
                                                            text = { Text("Параметры WireGuard", color = VelaColors.TextPrimary) },
                                                            leadingIcon = { Icon(Icons.Rounded.Edit, null, tint = VelaColors.AccentEmerald) },
                                                            onClick = {
                                                                menuOpen = false
                                                                val spec = runCatching {
                                                                    wgJson.decodeFromString(ProxyOutboundSpec.serializer(), node.outboundSpecJson)
                                                                }.getOrNull()
                                                                if (spec != null) {
                                                                    editWgTarget = node to spec
                                                                }
                                                            },
                                                        )
                                                    }
                                                    DropdownMenuItem(
                                                        text = { Text("Показать QR-код", color = VelaColors.TextPrimary) },
                                                        leadingIcon = { Icon(Icons.Rounded.QrCode2, null, tint = VelaColors.AccentEmerald) },
                                                        onClick = {
                                                            menuOpen = false
                                                            qrTargetNode = node
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Поделиться", color = VelaColors.TextPrimary) },
                                                        leadingIcon = { Icon(Icons.Rounded.Share, null, tint = VelaColors.AccentEmerald) },
                                                        onClick = {
                                                            menuOpen = false
                                                            val uriText = when (val payload = resolveSharePayload(node)) {
                                                                is NodeSharePayload.Ready -> payload.uri
                                                                is NodeSharePayload.TooLarge -> payload.rawText
                                                            }
                                                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                                                type = "text/plain"
                                                                putExtra(Intent.EXTRA_TEXT, uriText)
                                                            }
                                                            context.startActivity(Intent.createChooser(sendIntent, "Поделиться сервером"))
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Копировать ссылку", color = VelaColors.TextPrimary) },
                                                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, null, tint = VelaColors.TextSecondary) },
                                                        onClick = {
                                                            menuOpen = false
                                                            val uriText = when (val payload = resolveSharePayload(node)) {
                                                                is NodeSharePayload.Ready -> payload.uri
                                                                is NodeSharePayload.TooLarge -> payload.rawText
                                                            }
                                                            onCopyNodeUri(uriText)
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = {
                                                            Text(
                                                                if (isFav) "Убрать из избранного" else "В избранное",
                                                                color = VelaColors.TextPrimary,
                                                            )
                                                        },
                                                        leadingIcon = {
                                                            Icon(
                                                                if (isFav) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                                                null,
                                                                tint = if (isFav) VelaColors.WarningAmber else VelaColors.TextSecondary,
                                                            )
                                                        },
                                                        onClick = {
                                                            menuOpen = false
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            onToggleFavoriteNode(node.id)
                                                        },
                                                    )
                                                }
                                            }
                                        }

                                        if (index < filtered.lastIndex) {
                                            VelaGroupedDivider()
                                        }
                                    }
                                }
                                if (index == filtered.lastIndex) {
                                    Spacer(Modifier.height(12.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    deleteSubTarget?.let { sub ->
        AlertDialog(
            onDismissRequest = { deleteSubTarget = null },
            containerColor = VelaColors.SurfaceCard,
            shape = RoundedCornerShape(24.dp),
            title = { Text("Удалить подписку?", color = VelaColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "Все серверы из подписки «${sub.title.ifBlank { "Подписка" }}» будут удалены.",
                    color = VelaColors.TextSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteSubTarget = null
                        onDeleteSubscription(sub)
                    },
                ) {
                    Text("Удалить", color = VelaColors.DangerCoral, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteSubTarget = null }) {
                    Text("Отмена", color = VelaColors.TextSecondary)
                }
            },
        )
    }

    qrTargetNode?.let { node ->
        NodeQrBottomSheet(
            node = node,
            onDismiss = { qrTargetNode = null },
            onCopyUri = onCopyNodeUri,
        )
    }

    editWgTarget?.let { (node, spec) ->
        WireGuardNodeEditDialog(
            node = node,
            spec = spec,
            onDismiss = { editWgTarget = null },
            onSave = { name, endpoint, mtuRaw, keepAliveRaw, dnsRaw, jc, jmin, jmax, s1, s2, h1, h2, h3, h4 ->
                editWgTarget = null
                onUpdateWireGuardNode(node.id, name, endpoint, mtuRaw, keepAliveRaw, dnsRaw, jc, jmin, jmax, s1, s2, h1, h2, h3, h4)
            },
        )
    }

    if (showChainDialog) {
        ChainCreatorDialog(
            nodes = allNodes,
            onDismiss = { showChainDialog = false },
            onCreateChain = { name, entryId, exitId ->
                showChainDialog = false
                onCreateProxyChain(name, entryId, exitId)
            },
        )
    }

    if (showManualDialog) {
        ServersManualAddDialog(
            onDismiss = { showManualDialog = false },
            onAdd = { url, key ->
                showManualDialog = false
                onAddManualUrl(url, key)
            },
            onImportFile = {
                showManualDialog = false
                onImportFile()
            },
            onImportWgConf = {
                showManualDialog = false
                onImportWgConf()
            },
        )
    }
}

@Composable
private fun ServerLatencyText(latencyMs: Int?) {
    if (latencyMs == null || latencyMs <= 0) {
        Text(
            text = "—",
            color = VelaColors.TextSecondary,
            fontSize = 13.sp,
            style = TextStyle(fontFeatureSettings = VELA_TNUM),
            modifier = Modifier.padding(end = 2.dp),
        )
        return
    }
    val color = when {
        latencyMs < 450 -> VelaColors.AccentEmerald
        else -> VelaColors.WarningAmber
    }
    Text(
        text = "$latencyMs мс",
        color = color,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        style = TextStyle(fontFeatureSettings = VELA_TNUM),
        modifier = Modifier.padding(end = 2.dp),
    )
}

private val SERVER_TECH_NETWORK_RE = Regex("\"network\"\\s*:\\s*\"([^\"]+)\"")
private val SERVER_TECH_REALITY_PK_RE = Regex("\"realityPublicKey\"\\s*:\\s*\"([^\"]+)\"")

private fun serverTechLine(node: ServerNodeEntity, strategy: CoreStrategy): String {
    val proto = when (node.protocol.uppercase()) {
        "AWG", "AMNEZIAWG", "WG", "WIREGUARD" -> ProxyProtocol.WIREGUARD
        else -> runCatching { ProxyProtocol.valueOf(node.protocol) }.getOrNull()
            ?: if (node.rawFormat == "XRAY") ProxyProtocol.RAW_XRAY else ProxyProtocol.RAW_SINGBOX
    }
    val sel = CoreSelector.selectCore(proto, strategy, node.rawFormat)
    val short = when (node.protocol.uppercase()) {
        "HYSTERIA2" -> "HY2"
        "SHADOWSOCKS" -> "SS"
        "WIREGUARD", "WG" -> "WG"
        "AMNEZIAWG", "AWG" -> "AWG"
        else -> node.protocol.uppercase()
    }
    val specRaw = node.outboundSpecJson
    val net = SERVER_TECH_NETWORK_RE.find(specRaw)?.groupValues?.getOrNull(1)?.uppercase()
    val hasReality = specRaw.contains("realityPublicKey", ignoreCase = true) &&
        !SERVER_TECH_REALITY_PK_RE.find(specRaw)?.groupValues?.getOrNull(1).isNullOrBlank()
    val hasTls = specRaw.contains("\"tlsEnabled\":true", ignoreCase = true)
    val parts = buildList {
        add(short)
        if (!net.isNullOrBlank()) add(net)
        if (hasReality) add("Reality") else if (hasTls) add("TLS")
        add(sel.core.label)
    }
    return parts.joinToString(" · ")
}

@Composable
private fun WireGuardNodeEditDialog(
    node: ServerNodeEntity,
    spec: ProxyOutboundSpec,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        endpoint: String,
        mtuRaw: String,
        keepAliveRaw: String,
        dnsRaw: String,
        jcRaw: String,
        jminRaw: String,
        jmaxRaw: String,
        s1Raw: String,
        s2Raw: String,
        h1Raw: String,
        h2Raw: String,
        h3Raw: String,
        h4Raw: String,
    ) -> Unit,
) {
    var name by rememberSaveable(node.id) { mutableStateOf(node.name) }
    var endpoint by rememberSaveable(node.id) { mutableStateOf(WireGuardConfCodec.formatEndpoint(spec.host, spec.port)) }
    var mtu by rememberSaveable(node.id) { mutableStateOf(spec.wgMtu?.toString().orEmpty()) }
    var keepAlive by rememberSaveable(node.id) { mutableStateOf(spec.wgKeepAlive?.toString().orEmpty()) }
    var dns by rememberSaveable(node.id) { mutableStateOf(spec.wgDns.joinToString(", ")) }
    var jc by rememberSaveable(node.id) { mutableStateOf(spec.wgJc?.toString().orEmpty()) }
    var jmin by rememberSaveable(node.id) { mutableStateOf(spec.wgJmin?.toString().orEmpty()) }
    var jmax by rememberSaveable(node.id) { mutableStateOf(spec.wgJmax?.toString().orEmpty()) }
    var s1 by rememberSaveable(node.id) { mutableStateOf(spec.wgS1?.toString().orEmpty()) }
    var s2 by rememberSaveable(node.id) { mutableStateOf(spec.wgS2?.toString().orEmpty()) }
    var h1 by rememberSaveable(node.id) { mutableStateOf(spec.wgH1?.toString().orEmpty()) }
    var h2 by rememberSaveable(node.id) { mutableStateOf(spec.wgH2?.toString().orEmpty()) }
    var h3 by rememberSaveable(node.id) { mutableStateOf(spec.wgH3?.toString().orEmpty()) }
    var h4 by rememberSaveable(node.id) { mutableStateOf(spec.wgH4?.toString().orEmpty()) }
    var showPrivateKey by rememberSaveable(node.id) { mutableStateOf(false) }
    var showPsk by rememberSaveable(node.id) { mutableStateOf(false) }
    val colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = VelaColors.AccentEmerald,
        unfocusedBorderColor = VelaColors.BorderSubtle,
        focusedTextColor = VelaColors.TextPrimary,
        unfocusedTextColor = VelaColors.TextPrimary,
        focusedContainerColor = VelaColors.SurfaceElevated,
        unfocusedContainerColor = VelaColors.SurfaceElevated,
        cursorColor = VelaColors.AccentEmerald,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VelaColors.SurfaceCard,
        shape = RoundedCornerShape(24.dp),
        title = {
            val badge = remember(node.name, node.countryCode, node.flagEmoji) {
                ServerBadgeFormatter.resolve(node.name, node.countryCode, node.flagEmoji)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VelaServerFlagBadge(badge = badge, size = 36.dp, cornerRadius = 10.dp)
                Column {
                    Text(
                        if (spec.hasAmneziaWgParams) "Параметры AmneziaWG" else "Параметры WireGuard",
                        color = VelaColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                    )
                    Text(
                        badge.cleanTitle,
                        color = VelaColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Имя узла") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = colors,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = { Text("Endpoint (host:port)") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = colors,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = mtu,
                        onValueChange = { mtu = it.filter { ch -> ch.isDigit() } },
                        label = { Text("MTU") },
                        placeholder = { Text("1420") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = colors,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = keepAlive,
                        onValueChange = { keepAlive = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Keepalive") },
                        placeholder = { Text("25") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = colors,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = dns,
                    onValueChange = { dns = it },
                    label = { Text("DNS (через запятую)") },
                    placeholder = { Text("1.1.1.1, 8.8.8.8") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = colors,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Обфускация AmneziaWG (опционально)",
                    color = VelaColors.WarningAmber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = jc,
                        onValueChange = { jc = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Jc") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = colors,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = jmin,
                        onValueChange = { jmin = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Jmin") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = colors,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = jmax,
                        onValueChange = { jmax = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Jmax") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = colors,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = s1,
                        onValueChange = { s1 = it.filter { ch -> ch.isDigit() } },
                        label = { Text("S1") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = colors,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = s2,
                        onValueChange = { s2 = it.filter { ch -> ch.isDigit() } },
                        label = { Text("S2") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = colors,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = h1,
                        onValueChange = { h1 = it.filter { ch -> ch.isDigit() } },
                        label = { Text("H1") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = colors,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = h2,
                        onValueChange = { h2 = it.filter { ch -> ch.isDigit() } },
                        label = { Text("H2") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = colors,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = h3,
                        onValueChange = { h3 = it.filter { ch -> ch.isDigit() } },
                        label = { Text("H3") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = colors,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = h4,
                        onValueChange = { h4 = it.filter { ch -> ch.isDigit() } },
                        label = { Text("H4") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = colors,
                        modifier = Modifier.weight(1f),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = VelaColors.SurfaceElevated,
                    border = BorderStroke(1.dp, VelaColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("PrivateKey", color = VelaColors.TextSecondary, fontSize = 10.sp)
                            Text(
                                text = if (showPrivateKey) spec.uuidOrPassword else WireGuardConfCodec.maskSecret(spec.uuidOrPassword),
                                color = VelaColors.TextPrimary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { showPrivateKey = !showPrivateKey }) {
                            Icon(
                                if (showPrivateKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Показать или скрыть PrivateKey",
                                tint = VelaColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                if (!spec.wgPreSharedKey.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = VelaColors.SurfaceElevated,
                        border = BorderStroke(1.dp, VelaColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("PresharedKey", color = VelaColors.TextSecondary, fontSize = 10.sp)
                                Text(
                                    text = if (showPsk) spec.wgPreSharedKey else WireGuardConfCodec.maskSecret(spec.wgPreSharedKey),
                                    color = VelaColors.TextPrimary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { showPsk = !showPsk }) {
                                Icon(
                                    if (showPsk) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = "Показать или скрыть PresharedKey",
                                    tint = VelaColors.TextSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name, endpoint, mtu, keepAlive, dns, jc, jmin, jmax, s1, s2, h1, h2, h3, h4) },
            ) {
                Text("Сохранить", color = VelaColors.AccentEmerald, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена", color = VelaColors.TextSecondary)
            }
        },
    )
}

@Composable
private fun ServersManualAddDialog(
    onDismiss: () -> Unit,
    onAdd: (String, String?) -> Unit,
    onImportFile: () -> Unit,
    onImportWgConf: () -> Unit = {},
) {
    var input by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf("") }
    val colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = VelaColors.AccentEmerald,
        unfocusedBorderColor = VelaColors.BorderSubtle,
        focusedTextColor = VelaColors.TextPrimary,
        unfocusedTextColor = VelaColors.TextPrimary,
        focusedContainerColor = VelaColors.SurfaceElevated,
        unfocusedContainerColor = VelaColors.SurfaceElevated,
        cursorColor = VelaColors.AccentEmerald,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VelaColors.SurfaceCard,
        shape = RoundedCornerShape(24.dp),
        title = { Text("Добавить сервер или подписку", color = VelaColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("https://..., myvpn://, vless://, hy2://...", color = VelaColors.TextSecondary) },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(16.dp),
                    colors = colors,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (input.contains("crypt", ignoreCase = true)) {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        placeholder = { Text("Ключ расшифровки", color = VelaColors.TextSecondary) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = colors,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = VelaColors.SurfaceElevated,
                    border = BorderStroke(1.dp, VelaColors.BorderSubtle),
                    onClick = onImportFile,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.FileUpload, null, tint = VelaColors.AccentEmerald, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Импорт файла JSON / подписки", color = VelaColors.TextPrimary, fontSize = 13.sp)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = VelaColors.SurfaceElevated,
                    border = BorderStroke(1.dp, VelaColors.BorderSubtle),
                    onClick = onImportWgConf,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.FileUpload, null, tint = VelaColors.AccentEmerald, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Импорт .conf (WireGuard)", color = VelaColors.TextPrimary, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val t = input.trim()
                    if (t.isNotEmpty()) onAdd(t, key.trim().ifBlank { null })
                },
            ) {
                Text("Добавить", color = VelaColors.AccentEmerald, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена", color = VelaColors.TextSecondary)
            }
        },
    )
}
