package com.velavpn.client.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SupportAgent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.velavpn.client.core.update.AvailableUpdate
import com.velavpn.client.core.vpn.AlwaysOnVpnPolicy
import com.velavpn.client.core.vpn.RealIpInfo
import com.velavpn.client.core.vpn.ServerNodeListFilter
import com.velavpn.client.core.vpn.VelaVpnService
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.data.db.ProxyChainEntity
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.db.SubscriptionEntity
import com.velavpn.client.data.db.SubscriptionWithNodes
import com.velavpn.client.ui.MainUiState
import com.velavpn.client.ui.SpeedSample
import com.velavpn.client.ui.components.BadgeInfo
import com.velavpn.client.ui.components.NodeQrBottomSheet
import com.velavpn.client.ui.components.ServerBadgeFormatter
import com.velavpn.client.ui.components.VELA_TNUM
import com.velavpn.client.ui.components.VelaCircleIconButton
import com.velavpn.client.ui.components.VelaGroupedCard
import com.velavpn.client.ui.components.VelaGroupedDivider
import com.velavpn.client.ui.components.VelaOledBackground
import com.velavpn.client.ui.components.VelaSecondaryPillButton
import com.velavpn.client.ui.components.VelaServerFlagBadge
import com.velavpn.client.ui.components.bounceClick
import com.velavpn.client.ui.theme.VelaColors
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.ceil

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: MainUiState,
    speedHistory: List<SpeedSample> = emptyList(),
    onToggleConnect: () -> Unit,
    onPauseVpn: () -> Unit,
    onStopVpn: () -> Unit,
    onSelectNode: (Long) -> Unit,
    onSelectAutoMode: () -> Unit,
    onSelectChain: (Long) -> Unit,
    onCopyNodeUri: (String) -> Unit,
    onRefreshSubscription: (Long) -> Unit,
    onDeleteSubscription: (SubscriptionEntity) -> Unit,
    onPingAll: () -> Unit,
    onPasteFromClipboard: () -> Unit,
    onOpenQrScanner: () -> Unit,
    onAddManualUrl: (String, String?) -> Unit,
    onImportFile: () -> Unit,
    onImportWgConf: () -> Unit = {},
    onDismissStatusMessage: () -> Unit,
    onCheckRealIp: () -> Unit,
    onDismissIpInfo: () -> Unit,
    onOpenLiveConnections: () -> Unit,
    onOpenRoutingScreen: () -> Unit,
    onOpenServersTab: () -> Unit,
    onDownloadUpdate: (AvailableUpdate) -> Unit = {},
    onDismissUpdateBanner: () -> Unit = {},
) {
    val haptics = LocalHapticFeedback.current
    var providerExpanded by rememberSaveable { mutableStateOf(false) }
    var showGlobeSheet by rememberSaveable { mutableStateOf(false) }
    var showManualDialog by rememberSaveable { mutableStateOf(false) }
    var nodeQrTarget by remember { mutableStateOf<ServerNodeEntity?>(null) }
    var deleteSubTarget by remember { mutableStateOf<SubscriptionEntity?>(null) }

    val allNodes = remember(state.subscriptions) { state.subscriptions.flatMap { it.nodes } }
    val activeSubGroup: SubscriptionWithNodes? = remember(state.subscriptions, state.selectedNodeId) {
        state.subscriptions.firstOrNull { sub ->
            sub.nodes.any { it.id == state.selectedNodeId }
        } ?: state.subscriptions.firstOrNull()
    }

    VelaOledBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            VelaHomeTopBar(
                onOpenGlobe = {
                    showGlobeSheet = true
                    onCheckRealIp()
                },
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                StatusBanner(
                    message = state.statusMessage,
                    onDismiss = onDismissStatusMessage,
                )

                state.availableUpdate?.let { update ->
                    UpdateAvailableBanner(
                        version = update.version,
                        onUpdate = { onDownloadUpdate(update) },
                        onDismiss = onDismissUpdateBanner,
                    )
                }

                Spacer(Modifier.height(10.dp))

                HeroPowerSection(
                    state = state,
                    speedHistory = speedHistory,
                    onToggleConnect = onToggleConnect,
                    onStopVpn = onStopVpn,
                )

                Spacer(Modifier.height(22.dp))

                // Selected server grouped card
                SelectedServerCard(
                    state = state,
                    allNodes = allNodes,
                    activeSubTitle = activeSubGroup?.subscription?.title,
                    onClick = onOpenServersTab,
                    onPause = onPauseVpn,
                    onResumeOrStop = onToggleConnect,
                )

                if (state.isAlwaysOn || state.isLockdownEnabled) {
                    val context = LocalContext.current
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (state.isAlwaysOn) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = VelaColors.AccentEmeraldContainer,
                                border = BorderStroke(1.dp, VelaColors.AccentEmerald.copy(alpha = 0.45f)),
                                modifier = Modifier.bounceClick { AlwaysOnVpnPolicy.openSystemVpnSettings(context) },
                            ) {
                                Text(
                                    text = "Always-On активен",
                                    color = VelaColors.AccentEmerald,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                )
                            }
                        }
                        if (state.isLockdownEnabled) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = VelaColors.DangerCoral.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, VelaColors.DangerCoral.copy(alpha = 0.4f)),
                                modifier = Modifier.bounceClick { AlwaysOnVpnPolicy.openSystemVpnSettings(context) },
                            ) {
                                Text(
                                    text = "Lockdown активен",
                                    color = VelaColors.DangerCoral,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Active subscription card
                SubscriptionCard(
                    state = state,
                    activeGroup = activeSubGroup,
                    allNodes = allNodes,
                    expanded = providerExpanded,
                    onToggleExpanded = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        providerExpanded = !providerExpanded
                    },
                    onRefresh = {
                        activeSubGroup?.subscription?.id?.let(onRefreshSubscription)
                    },
                    onPingAll = onPingAll,
                    onOpenServersTab = onOpenServersTab,
                    onOpenManualDialog = { showManualDialog = true },
                    onOpenNodeQr = { nodeQrTarget = state.selectedNode },
                    onDeleteSubscription = { deleteSubTarget = it },
                    onSelectNode = onSelectNode,
                    onSelectAutoMode = onSelectAutoMode,
                    onSelectChain = onSelectChain,
                )

                AnimatedVisibility(
                    visible = !providerExpanded,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    Column {
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            VelaSecondaryPillButton(
                                text = "Добавить",
                                onClick = { showManualDialog = true },
                                modifier = Modifier.weight(1f),
                                height = 48.dp,
                                horizontalPadding = 8.dp,
                                fontSizeSp = 13.5f,
                            )
                            VelaSecondaryPillButton(
                                text = "Вставить",
                                onClick = onPasteFromClipboard,
                                modifier = Modifier.weight(1f),
                                height = 48.dp,
                                horizontalPadding = 8.dp,
                                fontSizeSp = 13.5f,
                            )
                            VelaSecondaryPillButton(
                                text = "QR-код",
                                onClick = onOpenQrScanner,
                                modifier = Modifier.weight(1f),
                                height = 48.dp,
                                horizontalPadding = 8.dp,
                                fontSizeSp = 13.5f,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(110.dp))
                Spacer(Modifier.navigationBarsPadding())
            }
        }
    }

    if (showGlobeSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = {
                showGlobeSheet = false
                onDismissIpInfo()
            },
            sheetState = sheetState,
            containerColor = VelaColors.SurfaceCard,
            contentColor = VelaColors.TextPrimary,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(vertical = 10.dp)
                        .width(40.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(50))
                        .background(VelaColors.BorderSubtle),
                )
            },
        ) {
            QuickGlobeSheetContent(
                info = state.realIpInfo,
                loading = state.isCheckingIp,
                error = state.realIpError,
                onRefreshIp = onCheckRealIp,
                onOpenLiveConnections = {
                    showGlobeSheet = false
                    onOpenLiveConnections()
                },
                onOpenRouting = {
                    showGlobeSheet = false
                    onOpenRoutingScreen()
                },
            )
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

    nodeQrTarget?.let { node ->
        NodeQrBottomSheet(
            node = node,
            onDismiss = { nodeQrTarget = null },
            onCopyUri = onCopyNodeUri,
        )
    }

    if (showManualDialog) {
        ManualAddDialog(
            onAddManualUrl = { url, key ->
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
            onDismiss = { showManualDialog = false },
        )
    }
}

@Composable
private fun VelaHomeTopBar(onOpenGlobe: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "VELA",
            color = VelaColors.AccentEmerald,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
        )

        VelaCircleIconButton(
            icon = Icons.Rounded.Public,
            contentDescription = "Проверка IP и маршрутизация",
            onClick = onOpenGlobe,
            size = 42.dp,
            iconSize = 20.dp,
        )
    }
}

@Composable
private fun rememberPowerPulseValue(active: Boolean): Float {
    if (!active) return 0f
    val pulse = rememberInfiniteTransition(label = "powerPulse")
    val pulseVal by pulse.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "powerPulseVal",
    )
    return pulseVal
}

@Composable
private fun HeroPowerSection(
    state: MainUiState,
    speedHistory: List<SpeedSample>,
    onToggleConnect: () -> Unit,
    onStopVpn: () -> Unit,
) {
    val status = state.vpnStatus
    val isConnecting = status == VpnStatus.CONNECTING || status == VpnStatus.DISCONNECTING
    val pulseVal = rememberPowerPulseValue(isConnecting)

    val haloTarget = when (status) {
        VpnStatus.CONNECTED -> VelaColors.AccentEmeraldContainer.copy(alpha = 0.65f)
        VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> VelaColors.AccentEmeraldContainer.copy(alpha = 0.35f + 0.35f * pulseVal)
        VpnStatus.PAUSED -> VelaColors.WarningAmber.copy(alpha = 0.14f)
        VpnStatus.RECONNECTING_BLOCKED, VpnStatus.ERROR -> VelaColors.DangerCoral.copy(alpha = 0.18f)
        VpnStatus.DISCONNECTED -> VelaColors.PowerHaloDisconnected
    }
    val ringTarget = when (status) {
        VpnStatus.CONNECTED -> VelaColors.AccentEmeraldRing
        VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> VelaColors.WarningAmber.copy(alpha = 0.7f)
        VpnStatus.PAUSED -> VelaColors.WarningAmber.copy(alpha = 0.55f)
        VpnStatus.RECONNECTING_BLOCKED, VpnStatus.ERROR -> VelaColors.DangerCoral.copy(alpha = 0.75f)
        VpnStatus.DISCONNECTED -> VelaColors.PowerRingDisconnected
    }
    val iconTarget = when (status) {
        VpnStatus.CONNECTED, VpnStatus.DISCONNECTED -> VelaColors.AccentEmerald
        VpnStatus.CONNECTING, VpnStatus.DISCONNECTING, VpnStatus.PAUSED -> VelaColors.WarningAmber
        VpnStatus.RECONNECTING_BLOCKED, VpnStatus.ERROR -> VelaColors.DangerCoral
    }

    val haloColor by animateColorAsState(haloTarget, tween(300), label = "haloColor")
    val ringColor by animateColorAsState(ringTarget, tween(300), label = "ringColor")
    val iconColor by animateColorAsState(iconTarget, tween(300), label = "iconColor")

    val connectedSinceMs by VpnRuntimeState.connectedSinceMs.collectAsStateWithLifecycle()
    val rxBytesPerSec by VpnRuntimeState.rxBytesPerSec.collectAsStateWithLifecycle()
    val txBytesPerSec by VpnRuntimeState.txBytesPerSec.collectAsStateWithLifecycle()
    val totalRxBytes by VpnRuntimeState.totalRxBytes.collectAsStateWithLifecycle()
    val totalTxBytes by VpnRuntimeState.totalTxBytes.collectAsStateWithLifecycle()

    var elapsedSec by remember { mutableLongStateOf(0L) }
    LaunchedEffect(status, connectedSinceMs) {
        val started = connectedSinceMs
        if (status == VpnStatus.CONNECTED && started != null) {
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - started) / 1000L).coerceAtLeast(0L)
                delay(1_000L)
            }
        } else if (status != VpnStatus.PAUSED) {
            elapsedSec = 0L
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Power button (~196.dp outer halo)
        Box(
            modifier = Modifier
                .size(196.dp)
                .graphicsLayer {
                    if (isConnecting) {
                        val s = 0.96f + 0.05f * pulseVal
                        scaleX = s
                        scaleY = s
                    }
                }
                .clip(CircleShape)
                .background(haloColor)
                .bounceClick(pressedScale = 0.94f, onClick = onToggleConnect),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(152.dp)
                    .clip(CircleShape)
                    .background(VelaColors.SurfaceCard)
                    .border(width = 9.dp, color = ringColor, shape = CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PowerSettingsNew,
                    contentDescription = when (status) {
                        VpnStatus.PAUSED -> "Возобновить VPN"
                        VpnStatus.CONNECTED, VpnStatus.CONNECTING, VpnStatus.RECONNECTING_BLOCKED -> "Отключить VPN"
                        else -> "Подключить VPN"
                    },
                    tint = iconColor,
                    modifier = Modifier.size(44.dp),
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        val statusLabel = when (status) {
            VpnStatus.DISCONNECTED -> "Отключено"
            VpnStatus.CONNECTING -> "Подключение…"
            VpnStatus.CONNECTED -> "Подключено"
            VpnStatus.PAUSED -> "Пауза"
            VpnStatus.DISCONNECTING -> "Отключение…"
            VpnStatus.RECONNECTING_BLOCKED -> "Kill Switch активен"
            VpnStatus.ERROR -> "Ошибка"
        }
        val statusColor = when (status) {
            VpnStatus.CONNECTED -> VelaColors.AccentEmerald
            VpnStatus.PAUSED, VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> VelaColors.WarningAmber
            VpnStatus.RECONNECTING_BLOCKED, VpnStatus.ERROR -> VelaColors.DangerCoral
            VpnStatus.DISCONNECTED -> VelaColors.TextSecondary
        }

        Text(
            text = statusLabel,
            color = statusColor,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )

        Spacer(Modifier.height(4.dp))

        Text(
            text = formatDuration(elapsedSec),
            color = VelaColors.TextPrimary,
            fontSize = 44.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp,
            style = TextStyle(fontFeatureSettings = VELA_TNUM),
        )

        Spacer(Modifier.height(4.dp))

        Text(
            text = if (status == VpnStatus.CONNECTED) {
                "↓ ${formatRateRu(rxBytesPerSec)}  ↑ ${formatRateRu(txBytesPerSec)}  за сессию ${formatTrafficBytes(totalRxBytes + totalTxBytes)}"
            } else {
                "↓ 0 КБ/с  ↑ 0 КБ/с  за сессию 0 МБ"
            },
            color = VelaColors.TextSecondary,
            fontSize = 13.sp,
            style = TextStyle(fontFeatureSettings = VELA_TNUM),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(Modifier.height(16.dp))

        MinimalSpeedSparkline(
            samples = speedHistory,
            active = status == VpnStatus.CONNECTED,
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
        )

        val errText = state.lastError.orEmpty().trim()
        AnimatedVisibility(
            visible = (status == VpnStatus.ERROR || status == VpnStatus.RECONNECTING_BLOCKED) && errText.isNotEmpty(),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                shape = RoundedCornerShape(16.dp),
                color = VelaColors.DangerCoral.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, VelaColors.DangerCoral.copy(alpha = 0.35f)),
            ) {
                Text(
                    text = errText,
                    color = VelaColors.DangerCoral,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        if (status == VpnStatus.PAUSED) {
            Spacer(Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                VelaSecondaryPillButton(
                    text = "Возобновить",
                    contentColor = VelaColors.AccentEmerald,
                    borderColor = VelaColors.AccentEmerald.copy(alpha = 0.55f),
                    onClick = onToggleConnect,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("vpn_resume_btn"),
                    height = 44.dp,
                )
                VelaSecondaryPillButton(
                    text = "Отключить",
                    contentColor = VelaColors.DangerCoral,
                    onClick = onStopVpn,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("vpn_stop_paused_btn"),
                    height = 44.dp,
                )
            }
        }
    }
}

/**
 * Pure minimalist full-width emerald sparkline: no grid, no axes, no outer box.
 */
@Composable
private fun MinimalSpeedSparkline(
    samples: List<SpeedSample>,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val path = remember { Path() }
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val strokeWidth = 2.dp.toPx()
        val lineColor = if (active) VelaColors.AccentEmerald else VelaColors.BorderSubtle

        if (!active || samples.size < 2) {
            val midY = h * 0.65f
            drawLine(
                color = if (active) VelaColors.AccentEmerald.copy(alpha = 0.55f) else lineColor,
                start = androidx.compose.ui.geometry.Offset(0f, midY),
                end = androidx.compose.ui.geometry.Offset(w, midY),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
            )
            return@Canvas
        }

        val maxVal = samples.maxOfOrNull { it.downBytesPerSec + it.upBytesPerSec }
            ?.coerceAtLeast(1024L)
            ?.toFloat()
            ?: 1024f
        val stepX = w / (samples.size - 1).coerceAtLeast(1)
        val verticalPad = 4.dp.toPx()
        val drawableH = (h - verticalPad * 2f).coerceAtLeast(1f)

        path.reset()
        var prevX = 0f
        var prevY = h - verticalPad - ((samples[0].downBytesPerSec + samples[0].upBytesPerSec).toFloat() / maxVal).coerceIn(0f, 1f) * drawableH
        path.moveTo(prevX, prevY)

        for (i in 1 until samples.size) {
            val x = i * stepX
            val total = (samples[i].downBytesPerSec + samples[i].upBytesPerSec).toFloat()
            val y = h - verticalPad - (total / maxVal).coerceIn(0f, 1f) * drawableH
            val cx = (prevX + x) * 0.5f
            path.cubicTo(cx, prevY, cx, y, x, y)
            prevX = x
            prevY = y
        }

        drawPath(
            path = path,
            color = VelaColors.AccentEmerald,
            style = Stroke(
                width = strokeWidth,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

@Composable
private fun SelectedServerCard(
    state: MainUiState,
    allNodes: List<ServerNodeEntity>,
    activeSubTitle: String?,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResumeOrStop: () -> Unit,
) {
    val selected = state.selectedNode
    val chain = state.activeChain
    val exitNode = chain?.let { c -> allNodes.firstOrNull { it.id == c.exitNodeId } }
    val selectedBadge = remember(selected?.name, selected?.countryCode, selected?.flagEmoji) {
        selected?.let { ServerBadgeFormatter.resolve(it.name, it.countryCode, it.flagEmoji) }
    }
    val exitBadge = remember(exitNode?.name, exitNode?.countryCode, exitNode?.flagEmoji) {
        exitNode?.let { ServerBadgeFormatter.resolve(it.name, it.countryCode, it.flagEmoji) }
    }
    val displayBadge = when {
        state.autoSelectModeEnabled && chain == null -> selectedBadge ?: BadgeInfo(null, null, "AU", "Автовыбор")
        chain != null -> exitBadge ?: BadgeInfo(null, null, "CH", chain.name)
        selectedBadge != null -> selectedBadge
        else -> BadgeInfo(null, null, "XX", "Сервер не выбран")
    }
    val serverTitle = resolveCleanTargetTitle(state, allNodes, activeSubTitle)
    val subtitle = if (state.showTechnicalDetails && selected != null) {
        "Выбранный сервер · ${selected.protocol.uppercase()}"
    } else {
        "Выбранный сервер"
    }

    VelaGroupedCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VelaServerFlagBadge(
                badge = displayBadge,
                size = 40.dp,
                cornerRadius = 12.dp,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = serverTitle,
                    color = VelaColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    color = VelaColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(10.dp))
            when (state.vpnStatus) {
                VpnStatus.CONNECTED -> {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = VelaColors.SurfaceCard,
                        border = BorderStroke(1.dp, VelaColors.BorderSubtle),
                        modifier = Modifier.bounceClick(onClick = onPause),
                    ) {
                        Text(
                            text = "Пауза",
                            color = VelaColors.WarningAmber,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                VpnStatus.RECONNECTING_BLOCKED -> {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = VelaColors.SurfaceCard,
                        border = BorderStroke(1.dp, VelaColors.BorderSubtle),
                        modifier = Modifier.bounceClick(onClick = onResumeOrStop),
                    ) {
                        Text(
                            text = "Отключить",
                            color = VelaColors.DangerCoral,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
                else -> {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = VelaColors.AccentEmerald,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SubscriptionCard(
    state: MainUiState,
    activeGroup: SubscriptionWithNodes?,
    allNodes: List<ServerNodeEntity>,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onRefresh: () -> Unit,
    onPingAll: () -> Unit,
    onOpenServersTab: () -> Unit,
    onOpenManualDialog: () -> Unit,
    onOpenNodeQr: () -> Unit,
    onDeleteSubscription: (SubscriptionEntity) -> Unit,
    onSelectNode: (Long) -> Unit,
    onSelectAutoMode: () -> Unit,
    onSelectChain: (Long) -> Unit,
) {
    val context = LocalContext.current
    val sub = activeGroup?.subscription
    var menuExpanded by remember { mutableStateOf(false) }

    VelaGroupedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("provider_card_header")
                .clickable { onToggleExpanded() }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sub?.title?.ifBlank { "Подписка" } ?: "Нет подписок",
                    color = VelaColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                val subtitle = if (sub != null) {
                    val used = (sub.uploadBytes + sub.downloadBytes).coerceAtLeast(0L)
                    val total = sub.totalBytes
                    val traffic = if (total > 0L) {
                        "${formatBytesCompact(used)} / ${formatBytesCompact(total)}"
                    } else {
                        "${activeGroup.nodes.size} серверов"
                    }
                    "${formatRemainingDays(sub.expireEpochSec)}, $traffic"
                } else {
                    "Добавьте подписку, ссылку или QR-код"
                }
                Text(
                    text = subtitle,
                    color = VelaColors.TextSecondary,
                    fontSize = 12.sp,
                    style = TextStyle(fontFeatureSettings = VELA_TNUM),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(10.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VelaCircleIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "Обновить подписку",
                    loading = sub != null && state.isRefreshingSubId == sub.id,
                    enabled = sub != null && !sub.isManualGroup,
                    size = 40.dp,
                    iconSize = 18.dp,
                    onClick = onRefresh,
                )
                Box {
                    VelaCircleIconButton(
                        icon = Icons.Rounded.Speed,
                        contentDescription = "Пинг всех серверов",
                        loading = state.isPinging,
                        enabled = allNodes.isNotEmpty(),
                        size = 40.dp,
                        iconSize = 18.dp,
                        onClick = onPingAll,
                    )
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = VelaColors.SurfaceElevated,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        DropdownMenuItem(
                            text = { Text("Все серверы и цепочки", color = VelaColors.TextPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.Dns, null, tint = VelaColors.AccentEmerald) },
                            onClick = {
                                menuExpanded = false
                                onOpenServersTab()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Добавить вручную / .conf", color = VelaColors.TextPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.Add, null, tint = VelaColors.AccentEmerald) },
                            onClick = {
                                menuExpanded = false
                                onOpenManualDialog()
                            },
                        )
                        if (state.selectedNode != null) {
                            DropdownMenuItem(
                                text = { Text("QR активного сервера", color = VelaColors.TextPrimary) },
                                leadingIcon = { Icon(Icons.Rounded.QrCode2, null, tint = VelaColors.AccentEmerald) },
                                onClick = {
                                    menuExpanded = false
                                    onOpenNodeQr()
                                },
                            )
                        }
                        if (sub != null) {
                            DropdownMenuItem(
                                text = { Text("Удалить подписку", color = VelaColors.DangerCoral) },
                                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = VelaColors.DangerCoral) },
                                onClick = {
                                    menuExpanded = false
                                    onDeleteSubscription(sub)
                                },
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            val sortedNodes = remember(activeGroup, state.serverSortMode, state.hideUnreachableServers) {
                val baseNodes = activeGroup?.nodes ?: emptyList()
                ServerNodeListFilter.filterAndSort(baseNodes, state.serverSortMode, state.hideUnreachableServers)
            }
            val isAutoActive = state.autoSelectModeEnabled && state.activeChainId == null
            Column(modifier = Modifier.fillMaxWidth()) {
                VelaGroupedDivider()
                if (sub != null) {
                    val announceText = sub.announce?.trim().orEmpty()
                    val hasSupport = !sub.supportUrl.isNullOrBlank()
                    val hasWeb = !sub.webPageUrl.isNullOrBlank()
                    if (announceText.isNotEmpty() || hasSupport || hasWeb) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (announceText.isNotEmpty()) {
                                Text(
                                    text = announceText,
                                    color = VelaColors.TextSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                )
                            }
                            if (hasSupport || hasWeb) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (hasSupport) {
                                        ProviderPillLink(
                                            label = "Поддержка",
                                            icon = Icons.Rounded.SupportAgent,
                                            onClick = {
                                                runCatching {
                                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sub.supportUrl)))
                                                }
                                            },
                                        )
                                    }
                                    if (hasWeb) {
                                        ProviderPillLink(
                                            label = "Сайт",
                                            icon = Icons.Rounded.OpenInBrowser,
                                            onClick = {
                                                runCatching {
                                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sub.webPageUrl)))
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        VelaGroupedDivider()
                    }
                }

                val nodesById = remember(allNodes) { allNodes.associateBy { it.id } }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    item(key = "inline_auto_select") {
                        InlineServerItemRow(
                            badge = BadgeInfo(null, null, "AU", "Авто"),
                            title = "Авто | Лучший сервер",
                            subtitle = if (isAutoActive) "Выбран" else "Лучший пинг",
                            subtitleColor = if (isAutoActive) VelaColors.AccentEmerald else VelaColors.TextSecondary,
                            latencyMs = state.selectedNode?.latencyMs,
                            onClick = onSelectAutoMode,
                        )
                        VelaGroupedDivider()
                    }

                    items(state.proxyChains, key = { "chain_${it.id}" }) { chain ->
                        val entry = nodesById[chain.entryNodeId]
                        val exit = nodesById[chain.exitNodeId]
                        val isMissing = entry == null || exit == null
                        val selected = state.activeChainId == chain.id
                        val exitBadge = exit?.let {
                            ServerBadgeFormatter.resolve(it.name, it.countryCode, it.flagEmoji)
                        } ?: BadgeInfo(null, null, "CH", chain.name)
                        val chainTitle = ServerBadgeFormatter.resolve(chain.name, exit?.countryCode).cleanTitle
                        InlineServerItemRow(
                            badge = exitBadge,
                            title = chainTitle,
                            subtitle = when {
                                isMissing -> "Узел недоступен"
                                selected -> "Выбран"
                                state.showTechnicalDetails -> "CHAIN"
                                else -> null
                            },
                            subtitleColor = when {
                                isMissing -> VelaColors.DangerCoral
                                selected -> VelaColors.AccentEmerald
                                else -> VelaColors.TextSecondary
                            },
                            latencyMs = exit?.latencyMs,
                            onClick = { if (!isMissing) onSelectChain(chain.id) },
                        )
                        VelaGroupedDivider()
                    }

                    items(sortedNodes, key = { it.id }) { node ->
                        val isSelected = !state.autoSelectModeEnabled && state.activeChainId == null && node.id == state.selectedNodeId
                        val badge = remember(node.name, node.countryCode, node.flagEmoji) {
                            ServerBadgeFormatter.resolve(node.name, node.countryCode, node.flagEmoji)
                        }
                        InlineServerItemRow(
                            badge = badge,
                            title = badge.cleanTitle,
                            subtitle = when {
                                isSelected && state.showTechnicalDetails -> "Выбран · ${node.protocol.uppercase()}"
                                isSelected -> "Выбран"
                                state.showTechnicalDetails -> node.protocol.uppercase()
                                else -> null
                            },
                            subtitleColor = if (isSelected) VelaColors.AccentEmerald else VelaColors.TextSecondary,
                            latencyMs = node.latencyMs,
                            onClick = { onSelectNode(node.id) },
                        )
                    }
                }

                VelaGroupedDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onOpenServersTab) {
                        Text("Все серверы", color = VelaColors.AccentEmerald, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                    TextButton(onClick = { menuExpanded = true }) {
                        Text("Действия", color = VelaColors.TextSecondary, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineServerItemRow(
    badge: BadgeInfo,
    title: String,
    subtitle: String?,
    subtitleColor: Color,
    latencyMs: Int?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VelaServerFlagBadge(badge = badge, size = 34.dp, cornerRadius = 10.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = VelaColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = subtitleColor,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        val pingColor = when {
            latencyMs == null || latencyMs <= 0 -> VelaColors.TextSecondary
            latencyMs < 450 -> VelaColors.AccentEmerald
            else -> VelaColors.WarningAmber
        }
        Text(
            text = if (latencyMs == null || latencyMs <= 0) "—" else "$latencyMs мс",
            color = pingColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            style = TextStyle(fontFeatureSettings = VELA_TNUM),
        )
    }
}

@Composable
private fun ProviderPillLink(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = VelaColors.SurfaceElevated,
        border = BorderStroke(1.dp, VelaColors.BorderSubtle),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = VelaColors.AccentEmerald,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                color = VelaColors.AccentEmerald,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun QuickGlobeSheetContent(
    info: RealIpInfo?,
    loading: Boolean,
    error: String?,
    onRefreshIp: () -> Unit,
    onOpenLiveConnections: () -> Unit,
    onOpenRouting: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Сеть и маршрутизация",
            color = VelaColors.TextPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
        )

        VelaGroupedCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Внешний IP и ASN", color = VelaColors.TextSecondary, fontSize = 13.sp)
                VelaCircleIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "Обновить IP",
                    loading = loading,
                    size = 36.dp,
                    iconSize = 17.dp,
                    onClick = onRefreshIp,
                )
            }

            Spacer(Modifier.height(10.dp))

            when {
                !error.isNullOrBlank() -> Text(error, color = VelaColors.DangerCoral, fontSize = 13.sp)
                info == null && loading -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = VelaColors.AccentEmerald,
                    )
                    Text("Определяем внешний адрес…", color = VelaColors.TextSecondary, fontSize = 13.sp)
                }
                info != null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        VelaServerFlagBadge(
                            badge = ServerBadgeFormatter.resolve(info.country, info.countryCode, info.flagEmoji),
                            size = 40.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = info.ip,
                                color = VelaColors.AccentEmerald,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                style = TextStyle(fontFeatureSettings = VELA_TNUM),
                            )
                            val loc = buildString {
                                append(info.country.ifBlank { info.countryCode })
                                if (info.city.isNotBlank()) append(" · ${info.city}")
                            }
                            Text("$loc · ${info.providerOrAsn}", color = VelaColors.TextSecondary, fontSize = 12.sp)
                        }
                        Text(
                            text = if (info.viaVpn) "VPN" else "Прямой",
                            color = if (info.viaVpn) VelaColors.AccentEmerald else VelaColors.WarningAmber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                else -> Text("Нажмите обновить для проверки IP", color = VelaColors.TextSecondary, fontSize = 13.sp)
            }
        }

        VelaGroupedCard(modifier = Modifier.fillMaxWidth()) {
            GlobeActionRow(
                icon = Icons.Rounded.Lan,
                title = "Live Connections",
                subtitle = "Активные соединения и быстрый перехват в Direct",
                onClick = onOpenLiveConnections,
            )
            VelaGroupedDivider()
            GlobeActionRow(
                icon = Icons.AutoMirrored.Rounded.AltRoute,
                title = "Маршрутизация и правила",
                subtitle = "Профили, правила и разделение приложений",
                onClick = onOpenRouting,
            )
        }
    }
}

@Composable
private fun GlobeActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(VelaColors.SurfaceElevated),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = VelaColors.AccentEmerald, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = VelaColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = VelaColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = VelaColors.AccentEmerald)
    }
}

@Composable
private fun UpdateAvailableBanner(
    version: String,
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        shape = RoundedCornerShape(18.dp),
        color = VelaColors.AccentEmeraldContainer,
        border = BorderStroke(1.dp, VelaColors.AccentEmerald.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 6.dp, end = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Доступна Vela v$version",
                color = VelaColors.AccentEmerald,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onUpdate) {
                Text("Обновить", color = VelaColors.AccentEmerald, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, "Скрыть", tint = VelaColors.TextSecondary, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun StatusBanner(
    message: String?,
    onDismiss: () -> Unit,
) {
    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
        enter = fadeIn(tween(180)) + expandVertically(),
        exit = fadeOut(tween(160)) + shrinkVertically(),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            shape = RoundedCornerShape(18.dp),
            color = VelaColors.SurfaceCard,
            border = BorderStroke(1.dp, VelaColors.BorderSubtle),
        ) {
            Row(
                modifier = Modifier.padding(start = 14.dp, top = 8.dp, end = 6.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = message.orEmpty(),
                    color = VelaColors.TextPrimary,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, "Закрыть", tint = VelaColors.TextSecondary, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun ManualAddDialog(
    onAddManualUrl: (String, String?) -> Unit,
    onImportFile: () -> Unit,
    onImportWgConf: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    var decryptKey by rememberSaveable { mutableStateOf("") }
    val fieldColors = OutlinedTextFieldDefaults.colors(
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
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (input.contains("crypt", ignoreCase = true)) {
                    OutlinedTextField(
                        value = decryptKey,
                        onValueChange = { decryptKey = it },
                        placeholder = { Text("Ключ расшифровки (опционально)", color = VelaColors.TextSecondary) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = fieldColors,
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
                        Text("Импортировать файл JSON / подписку", color = VelaColors.TextPrimary, fontSize = 13.sp)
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
                    val trimmed = input.trim()
                    if (trimmed.isNotEmpty()) {
                        onAddManualUrl(trimmed, decryptKey.trim().ifBlank { null })
                    }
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

private fun resolveCleanTargetTitle(
    state: MainUiState,
    allNodes: List<ServerNodeEntity>,
    activeSubTitle: String?,
): String {
    if (state.autoSelectModeEnabled && state.activeChainId == null) {
        val current = state.selectedNode
        return if (current != null) {
            "Авто · ${ServerBadgeFormatter.resolve(current.name, current.countryCode, current.flagEmoji).cleanTitle}"
        } else {
            "Автовыбор"
        }
    }
    val chain: ProxyChainEntity? = state.activeChain
    if (chain != null) {
        val entry = allNodes.firstOrNull { it.id == chain.entryNodeId }
        val exit = allNodes.firstOrNull { it.id == chain.exitNodeId }
        val cleanChainName = ServerBadgeFormatter.resolve(chain.name, exit?.countryCode).cleanTitle
        return if (entry == null || exit == null) {
            "$cleanChainName (недоступен)"
        } else {
            cleanChainName
        }
    }
    val selected = state.selectedNode
    if (selected != null) {
        return ServerBadgeFormatter.resolve(selected.name, selected.countryCode, selected.flagEmoji).cleanTitle
    }
    return activeSubTitle?.take(28)?.ifBlank { "Сервер не выбран" } ?: "Сервер не выбран"
}

private fun formatDuration(sec: Long): String {
    val s = sec.coerceAtLeast(0L)
    val h = s / 3600
    val m = (s % 3600) / 60
    val r = s % 60
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, r)
}

private fun formatRateRu(bytesPerSec: Long): String =
    VelaVpnService.formatRate(bytesPerSec)
        .replace("KB/s", "КБ/с")
        .replace("MB/s", "МБ/с")
        .replace("GB/s", "ГБ/с")
        .replace("B/s", "Б/с")

private fun formatTrafficBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f ГБ", safe / (1024.0 * 1024.0 * 1024.0))
        safe >= 1024L * 1024L -> String.format(Locale.US, "%.1f МБ", safe / (1024.0 * 1024.0))
        safe >= 1024L -> String.format(Locale.US, "%.0f КБ", safe / 1024.0)
        else -> "$safe Б"
    }
}

private fun formatBytesCompact(bytes: Long): String {
    if (bytes <= 0L) return "0 МБ"
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 1.0) String.format(Locale.US, "%.1f ГБ", gb)
    else String.format(Locale.US, "%.0f МБ", bytes / (1024.0 * 1024.0))
}

private fun formatRemainingDays(expireEpochSec: Long): String {
    if (expireEpochSec <= 0L) return "Бессрочно"
    val diff = expireEpochSec - (System.currentTimeMillis() / 1000L)
    if (diff <= 0L) return "Истекла"
    val days = ceil(diff / 86400.0).toInt()
    return "Осталось $days дн."
}
