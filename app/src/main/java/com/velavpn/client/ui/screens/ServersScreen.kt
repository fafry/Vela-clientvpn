package com.velavpn.client.ui.screens

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.core.subscription.NodeSharePayload
import com.velavpn.client.core.subscription.ProxyProtocol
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
import com.velavpn.client.ui.components.ServerDisplayFormatter
import com.velavpn.client.ui.components.VELA_TNUM
import com.velavpn.client.ui.components.bounceClick
import com.velavpn.client.ui.theme.VelaActiveBorder
import com.velavpn.client.ui.theme.VelaActiveFill
import com.velavpn.client.ui.theme.VelaAmber
import com.velavpn.client.ui.theme.VelaBg
import com.velavpn.client.ui.theme.VelaBorder
import com.velavpn.client.ui.theme.VelaEmerald
import com.velavpn.client.ui.theme.VelaLime
import com.velavpn.client.ui.theme.VelaMuted
import com.velavpn.client.ui.theme.VelaRed
import com.velavpn.client.ui.theme.VelaSurface
import com.velavpn.client.ui.theme.VelaSurfaceHigh
import com.velavpn.client.ui.theme.VelaText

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
) {
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var protocolFilter by rememberSaveable { mutableStateOf(ServerProtocolFilter.ALL) }
    var showChainsTab by rememberSaveable { mutableStateOf(false) }
    var showChainDialog by rememberSaveable { mutableStateOf(false) }
    var showManualDialog by rememberSaveable { mutableStateOf(false) }
    var qrTargetNode by remember { mutableStateOf<ServerNodeEntity?>(null) }
    var deleteSubTarget by remember { mutableStateOf<SubscriptionEntity?>(null) }

    val allNodes = remember(state.subscriptions) { state.subscriptions.flatMap { it.nodes } }
    val protocolCounts = remember(allNodes, state.favoriteNodeIds) {
        ServerListFilter.countByFilter(allNodes, state.favoriteNodeIds)
    }
    val subTitleById = remember(state.subscriptions) {
        state.subscriptions.associate { it.subscription.id to it.subscription.title }
    }
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = VelaSurface,
        labelColor = VelaMuted,
        selectedContainerColor = VelaActiveFill,
        selectedLabelColor = VelaEmerald,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VelaBg)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Серверы",
                color = VelaText,
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onPingAll()
                },
                enabled = !state.isPinging && allNodes.isNotEmpty(),
            ) {
                if (state.isPinging) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = VelaEmerald,
                    )
                } else {
                    Icon(Icons.Rounded.Speed, "Пинг всех", tint = VelaLime)
                }
            }
            IconButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    showManualDialog = true
                },
            ) {
                Icon(Icons.Rounded.Add, "Добавить", tint = VelaEmerald)
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Поиск по имени, хосту, стране или подписке", color = VelaMuted) },
            leadingIcon = { Icon(Icons.Rounded.Search, null, tint = VelaMuted) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = VelaEmerald,
                unfocusedBorderColor = VelaBorder,
                focusedContainerColor = VelaSurface,
                unfocusedContainerColor = VelaSurface,
                focusedTextColor = VelaText,
                unfocusedTextColor = VelaText,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = showChainsTab,
                onClick = { showChainsTab = !showChainsTab },
                label = { Text("Цепочки (${state.proxyChains.size})") },
                colors = chipColors,
            )
            ServerProtocolFilter.entries.forEach { pf ->
                val count = protocolCounts[pf] ?: 0
                if (pf == ServerProtocolFilter.ALL || pf == ServerProtocolFilter.FAVORITES || count > 0) {
                    FilterChip(
                        selected = !showChainsTab && protocolFilter == pf,
                        onClick = {
                            showChainsTab = false
                            protocolFilter = pf
                        },
                        label = { Text(if (pf == ServerProtocolFilter.ALL) pf.label else "${pf.label} ($count)") },
                        colors = chipColors,
                    )
                }
            }
            FilterChip(
                selected = state.favoritesFirst,
                onClick = { onToggleFavoritesFirst(!state.favoritesFirst) },
                label = { Text("Избранные сверху") },
                colors = chipColors,
            )
            ServerSortOrder.entries.forEach { ord ->
                FilterChip(
                    selected = state.serverSortOrder == ord,
                    onClick = {
                        onSetSortOrder(ord)
                        onSetSortMode(
                            if (ord == ServerSortOrder.PING_ASC) ServerSortMode.BY_PING
                            else ServerSortMode.SUBSCRIPTION_ORDER,
                        )
                    },
                    label = { Text(ord.label) },
                    colors = chipColors,
                )
            }
            FilterChip(
                selected = state.hideUnreachableServers,
                onClick = { onToggleHideUnreachable(!state.hideUnreachableServers) },
                label = { Text("Только живые") },
                colors = chipColors,
            )
            AssistChip(
                onClick = onAutoSelectFastest,
                enabled = !state.isPinging,
                label = { Text("Быстрейший") },
                leadingIcon = { Icon(Icons.Rounded.Bolt, null, tint = VelaEmerald, modifier = Modifier.size(16.dp)) },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = VelaSurface,
                    labelColor = VelaText,
                ),
            )
        }

        Spacer(Modifier.height(8.dp))

        if (showChainsTab) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .testTag("servers_list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "chains_section", contentType = "chains") {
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
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "auto_select_virtual", contentType = "auto_select") {
                    AutoSelectPickerCard(
                        selected = state.autoSelectModeEnabled && state.activeChainId == null,
                        nodeSummary = state.selectedNode?.let {
                            ServerDisplayFormatter.formatNodeWithFlag(it.flagEmoji, it.name)
                        },
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectAutoMode()
                        },
                    )
                }

                if (totalFilteredNodes == 0 && allNodes.isNotEmpty()) {
                    item(key = "empty_filter_state", contentType = "empty") {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp),
                            shape = RoundedCornerShape(18.dp),
                            color = VelaSurface,
                            border = BorderStroke(1.dp, VelaBorder),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "По текущему запросу серверы не найдены",
                                    color = VelaMuted,
                                    fontSize = 14.sp,
                                )
                                TextButton(
                                    onClick = {
                                        query = ""
                                        protocolFilter = ServerProtocolFilter.ALL
                                        onToggleHideUnreachable(false)
                                    },
                                ) {
                                    Text("Сбросить фильтры", color = VelaEmerald, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }

                filteredGroups.forEach { (group, filtered) ->

                    item(key = "hdr_${group.subscription.id}", contentType = "sub_header") {
                        var subMenuOpen by remember { mutableStateOf(false) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${group.subscription.title.ifBlank { "Подписка" }} · ${filtered.size}",
                                modifier = Modifier.weight(1f),
                                color = VelaMuted,
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = VELA_TNUM),
                            )
                            if (!group.subscription.isManualGroup) {
                                IconButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onRefreshSubscription(group.subscription.id)
                                    },
                                    enabled = state.isRefreshingSubId != group.subscription.id,
                                ) {
                                    if (state.isRefreshingSubId == group.subscription.id) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = VelaEmerald)
                                    } else {
                                        Icon(Icons.Rounded.Refresh, "Обновить", tint = VelaMuted, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                            Box {
                                IconButton(
                                    onClick = { subMenuOpen = true },
                                ) {
                                    Icon(Icons.Rounded.MoreVert, "Действия с подпиской", tint = VelaMuted, modifier = Modifier.size(18.dp))
                                }
                                DropdownMenu(
                                    expanded = subMenuOpen,
                                    onDismissRequest = { subMenuOpen = false },
                                    containerColor = VelaSurfaceHigh,
                                    shape = RoundedCornerShape(16.dp),
                                ) {
                                    if (!group.subscription.isManualGroup) {
                                        val hwidLabel = when (group.subscription.sendHwid) {
                                            true -> "HWID: включён (перезаписать: выкл)"
                                            false -> "HWID: выключен (перезаписать: авто)"
                                            null -> "HWID: как в настройках (вкл)"
                                        }
                                        val nextSendHwid = when (group.subscription.sendHwid) {
                                            null -> true
                                            true -> false
                                            false -> null
                                        }
                                        DropdownMenuItem(
                                            text = { Text(hwidLabel, color = VelaText) },
                                            onClick = {
                                                subMenuOpen = false
                                                onSetSubscriptionSendHwid(group.subscription.id, nextSendHwid)
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Удалить подписку", color = VelaRed) },
                                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = VelaRed) },
                                        onClick = {
                                            subMenuOpen = false
                                            deleteSubTarget = group.subscription
                                        },
                                    )
                                }
                            }
                        }
                    }

                    items(filtered, key = { it.id }, contentType = { "server_node" }) { node ->
                        val selected = !state.autoSelectModeEnabled && state.activeChainId == null && node.id == state.selectedNodeId
                        val isFav = node.id in state.favoriteNodeIds
                        var menuOpen by remember { mutableStateOf(false) }
                        val shape = RoundedCornerShape(16.dp)
                        val cleanName = remember(node.name) {
                            ServerDisplayFormatter.stripLeadingFlagEmoji(node.name)
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateItem()
                                .clip(shape)
                                .background(if (selected) VelaActiveFill else VelaSurface)
                                .border(1.dp, if (selected) VelaActiveBorder else VelaBorder, shape)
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
                                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(node.flagEmoji.ifBlank { "🌐" }, fontSize = 20.sp)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = cleanName,
                                        color = VelaText,
                                        fontSize = 14.sp,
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
                                            tint = VelaAmber,
                                            modifier = Modifier.size(13.dp),
                                        )
                                    }
                                }
                                if (state.showTechDetails) {
                                    Text(
                                        text = serverTechLine(node, state.coreStrategy),
                                        color = VelaMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                val isRawNode = node.protocol.equals("RAW_XRAY", ignoreCase = true) ||
                                    node.protocol.equals("RAW_SINGBOX", ignoreCase = true)
                                if (isRawNode && !state.applyRoutingToRawJson) {
                                    Text(
                                        text = "Готовый JSON-профиль: правила маршрутизации Vela не применяются",
                                        color = VelaAmber,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            ServerLatencyDot(node.latencyMs)
                            Box {
                                IconButton(
                                    onClick = { menuOpen = true },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(Icons.Rounded.MoreVert, "Меню сервера", tint = VelaMuted, modifier = Modifier.size(18.dp))
                                }
                                DropdownMenu(
                                    expanded = menuOpen,
                                    onDismissRequest = { menuOpen = false },
                                    containerColor = VelaSurfaceHigh,
                                    shape = RoundedCornerShape(16.dp),
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Показать QR-код", color = VelaText) },
                                        leadingIcon = { Icon(Icons.Rounded.QrCode2, null, tint = VelaEmerald) },
                                        onClick = {
                                            menuOpen = false
                                            qrTargetNode = node
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Поделиться", color = VelaText) },
                                        leadingIcon = { Icon(Icons.Rounded.Share, null, tint = VelaEmerald) },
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
                                        text = { Text("Копировать ссылку", color = VelaText) },
                                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, null, tint = VelaMuted) },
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
                                                color = VelaText,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                if (isFav) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                                null,
                                                tint = if (isFav) VelaAmber else VelaMuted,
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
                    }
                }
            }
        }
    }

    deleteSubTarget?.let { sub ->
        AlertDialog(
            onDismissRequest = { deleteSubTarget = null },
            containerColor = VelaSurface,
            title = { Text("Удалить подписку?", color = VelaText) },
            text = {
                Text(
                    text = "Все серверы из подписки «${sub.title.ifBlank { "Подписка" }}» будут удалены.",
                    color = VelaMuted,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteSubTarget = null
                        onDeleteSubscription(sub)
                    },
                ) {
                    Text("Удалить", color = VelaRed, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteSubTarget = null }) {
                    Text("Отмена", color = VelaMuted)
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
        )
    }
}

@Composable
private fun ServerLatencyDot(latencyMs: Int?) {
    if (latencyMs == null || latencyMs <= 0) {
        Text(
            text = ServerDisplayFormatter.formatLatency(latencyMs),
            color = VelaMuted,
            fontSize = 12.sp,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = VELA_TNUM),
            modifier = Modifier.padding(end = 2.dp),
        )
        return
    }
    val dotColor = when {
        latencyMs < 150 -> VelaEmerald
        latencyMs < 320 -> VelaAmber
        else -> VelaRed
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = ServerDisplayFormatter.formatLatency(latencyMs),
            color = dotColor,
            fontSize = 12.sp,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = VELA_TNUM),
        )
    }
}

private fun serverTechLine(node: ServerNodeEntity, strategy: CoreStrategy): String {
    val proto = runCatching { ProxyProtocol.valueOf(node.protocol) }.getOrNull()
        ?: if (node.rawFormat == "XRAY") ProxyProtocol.RAW_XRAY else ProxyProtocol.RAW_SINGBOX
    val sel = CoreSelector.selectCore(proto, strategy, node.rawFormat)
    val short = when (node.protocol.uppercase()) {
        "HYSTERIA2" -> "HY2"
        "SHADOWSOCKS" -> "SS"
        else -> node.protocol.uppercase()
    }
    return "$short · ${sel.core.label}"
}

@Composable
private fun ServersManualAddDialog(
    onDismiss: () -> Unit,
    onAdd: (String, String?) -> Unit,
    onImportFile: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf("") }
    val colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = VelaEmerald,
        unfocusedBorderColor = VelaBorder,
        focusedTextColor = VelaText,
        unfocusedTextColor = VelaText,
        focusedContainerColor = VelaSurfaceHigh,
        unfocusedContainerColor = VelaSurfaceHigh,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VelaSurface,
        title = { Text("Добавить сервер или подписку", color = VelaText) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("https://..., myvpn://, vless://, hy2://...", color = VelaMuted) },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(14.dp),
                    colors = colors,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (input.contains("crypt", ignoreCase = true)) {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        placeholder = { Text("Ключ расшифровки", color = VelaMuted) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = colors,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = VelaSurfaceHigh,
                    border = BorderStroke(1.dp, VelaBorder),
                    onClick = onImportFile,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.FileUpload, null, tint = VelaEmerald, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Импорт файла JSON / подписки", color = VelaText, fontSize = 13.sp)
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
            ) { Text("Добавить", color = VelaEmerald, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена", color = VelaMuted) }
        },
    )
}
