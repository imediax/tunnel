package com.imediax.tunnel.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.imediax.tunnel.theme.TunnelColors
import com.imediax.tunnel.theme.TunnelIcons
import com.imediax.tunnel.theme.TunnelRadius
import com.imediax.tunnel.theme.TunnelSpacing
import com.imediax.tunnel.theme.TunnelTheme

/** Subtle ambient radial aurora depth matching Obsidian Glass (Dark) & Alpine Porcelain (Light). */
internal fun Modifier.tunnelAmbientBackground(colors: TunnelColors): Modifier =
    this.drawBehind {
        drawRect(color = colors.bgCanvas)
        val maxDim = size.maxDimension.coerceAtLeast(1f)
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(colors.ambientGlowPrimary, Color.Transparent),
                center = Offset(size.width * 0.16f, size.height * 0.08f),
                radius = maxDim * 0.68f,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(colors.ambientGlowSecondary, Color.Transparent),
                center = Offset(size.width * 0.88f, size.height * 0.86f),
                radius = maxDim * 0.64f,
            ),
        )
    }

@Composable
internal fun BentoCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    containerColor: Color? = null,
    borderColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(18.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = TunnelTheme.colors
    val resolvedContainer = containerColor ?: when {
        highlighted -> if (colors.isDark) colors.bgElevated else colors.bgSurface
        else -> colors.bgSurfaceGlass
    }
    val resolvedBorder = borderColor ?: when {
        highlighted -> colors.accentPrimary.copy(alpha = if (colors.isDark) 0.42f else 0.36f)
        else -> colors.borderSubtle
    }
    val shape = RoundedCornerShape(TunnelRadius.bento)
    val shadow = if (colors.isDark) 0.dp else 2.dp

    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = shape,
            color = resolvedContainer,
            border = BorderStroke(1.dp, resolvedBorder),
            shadowElevation = shadow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
                content = content,
            )
        }
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = resolvedContainer,
            border = BorderStroke(1.dp, resolvedBorder),
            shadowElevation = shadow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
                content = content,
            )
        }
    }
}

@Composable
internal fun GlassPill(
    text: String,
    modifier: Modifier = Modifier,
    dotColor: Color? = null,
    accentColor: Color? = null,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
) {
    val colors = TunnelTheme.colors
    val containerColor = if (accentColor != null) {
        accentColor.copy(alpha = if (colors.isDark) 0.14f else 0.11f)
    } else {
        colors.bgSurfaceGlass
    }
    val borderColor = if (accentColor != null) {
        accentColor.copy(alpha = if (colors.isDark) 0.38f else 0.32f)
    } else {
        colors.borderSubtle
    }
    val contentColor = accentColor ?: colors.textSecondary
    val shape = RoundedCornerShape(TunnelRadius.pill)

    val pillContent: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(13.dp),
                )
            }
            Text(
                text = text,
                color = contentColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = shape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
        ) {
            pillContent()
        }
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
        ) {
            pillContent()
        }
    }
}

@Composable
internal fun TunnelSectionEyebrow(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = TunnelTheme.colors
    Text(
        text = text.uppercase(),
        color = colors.textTertiary,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.1.sp,
        modifier = modifier,
    )
}

@Composable
internal fun TunnelPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    loadingLabel: String = "Working…",
    leadingIcon: ImageVector? = null,
) {
    val colors = TunnelTheme.colors
    Button(
        onClick = onClick,
        enabled = enabled && !isLoading,
        shape = RoundedCornerShape(TunnelRadius.control),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.accentPrimary,
            contentColor = colors.accentOnPrimary,
            disabledContainerColor = colors.accentPrimary.copy(alpha = 0.42f),
            disabledContentColor = colors.accentOnPrimary.copy(alpha = 0.72f),
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        modifier = modifier,
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = colors.accentOnPrimary,
            )
            Spacer(Modifier.width(TunnelSpacing.sm))
            Text(
                text = loadingLabel,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(TunnelSpacing.sm))
            }
            Text(
                text = text,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun TunnelSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accentOutline: Boolean = false,
    leadingIcon: ImageVector? = null,
) {
    val colors = TunnelTheme.colors
    val container = if (accentOutline) colors.accentSoft else colors.bgElevated
    val border = if (accentOutline) {
        colors.accentPrimary.copy(alpha = if (colors.isDark) 0.52f else 0.45f)
    } else {
        colors.borderSubtle
    }
    val content = if (accentOutline) {
        if (colors.isDark) colors.accentBright else colors.accentPrimary
    } else {
        colors.textPrimary
    }

    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(TunnelRadius.control),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = container.copy(alpha = 0.5f),
            disabledContentColor = colors.textTertiary,
        ),
        border = BorderStroke(1.dp, if (enabled) border else colors.borderSubtle.copy(alpha = 0.5f)),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        modifier = modifier,
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.width(TunnelSpacing.sm))
        }
        Text(
            text = text,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun TunnelDangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    outlined: Boolean = false,
    leadingIcon: ImageVector? = null,
) {
    val colors = TunnelTheme.colors
    val shape = RoundedCornerShape(TunnelRadius.control)

    if (outlined) {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            shape = shape,
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = colors.dangerSoft,
                contentColor = colors.dangerPrimary,
                disabledContainerColor = colors.dangerSoft.copy(alpha = 0.45f),
                disabledContentColor = colors.dangerPrimary.copy(alpha = 0.5f),
            ),
            border = BorderStroke(
                1.dp,
                colors.dangerPrimary.copy(alpha = if (enabled) 0.46f else 0.25f),
            ),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            modifier = modifier,
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(TunnelSpacing.sm))
            }
            Text(
                text = text,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        Button(
            onClick = onClick,
            enabled = enabled,
            shape = shape,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.dangerPrimary,
                contentColor = colors.dangerOnPrimary,
                disabledContainerColor = colors.dangerPrimary.copy(alpha = 0.45f),
                disabledContentColor = colors.dangerOnPrimary.copy(alpha = 0.7f),
            ),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            modifier = modifier,
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(TunnelSpacing.sm))
            }
            Text(
                text = text,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun TunnelTopBar(
    inRoom: Boolean,
    activeTab: TunnelTab,
    remainingLabel: String,
    contactsCount: Int,
    activeRoomLabel: String = "",
    activeRoomsCount: Int = 0,
    onBrandClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onBurnClick: () -> Unit,
    onBurnAllClick: () -> Unit = {},
) {
    val colors = TunnelTheme.colors
    val subtitle = when {
        inRoom -> activeRoomLabel.ifBlank { "E2EE · RAM-Only" }
        activeTab == TunnelTab.CONTACTS -> if (contactsCount > 0) {
            "Paired Contacts · $contactsCount"
        } else {
            "Paired Contacts"
        }
        else -> if (activeRoomsCount > 0) {
            "$activeRoomsCount open ${if (activeRoomsCount == 1) "room" else "rooms"} · RAM-Only"
        } else {
            "Zero-Account · E2EE"
        }
    }

    Surface(
        color = colors.bgSurfaceGlass,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = TunnelSpacing.lg, vertical = TunnelSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (inRoom) 6.dp else 11.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(TunnelRadius.control))
                        .clickable(onClick = onBrandClick)
                        .padding(end = 6.dp, top = 2.dp, bottom = 2.dp),
                ) {
                    if (inRoom) {
                        Icon(
                            imageVector = TunnelIcons.ChevronLeft,
                            contentDescription = "Back to Rooms",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Surface(
                        color = colors.accentSoft,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            1.dp,
                            colors.accentPrimary.copy(alpha = if (colors.isDark) 0.4f else 0.3f),
                        ),
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = TunnelIcons.TunnelMark,
                                contentDescription = null,
                                tint = if (colors.isDark) colors.accentBright else colors.accentPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "Tunnel",
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            letterSpacing = (-0.3).sp,
                            lineHeight = 20.sp,
                        )
                        Text(
                            text = subtitle,
                            color = colors.textSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (inRoom) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                    ) {
                        if (remainingLabel.isNotBlank()) {
                            Surface(
                                color = colors.bgInset,
                                shape = RoundedCornerShape(TunnelRadius.pill),
                                border = BorderStroke(1.dp, colors.borderSubtle),
                            ) {
                                Text(
                                    text = remainingLabel,
                                    color = colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                        Surface(
                            onClick = onBurnClick,
                            shape = RoundedCornerShape(TunnelRadius.pill),
                            color = colors.dangerPrimary,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = TunnelIcons.Flame,
                                    contentDescription = null,
                                    tint = colors.dangerOnPrimary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "Burn",
                                    color = colors.dangerOnPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                    ) {
                        if (activeRoomsCount > 0) {
                            Surface(
                                onClick = onBurnAllClick,
                                shape = RoundedCornerShape(TunnelRadius.pill),
                                color = colors.dangerPrimary,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        imageVector = TunnelIcons.Flame,
                                        contentDescription = null,
                                        tint = colors.dangerOnPrimary,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = if (activeRoomsCount > 1) "Burn All ($activeRoomsCount)" else "Burn",
                                        color = colors.dangerOnPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        Surface(
                            onClick = onSettingsClick,
                            shape = RoundedCornerShape(TunnelRadius.control),
                            color = colors.bgElevated,
                            border = BorderStroke(1.dp, colors.borderSubtle),
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = TunnelIcons.Settings,
                                    contentDescription = "Settings",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = colors.borderSubtle, thickness = 1.dp)
        }
    }
}

@Composable
internal fun ActiveRoomsStrip(
    rooms: List<ActiveRoomSummary>,
    selectedRoomId: String?,
    inRoom: Boolean,
    canAddMore: Boolean,
    onSelectRoom: (String) -> Unit,
    onNewRoomClick: () -> Unit,
    onBurnAllPanic: () -> Unit,
) {
    if (rooms.isEmpty()) return
    val colors = TunnelTheme.colors
    var armed by remember { mutableStateOf(false) }

    LaunchedEffect(armed) {
        if (armed) {
            delay(3_000L)
            armed = false
        }
    }

    Surface(
        color = colors.bgInset,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = TunnelSpacing.md, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (room in rooms) {
                        val isActive = inRoom && room.roomId == selectedRoomId
                        val dotColor = when {
                            room.connectionState == ConnectionState.OFFLINE -> colors.dangerPrimary
                            !room.isPaired -> colors.warningPrimary
                            room.connectionState == ConnectionState.RECONNECTING -> colors.warningPrimary
                            else -> if (colors.isDark) colors.accentBright else colors.accentPrimary
                        }
                        Surface(
                            onClick = { onSelectRoom(room.roomId) },
                            shape = RoundedCornerShape(TunnelRadius.pill),
                            color = if (isActive) colors.accentSoft else colors.bgSurfaceGlass,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (isActive) colors.accentPrimary else colors.borderSubtle,
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(dotColor),
                                )
                                Text(
                                    text = room.label,
                                    color = if (isActive) colors.textPrimary else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = room.remainingLabel,
                                    color = colors.textTertiary,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                )
                                if (room.unreadCount > 0) {
                                    Surface(
                                        shape = RoundedCornerShape(TunnelRadius.pill),
                                        color = colors.accentPrimary,
                                    ) {
                                        Text(
                                            text = if (room.unreadCount > 99) "99+" else room.unreadCount.toString(),
                                            color = colors.accentOnPrimary,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (inRoom && canAddMore) {
                        Surface(
                            onClick = onNewRoomClick,
                            shape = RoundedCornerShape(TunnelRadius.pill),
                            color = colors.bgElevated,
                            border = BorderStroke(1.dp, colors.borderSubtle),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Icon(
                                    imageVector = TunnelIcons.Plus,
                                    contentDescription = "Open another room",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "New",
                                    color = colors.textSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }

                // Rapid 2-tap Panic Burn All button (no modal latency)
                val panicBg by animateColorAsState(
                    targetValue = if (armed) colors.dangerPrimary else colors.dangerSoft,
                    animationSpec = tween(160),
                    label = "PanicBg",
                )
                val panicBorder by animateColorAsState(
                    targetValue = if (armed) colors.dangerPrimary else colors.dangerPrimary.copy(alpha = 0.5f),
                    animationSpec = tween(160),
                    label = "PanicBorder",
                )
                val panicFg by animateColorAsState(
                    targetValue = if (armed) colors.dangerOnPrimary else colors.dangerPrimary,
                    animationSpec = tween(160),
                    label = "PanicFg",
                )
                Surface(
                    onClick = {
                        if (armed) {
                            armed = false
                            onBurnAllPanic()
                        } else {
                            armed = true
                        }
                    },
                    shape = RoundedCornerShape(TunnelRadius.pill),
                    color = panicBg,
                    border = BorderStroke(1.dp, panicBorder),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = TunnelIcons.Flame,
                            contentDescription = null,
                            tint = panicFg,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = when {
                                armed -> "Confirm All!"
                                rooms.size > 1 -> "Burn All (${rooms.size})"
                                else -> "Burn All"
                            },
                            color = panicFg,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
            HorizontalDivider(color = colors.borderSubtle, thickness = 1.dp)
        }
    }
}

@Composable
internal fun TunnelFloatingNavBar(
    activeTab: TunnelTab,
    contactsCount: Int,
    incomingRingsCount: Int,
    contactsEnabled: Boolean,
    activeRoomsCount: Int = 0,
    totalUnreadCount: Int = 0,
    onSelectTab: (TunnelTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = TunnelTheme.colors
    val rimColor = if (colors.isDark) colors.borderHighlight else colors.borderSubtle
    val elevation = if (colors.isDark) 14.dp else 10.dp

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(TunnelRadius.pill),
        color = colors.bgSurfaceGlass,
        border = BorderStroke(1.dp, rimColor),
        shadowElevation = elevation,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FloatingNavTabItem(
                label = "Rooms",
                icon = TunnelIcons.Rooms,
                isSelected = activeTab == TunnelTab.HOME,
                badgeCount = activeRoomsCount,
                hasAlertDot = totalUnreadCount > 0,
                onClick = { onSelectTab(TunnelTab.HOME) },
            )
            FloatingNavTabItem(
                label = "Contacts",
                icon = TunnelIcons.Contacts,
                isSelected = activeTab == TunnelTab.CONTACTS,
                badgeCount = if (contactsEnabled) contactsCount else 0,
                hasAlertDot = incomingRingsCount > 0,
                onClick = { onSelectTab(TunnelTab.CONTACTS) },
            )
        }
    }
}

@Composable
private fun FloatingNavTabItem(
    label: String,
    icon: ImageVector,
    isSelected: Boolean,
    badgeCount: Int,
    hasAlertDot: Boolean,
    onClick: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val activeAccent = if (colors.isDark) colors.accentBright else colors.accentPrimary
    val bgColor by animateColorAsState(
        targetValue = if (isSelected) colors.accentSoft else Color.Transparent,
        animationSpec = tween(durationMillis = 200),
        label = "NavTabBg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (isSelected) {
            colors.accentPrimary.copy(alpha = if (colors.isDark) 0.42f else 0.34f)
        } else {
            Color.Transparent
        },
        animationSpec = tween(durationMillis = 200),
        label = "NavTabBorder",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isSelected) activeAccent else colors.textSecondary,
        animationSpec = tween(durationMillis = 200),
        label = "NavTabContent",
    )

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(TunnelRadius.pill),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.semantics { selected = isSelected },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
                if (hasAlertDot) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(colors.dangerPrimary),
                    )
                }
            }
            Text(
                text = label,
                color = contentColor,
                fontSize = 13.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
            )
            if (badgeCount > 0) {
                Surface(
                    shape = RoundedCornerShape(TunnelRadius.pill),
                    color = if (isSelected) {
                        colors.accentPrimary.copy(alpha = if (colors.isDark) 0.25f else 0.18f)
                    } else {
                        colors.bgElevated
                    },
                ) {
                    Text(
                        text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                        color = if (isSelected) activeAccent else colors.textSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ErrorBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    Surface(
        color = colors.dangerSoft,
        shape = RoundedCornerShape(TunnelRadius.control),
        border = BorderStroke(1.dp, colors.dangerPrimary.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = TunnelSpacing.lg, vertical = TunnelSpacing.sm),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = TunnelIcons.Warning,
                contentDescription = null,
                tint = colors.dangerPrimary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                color = colors.textPrimary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.weight(1f),
            )
            Surface(
                onClick = onDismiss,
                shape = CircleShape,
                color = colors.dangerPrimary.copy(alpha = 0.14f),
                modifier = Modifier.size(28.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = TunnelIcons.Close,
                        contentDescription = "Dismiss error",
                        tint = colors.dangerPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun WarningNoticeBanner(
    message: String,
    onDismiss: (() -> Unit)? = null,
) {
    val colors = TunnelTheme.colors
    Surface(
        color = colors.warningSoft,
        shape = RoundedCornerShape(TunnelRadius.control),
        border = BorderStroke(1.dp, colors.warningPrimary.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = TunnelSpacing.md, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = TunnelIcons.Warning,
                contentDescription = null,
                tint = colors.warningPrimary,
                modifier = Modifier.size(17.dp),
            )
            Text(
                text = message,
                color = colors.textPrimary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.weight(1f),
            )
            if (onDismiss != null) {
                TextButton(
                    onClick = onDismiss,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = "OK",
                        color = colors.warningPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ConnectionStatusPill(connectionState: ConnectionState) {
    val colors = TunnelTheme.colors
    val (label, statusColor) = when (connectionState) {
        ConnectionState.CONNECTED -> "Connected" to (if (colors.isDark) colors.accentBright else colors.accentPrimary)
        ConnectionState.RECONNECTING -> "Reconnecting…" to colors.warningPrimary
        ConnectionState.OFFLINE -> "Offline" to colors.dangerPrimary
    }
    GlassPill(
        text = label,
        dotColor = statusColor,
        accentColor = statusColor,
    )
}

@Composable
internal fun OptionChipRow(
    label: String,
    options: List<Pair<Int, String>>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val colors = TunnelTheme.colors
    val activeAccent = if (colors.isDark) colors.accentBright else colors.accentPrimary

    Column(verticalArrangement = Arrangement.spacedBy(TunnelSpacing.sm)) {
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
        ) {
            for ((value, title) in options) {
                val isSelected = value == selected
                val bg by animateColorAsState(
                    targetValue = if (isSelected) colors.accentSoft else colors.bgInset,
                    animationSpec = tween(180),
                    label = "ChipBg",
                )
                val border by animateColorAsState(
                    targetValue = if (isSelected) colors.accentPrimary else colors.borderSubtle,
                    animationSpec = tween(180),
                    label = "ChipBorder",
                )
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) activeAccent else colors.textSecondary,
                    animationSpec = tween(180),
                    label = "ChipText",
                )
                Surface(
                    color = bg,
                    shape = RoundedCornerShape(TunnelRadius.chip),
                    border = BorderStroke(width = 1.dp, color = border),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(TunnelRadius.chip))
                        .clickable(role = Role.RadioButton) { onSelect(value) }
                        .semantics { this.selected = isSelected },
                ) {
                    Text(
                        text = title,
                        color = textColor,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun tunnelTextFieldColors(): TextFieldColors {
    val colors = TunnelTheme.colors
    return OutlinedTextFieldDefaults.colors(
        focusedTextColor = colors.textPrimary,
        unfocusedTextColor = colors.textPrimary,
        disabledTextColor = colors.textTertiary,
        focusedContainerColor = colors.bgInset,
        unfocusedContainerColor = colors.bgInset,
        disabledContainerColor = colors.bgInset.copy(alpha = 0.6f),
        focusedBorderColor = colors.accentPrimary,
        unfocusedBorderColor = colors.borderSubtle,
        disabledBorderColor = colors.borderSubtle.copy(alpha = 0.5f),
        focusedLabelColor = if (colors.isDark) colors.accentBright else colors.accentPrimary,
        unfocusedLabelColor = colors.textSecondary,
        focusedPlaceholderColor = colors.textTertiary,
        unfocusedPlaceholderColor = colors.textTertiary,
        focusedLeadingIconColor = if (colors.isDark) colors.accentBright else colors.accentPrimary,
        unfocusedLeadingIconColor = colors.textTertiary,
        focusedTrailingIconColor = colors.textSecondary,
        unfocusedTrailingIconColor = colors.textTertiary,
        cursorColor = colors.accentPrimary,
    )
}
