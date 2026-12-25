package com.velavpn.client.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.foundation.Image
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.velavpn.client.core.routing.RoutingProfile
import com.velavpn.client.core.routing.RoutingProfileCodec
import com.velavpn.client.core.routing.RoutingProfileTemplateKind
import com.velavpn.client.core.subscription.QrCodeCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.core.vpn.AppBypassPacks
import com.velavpn.client.core.vpn.BypassPackId
import com.velavpn.client.core.vpn.InstalledAppDescriptor
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.prefs.RoutingPreset
import com.velavpn.client.data.prefs.SplitTunnelMode
import com.velavpn.client.ui.InstalledAppItem
import com.velavpn.client.ui.components.AsyncAppIcon
import com.velavpn.client.ui.components.SettingsRow
import com.velavpn.client.ui.components.SettingsSectionCard
import com.velavpn.client.ui.components.VelaCard
import com.velavpn.client.ui.components.VelaDivider
import com.velavpn.client.ui.components.VELA_TNUM
import com.velavpn.client.ui.components.bounceClick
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

@Composable
fun RoutingScreen(
    preset: RoutingPreset,
    bypassCountryCode: String,
    customRules: List<RoutingRuleEntity>,
    routingProfiles: List<RoutingProfile> = emptyList(),
    activeRoutingProfileId: String = RoutingProfile.DEFAULT_PROFILE_ID,
    splitMode: SplitTunnelMode,
    splitPackages: Set<String>,
    installedApps: List<InstalledAppItem>,
    applyRoutingToRawJson: Boolean = false,
    isActiveNodeRawJson: Boolean = false,
    onToggleApplyRoutingToRawJson: (Boolean) -> Unit = {},
    onSelectPreset: (RoutingPreset) -> Unit,
    onCountryCodeChange: (String) -> Unit,
    onAddRule: (pattern: String, matchType: RoutingMatchType, action: RoutingAction) -> Unit,
    onToggleRule: (RoutingRuleEntity) -> Unit,
    onDeleteRule: (RoutingRuleEntity) -> Unit,
    onSetSplitMode: (SplitTunnelMode) -> Unit,
    onToggleAppPackage: (String, Boolean) -> Unit,
    onToggleAppPack: (Set<String>) -> Unit,
    onSwitchRoutingProfile: (profileId: String, onSwitchedWhileActive: () -> Unit) -> Unit = { _, _ -> },
    onCreateRoutingProfile: (name: String, template: RoutingProfileTemplateKind?, copyCurrent: Boolean) -> Unit = { _, _, _ -> },
    onRenameRoutingProfile: (profileId: String, newName: String) -> Unit = { _, _ -> },
    onDeleteRoutingProfile: (profileId: String) -> Unit = {},
    onReconnectVpn: () -> Unit = {},
    onImportRoutingProfile: (String) -> Unit,
    onShareRoutingProfile: (onReady: (profile: RoutingProfile, uriResult: Result<String>, jsonText: String) -> Unit) -> Unit = {},
    onOpenLiveConnections: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    if (onBack != null) {
        BackHandler(onBack = onBack)
    }
    var section by remember { mutableStateOf(0) } // 0 = Правила и режимы, 1 = Приложения
    var newPattern by remember { mutableStateOf("") }
    var showPatternError by remember { mutableStateOf(false) }
    var selectedMatchType by remember { mutableStateOf(RoutingMatchType.DOMAIN_SUFFIX) }
    var selectedAction by remember { mutableStateOf(RoutingAction.DIRECT) }
    var appQuery by remember { mutableStateOf("") }
    var showImportProfileDialog by remember { mutableStateOf(false) }
    var profileInput by remember { mutableStateOf("") }
    var importPreviewProfile by remember { mutableStateOf<Pair<String, RoutingProfile>?>(null) }
    var importPreviewError by remember { mutableStateOf<String?>(null) }
    var showCreateProfileDialog by remember { mutableStateOf(false) }
    var showRenameProfileDialog by remember { mutableStateOf(false) }
    var showDeleteProfileDialog by remember { mutableStateOf(false) }
    var sharePayload by remember { mutableStateOf<Triple<RoutingProfile, Result<String>, String>?>(null) }

    val haptics = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val activeProfile = routingProfiles.firstOrNull { it.id == activeRoutingProfileId }
        ?: routingProfiles.firstOrNull()

    Box(modifier = Modifier.fillMaxSize().background(VelaBg)) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Назад",
                            tint = VelaText,
                        )
                    }
                }
                Text(
                    text = "Маршрутизация",
                    style = MaterialTheme.typography.titleLarge.copy(
                        color = VelaText,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.4).sp,
                    ),
                )
            }
            Text(
                text = "Vela • Правила",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = VelaEmerald,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))

        // Live Connections entry card
        SettingsSectionCard(modifier = Modifier.fillMaxWidth()) {
            SettingsRow(
                icon = Icons.Default.Lan,
                iconTint = VelaBlue,
                title = "Соединения",
                subtitle = "Живые соединения и статистика трафика",
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onOpenLiveConnections()
                },
                trailing = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = VelaMuted,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Section switcher
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(VelaSurfaceHigh)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            VelaSegment(
                label = "Правила и режимы",
                selected = section == 0,
                modifier = Modifier.weight(1f),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    section = 0
                },
            )
            VelaSegment(
                label = "Приложения (${splitPackages.size})",
                selected = section == 1,
                modifier = Modifier.weight(1f),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    section = 1
                },
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (section == 0) {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isActiveNodeRawJson && !applyRoutingToRawJson) {
                    item(key = "raw_json_warning") {
                        VelaCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 18.dp,
                            containerColor = VelaAmber.copy(alpha = 0.12f),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            Text(
                                text = "Готовый JSON-профиль: правила маршрутизации Vela не применяются",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = VelaAmber,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Включите переключатель ниже, чтобы добавлять пресеты и свои правила поверх routing.rules / route.rules провайдера.",
                                style = MaterialTheme.typography.bodySmall.copy(color = VelaMuted),
                            )
                        }
                    }
                }
                item(key = "raw_json_overlay_toggle") {
                    SettingsSectionCard(title = "Совместимость с raw JSON") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = "Применять правила Vela поверх raw JSON",
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        color = VelaText,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                )
                                Text(
                                    text = "Выключено по умолчанию, чтобы не ломать сложные конфиги провайдеров. При включении правила вставляются в начало таблицы.",
                                    style = MaterialTheme.typography.bodySmall.copy(color = VelaMuted),
                                )
                            }
                            Switch(
                                checked = applyRoutingToRawJson,
                                onCheckedChange = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleApplyRoutingToRawJson(it)
                                },
                                colors = velaSwitchColors(),
                            )
                        }
                    }
                }
                item(key = "routing_profiles_card") {
                    SettingsSectionCard(
                        title = "Профили маршрутизации",
                    ) {
                        if (routingProfiles.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                routingProfiles.forEach { prof ->
                                    val selected = prof.id == (activeProfile?.id ?: activeRoutingProfileId)
                                    VelaChip(
                                        label = "${prof.name} (${prof.totalRuleCount})",
                                        selected = selected,
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            if (!selected) {
                                                onSwitchRoutingProfile(prof.id) {
                                                    scope.launch {
                                                        val res = snackbarHostState.showSnackbar(
                                                            message = "Профиль «${prof.name}» выбран",
                                                            actionLabel = "Применить сейчас",
                                                            duration = SnackbarDuration.Long,
                                                        )
                                                        if (res == SnackbarResult.ActionPerformed) {
                                                            onReconnectVpn()
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            VelaChip(
                                label = "+ Новый",
                                selected = false,
                                onClick = { showCreateProfileDialog = true },
                            )
                            if (activeProfile != null) {
                                VelaChip(
                                    label = "Переименовать",
                                    selected = false,
                                    onClick = { showRenameProfileDialog = true },
                                )
                                VelaChip(
                                    label = "Удалить",
                                    selected = false,
                                    enabled = routingProfiles.size > 1,
                                    onClick = { showDeleteProfileDialog = true },
                                )
                            }
                            VelaChip(
                                label = "QR / Экспорт",
                                selected = true,
                                onClick = {
                                    onShareRoutingProfile { profile, uriRes, jsonText ->
                                        sharePayload = Triple(profile, uriRes, jsonText)
                                    }
                                },
                            )
                            VelaChip(
                                label = "Импорт",
                                selected = false,
                                onClick = {
                                    val clip = clipboard.getText()?.text.orEmpty().trim()
                                    if (RoutingProfileCodec.isVelaRoutingDataUri(clip) ||
                                        RoutingProfileCodec.isVelaRoutingJson(clip)
                                    ) {
                                        RoutingProfileCodec.decode(clip).fold(
                                            onSuccess = { decoded ->
                                                importPreviewError = null
                                                importPreviewProfile = clip to decoded
                                            },
                                            onFailure = { err ->
                                                importPreviewError = err.message
                                                profileInput = clip
                                                showImportProfileDialog = true
                                            },
                                        )
                                    } else if (clip.startsWith("vela://routing", true) ||
                                        clip.startsWith("happ://routing", true)
                                    ) {
                                        onImportRoutingProfile(clip)
                                    } else {
                                        importPreviewError = null
                                        profileInput = clip
                                        showImportProfileDialog = true
                                    }
                                },
                            )
                        }
                    }
                }
                item {
                    val countryLabel = if (bypassCountryCode.equals("ru", ignoreCase = true)) {
                        "РФ (ru)"
                    } else {
                        bypassCountryCode.lowercase().ifBlank { "ru" }
                    }
                    SettingsSectionCard(title = "РЕЖИМ МАРШРУТИЗАЦИИ") {
                        PresetRow(
                            title = "Весь трафик через VPN",
                            subtitle = "Все подключения кроме локальной сети",
                            selected = preset == RoutingPreset.ALL_VPN,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectPreset(RoutingPreset.ALL_VPN)
                            },
                        )
                        VelaDivider()
                        PresetRow(
                            title = "Обход локальных сетей и $countryLabel",
                            subtitle = "Российские сайты и банки напрямую без VPN",
                            selected = preset == RoutingPreset.BYPASS_LOCAL_AND_COUNTRY,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectPreset(RoutingPreset.BYPASS_LOCAL_AND_COUNTRY)
                            },
                        )
                        if (preset == RoutingPreset.BYPASS_LOCAL_AND_COUNTRY) {
                            OutlinedTextField(
                                value = bypassCountryCode,
                                onValueChange = { if (it.length <= 2) onCountryCodeChange(it) },
                                label = { Text("Код страны для прямого доступа (например, ru, cn)") },
                                singleLine = true,
                                shape = RoundedCornerShape(15.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = VelaSurfaceHigh,
                                    unfocusedContainerColor = VelaSurfaceHigh,
                                    disabledContainerColor = VelaSurfaceHigh,
                                    focusedBorderColor = VelaEmerald,
                                    unfocusedBorderColor = VelaBorder,
                                    focusedTextColor = VelaText,
                                    unfocusedTextColor = VelaText,
                                    focusedLabelColor = VelaEmerald,
                                    unfocusedLabelColor = VelaMuted,
                                    cursorColor = VelaEmerald,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp),
                            )
                        }
                        VelaDivider()
                        PresetRow(
                            title = "Блокировка рекламы + VPN",
                            subtitle = "Фильтрация рекламных доменов (ads-all)",
                            selected = preset == RoutingPreset.ADBLOCK,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectPreset(RoutingPreset.ADBLOCK)
                            },
                        )
                    }
                }

                item {
                    SettingsSectionCard(title = "ДОБАВИТЬ СВОЁ ПРАВИЛО (ДОМЕН / IP)") {
                        OutlinedTextField(
                            value = newPattern,
                            onValueChange = {
                                newPattern = it
                                if (showPatternError && it.isNotBlank()) {
                                    showPatternError = false
                                }
                            },
                            placeholder = { Text("example.com или 10.0.0.0/8") },
                            singleLine = true,
                            shape = RoundedCornerShape(15.dp),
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
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            RoutingMatchType.entries.forEach { type ->
                                VelaChip(
                                    label = routingMatchTypeLabel(type),
                                    selected = selectedMatchType == type,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedMatchType = type
                                    },
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            RoutingAction.entries.forEach { act ->
                                VelaChip(
                                    label = routingActionLabel(act),
                                    selected = selectedAction == act,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedAction = act
                                    },
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (showPatternError && newPattern.isBlank()) {
                                Text(
                                    text = "Введите домен или IP",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = VelaAmber,
                                        fontFeatureSettings = VELA_TNUM,
                                    ),
                                )
                            } else {
                                Spacer(modifier = Modifier.width(1.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(15.dp))
                                    .background(
                                        if (newPattern.isNotBlank()) VelaEmerald.copy(alpha = 0.14f)
                                        else VelaSurfaceHigh,
                                    )
                                    .border(
                                        BorderStroke(
                                            1.dp,
                                            if (newPattern.isNotBlank()) VelaEmerald else VelaBorder,
                                        ),
                                        RoundedCornerShape(15.dp),
                                    )
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = ripple(color = VelaEmerald.copy(alpha = 0.2f)),
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            val trimmed = newPattern.trim()
                                            if (trimmed.isNotEmpty()) {
                                                onAddRule(trimmed, selectedMatchType, selectedAction)
                                                newPattern = ""
                                                showPatternError = false
                                            } else {
                                                showPatternError = true
                                            }
                                        },
                                    )
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "Добавить правило",
                                    tint = if (newPattern.isNotBlank()) VelaEmerald else VelaMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                if (customRules.isEmpty()) {
                    item(key = "empty_rules", contentType = "empty") {
                        VelaCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 22.dp,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 22.dp),
                        ) {
                            Text(
                                text = "Пользовательских правил пока нет",
                                style = MaterialTheme.typography.bodyMedium.copy(color = VelaMuted),
                            )
                        }
                    }
                } else {
                    items(customRules, key = { it.id }, contentType = { "routing_rule" }) { rule ->
                        VelaCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 22.dp,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = rule.pattern,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            color = VelaText,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${routingMatchTypeLabel(rule.matchType)} → ${routingActionLabel(rule.action)}",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            color = if (rule.enabled) VelaEmerald else VelaMuted,
                                            fontFeatureSettings = VELA_TNUM,
                                        ),
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Switch(
                                        checked = rule.enabled,
                                        onCheckedChange = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onToggleRule(rule)
                                        },
                                        colors = velaSwitchColors(),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    IconButton(onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onDeleteRule(rule)
                                    }) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteOutline,
                                            contentDescription = "Удалить",
                                            tint = VelaRed,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val filteredApps = remember(installedApps, appQuery, splitPackages) {
                val q = appQuery.trim().lowercase()
                val base = if (q.isEmpty()) installedApps else installedApps.filter {
                    it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
                }
                base.sortedByDescending { splitPackages.contains(it.packageName) }
            }
            LazyColumn(
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "split_mode_seg", contentType = "split_mode") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(VelaSurfaceHigh)
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        VelaSegment(
                            label = "Исключать выбранные",
                            selected = splitMode == SplitTunnelMode.EXCLUDE_SELECTED,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSetSplitMode(SplitTunnelMode.EXCLUDE_SELECTED)
                            },
                        )
                        VelaSegment(
                            label = "Только выбранные",
                            selected = splitMode == SplitTunnelMode.INCLUDE_ONLY_SELECTED,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSetSplitMode(SplitTunnelMode.INCLUDE_ONLY_SELECTED)
                            },
                        )
                    }
                }

                item(key = "split_packs", contentType = "split_packs") {
                    val descriptors = remember(installedApps) {
                        installedApps.map { InstalledAppDescriptor(it.packageName, it.isSystem) }
                    }
                    SettingsSectionCard(title = "Быстрые паки") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BypassPackId.entries.forEach { packId ->
                                val packInstalled = remember(descriptors, packId) {
                                    AppBypassPacks.installedPackagesForPack(packId, descriptors)
                                }
                                val (selectedCount, totalCount) = remember(packInstalled, splitPackages) {
                                    AppBypassPacks.selectedCountInPack(packInstalled, splitPackages)
                                }
                                val allSelected = totalCount > 0 && selectedCount == totalCount
                                VelaChip(
                                    label = "${packId.title} ($selectedCount/$totalCount)",
                                    selected = allSelected,
                                    enabled = totalCount > 0,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onToggleAppPack(packInstalled)
                                    },
                                )
                            }
                        }
                    }
                }

                item(key = "split_search", contentType = "search") {
                    VelaCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 22.dp,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        OutlinedTextField(
                            value = appQuery,
                            onValueChange = { appQuery = it },
                            placeholder = { Text("Поиск приложения или пакета") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    tint = VelaMuted,
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(15.dp),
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
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (filteredApps.isEmpty()) {
                    item(key = "empty_apps", contentType = "empty") {
                        VelaCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 22.dp,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 22.dp),
                        ) {
                            Text(
                                text = "Приложения не найдены",
                                style = MaterialTheme.typography.bodyMedium.copy(color = VelaMuted),
                            )
                        }
                    }
                } else {
                    items(filteredApps, key = { it.packageName }, contentType = { "installed_app" }) { app ->
                        val checked = splitPackages.contains(app.packageName)
                        VelaCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 22.dp,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                AsyncAppIcon(
                                    packageName = app.packageName,
                                    appLabel = app.label,
                                    modifier = Modifier.size(36.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 10.dp),
                                ) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            color = VelaText,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = app.packageName,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            color = if (checked) VelaEmerald else VelaMuted,
                                            fontFeatureSettings = VELA_TNUM,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Switch(
                                    checked = checked,
                                    onCheckedChange = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onToggleAppPackage(app.packageName, it)
                                    },
                                    colors = velaSwitchColors(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
    }

    if (showCreateProfileDialog) {
        var newName by remember { mutableStateOf("") }
        var copyCurrent by remember { mutableStateOf(true) }
        var chosenTemplate by remember { mutableStateOf<RoutingProfileTemplateKind?>(null) }
        AlertDialog(
            onDismissRequest = { showCreateProfileDialog = false },
            containerColor = VelaSurface,
            titleContentColor = VelaText,
            textContentColor = VelaText,
            title = { Text("Новый профиль маршрутизации", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { if (it.length <= RoutingProfileCodec.MAX_PROFILE_NAME_LENGTH) newName = it },
                        label = { Text("Название") },
                        placeholder = { Text(chosenTemplate?.title ?: "Например, Работа") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = VelaSurfaceHigh,
                            unfocusedContainerColor = VelaSurfaceHigh,
                            focusedBorderColor = VelaEmerald,
                            unfocusedBorderColor = VelaBorder,
                            focusedTextColor = VelaText,
                            unfocusedTextColor = VelaText,
                            cursorColor = VelaEmerald,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Шаблон:", color = VelaMuted, fontSize = 12.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        VelaChip(
                            label = "Копия текущего",
                            selected = copyCurrent && chosenTemplate == null,
                            onClick = {
                                copyCurrent = true
                                chosenTemplate = null
                            },
                        )
                        RoutingProfileTemplateKind.entries.forEach { tpl ->
                            VelaChip(
                                label = tpl.title,
                                selected = !copyCurrent && chosenTemplate == tpl,
                                onClick = {
                                    copyCurrent = false
                                    chosenTemplate = tpl
                                },
                            )
                        }
                    }
                    chosenTemplate?.let {
                        Text(it.subtitle, color = VelaMuted, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onCreateRoutingProfile(newName.trim(), chosenTemplate, copyCurrent)
                        showCreateProfileDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VelaEmerald,
                        contentColor = Color(0xFF06180E),
                    ),
                ) { Text("Создать") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateProfileDialog = false }) {
                    Text("Отмена", color = VelaMuted)
                }
            },
        )
    }

    if (showRenameProfileDialog && activeProfile != null) {
        var renameValue by remember(activeProfile.id) { mutableStateOf(activeProfile.name) }
        AlertDialog(
            onDismissRequest = { showRenameProfileDialog = false },
            containerColor = VelaSurface,
            titleContentColor = VelaText,
            textContentColor = VelaText,
            title = { Text("Переименовать профиль", fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = renameValue,
                    onValueChange = { if (it.length <= RoutingProfileCodec.MAX_PROFILE_NAME_LENGTH) renameValue = it },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = VelaSurfaceHigh,
                        unfocusedContainerColor = VelaSurfaceHigh,
                        focusedBorderColor = VelaEmerald,
                        unfocusedBorderColor = VelaBorder,
                        focusedTextColor = VelaText,
                        unfocusedTextColor = VelaText,
                        cursorColor = VelaEmerald,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = renameValue.trim().isNotEmpty(),
                    onClick = {
                        onRenameRoutingProfile(activeProfile.id, renameValue.trim())
                        showRenameProfileDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VelaEmerald,
                        contentColor = Color(0xFF06180E),
                    ),
                ) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameProfileDialog = false }) {
                    Text("Отмена", color = VelaMuted)
                }
            },
        )
    }

    if (showDeleteProfileDialog && activeProfile != null) {
        AlertDialog(
            onDismissRequest = { showDeleteProfileDialog = false },
            containerColor = VelaSurface,
            titleContentColor = VelaText,
            textContentColor = VelaText,
            title = { Text("Удалить профиль «${activeProfile.name}»?", fontWeight = FontWeight.SemiBold) },
            text = { Text("Все правила в этом профиле (${activeProfile.totalRuleCount}) будут удалены.", color = VelaMuted, fontSize = 13.sp) },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteRoutingProfile(activeProfile.id)
                        showDeleteProfileDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VelaRed,
                        contentColor = Color.White,
                    ),
                ) { Text("Удалить") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteProfileDialog = false }) {
                    Text("Отмена", color = VelaMuted)
                }
            },
        )
    }

    sharePayload?.let { (profile, uriResult, jsonText) ->
        var qrBitmap by remember(profile.id, uriResult) { mutableStateOf<ImageBitmap?>(null) }
        var qrError by remember(profile.id, uriResult) { mutableStateOf<String?>(null) }
        val encodedUri = uriResult.getOrNull()

        LaunchedEffect(encodedUri) {
            qrBitmap = null
            qrError = null
            if (encodedUri == null) {
                qrError = uriResult.exceptionOrNull()?.message ?: "Не удалось закодировать профиль"
                return@LaunchedEffect
            }
            val bytes = encodedUri.toByteArray(Charsets.UTF_8).size
            if (bytes > QrCodeCodec.MAX_QR_PAYLOAD_BYTES) {
                qrError = "Сжатая ссылка ($bytes байт) превышает лимит QR-кода (${QrCodeCodec.MAX_QR_PAYLOAD_BYTES} байт). Скопируйте ссылку vela://routing или JSON."
                return@LaunchedEffect
            }
            val res = withContext(Dispatchers.Default) { QrCodeCodec.encodeToBitmap(encodedUri, 640) }
            res.fold(
                onSuccess = { qrBitmap = it.asImageBitmap() },
                onFailure = { qrError = it.message ?: "Не удалось сгенерировать QR-код" },
            )
        }

        AlertDialog(
            onDismissRequest = { sharePayload = null },
            containerColor = VelaSurface,
            titleContentColor = VelaText,
            textContentColor = VelaText,
            title = { Text("Поделиться: ${profile.name}", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Direct: ${profile.directCount} · Proxy: ${profile.proxyCount} · Block: ${profile.blockCount}",
                        color = VelaMuted,
                        fontSize = 12.sp,
                    )
                    if (qrBitmap != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White)
                                .padding(10.dp),
                        ) {
                            Image(
                                bitmap = qrBitmap!!,
                                contentDescription = "QR профиля маршрутизации",
                                modifier = Modifier.size(200.dp),
                            )
                        }
                    } else if (qrError != null) {
                        Text(qrError!!, color = VelaAmber, fontSize = 12.sp)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (encodedUri != null) {
                            VelaChip(
                                label = "Копировать ссылку",
                                selected = true,
                                onClick = {
                                    clipboard.setText(AnnotatedString(encodedUri))
                                    scope.launch { snackbarHostState.showSnackbar("Ссылка vela://routing скопирована") }
                                },
                            )
                        }
                        VelaChip(
                            label = "Копировать JSON",
                            selected = false,
                            onClick = {
                                clipboard.setText(AnnotatedString(jsonText))
                                scope.launch { snackbarHostState.showSnackbar("JSON профиля скопирован") }
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { sharePayload = null }) {
                    Text("Закрыть", color = VelaEmerald)
                }
            },
        )
    }

    importPreviewProfile?.let { (rawPayload, previewProf) ->
        AlertDialog(
            onDismissRequest = { importPreviewProfile = null },
            containerColor = VelaSurface,
            titleContentColor = VelaText,
            textContentColor = VelaText,
            title = { Text("Импорт профиля маршрутизации", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(previewProf.name, color = VelaEmerald, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(
                        "Direct: ${previewProf.directCount} · Proxy: ${previewProf.proxyCount} · Block: ${previewProf.blockCount}",
                        color = VelaText,
                        fontSize = 13.sp,
                    )
                    Text(
                        "Будет создан новый профиль и сделан активным.",
                        color = VelaMuted,
                        fontSize = 12.sp,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        importPreviewProfile = null
                        onImportRoutingProfile(rawPayload)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VelaEmerald,
                        contentColor = Color(0xFF06180E),
                    ),
                ) { Text("Импортировать") }
            },
            dismissButton = {
                TextButton(onClick = { importPreviewProfile = null }) {
                    Text("Отмена", color = VelaMuted)
                }
            },
        )
    }

    if (showImportProfileDialog) {
        AlertDialog(
            onDismissRequest = { showImportProfileDialog = false },
            containerColor = VelaSurface,
            titleContentColor = VelaText,
            textContentColor = VelaText,
            title = { Text("Импорт профиля маршрутизации", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Вставьте ссылку vela://routing?data=... , happ://routing/add/... или JSON профиля:",
                        color = VelaMuted,
                        fontSize = 12.sp,
                    )
                    if (!importPreviewError.isNullOrBlank()) {
                        Text(importPreviewError!!, color = VelaRed, fontSize = 12.sp)
                    }
                    OutlinedTextField(
                        value = profileInput,
                        onValueChange = {
                            profileInput = it
                            importPreviewError = null
                        },
                        placeholder = { Text("vela://routing?data=... или JSON") },
                        maxLines = 4,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = VelaSurfaceHigh,
                            unfocusedContainerColor = VelaSurfaceHigh,
                            focusedBorderColor = VelaEmerald,
                            unfocusedBorderColor = VelaBorder,
                            focusedTextColor = VelaText,
                            unfocusedTextColor = VelaText,
                            cursorColor = VelaEmerald,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = profileInput.trim()
                        if (trimmed.isNotEmpty()) {
                            if (RoutingProfileCodec.isVelaRoutingDataUri(trimmed) ||
                                RoutingProfileCodec.isVelaRoutingJson(trimmed)
                            ) {
                                RoutingProfileCodec.decode(trimmed).fold(
                                    onSuccess = { decoded ->
                                        showImportProfileDialog = false
                                        importPreviewError = null
                                        importPreviewProfile = trimmed to decoded
                                    },
                                    onFailure = { err ->
                                        importPreviewError = err.message ?: "Ошибка валидации профиля"
                                    },
                                )
                            } else {
                                onImportRoutingProfile(trimmed)
                                showImportProfileDialog = false
                            }
                        }
                    },
                    enabled = profileInput.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VelaEmerald,
                        contentColor = Color(0xFF06180E),
                    ),
                ) { Text("Далее") }
            },
            dismissButton = {
                TextButton(onClick = { showImportProfileDialog = false }) {
                    Text("Отмена", color = VelaMuted)
                }
            },
        )
    }
}

@Composable
private fun velaSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color(0xFF062013),
    checkedTrackColor = VelaEmerald,
    checkedBorderColor = VelaEmerald,
    uncheckedThumbColor = VelaMuted,
    uncheckedTrackColor = VelaSurfaceHigh,
    uncheckedBorderColor = VelaBorder,
)

@Composable
private fun VelaSegment(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val container by animateColorAsState(
        targetValue = if (selected) VelaEmerald.copy(alpha = 0.14f) else Color.Transparent,
        label = "segmentContainer",
    )
    val content by animateColorAsState(
        targetValue = if (selected) VelaEmerald else VelaMuted,
        label = "segmentContent",
    )

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(15.dp))
            .background(container)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = VelaEmerald.copy(alpha = 0.2f)),
                onClick = onClick,
            )
            .padding(vertical = 10.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                color = content,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontFeatureSettings = VELA_TNUM,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun VelaChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val container by animateColorAsState(
        targetValue = if (selected) VelaEmerald.copy(alpha = 0.14f) else VelaSurfaceHigh,
        label = "chipContainer",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) VelaEmerald else VelaBorder,
        label = "chipBorder",
    )
    val content by animateColorAsState(
        targetValue = when {
            !enabled -> VelaMuted.copy(alpha = 0.5f)
            selected -> VelaEmerald
            else -> VelaText
        },
        label = "chipContent",
    )

    Box(
        modifier = Modifier
            .bounceClick(enabled = enabled, onClick = onClick)
            .clip(RoundedCornerShape(15.dp))
            .background(container)
            .border(BorderStroke(1.dp, borderColor), RoundedCornerShape(15.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                color = content,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontFeatureSettings = VELA_TNUM,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PresetRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val dotColor by animateColorAsState(
        targetValue = if (selected) VelaEmerald else VelaBorder,
        label = "presetDot",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(15.dp))
            .background(if (selected) VelaEmerald.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = VelaEmerald.copy(alpha = 0.18f)),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            )
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(RoundedCornerShape(50))
                .background(dotColor.copy(alpha = if (selected) 0.22f else 0.1f))
                .border(BorderStroke(1.5.dp, dotColor), RoundedCornerShape(50)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (selected) VelaEmerald else VelaMuted),
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = if (selected) VelaEmerald else VelaText,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium.copy(
                    color = VelaMuted,
                    fontFeatureSettings = VELA_TNUM,
                ),
            )
        }
    }
}

private fun routingMatchTypeLabel(type: RoutingMatchType): String = when (type) {
    RoutingMatchType.DOMAIN_SUFFIX -> "Домен"
    RoutingMatchType.DOMAIN_KEYWORD -> "Ключевое слово"
    RoutingMatchType.IP_CIDR -> "IP / подсеть"
}

private fun routingMatchTypeLabel(raw: String): String =
    RoutingMatchType.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
        ?.let(::routingMatchTypeLabel) ?: raw

private fun routingActionLabel(action: RoutingAction): String = when (action) {
    RoutingAction.PROXY -> "Через VPN"
    RoutingAction.DIRECT -> "Напрямую"
    RoutingAction.BLOCK -> "Блокировать"
}

private fun routingActionLabel(raw: String): String =
    RoutingAction.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
        ?.let(::routingActionLabel) ?: raw