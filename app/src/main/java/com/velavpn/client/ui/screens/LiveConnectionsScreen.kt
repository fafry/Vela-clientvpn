package com.velavpn.client.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.core.connections.ConnectionEvent
import com.velavpn.client.core.connections.DomainUtils
import com.velavpn.client.core.connections.QuickRoutingRuleHelper
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.ui.components.VelaCard
import com.velavpn.client.ui.components.VelaDivider
import com.velavpn.client.ui.components.VELA_TNUM
import com.velavpn.client.ui.theme.VelaAmber
import com.velavpn.client.ui.theme.VelaBg
import com.velavpn.client.ui.theme.VelaBlue
import com.velavpn.client.ui.theme.VelaBorder
import com.velavpn.client.ui.theme.VelaEmerald
import com.velavpn.client.ui.theme.VelaLime
import com.velavpn.client.ui.theme.VelaMuted
import com.velavpn.client.ui.theme.VelaRed
import com.velavpn.client.ui.theme.VelaSurface
import com.velavpn.client.ui.theme.VelaSurfaceHigh
import com.velavpn.client.ui.theme.VelaText
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ConnectionFilter(val label: String) {
    ALL("Все"),
    PROXY("Proxy"),
    DIRECT("Direct"),
    BLOCK("Block"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveConnectionsScreen(
    events: List<ConnectionEvent>,
    isPaused: Boolean,
    groupByDomain: Boolean,
    vpnStatus: VpnStatus,
    onBack: () -> Unit,
    onStartPolling: () -> Unit,
    onStopPolling: () -> Unit,
    onTogglePause: () -> Unit,
    onToggleGroupByDomain: (Boolean) -> Unit,
    onClear: () -> Unit,
    onAddDomainRule: (pattern: String, matchType: RoutingMatchType, action: RoutingAction) -> Unit,
    onReconnectVpn: () -> Unit,
) {
    BackHandler(onBack = onBack)
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ConnectionFilter.ALL) }
    var hideDns by remember { mutableStateOf(true) }
    var selectedEvent by remember { mutableStateOf<ConnectionEvent?>(null) }
    var showReconnectBanner by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    DisposableEffect(vpnStatus) {
        if (vpnStatus == VpnStatus.CONNECTED) {
            onStartPolling()
        }
        onDispose {
            onStopPolling()
        }
    }

    val filtered = remember(events, query, filter, hideDns) {
        val q = query.trim().lowercase()
        events.filter { e ->
            if (hideDns && e.outbound.equals("DNS", ignoreCase = true)) return@filter false
            val matchesFilter = when (filter) {
                ConnectionFilter.ALL -> true
                ConnectionFilter.PROXY -> e.outbound.equals("PROXY", ignoreCase = true)
                ConnectionFilter.DIRECT -> e.outbound.equals("DIRECT", ignoreCase = true)
                ConnectionFilter.BLOCK -> e.outbound.equals("BLOCK", ignoreCase = true)
            }
            if (!matchesFilter) return@filter false
            q.isEmpty() ||
                e.host.lowercase().contains(q) ||
                e.rawTag.lowercase().contains(q)
        }
    }

    val triggerRuleAdded: (String, RoutingMatchType, RoutingAction, String) -> Unit =
        { pattern, _, action, label ->
            val normalized = QuickRoutingRuleHelper.normalizeTarget(pattern)
            if (normalized == null) {
                scope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(
                        message = QuickRoutingRuleHelper.INVALID_TARGET_ERROR,
                        duration = SnackbarDuration.Short,
                    )
                }
            } else {
                onAddDomainRule(normalized.pattern, normalized.matchType, action)
                showReconnectBanner = true
                scope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    if (vpnStatus == VpnStatus.CONNECTED) {
                        val res = snackbarHostState.showSnackbar(
                            message = label,
                            actionLabel = "Применить сейчас",
                            duration = SnackbarDuration.Long,
                        )
                        if (res == SnackbarResult.ActionPerformed) {
                            onReconnectVpn()
                            showReconnectBanner = false
                        }
                    } else {
                        snackbarHostState.showSnackbar(
                            message = label,
                            duration = SnackbarDuration.Short,
                        )
                    }
                }
            }
        }

    Scaffold(
        containerColor = VelaBg,
        topBar = {
            TopAppBar(
                title = { Text("Соединения", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                },
                actions = {
                    IconButton(onClick = onTogglePause) {
                        Icon(
                            imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = if (isPaused) "Продолжить" else "Пауза",
                            tint = if (isPaused) VelaAmber else VelaEmerald,
                        )
                    }
                    TextButton(onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleGroupByDomain(!groupByDomain)
                    }) {
                        Text(
                            if (groupByDomain) "Группы" else "Поток",
                            fontSize = 12.sp,
                            color = VelaEmerald,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    IconButton(onClick = onClear) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Очистить")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = VelaBg,
                    titleContentColor = VelaText,
                    navigationIconContentColor = VelaText,
                    actionIconContentColor = VelaEmerald,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(horizontal = 14.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = VelaMuted) },
                placeholder = { Text("Поиск по домену, IP или тегу", color = VelaMuted) },
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = VelaSurfaceHigh,
                    unfocusedContainerColor = VelaSurfaceHigh,
                    disabledContainerColor = VelaSurfaceHigh,
                    focusedBorderColor = VelaEmerald,
                    unfocusedBorderColor = VelaBorder,
                    focusedTextColor = VelaText,
                    unfocusedTextColor = VelaText,
                    cursorColor = VelaEmerald,
                ),
            )

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ConnectionFilter.entries.forEach { f ->
                    VelaPill(
                        label = f.label,
                        selected = filter == f,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            filter = f
                        },
                    )
                }
                VelaPill(
                    label = "Скрыть DNS",
                    selected = hideDns,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        hideDns = !hideDns
                    },
                )
            }

            Spacer(Modifier.height(10.dp))

            if (showReconnectBanner) {
                VelaCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 16.dp,
                    containerColor = VelaEmerald.copy(alpha = 0.08f),
                    borderColor = VelaEmerald.copy(alpha = 0.35f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Правило маршрутизации добавлено",
                                color = VelaText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "Переподключите VPN, чтобы применить",
                                color = VelaMuted,
                                fontSize = 12.sp,
                            )
                        }
                        TextButton(onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onReconnectVpn()
                            showReconnectBanner = false
                        }) {
                            Text("Переподключить", color = VelaLime, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (events.isEmpty()) {
                            "Нет активных соединений.\nОткройте сайт или приложение при включённом VPN."
                        } else {
                            "Нет совпадений по фильтру."
                        },
                        color = VelaMuted,
                        textAlign = TextAlign.Center,
                        fontSize = 14.sp,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(filtered, key = { it.id }, contentType = { "connection_event" }) { event ->
                        ConnectionEventRow(
                            event = event,
                            modifier = Modifier.animateItem(),
                            onClick = { selectedEvent = event },
                            onQuickDirect = {
                                val root = DomainUtils.extractRootDomain(event.host)
                                val matchType = if (DomainUtils.isIpAddress(event.host)) {
                                    RoutingMatchType.IP_CIDR
                                } else {
                                    RoutingMatchType.DOMAIN_SUFFIX
                                }
                                triggerRuleAdded(root, matchType, RoutingAction.DIRECT, "$root → Direct")
                            },
                        )
                    }
                    item(key = "bottom_spacer", contentType = "spacer") { Spacer(Modifier.height(12.dp)) }
                }
            }
        }

        val current = selectedEvent
        if (current != null) {
            ModalBottomSheet(
                onDismissRequest = { selectedEvent = null },
                sheetState = sheetState,
                containerColor = VelaSurface,
                contentColor = VelaText,
            ) {
                val root = remember(current.host) { DomainUtils.extractRootDomain(current.host) }
                val isIp = remember(current.host) { DomainUtils.isIpAddress(current.host) }
                val hasSubdomain = !isIp && !root.equals(current.host, ignoreCase = true)
                var useRootDomain by remember(current.id) { mutableStateOf(hasSubdomain) }
                val effectiveTarget = if (hasSubdomain && useRootDomain) root else current.host
                val matchType = if (isIp) RoutingMatchType.IP_CIDR else RoutingMatchType.DOMAIN_SUFFIX

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = current.host + if (current.port > 0) ":${current.port}" else "",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = VelaText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (current.outbound.equals("UNKNOWN", ignoreCase = true)) {
                            "${current.network} • Outbound: неизвестен (${current.rawTag}) • ${current.core}"
                        } else {
                            "${current.network} • ${current.outbound} (${current.rawTag}) • ${current.core}"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = VelaMuted,
                    )

                    if (hasSubdomain) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !useRootDomain,
                                onClick = { useRootDomain = false },
                                label = { Text("Точный хост", fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = VelaEmerald.copy(alpha = 0.16f),
                                    selectedLabelColor = VelaEmerald,
                                ),
                            )
                            FilterChip(
                                selected = useRootDomain,
                                onClick = { useRootDomain = true },
                                label = { Text("Домен: $root", fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = VelaEmerald.copy(alpha = 0.16f),
                                    selectedLabelColor = VelaEmerald,
                                ),
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    VelaDivider()
                    Spacer(Modifier.height(6.dp))

                    SheetActionRow("Всегда напрямую (Direct) — $effectiveTarget") {
                        triggerRuleAdded(effectiveTarget, matchType, RoutingAction.DIRECT, "$effectiveTarget → Direct")
                        selectedEvent = null
                    }
                    SheetActionRow("Всегда через VPN (Proxy) — $effectiveTarget") {
                        triggerRuleAdded(effectiveTarget, matchType, RoutingAction.PROXY, "$effectiveTarget → Proxy")
                        selectedEvent = null
                    }
                    SheetActionRow("Заблокировать (Block) — $effectiveTarget") {
                        triggerRuleAdded(effectiveTarget, matchType, RoutingAction.BLOCK, "$effectiveTarget → Block")
                        selectedEvent = null
                    }
                    VelaDivider()
                    SheetActionRow("Скопировать ($effectiveTarget)") {
                        clipboard.setText(AnnotatedString(effectiveTarget))
                        selectedEvent = null
                        scope.launch {
                            snackbarHostState.showSnackbar("Скопировано: $effectiveTarget")
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun VelaPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) VelaEmerald.copy(alpha = 0.16f) else VelaSurfaceHigh,
                RoundedCornerShape(14.dp),
            )
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = VelaEmerald.copy(alpha = 0.2f)),
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(
                color = if (selected) VelaEmerald else VelaMuted,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontFeatureSettings = VELA_TNUM,
            ),
        )
    }
}

@Composable
private fun SheetActionRow(label: String, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = VelaEmerald.copy(alpha = 0.18f)),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            )
            .padding(vertical = 12.dp, horizontal = 6.dp),
    ) {
        Text(
            text = label,
            color = VelaText,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ConnectionEventRow(
    event: ConnectionEvent,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onQuickDirect: () -> Unit,
) {
    val outbound = event.outbound.uppercase()
    val routeColor = when (outbound) {
        "PROXY" -> VelaEmerald
        "DIRECT" -> VelaBlue
        "BLOCK" -> VelaRed
        "DNS" -> VelaAmber
        else -> VelaMuted
    }
    val timeText = remember(event.timestamp) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(event.timestamp))
    }

    VelaCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                Text(
                    text = event.host + if (event.port > 0) ":${event.port}" else "",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        color = VelaText,
                        fontFeatureSettings = VELA_TNUM,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(5.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ConnectionMiniBadge(event.network, VelaMuted)
                    if (event.hitCount > 1) {
                        ConnectionMiniBadge("×${event.hitCount}", VelaAmber)
                    }
                    ConnectionMiniBadge(timeText, VelaMuted)
                }
            }

            Box(
                modifier = Modifier
                    .background(routeColor.copy(alpha = 0.18f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = if (outbound == "UNKNOWN") "НЕИЗВЕСТЕН" else outbound,
                    style = TextStyle(
                        color = routeColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = VELA_TNUM,
                    ),
                )
            }

            if (outbound == "PROXY") {
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onQuickDirect) {
                    Text("→ Direct", fontSize = 12.sp, color = VelaLime, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ConnectionMiniBadge(text: String, color: Color) {
    Text(
        text = text,
        style = TextStyle(
            color = color,
            fontSize = 11.sp,
            fontFeatureSettings = VELA_TNUM,
        ),
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}