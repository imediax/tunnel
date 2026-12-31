package com.imediax.tunnel.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.imediax.tunnel.theme.TunnelIcons
import com.imediax.tunnel.theme.TunnelRadius
import com.imediax.tunnel.theme.TunnelSpacing
import com.imediax.tunnel.theme.TunnelTheme

@Composable
internal fun JoinConfirmView(
    state: TunnelUiState,
    onPassphraseChange: (String) -> Unit,
    onSelectVanish: (Int) -> Unit,
    onConfirmJoin: () -> Unit,
    onCancel: () -> Unit,
) {
    val pending = state.pendingInvite ?: return
    val colors = TunnelTheme.colors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(TunnelSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(TunnelSpacing.lg),
    ) {
        BentoCard(
            highlighted = true,
            modifier = Modifier.fillMaxWidth(),
        ) {
            GlassPill(
                text = "Host public key fingerprint verified",
                icon = TunnelIcons.Shield,
                accentColor = colors.accentPrimary,
            )

            Text(
                text = "Join Private Burn Room",
                color = colors.textPrimary,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
            )

            Text(
                text = "Connecting atomically burns this one-time invite link so no third party can claim it.",
                color = colors.textSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )

            Surface(
                color = colors.bgInset,
                shape = RoundedCornerShape(TunnelRadius.control),
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(TunnelSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(TunnelSpacing.xs),
                ) {
                    TunnelSectionEyebrow(text = "RELAY ORIGIN")
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                    ) {
                        Icon(
                            imageVector = TunnelIcons.Link,
                            contentDescription = null,
                            tint = colors.accentSecondary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = pending.parsed.serverOrigin,
                            color = colors.textPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (pending.passphraseRequired) {
                HorizontalDivider(color = colors.borderSubtle, thickness = 1.dp)
                OutlinedTextField(
                    value = state.joinPassphrase,
                    onValueChange = onPassphraseChange,
                    label = { Text("Shared Room Passphrase (Required)") },
                    leadingIcon = {
                        Icon(
                            imageVector = TunnelIcons.Key,
                            contentDescription = null,
                            tint = colors.accentPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                    ),
                    shape = RoundedCornerShape(TunnelRadius.control),
                    colors = tunnelTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            HorizontalDivider(color = colors.borderSubtle, thickness = 1.dp)

            OptionChipRow(
                label = "Local Message Screen-Burn Timer",
                options = listOf(0 to "Off", 30 to "30s", 60 to "60s", 300 to "5m"),
                selected = state.joinVanishSeconds,
                onSelect = onSelectVanish,
            )

            Spacer(Modifier.height(TunnelSpacing.xs))

            TunnelPrimaryButton(
                text = "Connect Now",
                onClick = onConfirmJoin,
                enabled = !state.isBusy,
                isLoading = state.isBusy,
                loadingLabel = state.busyLabel.ifBlank { "Connecting…" },
                leadingIcon = TunnelIcons.Lock,
                modifier = Modifier.fillMaxWidth(),
            )

            TunnelSecondaryButton(
                text = "Cancel",
                onClick = onCancel,
                enabled = !state.isBusy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
