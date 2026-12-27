package com.velavpn.client.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.ui.theme.VelaColors

/**
 * Full-screen Emerald OLED backdrop with a subtle translucent emerald ring
 * anchored past the top-right corner. Non-interactive (pure drawBehind).
 */
@Composable
fun VelaOledBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VelaColors.BgOled)
            .drawBehind {
                val radiusPx = 155.dp.toPx()
                val center = Offset(
                    x = size.width - radiusPx * 0.28f,
                    y = radiusPx * 0.16f,
                )
                drawCircle(
                    color = VelaColors.AccentEmerald.copy(alpha = 0.07f),
                    radius = radiusPx,
                    center = center,
                )
                drawCircle(
                    color = VelaColors.AccentEmerald.copy(alpha = 0.16f),
                    radius = radiusPx,
                    center = center,
                    style = Stroke(width = 1.dp.toPx()),
                )
            },
        content = content,
    )
}

/**
 * Grouped card with 24.dp corners, SurfaceCard fill, and 1.dp BorderSubtle stroke.
 */
@Composable
fun VelaGroupedCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    containerColor: Color = VelaColors.SurfaceCard,
    borderColor: Color = VelaColors.BorderSubtle,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }

    Surface(
        modifier = modifier,
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .clip(shape)
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            interactionSource = interactionSource,
                            indication = ripple(color = VelaColors.AccentEmerald.copy(alpha = 0.16f)),
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onClick()
                            },
                        )
                    } else {
                        Modifier
                    },
                )
                .padding(contentPadding),
            content = content,
        )
    }
}

/**
 * 1.dp DividerHairline with 16.dp horizontal insets for rows inside VelaGroupedCard.
 */
@Composable
fun VelaGroupedDivider(
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 16.dp,
) {
    HorizontalDivider(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding),
        thickness = 1.dp,
        color = VelaColors.DividerHairline,
    )
}

/**
 * Compact non-uppercase section label rendered above a grouped card.
 */
@Composable
fun VelaSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        color = VelaColors.TextSecondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = 6.dp, bottom = 8.dp),
    )
}

/**
 * Clean borderless screen header with bold 28.sp title, optional circular back button,
 * and optional trailing action buttons.
 */
@Composable
fun VelaScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            VelaCircleIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Назад",
                iconTint = VelaColors.TextPrimary,
                size = 38.dp,
                iconSize = 19.dp,
                onClick = onBack,
            )
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text = title,
            color = VelaColors.TextPrimary,
            fontSize = if (onBack != null) 24.sp else 28.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

/**
 * 42.dp circular icon button with SurfaceCard fill, 1.dp BorderSubtle outline,
 * and emerald icon by default.
 */
@Composable
fun VelaCircleIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    size: Dp = 42.dp,
    iconSize: Dp = 20.dp,
    iconTint: Color = VelaColors.AccentEmerald,
    containerColor: Color = VelaColors.SurfaceCard,
    borderColor: Color = VelaColors.BorderSubtle,
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }

    Surface(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = iconTint.copy(alpha = 0.2f)),
                enabled = enabled && !loading,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(iconSize - 2.dp),
                    strokeWidth = 2.dp,
                    color = VelaColors.AccentEmerald,
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = if (enabled) iconTint else VelaColors.TextSecondary.copy(alpha = 0.45f),
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    }
}

/**
 * Pill chip for filters, protocols, sources, and User-Agent selectors.
 * Uses maxLines=1 and softWrap=false so labels stay crisp in horizontal scrollers.
 */
@Composable
fun VelaPillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    height: Dp = 40.dp,
    horizontalPadding: Dp = 16.dp,
) {
    val haptics = LocalHapticFeedback.current
    val container by animateColorAsState(
        targetValue = if (selected) VelaColors.AccentEmerald.copy(alpha = 0.08f) else VelaColors.SurfaceCard,
        animationSpec = tween(160),
        label = "pillChipBg",
    )
    val border by animateColorAsState(
        targetValue = if (selected) VelaColors.AccentEmerald else VelaColors.BorderSubtle,
        animationSpec = tween(160),
        label = "pillChipBorder",
    )
    val textColor by animateColorAsState(
        targetValue = when {
            !enabled -> VelaColors.TextSecondary.copy(alpha = 0.45f)
            selected -> VelaColors.AccentEmerald
            else -> VelaColors.TextPrimary
        },
        animationSpec = tween(160),
        label = "pillChipText",
    )

    Surface(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(50))
            .clickable(
                enabled = enabled,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        shape = RoundedCornerShape(50),
        color = container,
        border = BorderStroke(1.dp, border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = label,
                color = textColor,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                style = TextStyle(fontFeatureSettings = VELA_TNUM),
            )
        }
    }
}

/**
 * Custom 50x28.dp Emerald OLED switch without heavy Material 3 outline.
 */
@Composable
fun VelaSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val haptics = LocalHapticFeedback.current
    val trackWidth = 50.dp
    val trackHeight = 28.dp
    val thumbSize = 22.dp
    val thumbPadding = 3.dp

    val trackColor by animateColorAsState(
        targetValue = if (checked) VelaColors.AccentEmerald else VelaColors.SwitchOffTrack,
        animationSpec = tween(180),
        label = "velaSwitchTrack",
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) VelaColors.SwitchOnThumb else VelaColors.SwitchOffThumb,
        animationSpec = tween(180),
        label = "velaSwitchThumb",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) trackWidth - thumbSize - thumbPadding else thumbPadding,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 500f),
        label = "velaSwitchOffset",
    )
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .size(width = trackWidth, height = trackHeight)
            .clip(RoundedCornerShape(50))
            .background(if (enabled) trackColor else trackColor.copy(alpha = 0.45f))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Switch,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(!checked)
                },
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                .size(thumbSize)
                .clip(CircleShape)
                .background(thumbColor),
        )
    }
}

/**
 * Full-width solid emerald pill CTA (54.dp height, dark bold label).
 */
@Composable
fun VelaPrimaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    leadingIcon: ImageVector? = null,
    height: Dp = 54.dp,
) {
    val haptics = LocalHapticFeedback.current
    val bg = if (enabled) VelaColors.AccentEmerald else VelaColors.AccentEmerald.copy(alpha = 0.30f)
    val fg = if (enabled) VelaColors.TextOnAccent else VelaColors.TextOnAccent.copy(alpha = 0.6f)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(50))
            .clickable(
                enabled = enabled && !loading,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        shape = RoundedCornerShape(50),
        color = bg,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = VelaColors.TextOnAccent,
                )
                Spacer(Modifier.width(10.dp))
            } else if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(19.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                color = fg,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Secondary pill button with SurfaceCard fill and BorderSubtle outline.
 */
@Composable
fun VelaSecondaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = VelaColors.TextPrimary,
    borderColor: Color = VelaColors.BorderSubtle,
    leadingIcon: ImageVector? = null,
    height: Dp = 50.dp,
    horizontalPadding: Dp = 14.dp,
    fontSizeSp: Float = 14f,
) {
    val haptics = LocalHapticFeedback.current
    val fg = if (enabled) contentColor else contentColor.copy(alpha = 0.45f)

    Surface(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(50))
            .clickable(
                enabled = enabled,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        shape = RoundedCornerShape(50),
        color = VelaColors.SurfaceCard,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = text,
                color = fg,
                fontSize = fontSizeSp.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Pill search field without underline, SurfaceCard background and BorderSubtle outline.
 */
@Composable
fun VelaSearchPillField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    height: Dp = 48.dp,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        shape = RoundedCornerShape(50),
        color = VelaColors.SurfaceCard,
        border = BorderStroke(1.dp, VelaColors.BorderSubtle),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = VelaColors.TextSecondary,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.width(10.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        color = VelaColors.TextSecondary,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = VelaColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    cursorBrush = SolidColor(VelaColors.AccentEmerald),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (value.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Очистить",
                    tint = VelaColors.TextSecondary,
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .clickable { onValueChange("") },
                )
            }
        }
    }
}

/**
 * Key-value info row: secondary muted label on the left, primary medium value aligned right.
 */
@Composable
fun VelaKeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = VelaColors.TextPrimary,
    verticalPadding: Dp = 14.dp,
    horizontalPadding: Dp = 16.dp,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = VelaColors.TextSecondary,
            fontSize = 14.sp,
            modifier = Modifier.weight(0.45f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            color = valueColor,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            style = TextStyle(fontFeatureSettings = VELA_TNUM),
            modifier = Modifier.weight(0.55f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Dark rounded-square server flag badge (`SurfaceElevated`, `12.dp` radius):
 * displays the Unicode flag emoji (`20.sp`–`22.sp`) when resolved, or falls back
 * to a crisp monochrome 2-character code (`13.sp`, `SemiBold`, `TextPrimary`).
 */
@Composable
fun VelaServerFlagBadge(
    badge: BadgeInfo,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    cornerRadius: Dp = 12.dp,
    textColor: Color = VelaColors.TextPrimary,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(VelaColors.SurfaceElevated),
        contentAlignment = Alignment.Center,
    ) {
        val flag = badge.flagEmoji
        if (!flag.isNullOrBlank()) {
            Text(
                text = flag,
                fontSize = if (size >= 38.dp) 21.sp else 17.sp,
                maxLines = 1,
                softWrap = false,
            )
        } else {
            val cleanCode = badge.fallbackCode.trim().uppercase().take(2).ifBlank { "XX" }
            Text(
                text = cleanCode,
                color = textColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Monochrome rounded-square server code badge (e.g. FI, DE, FR, ES) on SurfaceElevated.
 */
@Composable
fun VelaServerCodeBadge(
    code: String,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    cornerRadius: Dp = 12.dp,
    textColor: Color = VelaColors.TextPrimary,
) {
    val cleanCode = code.trim().uppercase().take(2).ifBlank { "XX" }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(VelaColors.SurfaceElevated),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = cleanCode,
            color = textColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.4.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Compatibility alias delegating to [VelaServerCodeBadge].
 */
@Composable
fun VelaCountryBadge(
    code: String,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    cornerRadius: Dp = 12.dp,
    textColor: Color = VelaColors.TextPrimary,
) {
    VelaServerCodeBadge(
        code = code,
        modifier = modifier,
        size = size,
        cornerRadius = cornerRadius,
        textColor = textColor,
    )
}

private data class OledTabItem(
    val index: Int,
    val label: String,
    val tag: String,
)

private val VelaOledTabs = listOf(
    OledTabItem(0, "Главная", "nav_home"),
    OledTabItem(1, "Серверы", "nav_servers"),
    OledTabItem(2, "Настройки", "nav_settings"),
)

/**
 * Floating text-only pill bottom navigation bar with 3 tabs: Главная, Серверы, Настройки.
 */
@Composable
fun VelaFloatingBottomBar(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.Transparent,
                        VelaColors.BgOled.copy(alpha = 0.85f),
                        VelaColors.BgOled,
                    ),
                ),
            )
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 12.dp),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp),
            shape = RoundedCornerShape(50),
            color = VelaColors.SurfaceCard,
            border = BorderStroke(1.dp, VelaColors.BorderSubtle),
            shadowElevation = 16.dp,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
            ) {
                val count = VelaOledTabs.size
                val slotWidth = (maxWidth / count).coerceAtLeast(0.dp)
                val indicatorOffset by animateDpAsState(
                    targetValue = slotWidth * selectedTab.coerceIn(0, count - 1),
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
                    label = "oledNavPillOffset",
                )

                Box(
                    modifier = Modifier
                        .offset { IntOffset(indicatorOffset.roundToPx(), 0) }
                        .width(slotWidth)
                        .height(50.dp)
                        .clip(RoundedCornerShape(50))
                        .background(VelaColors.AccentEmeraldContainer),
                )

                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VelaOledTabs.forEach { tab ->
                        val selected = tab.index == selectedTab
                        val labelColor by animateColorAsState(
                            targetValue = if (selected) VelaColors.AccentEmerald else VelaColors.TextSecondary,
                            animationSpec = tween(160),
                            label = "oledTabText",
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp)
                                .clip(RoundedCornerShape(50))
                                .testTag(tab.tag)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelectTab(tab.index)
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = tab.label,
                                color = labelColor,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
