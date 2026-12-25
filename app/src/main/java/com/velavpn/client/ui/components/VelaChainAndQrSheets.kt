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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import com.velavpn.client.core.subscription.resolveSharePayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.velavpn.client.data.db.ProxyChainEntity
import com.velavpn.client.data.db.ServerNodeEntity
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

// ---------------------------------------------------------------------------
// 1. Auto-select picker
// ---------------------------------------------------------------------------

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AutoSelectPickerCard(
    selected: Boolean,
    nodeSummary: String?,
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current

    VelaCard(
        cornerRadius = 18.dp,
        containerColor = if (selected) VelaEmerald.copy(alpha = 0.14f) else VelaSurfaceHigh,
        borderColor = if (selected) VelaEmerald else VelaBorder,
        onClick = {
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            onClick()
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "⚡ Автовыбор (лучший пинг)",
                    color = if (selected) VelaEmerald else VelaText,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = nodeSummary ?: "Подбор самого быстрого рабочего сервера",
                    color = VelaMuted,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(10.dp))

            Switch(
                checked = selected,
                onCheckedChange = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF062013),
                    checkedTrackColor = VelaEmerald,
                    checkedBorderColor = VelaEmerald,
                    uncheckedThumbColor = VelaMuted,
                    uncheckedTrackColor = VelaSurface,
                    uncheckedBorderColor = VelaBorder,
                ),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 2. Chain creator dialog
// ---------------------------------------------------------------------------

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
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

    // Keep the auto-generated name in sync until the user edits it manually.
    LaunchedEffect(entryNode?.id, exitNode?.id) {
        if (!nameEdited) {
            val entry = entryNode
            val exit = exitNode
            name = if (entry != null && exit != null) {
                "${ServerDisplayFormatter.formatNodeWithFlag(entry.flagEmoji, entry.name).take(20)} → ${ServerDisplayFormatter.formatNodeWithFlag(exit.flagEmoji, exit.name).take(20)}"
            } else {
                ""
            }
        }
    }

    val valid = entryNode != null && exitNode != null
    val entry = entryNode
    val exit = exitNode

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        containerColor = VelaSurface,
        titleContentColor = VelaText,
        textContentColor = VelaText,
        shape = RoundedCornerShape(22.dp),
        confirmButton = {
            Button(
                onClick = {
                    val e = entryNode
                    val x = exitNode
                    if (e != null && x != null) {
                        val finalName = name.trim()
                            .ifEmpty {
                                "${ServerDisplayFormatter.formatNodeWithFlag(e.flagEmoji, e.name)} → ${ServerDisplayFormatter.formatNodeWithFlag(x.flagEmoji, x.name)}"
                            }
                        onCreateChain(finalName, e.id, x.id)
                        onDismiss()
                    }
                },
                enabled = valid,
                colors = ButtonDefaults.buttonColors(
                    containerColor = VelaEmerald,
                    contentColor = Color(0xFF062014),
                    disabledContainerColor = VelaEmerald.copy(alpha = 0.25f),
                    disabledContentColor = Color(0xFF062014).copy(alpha = 0.5f),
                ),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("Создать цепочку", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена", color = VelaMuted)
            }
        },
        title = { Text("Новая цепочка", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // 1. Entry node
                VelaNodePicker(
                    label = "1. Входной сервер (мост)",
                    nodes = nodes,
                    selectedNode = entry,
                    expanded = entryExpanded,
                    onExpandedChange = { entryExpanded = it },
                    onNodeSelected = { entryNode = it },
                )

                // 2. Exit node
                VelaNodePicker(
                    label = "2. Выходной сервер (локация)",
                    nodes = nodes,
                    selectedNode = exit,
                    expanded = exitExpanded,
                    onExpandedChange = { exitExpanded = it },
                    onNodeSelected = { exitNode = it },
                )

                // Name
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        nameEdited = true
                        name = it
                    },
                    label = { Text("Название цепочки", color = VelaMuted, fontSize = 12.sp) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = VelaText),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VelaEmerald,
                        unfocusedBorderColor = VelaBorder,
                        focusedContainerColor = VelaSurfaceHigh,
                        unfocusedContainerColor = VelaSurfaceHigh,
                        cursorColor = VelaEmerald,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (!valid) {
                    Text(
                        text = "Выберите входной и выходной сервер",
                        color = VelaAmber,
                        fontSize = 12.sp,
                    )
                }
            }
        },
    )
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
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
            value = selectedNode?.let { ServerDisplayFormatter.formatNodeWithFlag(it.flagEmoji, it.name) } ?: "",
            onValueChange = { },
            readOnly = true,
            label = { Text(label, color = VelaMuted, fontSize = 12.sp) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = VelaText),
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = VelaEmerald,
                unfocusedBorderColor = VelaBorder,
                focusedContainerColor = VelaSurfaceHigh,
                unfocusedContainerColor = VelaSurfaceHigh,
            ),
            trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
            },
            modifier = Modifier
                .menuAnchor(androidx.compose.material3.MenuAnchorType.PrimaryNotEditable, enabled = true)
                .fillMaxWidth(),
        )

        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            containerColor = VelaSurfaceHigh,
        ) {
            if (nodes.isEmpty()) {
                DropdownMenuItem(
                    text = { Text("Нет доступных серверов", color = VelaMuted) },
                    onClick = { onExpandedChange(false) },
                )
            } else {
                nodes.forEach { node ->
                    DropdownMenuItem(
                        text = {
                        Text(
                            text = ServerDisplayFormatter.formatNodeWithFlag(node.flagEmoji, node.name),
                            color = if (node.id == selectedNode?.id) VelaEmerald else VelaText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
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

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(
            onClick = {
                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                onOpenCreateDialog()
            },
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = VelaEmerald,
            ),
            border = androidx.compose.foundation.BorderStroke(1.2.dp, VelaEmerald),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "+ Создать цепочку",
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            )
        }

        if (chains.isEmpty()) {
            VelaCard(
                cornerRadius = 18.dp,
                containerColor = VelaSurfaceHigh,
                borderColor = VelaBorder,
            ) {
                Text(
                    text = "Сохранённых цепочек пока нет",
                    color = VelaMuted,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp),
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            VelaCard(
                cornerRadius = 18.dp,
                containerColor = VelaSurfaceHigh,
                borderColor = VelaBorder,
            ) {
                Column {
                    chains.forEachIndexed { index, chain ->
                        ChainRow(
                            chain = chain,
                            entry = nodesById[chain.entryNodeId],
                            exit = nodesById[chain.exitNodeId],
                            isActive = chain.id == activeChainId,
                            onSelect = {
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                onSelectChain(chain.id)
                            },
                            onDelete = { onDeleteChain(chain) },
                        )
                        if (index != chains.lastIndex) {
                            VelaDivider(modifier = Modifier.padding(horizontal = 14.dp))
                        }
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
        targetValue = if (isActive) VelaEmerald.copy(alpha = 0.14f) else Color.Transparent,
        label = "chainRowBg",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bgColor)
            .then(if (!missing) Modifier.clickable(enabled = true, onClick = onSelect) else Modifier)
            .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (missing) {
                Text(
                    text = chain.name,
                    color = VelaText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(VelaRed.copy(alpha = 0.18f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "Узел недоступен",
                        color = VelaRed,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            } else {
                val e = requireNotNull(entry)
                val x = requireNotNull(exit)
                val titleText = if (chain.name.contains("→")) {
                    chain.name
                } else {
                    "${e.flagEmoji} → ${x.flagEmoji} ${ServerDisplayFormatter.stripLeadingFlagEmoji(chain.name)}"
                }
                Text(
                    text = titleText,
                    color = if (isActive) VelaEmerald else VelaText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${e.name} → ${x.name}",
                    color = VelaMuted,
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
                    .background(VelaLime),
            )
            Spacer(Modifier.width(6.dp))
        }

        IconButton(
            onClick = onDelete,
            enabled = true,
        ) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "Удалить цепочку",
                tint = VelaMuted,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 4. Node QR bottom sheet
// ---------------------------------------------------------------------------

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun NodeQrBottomSheet(
    node: ServerNodeEntity,
    onDismiss: () -> Unit,
    onCopyUri: (String) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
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
        containerColor = VelaSurface,
        contentColor = VelaText,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 8.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(VelaBorder)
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
            Text(
                text = "QR-код подключения",
                color = VelaText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = ServerDisplayFormatter.formatNodeWithFlag(node.flagEmoji, node.name),
                color = VelaMuted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            when (val p = payload) {
                is NodeSharePayload.Ready -> {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            color = Color.White,
                            shape = RoundedCornerShape(16.dp),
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
                                        modifier = Modifier
                                            .size(230.dp),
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
                                .clip(RoundedCornerShape(12.dp))
                                .background(VelaAmber.copy(alpha = 0.14f))
                                .border(1.dp, VelaAmber.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "⚠️ ${com.velavpn.client.core.subscription.WireGuardConfCodec.PRIVATE_KEY_WARNING}",
                                color = VelaAmber,
                                fontSize = 11.sp,
                            )
                        }
                    }

                    Text(
                        text = if (p.isWireGuardConf) {
                            "Стандартный конфиг WireGuard/AmneziaWG (.conf)"
                        } else {
                            p.uri
                        },
                        color = VelaMuted,
                        fontSize = 11.sp,
                        fontFamily = if (p.isWireGuardConf) FontFamily.Default else FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Button(
                        onClick = {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            onCopyUri(p.uri)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VelaEmerald,
                            contentColor = Color(0xFF062014),
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (p.isWireGuardConf) "Копировать .conf" else "Копировать ссылку",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                is NodeSharePayload.TooLarge -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(VelaAmber.copy(alpha = 0.14f))
                            .border(1.dp, VelaAmber.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                            .padding(14.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "⚠️ Данные слишком большие для QR",
                                color = VelaAmber,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                            )
                            Text(
                                text = p.reason,
                                color = VelaMuted,
                                fontSize = 12.sp,
                            )
                        }
                    }

                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onCopyUri(p.rawText)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VelaEmerald,
                            contentColor = Color(0xFF06180E),
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Скопировать конфигурацию", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}