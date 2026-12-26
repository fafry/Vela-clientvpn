package com.velavpn.client.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.core.diagnostics.DiagnosticCheckItem
import com.velavpn.client.core.diagnostics.DiagnosticStatus
import com.velavpn.client.core.diagnostics.DiagnosticsSnapshot
import com.velavpn.client.ui.components.VELA_TNUM
import com.velavpn.client.ui.components.VelaGroupedCard
import com.velavpn.client.ui.components.VelaGroupedDivider
import com.velavpn.client.ui.components.VelaKeyValueRow
import com.velavpn.client.ui.components.VelaOledBackground
import com.velavpn.client.ui.components.VelaPrimaryPillButton
import com.velavpn.client.ui.components.VelaScreenHeader
import com.velavpn.client.ui.components.VelaSecondaryPillButton
import com.velavpn.client.ui.components.VelaSectionLabel
import com.velavpn.client.ui.theme.VelaColors

@Composable
fun NetworkDiagnosticsScreen(
    snapshot: DiagnosticsSnapshot,
    onRunDiagnostics: () -> Unit,
    onBuildSanitizedReport: () -> String,
    onExportReportUri: (String) -> Result<android.net.Uri>,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    val summaryMap = snapshot.summaryLines.toMap()
    val statusText = summaryMap["Статус VPN"] ?: "DISCONNECTED"
    val engineText = summaryMap["Активный движок"] ?: "Не запущен"
    val hasErrors = snapshot.checks.any { it.status == DiagnosticStatus.ERROR }
    val hasWarnings = snapshot.checks.any { it.status == DiagnosticStatus.WARNING }
    val indicatorColor = when {
        hasErrors -> VelaColors.DangerCoral
        hasWarnings -> VelaColors.WarningAmber
        statusText.equals("CONNECTED", ignoreCase = true) -> VelaColors.AccentEmerald
        statusText.equals("PAUSED", ignoreCase = true) -> VelaColors.WarningAmber
        else -> VelaColors.TextSecondary
    }
    val statusTitle = when (statusText.uppercase()) {
        "CONNECTED" -> "Подключено"
        "CONNECTING" -> "Подключение…"
        "PAUSED" -> "Пауза"
        "ERROR" -> "Ошибка"
        else -> "Отключено"
    }

    val tunnelKeys = setOf("Активный движок", "Стек TUN", "Профиль маршрутизации", "DNS", "FakeIP", "Kill Switch")
    val tunnelLines = snapshot.summaryLines.filter { it.first in tunnelKeys }
    val systemLines = snapshot.summaryLines.filter { it.first !in tunnelKeys && it.first != "Статус VPN" }

    VelaOledBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            VelaScreenHeader(
                title = "Диагностика",
                onBack = onBack,
            )

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Status hero card
                item(key = "status_hero") {
                    VelaGroupedCard(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = statusTitle,
                                    color = VelaColors.TextPrimary,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = engineText,
                                    color = VelaColors.TextSecondary,
                                    fontSize = 13.sp,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(indicatorColor),
                            )
                        }
                    }
                }

                // Actions block
                item(key = "actions") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        VelaPrimaryPillButton(
                            text = if (snapshot.isRunning) "Выполняется проверка…" else "Запустить проверку",
                            loading = snapshot.isRunning,
                            onClick = onRunDiagnostics,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            VelaSecondaryPillButton(
                                text = "Копировать",
                                onClick = {
                                    val report = onBuildSanitizedReport()
                                    clipboard.setText(AnnotatedString(report))
                                    Toast.makeText(
                                        context,
                                        "Санитизированный отчёт скопирован",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                                modifier = Modifier.weight(1f),
                                height = 50.dp,
                            )
                            VelaSecondaryPillButton(
                                text = "Поделиться .txt",
                                onClick = {
                                    val report = onBuildSanitizedReport()
                                    onExportReportUri(report).fold(
                                        onSuccess = { uri ->
                                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                putExtra(Intent.EXTRA_SUBJECT, "Vela VPN Diagnostics")
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(
                                                Intent.createChooser(shareIntent, "Поделиться отчётом (.txt)"),
                                            )
                                        },
                                        onFailure = { err ->
                                            Toast.makeText(
                                                context,
                                                "Ошибка экспорта: ${err.message}",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        },
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                height = 50.dp,
                            )
                        }

                        Text(
                            text = "Ключи, пароли и ссылки скрываются при экспорте.",
                            color = VelaColors.TextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                    }
                }

                // Tunnel grouped card
                if (tunnelLines.isNotEmpty()) {
                    item(key = "tunnel_group") {
                        Column {
                            VelaSectionLabel(text = "Туннель")
                            VelaGroupedCard(modifier = Modifier.fillMaxWidth()) {
                                tunnelLines.forEachIndexed { idx, (label, value) ->
                                    VelaKeyValueRow(label = label, value = value)
                                    if (idx < tunnelLines.lastIndex) VelaGroupedDivider()
                                }
                            }
                        }
                    }
                }

                // System grouped card
                if (systemLines.isNotEmpty()) {
                    item(key = "system_group") {
                        Column {
                            VelaSectionLabel(text = "Система")
                            VelaGroupedCard(modifier = Modifier.fillMaxWidth()) {
                                systemLines.forEachIndexed { idx, (label, value) ->
                                    VelaKeyValueRow(label = label, value = value)
                                    if (idx < systemLines.lastIndex) VelaGroupedDivider()
                                }
                            }
                        }
                    }
                }

                // Active check results
                if (snapshot.checks.isNotEmpty()) {
                    item(key = "checks_group") {
                        Column {
                            VelaSectionLabel(text = "Результаты проверок")
                            VelaGroupedCard(modifier = Modifier.fillMaxWidth()) {
                                snapshot.checks.forEachIndexed { idx, check ->
                                    DiagnosticCheckRow(check)
                                    if (idx < snapshot.checks.lastIndex) VelaGroupedDivider()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticCheckRow(check: DiagnosticCheckItem) {
    val statusColor = when (check.status) {
        DiagnosticStatus.OK -> VelaColors.AccentEmerald
        DiagnosticStatus.WARNING -> VelaColors.WarningAmber
        DiagnosticStatus.ERROR -> VelaColors.DangerCoral
        DiagnosticStatus.RUNNING, DiagnosticStatus.IDLE -> VelaColors.TextSecondary
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = check.title,
                color = VelaColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = check.latencyMs?.let { "$it мс" } ?: check.status.label,
                color = statusColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = VELA_TNUM),
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = check.summary,
            color = VelaColors.TextSecondary,
            fontSize = 12.sp,
        )
        if (check.detail.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = check.detail,
                color = VelaColors.TextSecondary.copy(alpha = 0.8f),
                fontSize = 11.sp,
            )
        }
    }
}
