package com.velavpn.client.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SupportAgent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import com.velavpn.client.ui.SpeedSample
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.velavpn.client.BuildConfig
import com.velavpn.client.core.vpn.AlwaysOnVpnPolicy
import com.velavpn.client.core.vpn.VelaVpnService
import com.velavpn.client.core.vpn.RealIpInfo
import com.velavpn.client.core.vpn.ServerNodeListFilter
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.data.db.ProxyChainEntity
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.db.SubscriptionEntity
import com.velavpn.client.data.db.SubscriptionWithNodes
import com.velavpn.client.ui.MainUiState
import com.velavpn.client.ui.components.NodeQrBottomSheet
import com.velavpn.client.ui.components.ServerDisplayFormatter
import com.velavpn.client.ui.components.VELA_TNUM
import com.velavpn.client.ui.components.bounceClick
import com.velavpn.client.ui.theme.VelaActiveBorder
import com.velavpn.client.ui.theme.VelaActiveFill
import com.velavpn.client.ui.theme.VelaAmber
import com.velavpn.client.ui.theme.VelaBg
import com.velavpn.client.ui.theme.VelaBlue
import com.velavpn.client.ui.theme.VelaBorder
import com.velavpn.client.ui.theme.VelaDividerColor
import com.velavpn.client.ui.theme.VelaEmerald
import com.velavpn.client.ui.theme.VelaLabel
import com.velavpn.client.ui.theme.VelaLime
import com.velavpn.client.ui.theme.VelaMuted
import com.velavpn.client.ui.theme.VelaRed
import com.velavpn.client.ui.theme.VelaSurface
import com.velavpn.client.ui.theme.VelaSurfaceHigh
import com.velavpn.client.ui.theme.VelaText
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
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
    onDownloadUpdate: (com.velavpn.client.core.update.AvailableUpdate) -> Unit = {},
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VelaBg)
            .statusBarsPadding(),
    ) {
        VelaHomeTopBar(
            connected = state.vpnStatus == VpnStatus.CONNECTED,
            onOpenGlobe = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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

            HeroZone(
                state = state,
                speedHistory = speedHistory,
                allNodes = allNodes,
                activeSubTitle = activeSubGroup?.subscription?.title,
                onToggleConnect = onToggleConnect,
                onPauseVpn = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onPauseVpn()
                },
                onStopVpn = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onStopVpn()
                },
            )

            Spacer(Modifier.height(22.dp))

            AnimatedVisibility(
                visible = !providerExpanded,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Text(
                    text = "ТЕКУЩИЙ ПРОВАЙДЕР",
                    color = VelaMuted,
                    fontSize = 11.sp,
                    letterSpacing = 1.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, bottom = 8.dp),
                )
            }

            ProviderCard(
                state = state,
                activeGroup = activeSubGroup,
                allNodes = allNodes,
                expanded = providerExpanded,
                onToggleExpanded = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    providerExpanded = !providerExpanded
                },
                onRefresh = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    activeSubGroup?.subscription?.id?.let(onRefreshSubscription)
                },
                onPingAll = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onPingAll()
                },
                onOpenServersTab = onOpenServersTab,
                onOpenManualDialog = { showManualDialog = true },
                onOpenNodeQr = { nodeQrTarget = state.selectedNode },
                onDeleteSubscription = { deleteSubTarget = it },
                onSelectNode = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelectNode(it)
                },
                onSelectAutoMode = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelectAutoMode()
                },
                onSelectChain = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelectChain(it)
                },
            )

            AnimatedVisibility(
                visible = !providerExpanded,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Column {
                    Spacer(Modifier.height(12.dp))
                    QuickImportBar(
                        onAdd = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showManualDialog = true
                        },
                        onPaste = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onPasteFromClipboard()
                        },
                        onQr = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenQrScanner()
                        },
                    )
                }
            }

            Spacer(Modifier.height(120.dp))
            Spacer(Modifier.navigationBarsPadding())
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
            containerColor = VelaSurface,
            contentColor = VelaText,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            QuickGlobeSheetContent(
                info = state.realIpInfo,
                loading = state.isCheckingIp,
                error = state.realIpError,
                connected = state.vpnStatus == VpnStatus.CONNECTED,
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
private fun VelaHomeTopBar(
    connected: Boolean,
    onOpenGlobe: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "VELA",
                color = VelaEmerald,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "v${BuildConfig.VERSION_NAME}",
                color = VelaMuted,
                fontSize = 12.sp,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = VELA_TNUM),
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }

        Box(
            modifier = Modifier
                .size(40.dp)
                .bounceClick(pressedScale = 0.95f, onClick = onOpenGlobe)
                .clip(RoundedCornerShape(12.dp))
                .background(VelaSurfaceHigh)
                .border(1.dp, VelaBorder, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Public,
                contentDescription = "Проверка IP и маршрутизация",
                tint = if (connected) VelaEmerald else VelaText,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun HeroZone(
    state: MainUiState,
    speedHistory: List<SpeedSample>,
    allNodes: List<ServerNodeEntity>,
    activeSubTitle: String?,
    onToggleConnect: () -> Unit,
    onPauseVpn: () -> Unit,
    onStopVpn: () -> Unit,
) {
    val status = state.vpnStatus
    val pausedAmberGrey = Color(0xFFB8A36A)
    val disconnectedRing = Color(0xFF1A2420)

    val ringTarget: Color = when (status) {
        VpnStatus.CONNECTED -> VelaEmerald
        VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> VelaAmber
        VpnStatus.PAUSED -> pausedAmberGrey
        VpnStatus.RECONNECTING_BLOCKED, VpnStatus.ERROR -> VelaRed
        VpnStatus.DISCONNECTED -> disconnectedRing
    }
    val iconTarget: Color = when (status) {
        VpnStatus.CONNECTED -> VelaEmerald
        VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> VelaAmber
        VpnStatus.PAUSED -> pausedAmberGrey
        VpnStatus.RECONNECTING_BLOCKED, VpnStatus.ERROR -> VelaRed
        VpnStatus.DISCONNECTED -> VelaMuted
    }
    val ring by animateColorAsState(ringTarget, tween(340), label = "heroRing")
    val iconTint by animateColorAsState(iconTarget, tween(340), label = "heroIcon")

    val pulsing = status == VpnStatus.CONNECTING || status == VpnStatus.DISCONNECTING
    val pulse = rememberInfiniteTransition(label = "heroPulse")
    val pulseFactorState = pulse.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseFactor",
    )

    val haloAlphaState: State<Float> = animateFloatAsState(
        targetValue = when (status) {
            VpnStatus.CONNECTED -> 0.30f
            VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> 0.16f + 0.28f * pulseFactorState.value
            VpnStatus.PAUSED -> 0.12f
            VpnStatus.RECONNECTING_BLOCKED, VpnStatus.ERROR -> 0.22f
            VpnStatus.DISCONNECTED -> 0.08f
        },
        animationSpec = tween(220),
        label = "haloAlpha",
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(214.dp)) {
            val glowBaseColor = if (status == VpnStatus.DISCONNECTED) VelaEmerald else ring
            Box(
                modifier = Modifier
                    .size(214.dp)
                    .drawWithCache {
                        val centerOffset = Offset(size.width / 2f, size.height / 2f)
                        val brush = Brush.radialGradient(
                            colors = listOf(glowBaseColor, Color.Transparent),
                            radius = size.minDimension * 0.5f,
                            center = centerOffset,
                        )
                        onDrawBehind {
                            drawCircle(brush = brush, alpha = haloAlphaState.value)
                        }
                    }
                    .graphicsLayer {
                        val s = if (pulsing) 0.96f + 0.06f * pulseFactorState.value else 1f
                        scaleX = s
                        scaleY = s
                    },
            )

            // Outer bezel ring (152.dp with ~14.dp bezel drawn in Draw phase)
            val bezelRingAlpha = if (status == VpnStatus.DISCONNECTED) 0.78f else 0.62f
            Box(
                modifier = Modifier
                    .size(152.dp)
                    .bounceClick(pressedScale = 0.95f, onClick = onToggleConnect)
                    .graphicsLayer {
                        if (pulsing) {
                            val s = 0.98f + 0.03f * pulseFactorState.value
                            scaleX = s
                            scaleY = s
                        }
                    }
                    .clip(CircleShape)
                    .background(VelaSurface)
                    .drawWithCache {
                        val ringStroke = Stroke(width = 14.dp.toPx(), cap = StrokeCap.Round)
                        val ringBrush = Brush.linearGradient(
                            colors = listOf(
                                ring.copy(alpha = 0.36f),
                                ring.copy(alpha = bezelRingAlpha),
                                ring.copy(alpha = 0.36f),
                            ),
                        )
                        onDrawBehind {
                            val inset = ringStroke.width / 2f
                            drawCircle(
                                brush = ringBrush,
                                radius = (size.minDimension / 2f) - inset,
                                style = ringStroke,
                            )
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(124.dp)
                        .clip(CircleShape)
                        .background(VelaSurfaceHigh)
                        .border(
                            width = 1.dp,
                            color = if (status == VpnStatus.DISCONNECTED) VelaBorder else ring.copy(alpha = 0.55f),
                            shape = CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PowerSettingsNew,
                        contentDescription = when (status) {
                            VpnStatus.PAUSED -> "Возобновить VPN"
                            VpnStatus.CONNECTED, VpnStatus.CONNECTING, VpnStatus.RECONNECTING_BLOCKED -> "Отключить VPN"
                            else -> "Подключить VPN"
                        },
                        tint = iconTint,
                        modifier = Modifier.size(46.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        val statusLabel = when (status) {
            VpnStatus.DISCONNECTED -> "Нажмите для подключения"
            VpnStatus.CONNECTING -> "Подключение..."
            VpnStatus.CONNECTED -> "Подключено"
            VpnStatus.PAUSED -> "На паузе"
            VpnStatus.DISCONNECTING -> "Отключение..."
            VpnStatus.RECONNECTING_BLOCKED -> "Kill Switch: трафик заблокирован"
            VpnStatus.ERROR -> "Ошибка"
        }
        Text(
            text = statusLabel,
            color = when (status) {
                VpnStatus.CONNECTED -> VelaEmerald
                VpnStatus.PAUSED -> pausedAmberGrey
                VpnStatus.RECONNECTING_BLOCKED, VpnStatus.ERROR -> VelaRed
                else -> VelaText
            },
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )

        HeroLiveMetrics(
            status = status,
            speedHistory = speedHistory,
            monthlyRxBytes = state.monthlyDownlinkBytes,
            monthlyTxBytes = state.monthlyUplinkBytes,
        )

        val errText = state.lastError.orEmpty().trim()
        AnimatedVisibility(visible = (status == VpnStatus.ERROR || status == VpnStatus.RECONNECTING_BLOCKED) && errText.isNotEmpty()) {
            Surface(
                modifier = Modifier.padding(top = 8.dp),
                shape = RoundedCornerShape(12.dp),
                color = VelaRed.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, VelaRed.copy(alpha = 0.35f)),
            ) {
                Text(
                    text = errText,
                    color = VelaRed,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = VelaSurfaceHigh,
                border = BorderStroke(1.dp, VelaBorder),
            ) {
                Text(
                    text = resolveActiveTargetLabel(state, allNodes, activeSubTitle),
                    color = VelaMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }

            if (status == VpnStatus.RECONNECTING_BLOCKED) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = VelaRed.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, VelaRed.copy(alpha = 0.45f)),
                    modifier = Modifier.bounceClick(onClick = onToggleConnect),
                ) {
                    Text(
                        text = "Отключить",
                        color = VelaRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            if (status == VpnStatus.CONNECTED) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = VelaAmber.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, VelaAmber.copy(alpha = 0.35f)),
                    modifier = Modifier.bounceClick(onClick = onPauseVpn),
                ) {
                    Text(
                        text = "Пауза",
                        color = VelaAmber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        if (state.isAlwaysOn || state.isLockdownEnabled) {
            val context = LocalContext.current
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.isAlwaysOn) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = VelaEmerald.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, VelaEmerald.copy(alpha = 0.35f)),
                        modifier = Modifier.bounceClick { AlwaysOnVpnPolicy.openSystemVpnSettings(context) },
                    ) {
                        Text(
                            text = "Системный Always-On",
                            color = VelaEmerald,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                if (state.isLockdownEnabled) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = VelaRed.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, VelaRed.copy(alpha = 0.35f)),
                        modifier = Modifier.bounceClick { AlwaysOnVpnPolicy.openSystemVpnSettings(context) },
                    ) {
                        Text(
                            text = "Lockdown активен",
                            color = VelaRed,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }

        if (status == VpnStatus.PAUSED) {
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = VelaActiveFill,
                    border = BorderStroke(1.dp, VelaActiveBorder),
                    modifier = Modifier
                        .testTag("vpn_resume_btn")
                        .bounceClick(onClick = onToggleConnect),
                ) {
                    Text(
                        text = "Возобновить",
                        color = VelaEmerald,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = VelaRed.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, VelaRed.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .testTag("vpn_stop_paused_btn")
                        .bounceClick(onClick = onStopVpn),
                ) {
                    Text(
                        text = "Отключить",
                        color = VelaRed,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroLiveMetrics(
    status: VpnStatus,
    speedHistory: List<SpeedSample>,
    monthlyRxBytes: Long,
    monthlyTxBytes: Long,
) {
    if (status != VpnStatus.CONNECTED) return

    val connectedSinceMs by VpnRuntimeState.connectedSinceMs.collectAsStateWithLifecycle()
    val rxBytesPerSec by VpnRuntimeState.rxBytesPerSec.collectAsStateWithLifecycle()
    val txBytesPerSec by VpnRuntimeState.txBytesPerSec.collectAsStateWithLifecycle()
    val totalRxBytes by VpnRuntimeState.totalRxBytes.collectAsStateWithLifecycle()
    val totalTxBytes by VpnRuntimeState.totalTxBytes.collectAsStateWithLifecycle()

    var elapsedSec by remember { mutableLongStateOf(0L) }
    LaunchedEffect(status, connectedSinceMs) {
        val started = connectedSinceMs
        if (started != null) {
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - started) / 1000L).coerceAtLeast(0L)
                delay(1_000L)
            }
        } else {
            elapsedSec = 0L
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = formatDuration(elapsedSec),
            color = VelaText,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = VELA_TNUM),
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = "↓ ${VelaVpnService.formatRate(rxBytesPerSec)} · ↑ ${VelaVpnService.formatRate(txBytesPerSec)}",
            color = VelaLime,
            fontSize = 13.sp,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = VELA_TNUM),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Сессия: ${formatTrafficBytes(totalRxBytes + totalTxBytes)} · Месяц: ${formatTrafficBytes(monthlyRxBytes + monthlyTxBytes)}",
            color = VelaMuted,
            fontSize = 11.sp,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = VELA_TNUM),
        )
        if (speedHistory.size >= 2) {
            Spacer(Modifier.height(10.dp))
            LiveSpeedSparkline(
                samples = speedHistory,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
            )
        }
    }
}

@Composable
private fun LiveSpeedSparkline(
    samples: List<SpeedSample>,
    modifier: Modifier = Modifier,
) {
    val peakBps = remember(samples) {
        samples.maxOfOrNull { maxOf(it.downBytesPerSec, it.upBytesPerSec) }?.coerceAtLeast(1024L) ?: 1024L
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(VelaSurface)
            .border(1.dp, VelaBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "↓ Download   ↑ Upload",
                color = VelaMuted,
                fontSize = 10.sp,
            )
            Text(
                text = "Пик: ${VelaVpnService.formatRate(peakBps)}",
                color = VelaEmerald,
                fontSize = 10.sp,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = VELA_TNUM),
            )
        }
        Spacer(Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
        ) {
            val w = size.width
            val h = size.height
            val n = samples.size
            if (n < 2 || w <= 0f || h <= 0f) return@Canvas
            val maxVal = peakBps.toFloat().coerceAtLeast(1f)
            val stepX = w / (n - 1).coerceAtLeast(1)

            fun buildSmoothPath(selector: (SpeedSample) -> Long): Pair<Path, Path> {
                val line = Path()
                val fill = Path()
                var prevX = 0f
                var prevY = h - (selector(samples[0]).toFloat() / maxVal).coerceIn(0f, 1f) * (h - 4f) - 2f
                line.moveTo(prevX, prevY)
                fill.moveTo(prevX, h)
                fill.lineTo(prevX, prevY)
                for (i in 1 until n) {
                    val x = i * stepX
                    val y = h - (selector(samples[i]).toFloat() / maxVal).coerceIn(0f, 1f) * (h - 4f) - 2f
                    val cx = (prevX + x) * 0.5f
                    line.cubicTo(cx, prevY, cx, y, x, y)
                    fill.cubicTo(cx, prevY, cx, y, x, y)
                    prevX = x
                    prevY = y
                }
                fill.lineTo(w, h)
                fill.close()
                return line to fill
            }

            val (downLine, downFill) = buildSmoothPath { it.downBytesPerSec }
            val (upLine, upFill) = buildSmoothPath { it.upBytesPerSec }

            drawPath(
                path = downFill,
                brush = Brush.verticalGradient(listOf(VelaEmerald.copy(alpha = 0.28f), Color.Transparent)),
            )
            drawPath(
                path = upFill,
                brush = Brush.verticalGradient(listOf(VelaBlue.copy(alpha = 0.20f), Color.Transparent)),
            )
            drawPath(path = downLine, color = VelaEmerald, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
            drawPath(path = upLine, color = VelaBlue, style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

private fun formatTrafficBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f ГБ", safe / (1024.0 * 1024.0 * 1024.0))
        safe >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f МБ", safe / (1024.0 * 1024.0))
        safe >= 1024L -> String.format(java.util.Locale.US, "%.0f КБ", safe / 1024.0)
        else -> "$safe Б"
    }
}

@Composable
private fun ProviderCard(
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

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = VelaSurface,
        border = BorderStroke(1.dp, VelaBorder),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .testTag("provider_card_header")
                        .clip(RoundedCornerShape(10.dp))
                        .bounceClick(pressedScale = 0.98f, onClick = onToggleExpanded)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.KeyboardArrowDown else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = VelaMuted,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = sub?.title?.ifBlank { "Подписка" } ?: "Нет подписок",
                        color = VelaText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (sub != null && !sub.isManualGroup) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "${sub.updateIntervalHours}ч",
                            color = VelaLabel,
                            fontSize = 11.sp,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = VELA_TNUM),
                        )
                    }
                }

                Spacer(Modifier.width(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProviderActionCircle(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "Обновить подписку",
                        spinning = sub != null && state.isRefreshingSubId == sub.id,
                        enabled = sub != null && !sub.isManualGroup,
                        onClick = onRefresh,
                    )
                    ProviderActionCircle(
                        icon = Icons.Rounded.Speed,
                        contentDescription = "Пинг всех серверов",
                        spinning = state.isPinging,
                        enabled = allNodes.isNotEmpty(),
                        onClick = onPingAll,
                    )
                    Box {
                        ProviderActionCircle(
                            icon = Icons.Rounded.MoreHoriz,
                            contentDescription = "Меню провайдера",
                            spinning = false,
                            enabled = true,
                            onClick = { menuExpanded = true },
                        )
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            containerColor = VelaSurfaceHigh,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            DropdownMenuItem(
                                text = { Text("Все серверы и цепочки", color = VelaText) },
                                leadingIcon = { Icon(Icons.Rounded.Dns, null, tint = VelaEmerald) },
                                onClick = {
                                    menuExpanded = false
                                    onOpenServersTab()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Добавить вручную / JSON", color = VelaText) },
                                leadingIcon = { Icon(Icons.Rounded.Add, null, tint = VelaEmerald) },
                                onClick = {
                                    menuExpanded = false
                                    onOpenManualDialog()
                                },
                            )
                            if (state.selectedNode != null) {
                                DropdownMenuItem(
                                    text = { Text("QR активного сервера", color = VelaText) },
                                    leadingIcon = { Icon(Icons.Rounded.QrCode2, null, tint = VelaEmerald) },
                                    onClick = {
                                        menuExpanded = false
                                        onOpenNodeQr()
                                    },
                                )
                            }
                            if (sub != null) {
                                DropdownMenuItem(
                                    text = { Text("Удалить подписку", color = VelaRed) },
                                    leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = VelaRed) },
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

            if (sub != null) {
                val usedBytes = (sub.uploadBytes + sub.downloadBytes).coerceAtLeast(0L)
                val totalBytes = sub.totalBytes
                val usedText = formatBytesCompact(usedBytes)
                val trafficText = if (totalBytes > 0L) {
                    "$usedText / ${formatBytesCompact(totalBytes)}"
                } else {
                    "$usedText / ∞"
                }

                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = formatRemainingDays(sub.expireEpochSec),
                        color = VelaMuted,
                        fontSize = 12.sp,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = VELA_TNUM),
                    )
                    Text(
                        text = trafficText,
                        color = VelaText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = VELA_TNUM),
                    )
                }

                Spacer(Modifier.height(8.dp))

                val progress = if (totalBytes > 0L) {
                    (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = VelaEmerald,
                    trackColor = VelaSurfaceHigh,
                )

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val updatedStamp = remember(sub.lastUpdatedMs) {
                        SimpleDateFormat("dd.MM.yy, HH:mm", Locale.getDefault()).format(Date(sub.lastUpdatedMs))
                    }
                    Text(
                        text = "$updatedStamp · ${activeGroup.nodes.size} ≡",
                        color = VelaLabel,
                        fontSize = 11.sp,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = VELA_TNUM),
                    )
                }
            } else {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Добавьте подписку, ссылку или QR-код для начала работы",
                    color = VelaMuted,
                    fontSize = 13.sp,
                )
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
                Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    if (sub != null) {
                        val announceText = sub.announce?.trim().orEmpty()
                        val hasSupport = !sub.supportUrl.isNullOrBlank()
                        val hasWeb = !sub.webPageUrl.isNullOrBlank()
                        if (announceText.isNotEmpty() || hasSupport || hasWeb) {
                            HorizontalDivider(thickness = 1.dp, color = VelaDividerColor)
                            if (announceText.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = announceText,
                                    color = VelaMuted,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                )
                            }
                            if (hasSupport || hasWeb) {
                                Spacer(Modifier.height(10.dp))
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
                            Spacer(Modifier.height(10.dp))
                        }
                    }
                    HorizontalDivider(thickness = 1.dp, color = VelaDividerColor)
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 310.dp),
                        contentPadding = PaddingValues(bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        item(key = "inline_auto_select", contentType = "auto") {
                            InlineServerItemRow(
                                flag = "🚀",
                                title = "Авто | Лучший сервер",
                                microTags = listOf(MicroTag("AUTO", VelaEmerald), MicroTag("AUTO-FAILOVER", VelaLime)),
                                latencyMs = state.selectedNode?.latencyMs,
                                selected = isAutoActive,
                                showTags = true,
                                modifier = Modifier.animateItem(),
                                onClick = onSelectAutoMode,
                            )
                        }

                        items(state.proxyChains, key = { "chain_${it.id}" }, contentType = { "chain" }) { chain ->
                            val entry = allNodes.firstOrNull { it.id == chain.entryNodeId }
                            val exit = allNodes.firstOrNull { it.id == chain.exitNodeId }
                            val isMissing = entry == null || exit == null
                            val title = if (isMissing) {
                                "${chain.name} (Узел недоступен)"
                            } else {
                                chain.name.ifBlank {
                                    "${ServerDisplayFormatter.stripLeadingFlagEmoji(entry?.name.orEmpty())} → ${ServerDisplayFormatter.stripLeadingFlagEmoji(exit?.name.orEmpty())}"
                                }
                            }
                            val flags = if (isMissing) "⚠️" else "${entry?.flagEmoji}→${exit?.flagEmoji}"
                            InlineServerItemRow(
                                flag = flags,
                                title = title,
                                microTags = listOf(MicroTag("CHAIN", VelaAmber)),
                                latencyMs = exit?.latencyMs,
                                selected = state.activeChainId == chain.id,
                                showTags = state.showTechDetails,
                                modifier = Modifier.animateItem(),
                                onClick = { if (!isMissing) onSelectChain(chain.id) },
                            )
                        }

                        items(sortedNodes, key = { it.id }, contentType = { "node" }) { node ->
                            val isSelected = !state.autoSelectModeEnabled && state.activeChainId == null && node.id == state.selectedNodeId
                            InlineServerItemRow(
                                flag = node.flagEmoji,
                                title = ServerDisplayFormatter.stripLeadingFlagEmoji(node.name),
                                microTags = extractNodeMicroTags(node),
                                latencyMs = node.latencyMs,
                                selected = isSelected,
                                showTags = state.showTechDetails,
                                modifier = Modifier.animateItem(),
                                onClick = { onSelectNode(node.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class MicroTag(val label: String, val color: Color)

private fun extractNodeMicroTags(node: ServerNodeEntity): List<MicroTag> {
    val raw = node.outboundSpecJson
    val protoLabel = when (node.protocol.uppercase()) {
        "HYSTERIA2" -> "HY2"
        "SHADOWSOCKS" -> "SS"
        "RAW_XRAY" -> "XRAY"
        "RAW_SINGBOX" -> "SINGBOX"
        else -> node.protocol.uppercase()
    }
    val tags = mutableListOf(MicroTag(protoLabel, VelaEmerald))
    val network = extractJsonStringField(raw, "network")?.uppercase()
    if (!network.isNullOrBlank()) {
        tags += MicroTag(network, VelaBlue)
    } else if (protoLabel == "HY2") {
        tags += MicroTag("QUIC", VelaBlue)
    }
    val hasReality = raw.contains("realityPublicKey", ignoreCase = true) &&
        !extractJsonStringField(raw, "realityPublicKey").isNullOrBlank()
    val hasTls = raw.contains("\"tlsEnabled\":true", ignoreCase = true)
    when {
        hasReality -> tags += MicroTag("REALITY", VelaLime)
        hasTls -> tags += MicroTag("TLS", VelaMuted)
    }
    return tags
}

private fun extractJsonStringField(jsonText: String, key: String): String? {
    val regex = Regex("\"$key\"\\s*:\\s*\"([^\"]+)\"")
    return regex.find(jsonText)?.groupValues?.getOrNull(1)
}

@Composable
private fun InlineServerItemRow(
    flag: String,
    title: String,
    microTags: List<MicroTag>,
    latencyMs: Int?,
    selected: Boolean,
    showTags: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) VelaActiveFill else VelaSurfaceHigh.copy(alpha = 0.55f))
            .border(1.dp, if (selected) VelaActiveBorder else VelaBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = flag.ifBlank { "🌐" }, fontSize = 18.sp)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = VelaText,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showTags && microTags.isNotEmpty()) {
                Spacer(Modifier.height(3.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    microTags.forEach { tag ->
                        Text(
                            text = tag.label,
                            color = tag.color.copy(alpha = 0.9f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        val hasLatency = latencyMs != null && latencyMs > 0
        if (hasLatency) {
            val dotColor = when {
                latencyMs!! < 150 -> VelaEmerald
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
        } else {
            Text(
                text = ServerDisplayFormatter.formatLatency(latencyMs),
                color = VelaMuted,
                fontSize = 12.sp,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = VELA_TNUM),
            )
        }
    }
}

@Composable
private fun ProviderActionCircle(
    icon: ImageVector,
    contentDescription: String,
    spinning: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .bounceClick(enabled = enabled && !spinning, pressedScale = 0.92f, onClick = onClick)
            .clip(CircleShape)
            .background(VelaSurfaceHigh)
            .border(1.dp, VelaBorder, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (spinning) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = VelaEmerald,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) VelaText else VelaMuted.copy(alpha = 0.45f),
                modifier = Modifier.size(17.dp),
            )
        }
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
        color = VelaSurfaceHigh,
        border = BorderStroke(1.dp, VelaBorder),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = VelaEmerald,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                color = VelaEmerald,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun QuickImportBar(
    onAdd: () -> Unit,
    onPaste: () -> Unit,
    onQr: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier
                .weight(1f)
                .height(50.dp)
                .bounceClick(onClick = onAdd),
            shape = RoundedCornerShape(16.dp),
            color = VelaActiveFill,
            border = BorderStroke(1.dp, VelaActiveBorder),
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = VelaEmerald,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Добавить",
                    color = VelaEmerald,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Surface(
            modifier = Modifier
                .weight(1f)
                .height(50.dp)
                .bounceClick(onClick = onPaste),
            shape = RoundedCornerShape(16.dp),
            color = VelaSurfaceHigh,
            border = BorderStroke(1.dp, VelaBorder),
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentPaste,
                    contentDescription = null,
                    tint = VelaText,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Вставить",
                    color = VelaText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        Surface(
            modifier = Modifier
                .size(50.dp)
                .bounceClick(onClick = onQr),
            shape = RoundedCornerShape(16.dp),
            color = VelaSurfaceHigh,
            border = BorderStroke(1.dp, VelaBorder),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.QrCodeScanner,
                    contentDescription = "Сканировать QR",
                    tint = VelaText,
                    modifier = Modifier.size(21.dp),
                )
            }
        }
    }
}

@Composable
private fun QuickGlobeSheetContent(
    info: RealIpInfo?,
    loading: Boolean,
    error: String?,
    connected: Boolean,
    onRefreshIp: () -> Unit,
    onOpenLiveConnections: () -> Unit,
    onOpenRouting: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Сеть и диагностика",
            color = VelaText,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
        )

        // Real IP / ASN Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = VelaSurfaceHigh,
            border = BorderStroke(1.dp, VelaBorder),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Реальный IP и ASN", color = VelaMuted, fontSize = 12.sp)
                    ProviderActionCircle(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "Обновить IP",
                        spinning = loading,
                        enabled = true,
                        onClick = onRefreshIp,
                    )
                }

                when {
                    !error.isNullOrBlank() -> Text(error, color = VelaRed, fontSize = 13.sp)
                    info == null && loading -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = VelaEmerald)
                        Text("Определяем внешний адрес...", color = VelaMuted, fontSize = 13.sp)
                    }
                    info != null -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(info.flagEmoji, fontSize = 28.sp)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = info.ip,
                                    color = VelaEmerald,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = VELA_TNUM),
                                )
                                val loc = buildString {
                                    append(info.country.ifBlank { info.countryCode })
                                    if (info.city.isNotBlank()) append(" · ${info.city}")
                                }
                                Text("$loc · ${info.providerOrAsn}", color = VelaMuted, fontSize = 12.sp)
                            }
                            Text(
                                text = if (info.viaVpn) "VPN" else "Прямой",
                                color = if (info.viaVpn) VelaEmerald else VelaAmber,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    else -> Text("Нажмите кнопку обновления для проверки IP", color = VelaMuted, fontSize = 13.sp)
                }
            }
        }

        GlobeActionRow(
            icon = Icons.Rounded.Lan,
            iconTint = if (connected) VelaEmerald else VelaBlue,
            title = "Live Connections",
            subtitle = "Активные соединения и быстрый перехват в Direct",
            onClick = onOpenLiveConnections,
        )

        GlobeActionRow(
            icon = Icons.AutoMirrored.Rounded.AltRoute,
            iconTint = VelaLime,
            title = "Маршрутизация и правила",
            subtitle = "Профили, пользовательские правила, разделение приложений",
            onClick = onOpenRouting,
        )
    }
}

@Composable
private fun GlobeActionRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = VelaSurfaceHigh,
        border = BorderStroke(1.dp, VelaBorder),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(iconTint.copy(alpha = 0.14f))
                    .border(0.8.dp, iconTint.copy(alpha = 0.25f), RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = iconTint, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = VelaText, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, color = VelaMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = VelaMuted)
        }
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
        shape = RoundedCornerShape(14.dp),
        color = VelaActiveFill,
        border = BorderStroke(1.dp, VelaActiveBorder),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 8.dp, end = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Доступна Vela v$version",
                color = VelaEmerald,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onUpdate) {
                Text("Обновить", color = VelaEmerald, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, "Скрыть", tint = VelaMuted, modifier = Modifier.size(16.dp))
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
            shape = RoundedCornerShape(14.dp),
            color = VelaSurfaceHigh,
            border = BorderStroke(1.dp, VelaBorder),
        ) {
            Row(
                modifier = Modifier.padding(start = 14.dp, top = 8.dp, end = 6.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = message.orEmpty(),
                    color = VelaText,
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
                    Icon(Icons.Rounded.Close, "Закрыть", tint = VelaMuted, modifier = Modifier.size(16.dp))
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
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (input.contains("crypt", ignoreCase = true)) {
                    OutlinedTextField(
                        value = decryptKey,
                        onValueChange = { decryptKey = it },
                        placeholder = { Text("Ключ расшифровки (опционально)", color = VelaMuted) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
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
                        Text("Импортировать файл JSON / подписку", color = VelaText, fontSize = 13.sp)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = VelaSurfaceHigh,
                    border = BorderStroke(1.dp, VelaBorder),
                    onClick = onImportWgConf,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.FileUpload, null, tint = VelaLime, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Импорт .conf (WireGuard)", color = VelaText, fontSize = 13.sp)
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
                Text("Добавить", color = VelaEmerald, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена", color = VelaMuted)
            }
        },
    )
}

private fun resolveActiveTargetLabel(
    state: MainUiState,
    allNodes: List<ServerNodeEntity>,
    activeSubTitle: String?,
): String {
    if (state.autoSelectModeEnabled && state.activeChainId == null) {
        val current = state.selectedNode
        return if (current != null) "🚀 Авто · ${ServerDisplayFormatter.formatNodeWithFlag(current.flagEmoji, current.name)}" else "🚀 Авто | Лучший сервер"
    }
    val chain: ProxyChainEntity? = state.activeChain
    if (chain != null) {
        val entry = allNodes.firstOrNull { it.id == chain.entryNodeId }
        val exit = allNodes.firstOrNull { it.id == chain.exitNodeId }
        if (entry == null || exit == null) return "⚠️ ${chain.name} (Узел недоступен)"
        return if (chain.name.contains("→")) {
            chain.name
        } else {
            "${entry.flagEmoji} → ${exit.flagEmoji} ${ServerDisplayFormatter.stripLeadingFlagEmoji(chain.name)}"
        }
    }
    val selected = state.selectedNode
    if (selected != null) {
        return ServerDisplayFormatter.formatNodeWithFlag(selected.flagEmoji, selected.name)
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

private fun formatBytesCompact(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 1.0) String.format(Locale.US, "%.2f GB", gb)
    else String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))
}

private fun formatRemainingDays(expireEpochSec: Long): String {
    if (expireEpochSec <= 0L) return "Бессрочно"
    val diff = expireEpochSec - (System.currentTimeMillis() / 1000L)
    if (diff <= 0L) return "Истекла"
    val days = ceil(diff / 86400.0).toInt()
    return "Осталось $days дн."
}
