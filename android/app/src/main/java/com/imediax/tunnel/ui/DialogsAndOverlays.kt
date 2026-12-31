package com.imediax.tunnel.ui

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.imediax.tunnel.BuildConfig
import com.imediax.tunnel.security.generateQrBitmap
import com.imediax.tunnel.theme.ThemeMode
import com.imediax.tunnel.theme.TunnelIcons
import com.imediax.tunnel.theme.TunnelRadius
import com.imediax.tunnel.theme.TunnelSpacing
import com.imediax.tunnel.theme.TunnelTheme

@Composable
private fun DialogHeaderBadge(
    icon: ImageVector,
    tint: Color,
    containerColor: Color,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f)),
        modifier = Modifier.size(40.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun tunnelSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = TunnelTheme.colors.accentOnPrimary,
    checkedTrackColor = TunnelTheme.colors.accentPrimary,
    uncheckedThumbColor = TunnelTheme.colors.textSecondary,
    uncheckedTrackColor = TunnelTheme.colors.bgInset,
    uncheckedBorderColor = TunnelTheme.colors.borderSubtle,
)

@Composable
internal fun BurnedView(
    reason: String,
    onNewChat: () -> Unit,
) {
    val colors = TunnelTheme.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(TunnelSpacing.xxl),
        contentAlignment = Alignment.Center,
    ) {
        BentoCard(
            borderColor = colors.dangerPrimary.copy(alpha = 0.42f),
            contentPadding = PaddingValues(TunnelSpacing.xxl),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
            ) {
                Surface(
                    shape = CircleShape,
                    color = colors.dangerSoft,
                    border = BorderStroke(1.dp, colors.dangerPrimary.copy(alpha = 0.4f)),
                    modifier = Modifier.size(56.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = TunnelIcons.Flame,
                            contentDescription = null,
                            tint = colors.dangerPrimary,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
                Text(
                    text = "Room Burned",
                    color = colors.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                )
                Text(
                    text = reason,
                    color = colors.textSecondary,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(TunnelSpacing.xs))
                TunnelPrimaryButton(
                    text = "Start New Chat",
                    onClick = onNewChat,
                    leadingIcon = TunnelIcons.Plus,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
internal fun AppLockOverlay(
    modifier: Modifier = Modifier,
    errorMessage: String?,
    deviceLockAvailable: Boolean,
    onUnlockClick: () -> Unit,
    onDisableWhenUnavailable: () -> Unit,
) {
    val colors = TunnelTheme.colors
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(TunnelSpacing.xxl),
        contentAlignment = Alignment.Center,
    ) {
        BentoCard(
            highlighted = true,
            contentPadding = PaddingValues(TunnelSpacing.xxl),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
            ) {
                Surface(
                    shape = CircleShape,
                    color = colors.accentSoft,
                    border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.42f)),
                    modifier = Modifier.size(60.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = TunnelIcons.Lock,
                            contentDescription = null,
                            tint = if (colors.isDark) colors.accentBright else colors.accentPrimary,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
                Text(
                    text = "Tunnel Locked",
                    color = colors.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                )
                Text(
                    text = "Unlock with biometrics or your device PIN, pattern, or password to return to Tunnel.",
                    color = colors.textSecondary,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                )
                if (!errorMessage.isNullOrBlank()) {
                    Surface(
                        color = colors.dangerSoft,
                        shape = RoundedCornerShape(TunnelRadius.chip),
                        border = BorderStroke(1.dp, colors.dangerPrimary.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = errorMessage,
                            color = colors.dangerPrimary,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
                Spacer(Modifier.height(TunnelSpacing.xs))
                TunnelPrimaryButton(
                    text = "Unlock Tunnel",
                    onClick = onUnlockClick,
                    leadingIcon = TunnelIcons.Lock,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!deviceLockAvailable) {
                    TunnelSecondaryButton(
                        text = "Disable App Lock & Continue",
                        onClick = onDisableWhenUnavailable,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SafetyCodeDialog(
    safetyCode: String,
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val accentDisplay = if (colors.isDark) colors.accentBright else colors.accentPrimary
    val sasQrBitmap = remember(safetyCode) {
        if (safetyCode.isNotBlank()) {
            val sasPayload = "tunnel-sas:${safetyCode.split(" · ").joinToString("-")}"
            generateQrBitmap(sasPayload, sizePx = 420)
        } else {
            null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(TunnelRadius.sheet),
        containerColor = colors.bgSurface,
        tonalElevation = 0.dp,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DialogHeaderBadge(
                    icon = TunnelIcons.Shield,
                    tint = accentDisplay,
                    containerColor = colors.accentSoft,
                )
                Text(
                    text = "Verify Safety Code",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    letterSpacing = (-0.2).sp,
                )
            }
        },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
            ) {
                Text(
                    text = "Compare all 6 words out-of-band (voice or in person) with your peer. If every word matches, no MITM is intercepting your session.",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                Surface(
                    color = colors.bgInset,
                    shape = RoundedCornerShape(TunnelRadius.control),
                    border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = safetyCode,
                        color = accentDisplay,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                if (sasQrBitmap != null) {
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, colors.borderSubtle),
                    ) {
                        Image(
                            bitmap = sasQrBitmap.asImageBitmap(),
                            contentDescription = "In-person Safety Code QR",
                            modifier = Modifier
                                .size(160.dp)
                                .padding(10.dp),
                        )
                    }
                    Text(
                        text = "Public 6-word fingerprint QR (zero secrets) for quick in-person comparison.",
                        fontSize = 11.sp,
                        color = colors.textTertiary,
                        textAlign = TextAlign.Center,
                    )
                }
                Text(
                    text = "Derived from 5200x SHA-256 over HKDF(root, \"tunnel-v1-sas\") + room keys.",
                    fontSize = 11.sp,
                    color = colors.textTertiary,
                    textAlign = TextAlign.Center,
                )
            }
        },
        confirmButton = {
            TunnelPrimaryButton(
                text = "Verified",
                onClick = onDismiss,
                leadingIcon = TunnelIcons.Check,
            )
        },
    )
}

@Composable
internal fun UntrustedOriginDialog(
    defaultServerUrl: String,
    inviteServerOrigin: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val accentDisplay = if (colors.isDark) colors.accentBright else colors.accentPrimary
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(TunnelRadius.sheet),
        containerColor = colors.bgSurface,
        tonalElevation = 0.dp,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DialogHeaderBadge(
                    icon = TunnelIcons.Warning,
                    tint = colors.warningPrimary,
                    containerColor = colors.warningSoft,
                )
                Text(
                    text = "Unfamiliar Relay?",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "This invite link points to a different relay server than your configured default ($defaultServerUrl):",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                Surface(
                    color = colors.bgInset,
                    shape = RoundedCornerShape(TunnelRadius.chip),
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = inviteServerOrigin,
                        color = accentDisplay,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                Text(
                    text = "Only proceed if you trust the sender and this relay server.",
                    fontSize = 12.sp,
                    color = colors.textTertiary,
                )
            }
        },
        confirmButton = {
            TunnelPrimaryButton(
                text = "Inspect Invite",
                onClick = onConfirm,
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textSecondary, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

@Composable
internal fun BurnConfirmDialog(
    activeRoomLabel: String = "",
    totalActiveRooms: Int = 1,
    onConfirm: () -> Unit,
    onBurnAll: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val roomTitle = if (activeRoomLabel.isNotBlank()) "Burn $activeRoomLabel Forever?" else "Burn Room Forever?"
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(TunnelRadius.sheet),
        containerColor = colors.bgSurface,
        tonalElevation = 0.dp,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DialogHeaderBadge(
                    icon = TunnelIcons.Flame,
                    tint = colors.dangerPrimary,
                    containerColor = colors.dangerSoft,
                )
                Text(roomTitle, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md)) {
                Text(
                    text = "This immediately wipes ratchet keys and messages for this room from RAM and permanently deletes it on the server for both peers.",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                if (totalActiveRooms > 1) {
                    HorizontalDivider(color = colors.borderSubtle)
                    Text(
                        text = "You have $totalActiveRooms open rooms. Need an emergency wipe?",
                        fontSize = 12.sp,
                        color = colors.textTertiary,
                    )
                    TunnelDangerButton(
                        text = "Burn All $totalActiveRooms Rooms (Panic)",
                        onClick = onBurnAll,
                        outlined = true,
                        leadingIcon = TunnelIcons.Flame,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TunnelDangerButton(
                text = "Burn This Room",
                onClick = onConfirm,
                leadingIcon = TunnelIcons.Flame,
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textSecondary, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

@Composable
internal fun BurnAllConfirmDialog(
    roomCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val label = if (roomCount > 1) "Burn All $roomCount Rooms?" else "Burn Active Room?"
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(TunnelRadius.sheet),
        containerColor = colors.bgSurface,
        tonalElevation = 0.dp,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DialogHeaderBadge(
                    icon = TunnelIcons.Flame,
                    tint = colors.dangerPrimary,
                    containerColor = colors.dangerSoft,
                )
                Text(label, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        },
        text = {
            Text(
                text = "Emergency wipe: immediately destroys every open room's ratchet keys, drafts, and messages in RAM, clears the clipboard, and deletes all rooms from the relay.",
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
        },
        confirmButton = {
            TunnelDangerButton(
                text = if (roomCount > 1) "Burn All Now" else "Burn Now",
                onClick = onConfirm,
                leadingIcon = TunnelIcons.Flame,
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textSecondary, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

@Composable
private fun ThemeModeSelector(
    selectedMode: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
) {
    val colors = TunnelTheme.colors
    val activeAccent = if (colors.isDark) colors.accentBright else colors.accentPrimary
    val options = listOf(
        Triple(ThemeMode.SYSTEM, "System", TunnelIcons.AutoTheme),
        Triple(ThemeMode.DARK, "Dark", TunnelIcons.Moon),
        Triple(ThemeMode.LIGHT, "Light", TunnelIcons.Sun),
    )

    Column(verticalArrangement = Arrangement.spacedBy(TunnelSpacing.sm)) {
        TunnelSectionEyebrow(text = "Appearance")
        Surface(
            color = colors.bgInset,
            shape = RoundedCornerShape(TunnelRadius.control),
            border = BorderStroke(1.dp, colors.borderSubtle),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for ((mode, label, icon) in options) {
                    val isSelected = mode == selectedMode
                    val segmentBg by animateColorAsState(
                        targetValue = if (isSelected) {
                            if (colors.isDark) colors.accentSoft else colors.bgSurface
                        } else {
                            Color.Transparent
                        },
                        animationSpec = tween(180),
                        label = "ThemeSegBg",
                    )
                    val segmentBorder by animateColorAsState(
                        targetValue = if (isSelected) {
                            colors.accentPrimary.copy(alpha = if (colors.isDark) 0.45f else 0.35f)
                        } else {
                            Color.Transparent
                        },
                        animationSpec = tween(180),
                        label = "ThemeSegBorder",
                    )
                    val contentTint by animateColorAsState(
                        targetValue = if (isSelected) activeAccent else colors.textSecondary,
                        animationSpec = tween(180),
                        label = "ThemeSegTint",
                    )

                    Surface(
                        color = segmentBg,
                        shape = RoundedCornerShape(TunnelRadius.chip),
                        border = BorderStroke(1.dp, segmentBorder),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(TunnelRadius.chip))
                            .clickable(role = Role.RadioButton) { onSelect(mode) }
                            .semantics { selected = isSelected },
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 9.dp, horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = contentTint,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = label,
                                color = contentTint,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsDialog(
    serverUrl: String,
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    appLockEnabled: Boolean,
    deviceLockAvailable: Boolean,
    notificationsEnabled: Boolean,
    hasNotificationPermission: Boolean,
    notificationPermissionDenied: Boolean,
    isCheckingForUpdate: Boolean,
    updateCheckNotice: String?,
    contactsEnabled: Boolean,
    allowUnpairedRings: Boolean,
    blockedSendersCount: Int = 0,
    onSelectThemeMode: (ThemeMode) -> Unit = {},
    onToggleAppLock: (Boolean) -> Unit,
    onToggleNotifications: (Boolean) -> Unit,
    onToggleAllowUnpairedRings: (Boolean) -> Unit,
    onClearBlockedSenders: () -> Unit = {},
    onCheckForUpdates: () -> Unit,
    onRequestWipeContacts: () -> Unit,
    onSaveServerUrl: (String) -> String?,
    onResetServerUrl: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val accentDisplay = if (colors.isDark) colors.accentBright else colors.accentPrimary
    var draftUrl by remember(serverUrl) { mutableStateOf(serverUrl) }
    var urlError by remember { mutableStateOf<String?>(null) }

    val notificationsActive = notificationsEnabled && hasNotificationPermission
    val notificationSubtitle = when {
        notificationPermissionDenied ->
            "Permission denied. Enable notifications in Android Settings."
        notificationsEnabled && !hasNotificationPermission ->
            "Notifications disabled in Android Settings."
        else ->
            "Generic alerts only — no message text, sender, or room ID"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(TunnelRadius.sheet),
        containerColor = colors.bgSurface,
        tonalElevation = 0.dp,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DialogHeaderBadge(
                    icon = TunnelIcons.Settings,
                    tint = accentDisplay,
                    containerColor = colors.accentSoft,
                )
                Text(
                    text = "Tunnel Settings",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ThemeModeSelector(
                    selectedMode = themeMode,
                    onSelect = onSelectThemeMode,
                )

                HorizontalDivider(color = colors.borderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = TunnelSpacing.sm),
                    ) {
                        Text(
                            text = "Biometric / PIN App Lock",
                            color = colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                        )
                        Text(
                            text = if (deviceLockAvailable) {
                                "Require unlock when returning from background"
                            } else {
                                "Configure a screen lock in Android Settings first"
                            },
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                        )
                    }
                    Switch(
                        checked = appLockEnabled,
                        enabled = deviceLockAvailable || appLockEnabled,
                        onCheckedChange = onToggleAppLock,
                        colors = tunnelSwitchColors(),
                    )
                }

                HorizontalDivider(color = colors.borderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = TunnelSpacing.sm),
                    ) {
                        Text(
                            text = "Message Notifications",
                            color = colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                        )
                        Text(
                            text = notificationSubtitle,
                            color = if (notificationPermissionDenied || (notificationsEnabled && !hasNotificationPermission)) {
                                colors.dangerPrimary
                            } else {
                                colors.textSecondary
                            },
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                        )
                    }
                    Switch(
                        checked = notificationsActive,
                        onCheckedChange = onToggleNotifications,
                        colors = tunnelSwitchColors(),
                    )
                }

                HorizontalDivider(color = colors.borderSubtle)

                Surface(
                    color = colors.bgInset,
                    shape = RoundedCornerShape(TunnelRadius.chip),
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = TunnelIcons.Shield,
                            contentDescription = null,
                            tint = accentDisplay,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Screenshot Protection (FLAG_SECURE)",
                                color = colors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                            )
                            Text(
                                text = "Always active to block screenshots, screen recording, and Recents thumbnails.",
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            )
                        }
                    }
                }

                HorizontalDivider(color = colors.borderSubtle)

                OutlinedTextField(
                    value = draftUrl,
                    onValueChange = {
                        draftUrl = it
                        urlError = null
                    },
                    label = { Text("Relay Server URL") },
                    singleLine = true,
                    shape = RoundedCornerShape(TunnelRadius.control),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                    ),
                    colors = tunnelTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (urlError != null) {
                    Text(urlError!!, color = colors.dangerPrimary, fontSize = 12.sp)
                }
                if (draftUrl != BuildConfig.DEFAULT_BASE_URL) {
                    TextButton(
                        onClick = {
                            onResetServerUrl()
                            draftUrl = BuildConfig.DEFAULT_BASE_URL
                            urlError = null
                        },
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Text(
                            text = "Reset to ${BuildConfig.DEFAULT_BASE_URL}",
                            color = accentDisplay,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                HorizontalDivider(color = colors.borderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "App Version v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                            color = colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                        )
                        Text(
                            text = updateCheckNotice ?: "SHA-256 verified self-updates from relay",
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                        )
                    }
                    TextButton(
                        onClick = onCheckForUpdates,
                        enabled = !isCheckingForUpdate,
                    ) {
                        Text(
                            text = if (isCheckingForUpdate) "Checking…" else "Check",
                            color = accentDisplay,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                        )
                    }
                }

                if (contactsEnabled) {
                    HorizontalDivider(color = colors.borderSubtle)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = TunnelSpacing.sm),
                        ) {
                            Text(
                                text = "Allow Unpaired Rings",
                                color = colors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                            )
                            Text(
                                text = "Ring even if you haven't saved the sender back yet (shows Unpaired badge)",
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            )
                        }
                        Switch(
                            checked = allowUnpairedRings,
                            onCheckedChange = onToggleAllowUnpairedRings,
                            colors = tunnelSwitchColors(),
                        )
                    }

                    if (blockedSendersCount > 0) {
                        HorizontalDivider(color = colors.borderSubtle)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Blocked Ring Senders ($blockedSendersCount)",
                                    color = colors.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                )
                                Text(
                                    text = "Clear local blocklist to receive rings from blocked keys again",
                                    color = colors.textSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                )
                            }
                            TextButton(onClick = onClearBlockedSenders) {
                                Text(
                                    text = "Clear",
                                    color = accentDisplay,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = colors.borderSubtle)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Paired Contacts Vault",
                                color = colors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                            )
                            Text(
                                text = "Wipe saved contacts, identity key & server mailbox",
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            )
                        }
                        TextButton(onClick = onRequestWipeContacts) {
                            Text(
                                text = "Wipe",
                                color = colors.dangerPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TunnelPrimaryButton(
                text = "Save",
                onClick = {
                    val err = onSaveServerUrl(draftUrl)
                    if (err == null) {
                        onDismiss()
                    } else {
                        urlError = err
                    }
                },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = colors.textSecondary, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

@Composable
internal fun RelaySwitchConfirmDialog(
    currentUrl: String,
    targetUrl: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(TunnelRadius.sheet),
        containerColor = colors.bgSurface,
        tonalElevation = 0.dp,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DialogHeaderBadge(
                    icon = TunnelIcons.Warning,
                    tint = colors.warningPrimary,
                    containerColor = colors.warningSoft,
                )
                Text("Switch Relay Server?", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Switching from $currentUrl to $targetUrl will delete your mailbox on the current relay and re-register your paired-contacts identity on the new relay.",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                Surface(
                    color = colors.dangerSoft,
                    shape = RoundedCornerShape(TunnelRadius.chip),
                    border = BorderStroke(1.dp, colors.dangerPrimary.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Only switch to a relay server you trust.",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.dangerPrimary,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        },
        confirmButton = {
            TunnelPrimaryButton(
                text = "Switch Relay",
                onClick = onConfirm,
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textSecondary, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

@Composable
internal fun PhotoViewerDialog(
    bitmap: Bitmap,
    caption: String,
    onDismiss: () -> Unit,
) {
    if (bitmap.isRecycled) {
        onDismiss()
        return
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xEB05080F))
                .clickable(onClick = onDismiss)
                .padding(TunnelSpacing.lg),
        ) {
            Surface(
                color = Color(0x99161E2E),
                shape = CircleShape,
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(44.dp),
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Icon(
                        imageVector = TunnelIcons.Close,
                        contentDescription = "Close encrypted photo",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "Encrypted photo fullscreen",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(14.dp)),
                )
                if (caption.isNotBlank()) {
                    Text(
                        text = caption,
                        color = Color.White,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = TunnelSpacing.md),
                    )
                }
                Text(
                    text = "RAM-only · EXIF stripped · zero disk save",
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
