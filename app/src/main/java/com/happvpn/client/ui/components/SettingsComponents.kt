package com.happvpn.client.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.happvpn.client.data.prefs.CoreStrategy
import com.happvpn.client.data.prefs.GeoSource
import com.happvpn.client.data.prefs.PingMode
import com.happvpn.client.data.prefs.SplitTunnelMode
import com.happvpn.client.ui.theme.VelaBorder
import com.happvpn.client.ui.theme.VelaDividerColor
import com.happvpn.client.ui.theme.VelaIdle
import com.happvpn.client.ui.theme.VelaLabel
import com.happvpn.client.ui.theme.VelaMuted
import com.happvpn.client.ui.theme.VelaSurface
import com.happvpn.client.ui.theme.VelaText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight

@Composable
fun SettingsGroupHeader(title: String) {
    Text(
        text = title.uppercase(),
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 1.1.sp,
        color = VelaLabel,
        modifier = Modifier.padding(start = 6.dp, top = 18.dp, bottom = 8.dp),
    )
}

@Composable
fun SettingsGroupCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = VelaSurface,
        border = BorderStroke(1.dp, VelaBorder),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.Top,
            content = content,
        )
    }
}

@Composable
fun SettingsHairlineDivider() {
    HorizontalDivider(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 68.dp),
        thickness = 0.5.dp,
        color = VelaDividerColor,
    )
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
            .bounceClick(pressedScale = 0.97f, onClick = onClick)
            .padding(horizontal = 14.dp),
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
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }

        Spacer(Modifier.width(12.dp))

        Text(
            text = title,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = VelaText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        Spacer(Modifier.width(10.dp))

        Text(
            text = valueText,
            style = TextStyle(
                fontSize = 14.sp,
                color = VelaLabel,
                fontFeatureSettings = VELA_TNUM,
            ),
            maxLines = 1,
        )
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = VelaIdle,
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