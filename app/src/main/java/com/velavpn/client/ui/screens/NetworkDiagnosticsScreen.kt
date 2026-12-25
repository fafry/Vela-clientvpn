package com.velavpn.client.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.core.diagnostics.DiagnosticCheckItem
import com.velavpn.client.core.diagnostics.DiagnosticStatus
import com.velavpn.client.core.diagnostics.DiagnosticsSnapshot
import com.velavpn.client.ui.components.SettingsSectionCard
import com.velavpn.client.ui.components.VelaCard
import com.velavpn.client.ui.components.VelaDivider
import com.velavpn.client.ui.components.VELA_TNUM
import com.velavpn.client.ui.theme.VelaAmber
import com.velavpn.client.ui.theme.VelaBg
import com.velavpn.client.ui.theme.VelaBorder
import com.velavpn.client.ui.theme.VelaEmerald
import com.velavpn.client.ui.theme.VelaMuted
import com.velavpn.client.ui.theme.VelaRed
import com.velavpn.client.ui.theme.VelaSurfaceHigh
import com.velavpn.client.ui.theme.VelaText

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VelaBg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Назад",
                    tint = VelaText,
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "Диагностика сети",
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = VelaText,
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "actions") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onRunDiagnostics,
                        enabled = !snapshot.isRunning,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = VelaEmerald,
                            contentColor = Color(0xFF06180E),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (snapshot.isRunning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color(0xFF06180E),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Выполняется проверка...", fontWeight = FontWeight.SemiBold)
                        } else {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Запустить проверку", fontWeight = FontWeight.SemiBold)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                val report = onBuildSanitizedReport()
                                clipboard.setText(AnnotatedString(report))
                                Toast.makeText(
                                    context,
                                    "Санитизированный отчёт скопирован",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, VelaBorder),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = VelaText),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Копировать", maxLines = 1)
                        }
                        OutlinedButton(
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
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, VelaBorder),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = VelaEmerald),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Share, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Поделиться .txt", maxLines = 1)
                        }
                    }

                    Text(
                        text = "При экспорте автоматически маскируются UUID, ключи, пароли, заголовки авторизации, ссылки узлов и пути подписок (<REDACTED>).",
                        style = MaterialTheme.typography.labelSmall.copy(color = VelaMuted),
                    )
                }
            }

            if (snapshot.summaryLines.isNotEmpty()) {
                item(key = "summary") {
                    SettingsSectionCard(title = "Сводка туннеля и ОС") {
                        snapshot.summaryLines.forEachIndexed { idx, (label, value) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodySmall.copy(color = VelaMuted),
                                    modifier = Modifier.weight(0.45f),
                                )
                                Text(
                                    text = value,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = VelaText,
                                        fontWeight = FontWeight.Medium,
                                        fontFeatureSettings = VELA_TNUM,
                                    ),
                                    modifier = Modifier.weight(0.55f),
                                )
                            }
                            if (idx < snapshot.summaryLines.lastIndex) {
                                VelaDivider()
                            }
                        }
                    }
                }
            }

            if (snapshot.checks.isEmpty()) {
                item(key = "empty_checks") {
                    VelaCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 20.dp,
                        contentPadding = PaddingValues(18.dp),
                    ) {
                        Text(
                            text = "Нажмите «Запустить проверку», чтобы измерить внешний IPv4/IPv6, связность HTTP 204, DNS и целостность Geo/SRS баз.",
                            style = MaterialTheme.typography.bodyMedium.copy(color = VelaMuted),
                        )
                    }
                }
            } else {
                items(snapshot.checks, key = { it.id }) { check ->
                    DiagnosticCheckCard(check)
                }
            }
        }
    }
}

@Composable
private fun DiagnosticCheckCard(check: DiagnosticCheckItem) {
    val accent = when (check.status) {
        DiagnosticStatus.OK -> VelaEmerald
        DiagnosticStatus.WARNING -> VelaAmber
        DiagnosticStatus.ERROR -> VelaRed
        DiagnosticStatus.RUNNING, DiagnosticStatus.IDLE -> VelaMuted
    }
    VelaCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                if (check.status == DiagnosticStatus.RUNNING) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = VelaEmerald,
                    )
                } else {
                    val icon = when (check.status) {
                        DiagnosticStatus.OK -> Icons.Rounded.CheckCircle
                        DiagnosticStatus.WARNING -> Icons.Rounded.WarningAmber
                        else -> Icons.Rounded.ErrorOutline
                    }
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = check.title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        color = VelaText,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = accent.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
            ) {
                Text(
                    text = check.latencyMs?.let { "${check.status.label} · ${it}мс" } ?: check.status.label,
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = check.summary,
            style = MaterialTheme.typography.bodyMedium.copy(
                color = VelaText,
                fontFamily = FontFamily.Monospace,
            ),
        )
        if (check.detail.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VelaSurfaceHigh, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = check.detail,
                    style = MaterialTheme.typography.labelSmall.copy(color = VelaMuted),
                )
            }
        }
    }
}
