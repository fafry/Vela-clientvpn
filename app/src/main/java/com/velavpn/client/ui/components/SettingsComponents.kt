package com.velavpn.client.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.data.prefs.CoreStrategy
import com.velavpn.client.data.prefs.GeoSource
import com.velavpn.client.data.prefs.PingMode
import com.velavpn.client.data.prefs.SplitTunnelMode
import com.velavpn.client.ui.theme.VelaColors

@Composable
fun SettingsGroupHeader(title: String) {
    Text(
        text = title,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = VelaColors.TextSecondary,
        modifier = Modifier.padding(start = 6.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
fun SettingsGroupCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    VelaGroupedCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 24.dp,
        content = content,
    )
}

@Composable
fun SettingsHairlineDivider() {
    VelaGroupedDivider(horizontalPadding = 16.dp)
}

@Composable
fun SettingsNavigationRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    valueText: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(62.dp)
            .bounceClick(pressedScale = 0.98f, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(VelaColors.SurfaceElevated),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(19.dp),
            )
        }

        Spacer(Modifier.width(12.dp))

        Text(
            text = title,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = VelaColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        Spacer(Modifier.width(10.dp))

        Text(
            text = valueText,
            style = TextStyle(
                fontSize = 13.sp,
                color = VelaColors.TextSecondary,
                fontFeatureSettings = VELA_TNUM,
            ),
            maxLines = 1,
        )
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = VelaColors.AccentEmerald,
            modifier = Modifier.size(18.dp),
        )
    }
}

object SettingsValueFormatter {
    fun splitTunnelValue(mode: SplitTunnelMode, selectedCount: Int): String = when {
        selectedCount <= 0 -> "Выкл"
        mode == SplitTunnelMode.EXCLUDE_SELECTED -> "Исключено: $selectedCount"
        else -> "Только: $selectedCount"
    }

    fun coreStrategyValue(strategy: CoreStrategy): String = when (strategy) {
        CoreStrategy.AUTO -> "Авто"
        CoreStrategy.PREFER_XRAY -> "Xray"
        CoreStrategy.PREFER_SINGBOX -> "sing-box"
    }

    fun providersAutoValue(autoUpdateOnStart: Boolean): String =
        if (autoUpdateOnStart) "Авто" else "Вручную"

    fun pingModeValue(mode: PingMode): String =
        if (mode == PingMode.URL_TEST) "Real-Delay" else "TCP"

    fun geoSourceValue(source: GeoSource): String = when (source) {
        GeoSource.RUNETFREEDOM -> "runetfreedom"
        GeoSource.LOYALSOLDIER -> "Loyalsoldier"
        GeoSource.V2FLY -> "v2fly"
        GeoSource.CUSTOM -> "Custom"
    }
}
