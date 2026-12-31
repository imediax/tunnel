package com.imediax.tunnel.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.imediax.tunnel.theme.TunnelIcons
import com.imediax.tunnel.theme.TunnelRadius
import com.imediax.tunnel.theme.TunnelSpacing
import com.imediax.tunnel.theme.TunnelTheme

@Composable
internal fun WaitingRoomView(
    state: TunnelUiState,
    notificationsActive: Boolean,
    onEnableNotifications: () -> Unit,
    onCopyInvite: () -> Unit,
    onShareInvite: () -> Unit,
    onGenerateShortCode: () -> Unit,
    onCopyShortCode: () -> Unit,
    onCancelBurn: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val isRinging = state.ringingContactName.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(TunnelSpacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(TunnelSpacing.lg),
    ) {
        // 1. Live Waiting / Ringing Status Bento Card
        BentoCard(
            highlighted = true,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
            ) {
                Surface(
                    color = colors.accentSoft,
                    shape = RoundedCornerShape(TunnelRadius.pill),
                    border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.4f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = colors.accentPrimary,
                        )
                        Text(
                            text = if (isRinging) {
                                "Ringing ${state.ringingContactName}…"
                            } else {
                                "Waiting for peer to join…"
                            },
                            color = colors.accentPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                        )
                    }
                }

                Text(
                    text = if (isRinging) {
                        "An end-to-end encrypted ring request was sent to ${state.ringingContactName}. They'll join this room when they tap Accept — or share the link/QR below as a backup."
                    } else {
                        "Share this single-use invite link or QR code. Once your peer connects, the link burns automatically."
                    },
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center,
                )

                if (notificationsActive) {
                    Surface(
                        color = colors.accentSoft,
                        shape = RoundedCornerShape(TunnelRadius.control),
                        border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = TunnelSpacing.md, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                        ) {
                            Icon(
                                imageVector = TunnelIcons.Bell,
                                contentDescription = null,
                                tint = colors.accentPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Running in background — you'll get a notification when your peer joins.",
                                color = colors.accentPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                } else {
                    TunnelSecondaryButton(
                        text = "Notify me when peer joins",
                        onClick = onEnableNotifications,
                        accentOutline = true,
                        leadingIcon = TunnelIcons.Bell,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 2. Single-Use Invite QR & Link Bento Card
        BentoCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TunnelSectionEyebrow(text = "SINGLE-USE INVITE")
                    GlassPill(
                        text = "Burns on Claim",
                        icon = TunnelIcons.Lock,
                        accentColor = colors.accentPrimary,
                    )
                }

                val qr = state.inviteQrBitmap
                if (qr != null) {
                    // Always keep a crisp pure-white quiet zone around the QR bitmap even in dark mode.
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(TunnelRadius.card),
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier.padding(vertical = TunnelSpacing.xs),
                    ) {
                        Image(
                            bitmap = qr.asImageBitmap(),
                            contentDescription = "Tunnel Invite QR Code",
                            modifier = Modifier
                                .size(220.dp)
                                .padding(12.dp),
                        )
                    }
                }

                Surface(
                    color = colors.bgInset,
                    shape = RoundedCornerShape(TunnelRadius.control),
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = state.inviteUrl,
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(TunnelSpacing.md),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
                ) {
                    TunnelPrimaryButton(
                        text = "Copy Link",
                        onClick = onCopyInvite,
                        leadingIcon = TunnelIcons.Copy,
                        modifier = Modifier.weight(1f),
                    )
                    TunnelSecondaryButton(
                        text = "Share",
                        onClick = onShareInvite,
                        leadingIcon = TunnelIcons.Share,
                        modifier = Modifier.weight(1f),
                    )
                }

                if (state.clipboardClearRemainingSec > 0) {
                    GlassPill(
                        text = "Clipboard auto-clears in ${state.clipboardClearRemainingSec}s",
                        dotColor = colors.accentPrimary,
                        accentColor = colors.accentPrimary,
                    )
                }
            }
        }

        // 3. One-Time 10-Char Pairing Code Bento Card
        BentoCard(
            contentPadding = PaddingValues(TunnelSpacing.lg),
            modifier = Modifier.fillMaxWidth(),
        ) {
            TunnelSectionEyebrow(text = "10-CHAR PAIRING CODE")

            if (state.shortCodeDisplay.isNotBlank()) {
                Surface(
                    color = colors.bgInset,
                    shape = RoundedCornerShape(TunnelRadius.control),
                    border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(TunnelSpacing.lg),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                    ) {
                        Text(
                            text = state.shortCodeDisplay,
                            color = colors.accentPrimary,
                            fontSize = 26.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.5.sp,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                        ) {
                            GlassPill(
                                text = if (state.shortCodeRemainingLabel.isNotBlank()) {
                                    "Expires in ${state.shortCodeRemainingLabel}"
                                } else {
                                    "Single-use · 5m max"
                                },
                                dotColor = colors.accentSecondary,
                            )
                        }
                        Spacer(Modifier.height(TunnelSpacing.xs))
                        TunnelSecondaryButton(
                            text = "Copy Code",
                            onClick = onCopyShortCode,
                            accentOutline = true,
                            leadingIcon = TunnelIcons.Copy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "Always compare the 6-word Safety Code after pairing.",
                            color = colors.textTertiary,
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                Text(
                    text = "Need to pair verbally or over another channel without sending a link? Generate a single-use zero-knowledge code.",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                TunnelSecondaryButton(
                    text = if (state.isGeneratingShortCode) "Generating code…" else "Generate 10-Char Pairing Code",
                    onClick = onGenerateShortCode,
                    enabled = !state.isGeneratingShortCode,
                    accentOutline = true,
                    leadingIcon = TunnelIcons.Key,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // 4. Cancel & Burn Room Action
        TunnelDangerButton(
            text = "Cancel & Burn Room",
            onClick = onCancelBurn,
            outlined = true,
            leadingIcon = TunnelIcons.Flame,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = TunnelSpacing.md),
        )
    }
}
