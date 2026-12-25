package com.velavpn.client.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.material.icons.rounded.Check
import com.velavpn.client.data.prefs.VelaTunStackMode
import com.velavpn.client.data.prefs.XrayTunEngine
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import com.velavpn.client.core.vpn.AlwaysOnVpnPolicy
import com.velavpn.client.core.vpn.DnsConfigValidator
import com.velavpn.client.data.prefs.DnsPreset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.data.prefs.IpType
import com.velavpn.client.data.prefs.TunnelMode
import com.velavpn.client.ui.components.SettingsRow
import com.velavpn.client.ui.components.SettingsSectionCard
import com.velavpn.client.ui.components.SettingsSwitchRow
import com.velavpn.client.ui.components.VELA_TNUM
import com.velavpn.client.ui.components.VelaCard
import com.velavpn.client.ui.components.VelaDivider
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

@Immutable
data class TunnelSettingsDraft(
    val tunnelMode: TunnelMode,
    val routingProfilesEnabled: Boolean,
    val showSpeedInNotification: Boolean,
    val wakeLockEnabled: Boolean,
    val tlsFragmentEnabled: Boolean,
    val tlsFragmentPackets: String,
    val tlsFragmentLength: String,
    val tlsFragmentInterval: String,
    val muxEnabled: Boolean,
    val ipType: IpType,
    val customDnsEnabled: Boolean,
    val customDnsUrl: String,
    val dnsPreset: DnsPreset = DnsPreset.DEFAULT,
    val fakeIpEnabled: Boolean = false,
    val autoFailoverEnabled: Boolean = true,
    val stallDetectionEnabled: Boolean = true,
    val xrayTunEngine: XrayTunEngine = XrayTunEngine.VELA_TUN,
    val velaTunStackMode: VelaTunStackMode = VelaTunStackMode.GVISOR,
    val blockQuicEnabled: Boolean = false,
    val localProxyShareEnabled: Boolean = false,
    val killSwitchEnabled: Boolean = false,
    val autoStartOnBoot: Boolean = false,
    val isAlwaysOn: Boolean = false,
    val isLockdownEnabled: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TunnelSettingsScreen(
    initial: TunnelSettingsDraft,
    onBack: () -> Unit,
    onOpenRoutingSettings: () -> Unit,
    onApplyAndDone: (TunnelSettingsDraft) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    BackHandler(onBack = onBack)
    var draft by remember(initial) { mutableStateOf(initial) }

    Scaffold(
        containerColor = VelaBg,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Туннель",
                        color = VelaText,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Назад",
                        )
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
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VelaBg)
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
            ) {
                VelaDivider()
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onApplyAndDone(draft)
                    },
                    enabled = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VelaEmerald,
                        contentColor = Color(0xFF06180E),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = Color(0xFF06180E),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Применить и переподключить",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = Color(0xFF06180E),
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // ── 1. Mode / IP type / MTU ───────────────────────────────────────
            SettingsSectionCard(title = "Режим туннеля") {
                Text(
                    text = "Протокол и маршрут",
                    style = MaterialTheme.typography.bodyLarge,
                    color = VelaText,
                )
                Spacer(Modifier.height(10.dp))

                SegmentedChips(
                    options = TunnelMode.entries.map { it.label },
                    selectedIndex = TunnelMode.entries.indexOfFirst { it == draft.tunnelMode }
                        .coerceAtLeast(0),
                    onSelect = { index ->
                        TunnelMode.entries
                            .getOrNull(index)
                            ?.let { mode ->
                                draft = draft.copy(tunnelMode = mode)
                            }
                    },
                )

                Spacer(Modifier.height(12.dp))
                VelaDivider()
                Spacer(Modifier.height(12.dp))

                Text(
                    text = "Тип IP",
                    style = MaterialTheme.typography.bodyLarge,
                    color = VelaText,
                )
                Spacer(Modifier.height(10.dp))
                SegmentedChips(
                    options = IpType.entries.map { it.label },
                    selectedIndex = IpType.entries.indexOfFirst { it == draft.ipType }
                        .coerceAtLeast(0),
                    onSelect = { index ->
                        IpType.entries
                            .getOrNull(index)
                            ?.let { ip ->
                                draft = draft.copy(ipType = ip)
                            }
                    },
                )

                Spacer(Modifier.height(12.dp))
                VelaDivider()
                Spacer(Modifier.height(12.dp))

                SettingsRow(
                    icon = Icons.Rounded.GraphicEq,
                    iconTint = VelaBlue,
                    title = "MTU",
                    subtitle = "1400 · оптимально для LTE/5G без фрагментации",
                    trailing = {
                        Text(
                            text = "1400",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = VelaEmerald,
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = VELA_TNUM,
                            ),
                        )
                    },
                )
            }

            // ── 2. TUN engine ─────────────────────────────────────────────────
            SettingsSectionCard(title = "TUN-движок") {
                Text(
                    text = "Движок туннеля для Xray (VLESS / VMess / Trojan / SS)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = VelaMuted,
                )
                Spacer(Modifier.height(12.dp))

                XrayTunEngine.entries.forEach { engine ->
                    TunEngineOptionCard(
                        engine = engine,
                        selected = engine == draft.xrayTunEngine,
                        onSelect = { draft = draft.copy(xrayTunEngine = engine) },
                    )
                    if (engine != XrayTunEngine.entries.last()) {
                        Spacer(Modifier.height(10.dp))
                    }
                }

                AnimatedVisibility(visible = draft.xrayTunEngine == XrayTunEngine.VELA_TUN) {
                    Column(modifier = Modifier.padding(top = 12.dp)) {
                        VelaDivider()
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "Стек пакетов Vela TUN",
                            style = MaterialTheme.typography.bodyLarge,
                            color = VelaText,
                        )
                        Spacer(Modifier.height(10.dp))
                        SegmentedChips(
                            options = VelaTunStackMode.entries.map { mode ->
                                when (mode) {
                                    VelaTunStackMode.GVISOR -> "gVisor"
                                    VelaTunStackMode.MIXED -> "Mixed"
                                    VelaTunStackMode.SYSTEM -> "System"
                                }
                            },
                            selectedIndex = VelaTunStackMode.entries.indexOfFirst {
                                it == draft.velaTunStackMode
                            }.coerceAtLeast(0),
                            onSelect = { index ->
                                VelaTunStackMode.entries
                                    .getOrNull(index)
                                    ?.let { mode ->
                                        draft = draft.copy(velaTunStackMode = mode)
                                    }
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Рекомендуется gVisor — для Mixed/System на Android действует авто-фолбэк",
                            style = MaterialTheme.typography.bodySmall,
                            color = VelaMuted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // ── 3. Routing profiles ───────────────────────────────────────────
            SettingsSectionCard(title = "Маршрутизация") {
                SettingsSwitchRow(
                    icon = Icons.Rounded.Layers,
                    iconTint = VelaLime,
                    title = "Профили маршрутизации",
                    subtitle = "Применять выбранный пресет и пользовательские правила",
                    checked = draft.routingProfilesEnabled,
                    onCheckedChange = {
                        draft = draft.copy(routingProfilesEnabled = it)
                    },
                )

                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(10.dp))

                SettingsRow(
                    icon = Icons.Rounded.Router,
                    iconTint = VelaEmerald,
                    title = "Настройки маршрутизации",
                    subtitle = "Пресеты, правила и Split Tunneling",
                    onClick = onOpenRoutingSettings,
                    trailing = {
                        Text(
                            text = "Изменить",
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = VelaEmerald,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    },
                )

                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(10.dp))

                val dnsError = remember(draft.dnsPreset, draft.customDnsEnabled, draft.customDnsUrl) {
                    if (draft.dnsPreset == DnsPreset.CUSTOM || (draft.customDnsEnabled && draft.customDnsUrl.isNotBlank())) {
                        val res = DnsConfigValidator.validate(draft.customDnsUrl)
                        if (res.isValid) null else res.errorMessage
                    } else null
                }
                Text(
                    text = "DNS и FakeIP",
                    style = MaterialTheme.typography.bodyLarge,
                    color = VelaText,
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DnsPreset.entries.forEach { preset ->
                        val selected = draft.dnsPreset == preset
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) VelaEmerald.copy(alpha = 0.14f) else VelaSurfaceHigh)
                                .border(
                                    width = 1.dp,
                                    color = if (selected) VelaEmerald else VelaBorder,
                                    shape = RoundedCornerShape(10.dp),
                                )
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    draft = draft.copy(
                                        dnsPreset = preset,
                                        customDnsEnabled = preset == DnsPreset.CUSTOM,
                                    )
                                }
                                .padding(horizontal = 11.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = preset.label,
                                fontSize = 12.sp,
                                color = if (selected) VelaEmerald else VelaMuted,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = draft.dnsPreset == DnsPreset.CUSTOM || draft.customDnsEnabled) {
                    Column(modifier = Modifier.padding(top = 8.dp)) {
                        OutlinedTextField(
                            value = draft.customDnsUrl,
                            onValueChange = { draft = draft.copy(customDnsUrl = it, customDnsEnabled = true) },
                            label = { Text("Адрес DoH / DoQ / DoT / IP") },
                            placeholder = { Text("https://dns.quad9.net/dns-query или quic://dns.cloudflare.com:853") },
                            singleLine = true,
                            isError = dnsError != null,
                            supportingText = dnsError?.let { msg -> { Text(msg, color = VelaRed) } },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = VelaText,
                                fontFeatureSettings = VELA_TNUM,
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = VelaSurfaceHigh,
                                unfocusedContainerColor = VelaSurfaceHigh,
                                focusedBorderColor = VelaEmerald,
                                unfocusedBorderColor = VelaBorder,
                                cursorColor = VelaEmerald,
                                focusedLabelColor = VelaEmerald,
                                unfocusedLabelColor = VelaMuted,
                                focusedTextColor = VelaText,
                                unfocusedTextColor = VelaText,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                SettingsSwitchRow(
                    icon = Icons.Rounded.Dns,
                    iconTint = VelaBlue,
                    title = "FakeIP (sing-box)",
                    subtitle = "Мгновенный резолв через виртуальный пул 198.18.0.0/15 (и fc00::/18 для IPv6); прямой трафик РФ и sniff сохраняются",
                    checked = draft.fakeIpEnabled,
                    onCheckedChange = {
                        draft = draft.copy(fakeIpEnabled = it)
                    },
                )
            }

            // ── 3. Indicators & performance ───────────────────────────────────
            SettingsSectionCard(title = "Индикация и производительность") {
                SettingsSwitchRow(
                    icon = Icons.Rounded.Speed,
                    iconTint = VelaLime,
                    title = "Скорость в уведомлении",
                    subtitle = "Показывать текущую скорость ↑/↓ в шторке Android",
                    checked = draft.showSpeedInNotification,
                    onCheckedChange = {
                        draft = draft.copy(showSpeedInNotification = it)
                    },
                )

                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(10.dp))

                SettingsSwitchRow(
                    icon = Icons.Rounded.Bolt,
                    iconTint = VelaAmber,
                    title = "Держать устройство активным",
                    subtitle = "Wakelock во время работы. Помогает при агрессивном энергосбережении (Xiaomi/HyperOS), но повышает расход батареи",
                    checked = draft.wakeLockEnabled,
                    onCheckedChange = {
                        draft = draft.copy(wakeLockEnabled = it)
                    },
                )

                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(10.dp))

                SettingsSwitchRow(
                    icon = Icons.Rounded.Lan,
                    iconTint = VelaEmerald,
                    title = "Автопереключение при обрыве",
                    subtitle = "Watchdog (generate_204) переводит трафик на следующий быстрый узел при 2 сбоях подряд",
                    checked = draft.autoFailoverEnabled,
                    onCheckedChange = {
                        draft = draft.copy(autoFailoverEnabled = it)
                    },
                )

                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(10.dp))

                SettingsSwitchRow(
                    icon = Icons.Rounded.Speed,
                    iconTint = VelaBlue,
                    title = "Детектор зависания (Stall Detection)",
                    subtitle = "Отслеживает отправку без ответа и автоматически перезапускает/переключает туннель после 2 неудачных проб",
                    checked = draft.stallDetectionEnabled,
                    onCheckedChange = {
                        draft = draft.copy(stallDetectionEnabled = it)
                    },
                )

                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(10.dp))

                SettingsSwitchRow(
                    icon = Icons.Rounded.Shield,
                    iconTint = VelaRed,
                    title = "Мягкий Kill Switch",
                    subtitle = "При сбое ядра, перезапуске или смене узла удерживает блокирующий TUN до переподключения или кнопки «Отключить»",
                    checked = draft.killSwitchEnabled,
                    onCheckedChange = {
                        draft = draft.copy(killSwitchEnabled = it)
                    },
                )

                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(10.dp))

                SettingsSwitchRow(
                    icon = Icons.Rounded.Router,
                    iconTint = if (draft.localProxyShareEnabled) VelaAmber else VelaMuted,
                    title = "Локальный прокси для других приложений",
                    subtitle = "Включает фиксированные порты 10808/10809 без авторизации (по умолчанию используются случайные порты с паролем на сессию)",
                    checked = draft.localProxyShareEnabled,
                    onCheckedChange = {
                        draft = draft.copy(localProxyShareEnabled = it)
                    },
                )

                AnimatedVisibility(visible = draft.localProxyShareEnabled) {
                    Text(
                        text = "Внимание: при включении 10808/10809 любые локальные приложения (включая исключённые из VPN) смогут обращаться к прокси без авторизации.",
                        style = MaterialTheme.typography.bodySmall,
                        color = VelaAmber,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }

            // ── 3b. System Always-On VPN & Boot autostart ─────────────────────
            SettingsSectionCard(title = "Always-On и автозапуск") {
                val sysStatusText = when {
                    draft.isAlwaysOn && draft.isLockdownEnabled -> "Системный Always-On · Lockdown активен"
                    draft.isAlwaysOn -> "Системный Always-On активен"
                    draft.isLockdownEnabled -> "Lockdown активен"
                    else -> "Не включён в настройках Android"
                }
                SettingsRow(
                    icon = Icons.Rounded.Shield,
                    iconTint = when {
                        draft.isLockdownEnabled -> VelaRed
                        draft.isAlwaysOn -> VelaEmerald
                        else -> VelaMuted
                    },
                    title = "Системный Always-On VPN",
                    subtitle = sysStatusText,
                    onClick = { AlwaysOnVpnPolicy.openSystemVpnSettings(context) },
                    trailing = {
                        Text(
                            text = "Открыть",
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = VelaEmerald,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    },
                )

                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(10.dp))

                SettingsSwitchRow(
                    icon = Icons.Rounded.Bolt,
                    iconTint = VelaEmerald,
                    title = "Автозапуск после перезагрузки",
                    subtitle = "При включённом системном Always-On Android запускает Vela сам — отдельный автозапуск не требуется",
                    checked = draft.autoStartOnBoot,
                    onCheckedChange = {
                        draft = draft.copy(autoStartOnBoot = it)
                    },
                )
            }

            // ── 4. DPI bypass / core ──────────────────────────────────────────
            SettingsSectionCard(title = "Обход DPI · Ядро") {
                SettingsSwitchRow(
                    icon = Icons.Rounded.Shield,
                    iconTint = VelaRed,
                    title = "Фрагментирование TLS",
                    subtitle = "Дробление TLS ClientHello для Xray (dialerProxy = fragment)",
                    checked = draft.tlsFragmentEnabled,
                    onCheckedChange = {
                        draft = draft.copy(tlsFragmentEnabled = it)
                    },
                )

                AnimatedVisibility(visible = draft.tlsFragmentEnabled) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        NumericField(
                            value = draft.tlsFragmentPackets,
                            label = "packets",
                            onValueChange = { draft = draft.copy(tlsFragmentPackets = it) },
                            modifier = Modifier.weight(1f),
                        )
                        NumericField(
                            value = draft.tlsFragmentLength,
                            label = "length",
                            onValueChange = { draft = draft.copy(tlsFragmentLength = it) },
                            modifier = Modifier.weight(1f),
                        )
                        NumericField(
                            value = draft.tlsFragmentInterval,
                            label = "interval",
                            onValueChange = { draft = draft.copy(tlsFragmentInterval = it) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(10.dp))

                SettingsSwitchRow(
                    icon = Icons.Rounded.WifiTethering,
                    iconTint = VelaBlue,
                    title = "Мультиплексирование (Mux)",
                    subtitle = "Автоматически отключается для VLESS Vision (flow) и Hysteria 2",
                    checked = draft.muxEnabled,
                    onCheckedChange = {
                        draft = draft.copy(muxEnabled = it)
                    },
                )

                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(10.dp))

                SettingsSwitchRow(
                    icon = Icons.Rounded.Shield,
                    iconTint = VelaAmber,
                    title = "Блокировать QUIC (UDP 443)",
                    subtitle = "Убирает TCP-over-TCP и ускоряет браузер/видео для TCP-узлов Xray (автоматически не применяется к Hysteria 2)",
                    checked = draft.blockQuicEnabled,
                    onCheckedChange = {
                        draft = draft.copy(blockQuicEnabled = it)
                    },
                )

                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(10.dp))

                SettingsRow(
                    icon = Icons.Rounded.Tune,
                    iconTint = VelaMuted,
                    title = "Стратегия IP",
                    subtitle = draft.ipType.xrayQueryStrategy,
                    trailing = {
                        Text(
                            text = draft.ipType.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = VelaEmerald,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    },
                )
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SegmentedChips(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val tint = if (selected) VelaEmerald else VelaMuted
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (selected) VelaEmerald.copy(alpha = 0.14f) else VelaSurfaceHigh,
                    )
                    .border(
                        width = 1.dp,
                        color = if (selected) VelaEmerald else VelaBorder,
                        shape = RoundedCornerShape(12.dp),
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(color = VelaEmerald.copy(alpha = 0.18f)),
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(index)
                        },
                    )
                    .padding(vertical = 11.dp, horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge.copy(
                        color = tint,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        fontFeatureSettings = VELA_TNUM,
                    ),
                )
            }
        }
    }
}

@Composable
private fun NumericField(
    value: String,
    label: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            color = VelaText,
            fontFeatureSettings = VELA_TNUM,
        ),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = VelaSurfaceHigh,
            unfocusedContainerColor = VelaSurfaceHigh,
            focusedBorderColor = VelaEmerald,
            unfocusedBorderColor = VelaBorder,
            cursorColor = VelaEmerald,
            focusedLabelColor = VelaEmerald,
            unfocusedLabelColor = VelaMuted,
            focusedTextColor = VelaText,
            unfocusedTextColor = VelaText,
        ),
        modifier = modifier,
    )
}

@Composable
private fun TunEngineOptionCard(
    engine: XrayTunEngine,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    val container by animateColorAsState(
        targetValue = if (selected) VelaEmerald.copy(alpha = 0.14f) else VelaSurfaceHigh,
        label = "tunEngineContainer",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) VelaEmerald else VelaBorder,
        label = "tunEngineBorder",
    )
    val shape = RoundedCornerShape(14.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(container)
            .border(width = 1.dp, color = borderColor, shape = shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = VelaEmerald.copy(alpha = 0.18f)),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelect()
                },
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Layers,
            contentDescription = null,
            tint = if (selected) VelaEmerald else VelaMuted,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            val engineTitle = when (engine) {
                XrayTunEngine.VELA_TUN -> "Vela TUN"
                XrayTunEngine.HEV_SOCKS5 -> "hev-socks5-tunnel"
            }
            val engineSubtitle = when (engine) {
                XrayTunEngine.VELA_TUN -> "Прямой движок Go/gVisor · быстрее на UDP/QUIC"
                XrayTunEngine.HEV_SOCKS5 -> "Классический движок · минимальный расход RAM"
            }
            Text(
                text = engineTitle,
                style = MaterialTheme.typography.bodyLarge.copy(
                    color = VelaText,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = engineSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = VelaMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "Выбрано",
                tint = VelaEmerald,
                modifier = Modifier.size(22.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(RoundedCornerShape(50))
                    .border(width = 1.5.dp, color = VelaBorder, shape = RoundedCornerShape(50)),
            )
        }
    }
}