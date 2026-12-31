package com.imediax.tunnel.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.imediax.tunnel.theme.TunnelIcons
import com.imediax.tunnel.theme.TunnelRadius
import com.imediax.tunnel.theme.TunnelSpacing
import com.imediax.tunnel.theme.TunnelTheme

private enum class JoinInputTab {
    CODE,
    LINK,
}

@Composable
internal fun LobbyView(
    state: TunnelUiState,
    onSelectTtl: (Int) -> Unit,
    onSelectVanish: (Int) -> Unit,
    onSelectIdleBurn: (Int) -> Unit,
    onTogglePassphrase: (Boolean) -> Unit,
    onCreatePassphraseChange: (String) -> Unit,
    onCreateRoom: () -> Unit,
    onJoinInputChange: (String) -> Unit,
    onJoinLink: () -> Unit,
    onJoinCodeChange: (String) -> Unit,
    onJoinShortCode: () -> Unit,
    onScanQr: () -> Unit,
) {
    val colors = TunnelTheme.colors
    var activeJoinTab by rememberSaveable { mutableStateOf(JoinInputTab.CODE) }

    val ttlSummary = when (state.ttlSeconds) {
        900 -> "15m TTL"
        3600 -> "1h TTL"
        21600 -> "6h TTL"
        86400 -> "24h TTL"
        else -> "${state.ttlSeconds / 60}m TTL"
    }
    val vanishSummary = when (state.vanishSeconds) {
        0 -> "RAM-only"
        30 -> "30s burn"
        60 -> "60s burn"
        300 -> "5m burn"
        else -> "${state.vanishSeconds}s burn"
    }
    val atRoomLimit = state.activeRooms.size >= TunnelViewModel.MAX_CONCURRENT_ROOMS

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = TunnelSpacing.lg,
                end = TunnelSpacing.lg,
                top = TunnelSpacing.md,
                bottom = 104.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(TunnelSpacing.lg),
    ) {
        // 1. Compact Hero Header & Security Posture Strip
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
        ) {
            Text(
                text = "Ephemeral Encrypted Rooms",
                color = colors.textPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
            )
            Text(
                text = "Share a single-use link or pairing code. Messages live strictly in RAM and burn off the relay on delivery.",
                color = colors.textSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = TunnelSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassPill(
                    text = "E2EE P-256",
                    dotColor = colors.accentPrimary,
                    accentColor = colors.accentPrimary,
                )
                GlassPill(
                    text = "RAM-Only",
                    icon = TunnelIcons.Flame,
                )
                GlassPill(
                    text = "FLAG_SECURE",
                    icon = TunnelIcons.Shield,
                    accentColor = colors.accentSecondary,
                )
            }
        }

        // 2. 2-Column Quick-Action Bento Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
        ) {
            // Left: Highlighted "New Room" Hero Tile
            BentoCard(
                highlighted = true,
                contentPadding = PaddingValues(TunnelSpacing.lg),
                onClick = if (!state.isBusy && !atRoomLimit) onCreateRoom else null,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        color = colors.accentSoft,
                        shape = RoundedCornerShape(TunnelRadius.control),
                        border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.35f)),
                    ) {
                        Box(
                            modifier = Modifier.size(40.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (state.isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.accentPrimary,
                                )
                            } else {
                                Icon(
                                    imageVector = TunnelIcons.Plus,
                                    contentDescription = null,
                                    tint = colors.accentPrimary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                    GlassPill(
                        text = ttlSummary,
                        accentColor = colors.accentPrimary,
                    )
                }

                Spacer(Modifier.height(TunnelSpacing.md))

                Text(
                    text = "New Room",
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = if (state.usePassphrase) {
                        "$vanishSummary · Passphrase"
                    } else {
                        "Instant create · $vanishSummary"
                    },
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Right: Tactile "Scan QR" Tile
            BentoCard(
                highlighted = false,
                contentPadding = PaddingValues(TunnelSpacing.lg),
                onClick = if (!state.isBusy) onScanQr else null,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        color = colors.accentSecondarySoft,
                        shape = RoundedCornerShape(TunnelRadius.control),
                        border = BorderStroke(1.dp, colors.accentSecondary.copy(alpha = 0.35f)),
                    ) {
                        Box(
                            modifier = Modifier.size(40.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = TunnelIcons.QrCode,
                                contentDescription = null,
                                tint = colors.accentSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Icon(
                        imageVector = TunnelIcons.ChevronRight,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Spacer(Modifier.height(TunnelSpacing.md))

                Text(
                    text = "Scan QR",
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Scan room invite or pairing QR",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 3. "Room Configuration" Bento Card
        BentoCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TunnelSectionEyebrow(text = "ROOM CONFIGURATION")
                Icon(
                    imageVector = TunnelIcons.Lock,
                    contentDescription = null,
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(15.dp),
                )
            }

            OptionChipRow(
                label = "Room Lifetime (auto-burn)",
                options = listOf(900 to "15m", 3600 to "1h", 21600 to "6h", 86400 to "24h"),
                selected = state.ttlSeconds,
                onSelect = onSelectTtl,
            )

            OptionChipRow(
                label = "Message Screen-Burn Timer",
                options = listOf(0 to "Off", 30 to "30s", 60 to "60s", 300 to "5m"),
                selected = state.vanishSeconds,
                onSelect = onSelectVanish,
            )

            OptionChipRow(
                label = "Idle Auto-Burn Timer",
                options = listOf(0 to "Off", 300 to "5m", 900 to "15m", 1800 to "30m"),
                selected = state.idleBurnSeconds,
                onSelect = onSelectIdleBurn,
            )

            HorizontalDivider(color = colors.borderSubtle, thickness = 1.dp)

            Surface(
                color = colors.bgInset,
                shape = RoundedCornerShape(TunnelRadius.control),
                border = BorderStroke(
                    1.dp,
                    if (state.usePassphrase) colors.accentPrimary.copy(alpha = 0.4f) else colors.borderSubtle,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = TunnelSpacing.md, vertical = TunnelSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
                    ) {
                        Icon(
                            imageVector = TunnelIcons.Key,
                            contentDescription = null,
                            tint = if (state.usePassphrase) colors.accentPrimary else colors.textTertiary,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Shared Passphrase",
                                color = colors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "600k PBKDF2-SHA256 mixed into HKDF salt",
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            )
                        }
                        Switch(
                            checked = state.usePassphrase,
                            onCheckedChange = onTogglePassphrase,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = colors.accentOnPrimary,
                                checkedTrackColor = colors.accentPrimary,
                                uncheckedThumbColor = colors.textTertiary,
                                uncheckedTrackColor = colors.bgElevated,
                                uncheckedBorderColor = colors.borderSubtle,
                            ),
                        )
                    }

                    AnimatedVisibility(
                        visible = state.usePassphrase,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        OutlinedTextField(
                            value = state.createPassphrase,
                            onValueChange = onCreatePassphraseChange,
                            label = { Text("Enter shared passphrase") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                autoCorrectEnabled = false,
                            ),
                            shape = RoundedCornerShape(TunnelRadius.control),
                            colors = tunnelTextFieldColors(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = TunnelSpacing.xs),
                        )
                    }
                }
            }

            TunnelPrimaryButton(
                text = "Create Private Room",
                onClick = onCreateRoom,
                enabled = !state.isBusy && !atRoomLimit,
                isLoading = state.isBusy,
                loadingLabel = state.busyLabel.ifBlank { "Working…" },
                leadingIcon = TunnelIcons.Plus,
                modifier = Modifier.fillMaxWidth(),
            )
            if (atRoomLimit) {
                Text(
                    text = "Maximum of ${TunnelViewModel.MAX_CONCURRENT_ROOMS} open rooms reached. Burn a room or tap Burn All above.",
                    color = colors.warningPrimary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
        }

        // 4. Unified "Join Session" Bento Card with 2-Tab Segmented Toggle
        BentoCard(modifier = Modifier.fillMaxWidth()) {
            TunnelSectionEyebrow(text = "JOIN SESSION")

            Surface(
                color = colors.bgInset,
                shape = RoundedCornerShape(TunnelRadius.control),
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(TunnelSpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.xs),
                ) {
                    JoinSegmentedTab(
                        label = "10-Char Code",
                        icon = TunnelIcons.Key,
                        selected = activeJoinTab == JoinInputTab.CODE,
                        onClick = { activeJoinTab = JoinInputTab.CODE },
                        modifier = Modifier.weight(1f),
                    )
                    JoinSegmentedTab(
                        label = "Invite Link",
                        icon = TunnelIcons.Link,
                        selected = activeJoinTab == JoinInputTab.LINK,
                        onClick = { activeJoinTab = JoinInputTab.LINK },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            when (activeJoinTab) {
                JoinInputTab.CODE -> {
                    Text(
                        text = "Enter the host's one-time 10-character pairing code (5m validity).",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    OutlinedTextField(
                        value = state.joinCodeInput,
                        onValueChange = onJoinCodeChange,
                        label = { Text("10-char code (e.g. K7P4M-9X2NQ)") },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.sp,
                            fontSize = 15.sp,
                        ),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        shape = RoundedCornerShape(TunnelRadius.control),
                        colors = tunnelTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TunnelSecondaryButton(
                        text = "Pair with Code",
                        onClick = onJoinShortCode,
                        enabled = !state.isBusy &&
                            state.joinCodeInput.isNotBlank() &&
                            state.activeRooms.size < TunnelViewModel.MAX_CONCURRENT_ROOMS,
                        accentOutline = true,
                        leadingIcon = TunnelIcons.Key,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                JoinInputTab.LINK -> {
                    Text(
                        text = "Paste a single-use Tunnel invite link to verify the host key fingerprint before joining.",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    OutlinedTextField(
                        value = state.joinLinkInput,
                        onValueChange = onJoinInputChange,
                        label = { Text("Paste invite link (/r/…#jt=…)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        shape = RoundedCornerShape(TunnelRadius.control),
                        colors = tunnelTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TunnelSecondaryButton(
                        text = "Inspect & Join Link",
                        onClick = onJoinLink,
                        enabled = !state.isBusy &&
                            state.joinLinkInput.isNotBlank() &&
                            state.activeRooms.size < TunnelViewModel.MAX_CONCURRENT_ROOMS,
                        accentOutline = true,
                        leadingIcon = TunnelIcons.Link,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        Text(
            text = "Zero accounts · RAM-only · FLAG_SECURE active · Forward-secret tunnel-v1",
            color = colors.textTertiary,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = TunnelSpacing.xs),
        )
    }
}

@Composable
private fun JoinSegmentedTab(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = TunnelTheme.colors
    val shape = RoundedCornerShape(TunnelRadius.chip)
    Surface(
        color = if (selected) colors.accentSoft else Color.Transparent,
        shape = shape,
        border = if (selected) BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.45f)) else null,
        modifier = modifier
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TunnelSpacing.md, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colors.accentPrimary else colors.textSecondary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.size(TunnelSpacing.xs + 2.dp))
            Text(
                text = label,
                color = if (selected) colors.textPrimary else colors.textSecondary,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
