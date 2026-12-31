package com.imediax.tunnel.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.imediax.tunnel.contacts.ContactCrypto
import com.imediax.tunnel.contacts.PairedContact
import com.imediax.tunnel.theme.TunnelColors
import com.imediax.tunnel.theme.TunnelIcons
import com.imediax.tunnel.theme.TunnelRadius
import com.imediax.tunnel.theme.TunnelSpacing
import com.imediax.tunnel.theme.TunnelTheme

@Composable
internal fun ContactsScreen(
    state: TunnelUiState,
    hasNotificationPermission: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onEnableContacts: () -> Unit,
    onEnableNotifications: () -> Unit,
    onOpenMyCard: () -> Unit,
    onOpenAddContact: () -> Unit,
    onRingContact: (PairedContact) -> Unit,
    onRemoveContact: (PairedContact) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val isBusy = state.isBusy || state.isContactsBusy

    if (!state.contactsEnabled) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = TunnelSpacing.lg,
                end = TunnelSpacing.lg,
                top = TunnelSpacing.md,
                bottom = 104.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(TunnelSpacing.lg),
        ) {
            item(key = "opt_in_hero") {
                ContactsOptInHeroCard(
                    isBusy = isBusy,
                    onEnableContacts = onEnableContacts,
                )
            }
        }
        return
    }

    val trimmedQuery = state.contactSearchQuery.trim()
    val normalizedQuery = remember(trimmedQuery) { trimmedQuery.replace("-", "") }
    val filteredContacts = remember(state.contacts, trimmedQuery, normalizedQuery) {
        if (trimmedQuery.isEmpty()) {
            state.contacts
        } else {
            state.contacts.filter { contact ->
                val shortCode = ContactCrypto.shortIdentityCode(contact.mailboxId)
                contact.nickname.contains(trimmedQuery, ignoreCase = true) ||
                    shortCode.contains(trimmedQuery, ignoreCase = true) ||
                    (normalizedQuery.isNotEmpty() &&
                        shortCode.replace("-", "").contains(normalizedQuery, ignoreCase = true))
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = TunnelSpacing.lg,
            end = TunnelSpacing.lg,
            top = TunnelSpacing.md,
            bottom = 104.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
    ) {
        item(key = "identity_reachability") {
            IdentityReachabilityCard(
                shortIdentity = state.myShortIdentity,
                pushReady = state.contactPushReady,
                hasNotificationPermission = hasNotificationPermission,
                isBusy = isBusy,
                onEnableNotifications = onEnableNotifications,
                onOpenMyCard = onOpenMyCard,
                onOpenAddContact = onOpenAddContact,
            )
        }

        item(key = "search_bar") {
            Column(verticalArrangement = Arrangement.spacedBy(TunnelSpacing.sm)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TunnelSectionEyebrow("PAIRED CONTACTS")
                    val badgeLabel = if (trimmedQuery.isNotEmpty() && state.contacts.isNotEmpty()) {
                        "${filteredContacts.size} of ${state.contacts.size}"
                    } else {
                        "${state.contacts.size} ${if (state.contacts.size == 1) "contact" else "contacts"}"
                    }
                    GlassPill(
                        text = badgeLabel,
                        accentColor = if (state.contacts.isNotEmpty()) colors.accentPrimary else null,
                    )
                }

                OutlinedTextField(
                    value = state.contactSearchQuery,
                    onValueChange = { onSearchQueryChange(it.take(64)) },
                    placeholder = {
                        Text(
                            text = "Search by name or short ID…",
                            color = colors.textTertiary,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = TunnelIcons.Search,
                            contentDescription = "Search contacts",
                            tint = colors.textTertiary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon = if (state.contactSearchQuery.isNotEmpty()) {
                        {
                            IconButton(onClick = { onSearchQueryChange("") }) {
                                Icon(
                                    imageVector = TunnelIcons.Close,
                                    contentDescription = "Clear search",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(TunnelRadius.control),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    colors = tunnelTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (state.contacts.isEmpty()) {
            item(key = "empty_contacts") {
                EmptyContactsStateCard(
                    isBusy = isBusy,
                    onOpenAddContact = onOpenAddContact,
                )
            }
        } else if (filteredContacts.isEmpty()) {
            item(key = "no_search_matches") {
                NoSearchResultsCard(
                    query = trimmedQuery,
                    onClearSearch = { onSearchQueryChange("") },
                )
            }
        } else {
            items(
                items = filteredContacts,
                key = { it.mailboxId },
            ) { contact ->
                val isRingingThis = state.isContactsBusy && state.ringingContactName == contact.nickname
                ContactProfileCard(
                    contact = contact,
                    isBusy = isBusy,
                    isRinging = isRingingThis,
                    onRing = { onRingContact(contact) },
                    onRemove = { onRemoveContact(contact) },
                )
            }
        }

        item(key = "security_footer") {
            ContactsSecurityFooterCard(
                allowUnpairedRings = state.allowUnpairedRings,
                blockedSendersCount = state.blockedSendersCount,
                onOpenSettings = onOpenSettings,
            )
        }
    }
}

@Composable
private fun ContactsOptInHeroCard(
    isBusy: Boolean,
    onEnableContacts: () -> Unit,
) {
    val colors = TunnelTheme.colors
    BentoCard(
        highlighted = true,
        contentPadding = PaddingValues(TunnelSpacing.xl),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Box(modifier = Modifier.size(60.dp)) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(TunnelRadius.card))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(colors.accentSoft, colors.accentSecondarySoft),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        color = Color.Transparent,
                        shape = RoundedCornerShape(TunnelRadius.card),
                        border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = TunnelIcons.Contacts,
                                contentDescription = null,
                                tint = colors.accentPrimary,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
                Surface(
                    color = colors.accentPrimary,
                    shape = CircleShape,
                    border = BorderStroke(2.dp, colors.bgSurface),
                    modifier = Modifier
                        .size(24.dp)
                        .align(Alignment.BottomEnd),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = TunnelIcons.Shield,
                            contentDescription = null,
                            tint = colors.accentOnPrimary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }

            GlassPill(
                text = "Zero-Knowledge",
                icon = TunnelIcons.Shield,
                accentColor = colors.accentPrimary,
            )
        }

        Spacer(Modifier.height(TunnelSpacing.md))

        TunnelSectionEyebrow("OPT-IN DIRECT RING")
        Spacer(Modifier.height(TunnelSpacing.xs))
        Text(
            text = "Paired Contacts",
            color = colors.textPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
        )
        Spacer(Modifier.height(TunnelSpacing.sm))
        Text(
            text = "Pair once with a friend's QR or 10-char code to ring them into a fresh forward-secret room with zero texting.",
            color = colors.textSecondary,
            fontSize = 14.sp,
            lineHeight = 21.sp,
        )

        Spacer(Modifier.height(TunnelSpacing.lg))

        Column(verticalArrangement = Arrangement.spacedBy(TunnelSpacing.sm)) {
            ZeroKnowledgeHighlightRow(
                icon = TunnelIcons.Lock,
                accent = colors.accentPrimary,
                accentSoft = colors.accentSoft,
                title = "Hardware Keystore vault",
                subtitle = "Keys & local nicknames stay encrypted inside Android Keystore.",
            )
            ZeroKnowledgeHighlightRow(
                icon = TunnelIcons.Ring,
                accent = colors.accentSecondary,
                accentSoft = colors.accentSecondarySoft,
                title = "Signed FCM Direct Ring",
                subtitle = "Sealed, signed room invites — relay servers see zero plaintext.",
            )
            ZeroKnowledgeHighlightRow(
                icon = TunnelIcons.Flame,
                accent = colors.warningPrimary,
                accentSoft = colors.warningSoft,
                title = "100% RAM-only chats",
                subtitle = "Conversations & ratchet keys never hit disk and vanish on burn.",
            )
        }

        Spacer(Modifier.height(TunnelSpacing.xl))

        TunnelPrimaryButton(
            text = "Enable Paired Contacts",
            onClick = onEnableContacts,
            enabled = !isBusy,
            isLoading = isBusy,
            loadingLabel = "Initializing vault…",
            leadingIcon = TunnelIcons.UserPlus,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(TunnelSpacing.md))

        Text(
            text = "Optional & reversible — wipe your encrypted vault and server mailbox permanently anytime.",
            color = colors.textTertiary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ZeroKnowledgeHighlightRow(
    icon: ImageVector,
    accent: Color,
    accentSoft: Color,
    title: String,
    subtitle: String,
) {
    val colors = TunnelTheme.colors
    Surface(
        color = colors.bgInset,
        shape = RoundedCornerShape(TunnelRadius.control),
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = TunnelSpacing.md, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(TunnelRadius.chip))
                    .background(accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = subtitle,
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
        }
    }
}

@Composable
private fun IdentityReachabilityCard(
    shortIdentity: String,
    pushReady: Boolean,
    hasNotificationPermission: Boolean,
    isBusy: Boolean,
    onEnableNotifications: () -> Unit,
    onOpenMyCard: () -> Unit,
    onOpenAddContact: () -> Unit,
) {
    val colors = TunnelTheme.colors
    BentoCard(
        highlighted = true,
        contentPadding = PaddingValues(TunnelSpacing.lg),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TunnelSectionEyebrow("YOUR IDENTITY")
                Surface(
                    color = colors.bgInset,
                    shape = RoundedCornerShape(TunnelRadius.chip),
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier
                        .clip(RoundedCornerShape(TunnelRadius.chip))
                        .clickable(enabled = !isBusy, onClick = onOpenMyCard),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = TunnelIcons.IdCard,
                            contentDescription = null,
                            tint = colors.accentPrimary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = shortIdentity.ifBlank { "SYNCING" },
                            color = colors.textPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            letterSpacing = 0.8.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.width(TunnelSpacing.sm))

            GlassPill(
                text = if (pushReady) "Push Ready" else "Syncing…",
                dotColor = if (pushReady) colors.accentPrimary else colors.warningPrimary,
                accentColor = if (pushReady) colors.accentPrimary else colors.warningPrimary,
            )
        }

        if (!hasNotificationPermission) {
            Spacer(Modifier.height(TunnelSpacing.md))
            Surface(
                color = colors.dangerSoft,
                shape = RoundedCornerShape(TunnelRadius.control),
                border = BorderStroke(1.dp, colors.dangerPrimary.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(TunnelRadius.control))
                    .clickable(onClick = onEnableNotifications),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = TunnelSpacing.md, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(colors.dangerPrimary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = TunnelIcons.Bell,
                            contentDescription = null,
                            tint = colors.dangerPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Notifications disabled",
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Enable notifications to receive incoming rings",
                            color = colors.textSecondary,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Enable",
                            color = colors.dangerPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Icon(
                            imageVector = TunnelIcons.ChevronRight,
                            contentDescription = "Enable notifications",
                            tint = colors.dangerPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(TunnelSpacing.md))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TunnelSecondaryButton(
                text = "My Card",
                onClick = onOpenMyCard,
                enabled = !isBusy,
                leadingIcon = TunnelIcons.QrCode,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            )
            TunnelPrimaryButton(
                text = "Add Contact",
                onClick = onOpenAddContact,
                enabled = !isBusy,
                leadingIcon = TunnelIcons.UserPlus,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
private fun ContactProfileCard(
    contact: PairedContact,
    isBusy: Boolean,
    isRinging: Boolean,
    onRing: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val shortCode = remember(contact.mailboxId) {
        ContactCrypto.shortIdentityCode(contact.mailboxId)
    }

    BentoCard(
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
        ) {
            ContactMonogramAvatar(
                nickname = contact.nickname,
                mailboxId = contact.mailboxId,
                size = 44.dp,
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = contact.nickname,
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    color = colors.bgInset,
                    shape = RoundedCornerShape(TunnelRadius.chip),
                    border = BorderStroke(1.dp, colors.borderSubtle),
                ) {
                    Text(
                        text = shortCode,
                        color = colors.textSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.5.sp,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }

            IconButton(
                onClick = onRemove,
                enabled = !isBusy,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = TunnelIcons.Trash,
                    contentDescription = "Remove ${contact.nickname}",
                    tint = colors.textTertiary,
                    modifier = Modifier.size(18.dp),
                )
            }

            Button(
                onClick = onRing,
                enabled = !isBusy,
                shape = RoundedCornerShape(TunnelRadius.pill),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentPrimary,
                    contentColor = colors.accentOnPrimary,
                    disabledContainerColor = colors.accentSoft,
                    disabledContentColor = colors.textTertiary,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                if (isRinging) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = colors.accentOnPrimary,
                    )
                } else {
                    Icon(
                        imageVector = TunnelIcons.Ring,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (isRinging) "Ringing" else "Ring",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun EmptyContactsStateCard(
    isBusy: Boolean,
    onOpenAddContact: () -> Unit,
) {
    val colors = TunnelTheme.colors
    BentoCard(
        contentPadding = PaddingValues(TunnelSpacing.xl),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
        ) {
            Surface(
                color = colors.bgInset,
                shape = CircleShape,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.size(52.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = TunnelIcons.Contacts,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Text(
                text = "No paired contacts yet",
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Tap Add Contact to scan a friend's QR card or enter a 10-char code, or share My Card so they can ring you.",
                color = colors.textSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(TunnelSpacing.xs))
            TunnelSecondaryButton(
                text = "Add Contact",
                onClick = onOpenAddContact,
                enabled = !isBusy,
                accentOutline = true,
                leadingIcon = TunnelIcons.UserPlus,
            )
        }
    }
}

@Composable
private fun NoSearchResultsCard(
    query: String,
    onClearSearch: () -> Unit,
) {
    val colors = TunnelTheme.colors
    BentoCard(
        contentPadding = PaddingValues(TunnelSpacing.xl),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
        ) {
            Surface(
                color = colors.bgInset,
                shape = CircleShape,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = TunnelIcons.Search,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Text(
                text = "No contacts matching '$query'",
                color = colors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Try searching by local nickname or 8-character short identity code.",
                color = colors.textSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(TunnelSpacing.xs))
            TunnelSecondaryButton(
                text = "Clear Search",
                onClick = onClearSearch,
                leadingIcon = TunnelIcons.Close,
            )
        }
    }
}

@Composable
private fun ContactsSecurityFooterCard(
    allowUnpairedRings: Boolean,
    blockedSendersCount: Int,
    onOpenSettings: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val unpairedStatus = if (allowUnpairedRings) "On" else "Off"
    val statusDetail = if (blockedSendersCount > 0) {
        "Unpaired Rings: $unpairedStatus · $blockedSendersCount blocked"
    } else {
        "Unpaired Rings: $unpairedStatus"
    }

    BentoCard(
        containerColor = colors.bgInset,
        contentPadding = PaddingValues(horizontal = TunnelSpacing.lg, vertical = 14.dp),
        onClick = onOpenSettings,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.md),
        ) {
            Surface(
                color = colors.bgElevated,
                shape = RoundedCornerShape(TunnelRadius.chip),
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = TunnelIcons.Shield,
                        contentDescription = null,
                        tint = colors.accentSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Ring Privacy & Security",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = statusDetail,
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Manage",
                    color = colors.accentPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Icon(
                    imageVector = TunnelIcons.ChevronRight,
                    contentDescription = "Manage ring security settings",
                    tint = colors.accentPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun ContactMonogramAvatar(
    nickname: String,
    mailboxId: String,
    size: Dp = 44.dp,
) {
    val colors = TunnelTheme.colors
    val isDark = colors.bgCanvas.luminance() < 0.5f
    val accent = remember(mailboxId, colors, isDark) {
        deterministicAvatarAccent(mailboxId, colors, isDark)
    }
    val initials = remember(nickname) { extractMonogramInitials(nickname) }
    val bgAlpha = if (isDark) 0.18f else 0.12f
    val borderAlpha = if (isDark) 0.42f else 0.30f

    Surface(
        color = accent.copy(alpha = bgAlpha),
        shape = CircleShape,
        border = BorderStroke(1.dp, accent.copy(alpha = borderAlpha)),
        modifier = Modifier.size(size),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = initials,
                color = accent,
                fontSize = if (size >= 44.dp) 15.sp else 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
                maxLines = 1,
            )
        }
    }
}

private val WHITESPACE_REGEX = Regex("\\s+")

private fun extractMonogramInitials(nickname: String): String {
    val trimmed = nickname.trim()
    if (trimmed.isEmpty()) return "?"
    val parts = trimmed.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
    if (parts.size >= 2) {
        val first = parts[0].firstOrNull { it.isLetterOrDigit() } ?: parts[0].first()
        val second = parts[1].firstOrNull { it.isLetterOrDigit() } ?: parts[1].first()
        return "$first$second".uppercase()
    }
    val alnum = trimmed.filter { it.isLetterOrDigit() }
    val source = if (alnum.isNotEmpty()) alnum else trimmed
    return source.take(2).uppercase()
}

private fun deterministicAvatarAccent(
    mailboxId: String,
    colors: TunnelColors,
    isDark: Boolean,
): Color {
    var hash = 0x811c9dc5.toInt()
    for (ch in mailboxId) {
        hash = hash xor ch.code
        hash *= 0x01000193
    }
    return when ((hash and 0x7fffffff) % 6) {
        0 -> colors.accentPrimary
        1 -> colors.accentSecondary
        2 -> if (isDark) Color(0xFFA78BFA) else Color(0xFF7C3AED)
        3 -> colors.warningPrimary
        4 -> colors.dangerPrimary
        else -> if (isDark) Color(0xFF2DD4BF) else Color(0xFF0D9488)
    }
}
