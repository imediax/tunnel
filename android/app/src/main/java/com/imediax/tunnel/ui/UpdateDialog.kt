package com.imediax.tunnel.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.imediax.tunnel.theme.TunnelIcons
import com.imediax.tunnel.theme.TunnelRadius
import com.imediax.tunnel.theme.TunnelSpacing
import com.imediax.tunnel.theme.TunnelTheme
import com.imediax.tunnel.update.UpdateManifest

@Composable
internal fun UpdateAvailableDialog(
    manifest: UpdateManifest,
    isForced: Boolean,
    isDownloading: Boolean,
    progress: Float,
    statusLabel: String,
    needsUnknownSourcesPermission: Boolean,
    errorMessage: String?,
    canResetRelay: Boolean = false,
    onStartUpdate: () -> Unit,
    onOpenPermissionSettings: () -> Unit,
    onCancelDownload: () -> Unit = {},
    onResetRelay: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val accentDisplay = if (colors.isDark) colors.accentBright else colors.accentPrimary

    AlertDialog(
        onDismissRequest = { if (!isForced && !isDownloading) onDismiss() },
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
                Surface(
                    shape = CircleShape,
                    color = if (isForced) colors.warningSoft else colors.accentSoft,
                    border = BorderStroke(
                        1.dp,
                        (if (isForced) colors.warningPrimary else colors.accentPrimary).copy(alpha = 0.4f),
                    ),
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isForced) TunnelIcons.Shield else TunnelIcons.Refresh,
                            contentDescription = null,
                            tint = if (isForced) colors.warningPrimary else accentDisplay,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (isForced) {
                            "Required Update v${manifest.versionName}"
                        } else {
                            "Tunnel Update v${manifest.versionName}"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        letterSpacing = (-0.2).sp,
                    )
                    Text(
                        text = "Signed Release · Build ${manifest.versionCode}",
                        color = colors.textTertiary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md)) {
                Text(
                    text = if (isForced) {
                        "This version is no longer supported. Update now to keep connecting safely."
                    } else {
                        "A newer signed release (build ${manifest.versionCode}) is available and will be SHA-256 verified before install."
                    },
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                if (manifest.changelog.isNotBlank()) {
                    Surface(
                        color = colors.bgInset,
                        shape = RoundedCornerShape(TunnelRadius.control),
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = manifest.changelog,
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                Surface(
                    color = colors.bgInset,
                    shape = RoundedCornerShape(TunnelRadius.chip),
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "SHA-256: ${manifest.sha256.take(16)}…${manifest.sha256.takeLast(8)}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
                if (needsUnknownSourcesPermission) {
                    Surface(
                        color = colors.accentSoft,
                        shape = RoundedCornerShape(TunnelRadius.chip),
                        border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.38f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Allow \"Install unknown apps\" for Tunnel once in Android Settings, then return and tap Update Now.",
                            color = accentDisplay,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
                if (isDownloading) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            color = colors.accentPrimary,
                            trackColor = colors.bgInset,
                            strokeCap = StrokeCap.Round,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = statusLabel.ifBlank { "Downloading & verifying…" },
                            color = accentDisplay,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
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
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (needsUnknownSourcesPermission) {
                TunnelPrimaryButton(
                    text = "Allow Installs",
                    onClick = onOpenPermissionSettings,
                )
            } else {
                TunnelPrimaryButton(
                    text = "Update Now",
                    onClick = onStartUpdate,
                    isLoading = isDownloading,
                    loadingLabel = "Updating…",
                    leadingIcon = TunnelIcons.Refresh,
                )
            }
        },
        dismissButton = {
            if (isDownloading) {
                TextButton(onClick = onCancelDownload) {
                    Text("Cancel", color = colors.textSecondary, fontWeight = FontWeight.SemiBold)
                }
            } else if (!isForced) {
                TextButton(onClick = onDismiss) {
                    Text("Later", color = colors.textSecondary, fontWeight = FontWeight.SemiBold)
                }
            } else if (canResetRelay) {
                TextButton(onClick = onResetRelay) {
                    Text("Reset Relay", color = colors.textSecondary, fontWeight = FontWeight.SemiBold)
                }
            }
        },
    )
}
