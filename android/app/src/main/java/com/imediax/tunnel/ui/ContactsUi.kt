package com.imediax.tunnel.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.imediax.tunnel.contacts.ContactCrypto
import com.imediax.tunnel.contacts.PairedContact
import com.imediax.tunnel.contacts.ParsedContactCard
import com.imediax.tunnel.contacts.VerifiedIncomingRing
import com.imediax.tunnel.security.generateQrBitmap
import com.imediax.tunnel.theme.TunnelIcons
import com.imediax.tunnel.theme.TunnelRadius
import com.imediax.tunnel.theme.TunnelSpacing
import com.imediax.tunnel.theme.TunnelTheme

@Composable
private fun ContactDialogHeader(
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    title: String,
) {
    val colors = TunnelTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(TunnelRadius.chip))
                .background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(19.dp),
            )
        }
        Text(
            text = title,
            color = colors.textPrimary,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun MyContactCardDialog(
    cardUrl: String,
    shortIdentity: String,
    pushReady: Boolean,
    addCodeDisplay: String,
    addCodeRemainingLabel: String,
    isGeneratingCode: Boolean,
    onCopyLink: () -> Unit,
    onShareCard: () -> Unit,
    onGenerateAddCode: () -> Unit,
    onCopyAddCode: () -> Unit,
    onRequestWipe: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val qrBitmap = remember(cardUrl) {
        if (cardUrl.isNotBlank()) generateQrBitmap(cardUrl, sizePx = 480) else null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(TunnelRadius.sheet),
        containerColor = colors.bgSurface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            ContactDialogHeader(
                icon = TunnelIcons.IdCard,
                iconTint = colors.accentPrimary,
                iconBg = colors.accentSoft,
                title = "My Contact Card",
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
            ) {
                Text(
                    text = "Let a trusted friend scan this once to ring you directly anytime. Keys stay in the URL fragment and never hit the server.",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )

                if (qrBitmap != null) {
                    // Always render an explicit high-contrast pure white quiet zone even in Dark Mode
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(TunnelRadius.card),
                        border = BorderStroke(1.dp, colors.borderSubtle),
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Tunnel Contact Card QR",
                            modifier = Modifier
                                .size(204.dp)
                                .padding(12.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        color = colors.bgInset,
                        shape = RoundedCornerShape(TunnelRadius.chip),
                        border = BorderStroke(1.dp, colors.borderSubtle),
                    ) {
                        Text(
                            text = "ID: $shortIdentity",
                            color = colors.textPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            letterSpacing = 0.6.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    Spacer(Modifier.width(TunnelSpacing.sm))
                    GlassPill(
                        text = if (pushReady) "FCM active" else "Syncing…",
                        dotColor = if (pushReady) colors.accentPrimary else colors.warningPrimary,
                        accentColor = if (pushReady) colors.accentPrimary else colors.warningPrimary,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TunnelSecondaryButton(
                        text = "Copy Link",
                        onClick = onCopyLink,
                        leadingIcon = TunnelIcons.Copy,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    )
                    TunnelPrimaryButton(
                        text = "Share",
                        onClick = onShareCard,
                        leadingIcon = TunnelIcons.Share,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    )
                }

                HorizontalDivider(color = colors.borderSubtle)

                if (addCodeDisplay.isNotBlank()) {
                    Surface(
                        color = colors.bgInset,
                        shape = RoundedCornerShape(TunnelRadius.control),
                        border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(TunnelSpacing.md),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(TunnelSpacing.xs),
                        ) {
                            TunnelSectionEyebrow("ONE-TIME ADD CODE")
                            Text(
                                text = addCodeDisplay,
                                color = colors.accentPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 22.sp,
                                letterSpacing = 1.4.sp,
                            )
                            Text(
                                text = "Expires in $addCodeRemainingLabel",
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                            )
                            TextButton(
                                onClick = onCopyAddCode,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            ) {
                                Icon(
                                    imageVector = TunnelIcons.Copy,
                                    contentDescription = null,
                                    tint = colors.accentPrimary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Copy Code",
                                    color = colors.accentPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                } else if (isGeneratingCode) {
                    TunnelPrimaryButton(
                        text = "Generate 10-Char Code (5m)",
                        onClick = {},
                        enabled = false,
                        isLoading = true,
                        loadingLabel = "Generating Code…",
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    TunnelSecondaryButton(
                        text = "Generate 10-Char Code (5m)",
                        onClick = onGenerateAddCode,
                        accentOutline = true,
                        leadingIcon = TunnelIcons.Key,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                TunnelDangerButton(
                    text = "Wipe Contacts & Identity",
                    onClick = onRequestWipe,
                    outlined = true,
                    leadingIcon = TunnelIcons.Trash,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "Done",
                    color = colors.accentPrimary,
                    fontWeight = FontWeight.Bold,
                )
            }
        },
    )
}

@Composable
internal fun AddContactDialog(
    pendingCard: ParsedContactCard?,
    isBusy: Boolean,
    errorMessage: String?,
    onScanQr: () -> Unit,
    onParseLink: (String) -> Unit,
    onLookupCode: (String) -> Unit,
    onSaveContact: (String) -> Unit,
    onClearPending: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    var linkDraft by remember { mutableStateOf("") }
    var codeDraft by remember { mutableStateOf("") }
    var nicknameDraft by remember(pendingCard) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        shape = RoundedCornerShape(TunnelRadius.sheet),
        containerColor = colors.bgSurface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            ContactDialogHeader(
                icon = TunnelIcons.UserPlus,
                iconTint = colors.accentPrimary,
                iconBg = colors.accentSoft,
                title = "Add Paired Contact",
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
            ) {
                if (pendingCard != null) {
                    Surface(
                        color = colors.bgInset,
                        shape = RoundedCornerShape(TunnelRadius.control),
                        border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(TunnelSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            GlassPill(
                                text = "Verified Contact Card",
                                icon = TunnelIcons.Check,
                                accentColor = colors.accentPrimary,
                            )
                            Text(
                                text = "ID: ${pendingCard.shortCode}",
                                color = colors.textPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp,
                            )
                            Text(
                                text = "Compare this short ID with your friend in person or by voice. (For them to see your name when you ring, share your My Card too.)",
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }

                    OutlinedTextField(
                        value = nicknameDraft,
                        onValueChange = { nicknameDraft = it.take(32) },
                        label = { Text("Local Nickname (never sent to server)") },
                        singleLine = true,
                        shape = RoundedCornerShape(TunnelRadius.control),
                        colors = tunnelTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    TextButton(
                        onClick = onClearPending,
                        enabled = !isBusy,
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Icon(
                            imageVector = TunnelIcons.Refresh,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Use a different card", color = colors.textSecondary, fontSize = 12.sp)
                    }
                } else {
                    TunnelSecondaryButton(
                        text = "Scan Contact QR Code",
                        onClick = onScanQr,
                        enabled = !isBusy,
                        accentOutline = true,
                        leadingIcon = TunnelIcons.QrCode,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    HorizontalDivider(color = colors.borderSubtle)

                    OutlinedTextField(
                        value = linkDraft,
                        onValueChange = { linkDraft = it.take(2048) },
                        label = { Text("Or paste contact card link (/c/#…)") },
                        leadingIcon = {
                            Icon(
                                imageVector = TunnelIcons.Link,
                                contentDescription = null,
                                tint = colors.textTertiary,
                                modifier = Modifier.size(17.dp),
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        shape = RoundedCornerShape(TunnelRadius.control),
                        colors = tunnelTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    TunnelSecondaryButton(
                        text = "Verify Card Link",
                        onClick = { onParseLink(linkDraft) },
                        enabled = !isBusy && linkDraft.isNotBlank(),
                        leadingIcon = TunnelIcons.Check,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    HorizontalDivider(color = colors.borderSubtle)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                    ) {
                        OutlinedTextField(
                            value = codeDraft,
                            onValueChange = {
                                codeDraft = it.uppercase()
                                    .filter { c -> c.isLetterOrDigit() || c == '-' }
                                    .take(13)
                            },
                            label = { Text("10-char add code") },
                            singleLine = true,
                            textStyle = LocalTextStyle.current.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                            shape = RoundedCornerShape(TunnelRadius.control),
                            colors = tunnelTextFieldColors(),
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = { onLookupCode(codeDraft) },
                            enabled = !isBusy && codeDraft.isNotBlank(),
                            shape = RoundedCornerShape(TunnelRadius.control),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.bgElevated,
                                contentColor = colors.accentPrimary,
                                disabledContainerColor = colors.bgInset,
                                disabledContentColor = colors.textTertiary,
                            ),
                            border = BorderStroke(
                                1.dp,
                                if (!isBusy && codeDraft.isNotBlank()) {
                                    colors.accentPrimary.copy(alpha = 0.5f)
                                } else {
                                    colors.borderSubtle
                                },
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                        ) {
                            Text("Look Up", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }

                if (isBusy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.accentPrimary,
                        )
                        Text("Working…", color = colors.accentPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }

                if (!errorMessage.isNullOrBlank()) {
                    Surface(
                        color = colors.dangerSoft,
                        shape = RoundedCornerShape(TunnelRadius.chip),
                        border = BorderStroke(1.dp, colors.dangerPrimary.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                        ) {
                            Icon(
                                imageVector = TunnelIcons.Warning,
                                contentDescription = null,
                                tint = colors.dangerPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = errorMessage,
                                color = colors.dangerPrimary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (pendingCard != null) {
                Button(
                    onClick = { onSaveContact(nicknameDraft) },
                    enabled = !isBusy && nicknameDraft.trim().isNotEmpty(),
                    shape = RoundedCornerShape(TunnelRadius.control),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentPrimary,
                        contentColor = colors.accentOnPrimary,
                        disabledContainerColor = colors.accentSoft,
                        disabledContentColor = colors.textTertiary,
                    ),
                ) {
                    Text("Save Contact", fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { if (!isBusy) onDismiss() }) {
                Text("Cancel", color = colors.textSecondary)
            }
        },
    )
}

@Composable
internal fun IncomingRingDialog(
    ring: VerifiedIncomingRing,
    onAccept: (saveNickname: String) -> Unit,
    onDecline: () -> Unit,
    onBlockSender: () -> Unit = {},
) {
    val colors = TunnelTheme.colors
    var saveNicknameDraft by remember(ring.ringId) { mutableStateOf("") }
    val canSaveSender = !ring.isKnownContact && ring.senderBoxPubB64u.isNotBlank()
    val shortCode = remember(ring.contact.mailboxId) {
        ContactCrypto.shortIdentityCode(ring.contact.mailboxId)
    }

    AlertDialog(
        onDismissRequest = onDecline,
        shape = RoundedCornerShape(TunnelRadius.sheet),
        containerColor = colors.bgSurface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            ContactDialogHeader(
                icon = if (ring.isKnownContact) TunnelIcons.Ring else TunnelIcons.Warning,
                iconTint = if (ring.isKnownContact) colors.accentPrimary else colors.warningPrimary,
                iconBg = if (ring.isKnownContact) colors.accentSoft else colors.warningSoft,
                title = if (ring.isKnownContact) "Incoming Tunnel Request" else "Unpaired Tunnel Request",
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md)) {
                Surface(
                    color = colors.bgInset,
                    shape = RoundedCornerShape(TunnelRadius.control),
                    border = BorderStroke(
                        1.dp,
                        if (ring.isKnownContact) {
                            colors.accentPrimary.copy(alpha = 0.45f)
                        } else {
                            colors.warningPrimary.copy(alpha = 0.5f)
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
                    ) {
                        ContactMonogramAvatar(
                            nickname = ring.contact.nickname,
                            mailboxId = ring.contact.mailboxId,
                            size = 42.dp,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = ring.contact.nickname,
                                color = if (ring.isKnownContact) colors.accentPrimary else colors.textPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (ring.isKnownContact) {
                                    "Verified signature · $shortCode"
                                } else {
                                    "Valid signature, not saved locally yet · $shortCode"
                                },
                                color = colors.textSecondary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            )
                        }
                    }
                }

                if (canSaveSender) {
                    OutlinedTextField(
                        value = saveNicknameDraft,
                        onValueChange = { saveNicknameDraft = it.take(32) },
                        label = { Text("Save sender locally (optional nickname)") },
                        singleLine = true,
                        shape = RoundedCornerShape(TunnelRadius.control),
                        colors = tunnelTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Text(
                    text = if (ring.isKnownContact) {
                        "Accepting joins a fresh forward-secret tunnel-v1 room immediately."
                    } else {
                        "Only accept if you expected this request. Always compare the 6-word Safety Code after joining."
                    },
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )

                TextButton(
                    onClick = onBlockSender,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Icon(
                        imageVector = TunnelIcons.Shield,
                        contentDescription = null,
                        tint = colors.dangerPrimary,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Block Sender",
                        color = colors.dangerPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onAccept(saveNicknameDraft.trim()) },
                shape = RoundedCornerShape(TunnelRadius.control),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentPrimary,
                    contentColor = colors.accentOnPrimary,
                ),
            ) {
                Text(
                    text = if (canSaveSender && saveNicknameDraft.isNotBlank()) "Accept & Save" else "Accept & Join",
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDecline) {
                Text(
                    text = "Decline",
                    color = colors.dangerPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
    )
}

@Composable
internal fun RemoveContactConfirmDialog(
    contact: PairedContact,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val shortCode = remember(contact.mailboxId) {
        ContactCrypto.shortIdentityCode(contact.mailboxId)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(TunnelRadius.sheet),
        containerColor = colors.bgSurface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            ContactDialogHeader(
                icon = TunnelIcons.Trash,
                iconTint = colors.dangerPrimary,
                iconBg = colors.dangerSoft,
                title = "Remove Contact?",
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md)) {
                Surface(
                    color = colors.bgInset,
                    shape = RoundedCornerShape(TunnelRadius.control),
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(TunnelSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
                    ) {
                        ContactMonogramAvatar(
                            nickname = contact.nickname,
                            mailboxId = contact.mailboxId,
                            size = 38.dp,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = contact.nickname,
                                color = colors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = shortCode,
                                color = colors.textSecondary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
                Text(
                    text = "Remove \"${contact.nickname}\" ($shortCode) from your local contact vault? You can re-add them later via QR or contact card.",
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = RoundedCornerShape(TunnelRadius.control),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.dangerPrimary,
                    contentColor = colors.dangerOnPrimary,
                ),
            ) {
                Text("Remove", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textSecondary)
            }
        },
    )
}

@Composable
internal fun WipeContactsConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = TunnelTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(TunnelRadius.sheet),
        containerColor = colors.bgSurface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            ContactDialogHeader(
                icon = TunnelIcons.Warning,
                iconTint = colors.dangerPrimary,
                iconBg = colors.dangerSoft,
                title = "Wipe Contacts & Identity?",
            )
        },
        text = {
            Surface(
                color = colors.dangerSoft,
                shape = RoundedCornerShape(TunnelRadius.control),
                border = BorderStroke(1.dp, colors.dangerPrimary.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "This permanently deletes your encrypted local contact list, rotates/destroys your Android Keystore identity key, and deletes your server mailbox + pending rings. You will need to re-pair contacts to ring again.",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(TunnelSpacing.md),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = RoundedCornerShape(TunnelRadius.control),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.dangerPrimary,
                    contentColor = colors.dangerOnPrimary,
                ),
            ) {
                Text("Wipe Forever", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textSecondary)
            }
        },
    )
}
