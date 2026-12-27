package com.velavpn.client.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.velavpn.client.core.subscription.NodeSharePayload
import com.velavpn.client.core.subscription.QrCodeCodec
import com.velavpn.client.core.subscription.WireGuardConfCodec
import com.velavpn.client.core.subscription.resolveSharePayload
import com.velavpn.client.data.db.ProxyChainEntity
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.ui.theme.VelaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------------------
// 1. Auto-select picker
// ---------------------------------------------------------------------------

@Composable
fun AutoSelectPickerCard(
    selected: Boolean,
    nodeSummary: String?,
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current

    VelaGroupedCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 24.dp,
        borderColor = if (selected) VelaColors.AccentEmerald.copy(alpha = 0.55f) else VelaColors.BorderSubtle,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (selected) VelaColors.AccentEmeraldContainer else VelaColors.SurfaceElevated,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Bolt,
                    contentDescription = null,
                    tint = VelaColors.AccentEmerald,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Автовыбор",
                    color = VelaColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (selected && !nodeSummary.isNullOrBlank()) {
                        "Сервер с лучшим пингом · ${ServerBadgeFormatter.resolve(nodeSummary).cleanTitle}"
                    } else {
                        "Сервер с лучшим пингом"
                    },
                    color = if (selected) VelaColors.AccentEmerald else VelaColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(12.dp))

            VelaSwitch(
                checked = selected,
                onCheckedChange = { onClick() },
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 2. Chain creator dialog
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChainCreatorDialog(
    nodes: List<ServerNodeEntity>,
    onDismiss: () -> Unit,
    onCreateChain: (name: String, entryNodeId: Long, exitNodeId: Long) -> Unit,
) {
    var entryNode by remember(nodes) { mutableStateOf<ServerNodeEntity?>(null) }
    var exitNode by remember(nodes) { mutableStateOf<ServerNodeEntity?>(null) }

    var entryExpanded by remember { mutableStateOf(false) }
    var exitExpanded by remember { mutableStateOf(false) }

    var name by remember { mutableStateOf("") }
    var nameEdited by remember { mutableStateOf(false) }

    LaunchedEffect(entryNode?.id, exitNode?.id) {
        if (!nameEdited) {
            val entry = entryNode
            val exit = exitNode
            name = if (entry != null && exit != null) {
                "${ServerBadgeFormatter.resolve(entry.name, entry.countryCode, entry.flagEmoji).cleanTitle.take(18)} → ${ServerBadgeFormatter.resolve(exit.name, exit.countryCode, exit.flagEmoji).cleanTitle.take(18)}"
            } else {
                ""
            }
        }
    }

    val valid = entryNode != null && exitNode != null

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.padding(horizontal = 20.dp),
        containerColor = VelaColors.SurfaceCard,
        titleContentColor = VelaColors.TextPrimary,
        textContentColor = VelaColors.TextPrimary,
        shape = RoundedCornerShape(24.dp),
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    val e = entryNode
                    val x = exitNode
                    if (e != null && x != null) {
                        val finalName = name.trim().ifEmpty {
                            "${ServerBadgeFormatter.resolve(e.name, e.countryCode, e.flagEmoji).cleanTitle} → ${ServerBadgeFormatter.resolve(x.name, x.countryCode, x.flagEmoji).cleanTitle}"
                        }
                        onCreateChain(finalName, e.id, x.id)
                        onDismiss()
                    }
                },
            ) {
                Text(
                    text = "Создать цепочку",
                    color = if (valid) VelaColors.AccentEmerald else VelaColors.TextSecondary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена", color = VelaColors.TextSecondary)
            }
        },
        title = { Text("Новая цепочка", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                VelaNodePicker(
                    label = "1. Входной сервер (мост)",
                    nodes = nodes,
                    selectedNode = entryNode,
                    expanded = entryExpanded,
                    onExpandedChange = { entryExpanded = it },
                    onNodeSelected = { entryNode = it },
                )

                VelaNodePicker(
                    label = "2. Выходной сервер (локация)",
                    nodes = nodes,
                    selectedNode = exitNode,
                    expanded = exitExpanded,
                    onExpandedChange = { exitExpanded = it },
                    onNodeSelected = { exitNode = it },
                )

                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        nameEdited = true
                        name = it
                    },
                    label = { Text("Название цепочки", color = VelaColors.TextSecondary, fontSize = 12.sp) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = VelaColors.TextPrimary),
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VelaColors.AccentEmerald,
                        unfocusedBorderColor = VelaColors.BorderSubtle,
                        focusedContainerColor = VelaColors.SurfaceElevated,
                        unfocusedContainerColor = VelaColors.SurfaceElevated,
                        cursorColor = VelaColors.AccentEmerald,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (!valid) {
                    Text(
                        text = "Выберите входной и выходной сервер",
                        color = VelaColors.WarningAmber,
                        fontSize = 12.sp,
                    )
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VelaNodePicker(
    label: String,
    nodes: List<ServerNodeEntity>,
    selectedNode: ServerNodeEntity?,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onNodeSelected: (ServerNodeEntity) -> Unit,
) {
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = onExpandedChange,
    ) {
        OutlinedTextField(
            value = selectedNode?.let {
                val b = ServerBadgeFormatter.resolve(it.name, it.countryCode, it.flagEmoji)
                "${b.code} · ${b.cleanTitle}"
            } ?: "",
            onValueChange = {},
            readOnly = true,
            label = { Text(label, color = VelaColors.TextSecondary, fontSize = 12.sp) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = VelaColors.TextPrimary),
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = VelaColors.AccentEmerald,
                unfocusedBorderColor = VelaColors.BorderSubtle,
                focusedContainerColor = VelaColors.SurfaceElevated,
                unfocusedContainerColor = VelaColors.SurfaceElevated,
            ),
            trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
            },
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                .fillMaxWidth(),
        )

        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            containerColor = VelaColors.SurfaceElevated,
        ) {
            if (nodes.isEmpty()) {
                DropdownMenuItem(
                    text = { Text("Нет доступных серверов", color = VelaColors.TextSecondary) },
                    onClick = { onExpandedChange(false) },
                )
            } else {
                nodes.forEach { node ->
                    DropdownMenuItem(
                        text = {
                            val b = ServerBadgeFormatter.resolve(node.name, node.countryCode, node.flagEmoji)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                VelaServerFlagBadge(badge = b, size = 30.dp, cornerRadius = 8.dp)
                                Text(
                                    text = b.cleanTitle,
                                    color = if (node.id == selectedNode?.id) VelaColors.AccentEmerald else VelaColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        onClick = {
                            onNodeSelected(node)
                            onExpandedChange(false)
                        },
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 3. Saved proxy chains
// ---------------------------------------------------------------------------

@Composable
fun ProxyChainsListSection(
    chains: List<ProxyChainEntity>,
    allNodes: List<ServerNodeEntity>,
    activeChainId: Long?,
    onSelectChain: (Long) -> Unit,
    onDeleteChain: (ProxyChainEntity) -> Unit,
    onOpenCreateDialog: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val nodesById = remember(allNodes) { allNodes.associateBy { it.id } }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        VelaPrimaryPillButton(
            text = "Создать цепочку",
            leadingIcon = Icons.Rounded.Add,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onOpenCreateDialog()
            },
        )

        if (chains.isEmpty()) {
            VelaGroupedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 22.dp, horizontal = 16.dp),
            ) {
                Text(
                    text = "Сохранённых цепочек пока нет",
                    color = VelaColors.TextSecondary,
                    fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            VelaGroupedCard(modifier = Modifier.fillMaxWidth()) {
                chains.forEachIndexed { index, chain ->
                    ChainRow(
                        chain = chain,
                        entry = nodesById[chain.entryNodeId],
                        exit = nodesById[chain.exitNodeId],
                        isActive = chain.id == activeChainId,
                        onSelect = { onSelectChain(chain.id) },
                        onDelete = { onDeleteChain(chain) },
                    )
                    if (index != chains.lastIndex) {
                        VelaGroupedDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun ChainRow(
    chain: ProxyChainEntity,
    entry: ServerNodeEntity?,
    exit: ServerNodeEntity?,
    isActive: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    val missing = entry == null || exit == null
    val bgColor by animateColorAsState(
        targetValue = if (isActive) VelaColors.AccentEmeraldContainer.copy(alpha = 0.55f) else Color.Transparent,
        label = "chainRowBg",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bgColor)
            .then(if (!missing) Modifier.clickable(onClick = onSelect) else Modifier)
            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val exitBadge = exit?.let { ServerBadgeFormatter.resolve(it.name, it.countryCode, it.flagEmoji) }
            ?: BadgeInfo(null, null, "CH", chain.name)
        val entryBadge = entry?.let { ServerBadgeFormatter.resolve(it.name, it.countryCode, it.flagEmoji) }
        VelaServerFlagBadge(
            badge = exitBadge,
            size = 40.dp,
            textColor = if (isActive) VelaColors.AccentEmerald else VelaColors.TextPrimary,
        )
        Spacer(Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = ServerBadgeFormatter.resolve(chain.name, exit?.countryCode).cleanTitle,
                color = VelaColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (missing) {
                Text(
                    text = "Узел недоступен",
                    color = VelaColors.DangerCoral,
                    fontSize = 12.sp,
                )
            } else {
                Text(
                    text = if (isActive) {
                        "Выбран · ${entryBadge!!.code} → ${exitBadge!!.code}"
                    } else {
                        "${entryBadge!!.cleanTitle} → ${exitBadge!!.cleanTitle}"
                    },
                    color = if (isActive) VelaColors.AccentEmerald else VelaColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (isActive) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(VelaColors.AccentEmerald),
            )
            Spacer(Modifier.width(4.dp))
        }

        IconButton(onClick = onDelete) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "Удалить цепочку",
                tint = VelaColors.DangerCoral,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 4. Node QR bottom sheet
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NodeQrBottomSheet(
    node: ServerNodeEntity,
    onDismiss: () -> Unit,
    onCopyUri: (String) -> Unit,
) {
    val payload = remember(node.id) { resolveSharePayload(node) }

    var bitmap by remember(node.id) { mutableStateOf<ImageBitmap?>(null) }
    var qrError by remember(node.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(node.id) {
        bitmap = null
        qrError = null
        val ready = payload as? NodeSharePayload.Ready
        if (ready != null) {
            val res = withContext(Dispatchers.Default) {
                QrCodeCodec.encodeToBitmap(ready.uri, 640)
            }
            res.fold(
                onSuccess = { bitmap = it.asImageBitmap() },
                onFailure = { qrError = it.message ?: "Не удалось сгенерировать QR-код" },
            )
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val qrBadge = remember(node.name, node.countryCode, node.flagEmoji) {
                ServerBadgeFormatter.resolve(node.name, node.countryCode, node.flagEmoji)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VelaServerFlagBadge(badge = qrBadge, size = 40.dp)
                Column {
                    Text(
                        text = "QR-код подключения",
                        color = VelaColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = qrBadge.cleanTitle,
                        color = VelaColors.TextSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            when (val p = payload) {
                is NodeSharePayload.Ready -> {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            color = Color.White,
                            shape = RoundedCornerShape(20.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                if (bitmap != null) {
                                    Image(
                                        bitmap = bitmap!!,
                                        contentDescription = "QR-код сервера ${node.name}",
                                        modifier = Modifier
                                            .size(230.dp)
                                            .clip(RoundedCornerShape(8.dp)),
                                    )
                                } else if (qrError != null) {
                                    Box(
                                        modifier = Modifier.size(230.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = qrError!!,
                                            color = Color(0xFFB91C1C),
                                            fontSize = 12.sp,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(12.dp),
                                        )
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier.size(230.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "Генерация…",
                                            color = Color(0xFF111111),
                                            fontSize = 13.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (p.containsPrivateKey) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(VelaColors.WarningAmber.copy(alpha = 0.12f))
                                .border(1.dp, VelaColors.WarningAmber.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = WireGuardConfCodec.PRIVATE_KEY_WARNING,
                                color = VelaColors.WarningAmber,
                                fontSize = 12.sp,
                            )
                        }
                    }

                    Text(
                        text = if (p.isWireGuardConf) {
                            "Стандартный конфиг WireGuard / AmneziaWG (.conf)"
                        } else {
                            p.uri
                        },
                        color = VelaColors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = if (p.isWireGuardConf) FontFamily.Default else FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    VelaPrimaryPillButton(
                        text = if (p.isWireGuardConf) "Копировать .conf" else "Копировать ссылку",
                        onClick = { onCopyUri(p.uri) },
                    )
                }

                is NodeSharePayload.TooLarge -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(VelaColors.WarningAmber.copy(alpha = 0.12f))
                            .border(1.dp, VelaColors.WarningAmber.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                            .padding(14.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Данные слишком большие для QR",
                                color = VelaColors.WarningAmber,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                            )
                            Text(
                                text = p.reason,
                                color = VelaColors.TextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }

                    VelaPrimaryPillButton(
                        text = "Скопировать конфигурацию",
                        onClick = { onCopyUri(p.rawText) },
                    )
                }
            }
        }
    }
}
