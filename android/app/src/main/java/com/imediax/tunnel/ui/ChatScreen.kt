package com.imediax.tunnel.ui

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun ActiveChatView(
    state: TunnelUiState,
    onSafetyCodeClick: () -> Unit,
    onPanicBurn: () -> Unit,
    onDismissSasReminder: () -> Unit,
    onDismissScreenCaptureNotice: () -> Unit,
    onComposerChange: (String) -> Unit,
    onAttachPhoto: () -> Unit,
    onClearPendingPhoto: () -> Unit,
    onPhotoClick: (ChatBubble) -> Unit,
    onSend: () -> Unit,
) {
    val colors = TunnelTheme.colors
    val listState = rememberLazyListState()
    var lastPanicTapMs by remember { mutableLongStateOf(0L) }
    var panicTapCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(state.activeRoomId, state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.size)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        // E2EE Triple-Tap Panic Trigger, Connection Pill & 6-Word Safety Code Bar
        Surface(
            color = colors.bgSurfaceGlass,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = TunnelSpacing.md, vertical = TunnelSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        GlassPill(
                            text = "E2EE · RAM-only",
                            dotColor = colors.accentPrimary,
                            accentColor = colors.accentPrimary,
                            onClick = {
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastPanicTapMs <= 1_500L) {
                                    panicTapCount += 1
                                } else {
                                    panicTapCount = 1
                                }
                                lastPanicTapMs = now
                                if (panicTapCount >= 3) {
                                    panicTapCount = 0
                                    onPanicBurn()
                                }
                            },
                        )
                        ConnectionStatusPill(connectionState = state.connectionState)
                    }

                    val sasShape = RoundedCornerShape(TunnelRadius.pill)
                    Surface(
                        color = colors.bgElevated,
                        shape = sasShape,
                        border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.42f)),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(start = TunnelSpacing.sm)
                            .clip(sasShape)
                            .clickable(onClick = onSafetyCodeClick),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = TunnelIcons.Shield,
                                contentDescription = null,
                                tint = colors.accentPrimary,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = state.safetyCode,
                                color = colors.textPrimary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                HorizontalDivider(color = colors.borderSubtle, thickness = 1.dp)
            }
        }

        if (state.screenCaptureNoticeVisible) {
            WarningNoticeBanner(
                message = "Screenshot attempt detected (FLAG_SECURE blocked the screen contents).",
                onDismiss = onDismissScreenCaptureNotice,
            )
        }
        if (state.shortCodeSasReminderVisible) {
            WarningNoticeBanner(
                message = "Paired via short code — tap the 6-word Safety Code above and compare out-of-band.",
                onDismiss = onDismissSasReminder,
            )
        }

        // Message Stream
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = TunnelSpacing.md),
            contentPadding = PaddingValues(vertical = TunnelSpacing.md),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "sys-banner") {
                Surface(
                    color = colors.bgSurfaceGlass,
                    shape = RoundedCornerShape(TunnelRadius.control),
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = TunnelSpacing.xs, vertical = TunnelSpacing.xs),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = TunnelSpacing.md, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                    ) {
                        Icon(
                            imageVector = TunnelIcons.Lock,
                            contentDescription = null,
                            tint = colors.accentPrimary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "Forward-secret tunnel-v1 active. Messages & photos exist only in RAM and burn off the server on delivery. Triple-tap 'E2EE · RAM-only' to panic burn.",
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            textAlign = TextAlign.Start,
                        )
                    }
                }
            }

            items(state.messages, key = { it.id }) { msg ->
                MessageBubbleRow(
                    msg = msg,
                    nowElapsedMs = state.nowElapsedMs,
                    peerAckSeq = state.peerAckSeq,
                    onPhotoClick = onPhotoClick,
                )
            }
        }

        // Modern Floating Pill Composer Dock
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = TunnelSpacing.md,
                    end = TunnelSpacing.md,
                    top = TunnelSpacing.xs,
                    bottom = TunnelSpacing.md,
                ),
            verticalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
        ) {
            if (state.hasPendingOutbound) {
                Surface(
                    color = colors.dangerSoft,
                    shape = RoundedCornerShape(TunnelRadius.control),
                    border = BorderStroke(1.dp, colors.dangerPrimary.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = TunnelSpacing.md, vertical = TunnelSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(TunnelSpacing.sm),
                    ) {
                        Icon(
                            imageVector = TunnelIcons.Warning,
                            contentDescription = null,
                            tint = colors.dangerPrimary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "Previous message did not send — tap Retry to deliver safely in sequence.",
                            color = colors.dangerPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 15.sp,
                        )
                    }
                }
            }

            val pendingPhoto = state.pendingPhoto
            if (pendingPhoto != null && !pendingPhoto.previewBitmap.isRecycled) {
                val kb = ((pendingPhoto.byteSize + 1023) / 1024).coerceAtLeast(1)
                val fmtLabel = if (pendingPhoto.mime == "image/webp") "WebP" else "JPEG"
                Surface(
                    color = colors.bgSurfaceGlass,
                    shape = RoundedCornerShape(TunnelRadius.control),
                    border = BorderStroke(1.dp, colors.accentPrimary.copy(alpha = 0.42f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Image(
                            bitmap = pendingPhoto.previewBitmap.asImageBitmap(),
                            contentDescription = "Selected photo preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Encrypted photo ready",
                                color = colors.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${pendingPhoto.width}×${pendingPhoto.height} · ${kb} KB $fmtLabel · EXIF stripped",
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = onClearPendingPhoto,
                            enabled = !state.isSending && !state.hasPendingOutbound,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                imageVector = TunnelIcons.Close,
                                contentDescription = "Remove attached photo",
                                tint = colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Surface(
                color = colors.bgSurfaceGlass,
                shape = RoundedCornerShape(26.dp),
                border = BorderStroke(
                    1.dp,
                    if (state.hasPendingOutbound) {
                        colors.dangerPrimary.copy(alpha = 0.55f)
                    } else {
                        colors.borderSubtle
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        color = colors.bgElevated,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier
                            .padding(bottom = 4.dp)
                            .size(42.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (state.isAttachingPhoto) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.accentPrimary,
                                )
                            } else {
                                IconButton(
                                    onClick = onAttachPhoto,
                                    enabled = !state.isSending && !state.hasPendingOutbound,
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    Icon(
                                        imageVector = TunnelIcons.Photo,
                                        contentDescription = "Attach encrypted photo",
                                        tint = if (!state.isSending && !state.hasPendingOutbound) {
                                            colors.accentPrimary
                                        } else {
                                            colors.textTertiary
                                        },
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = state.composerText,
                        onValueChange = onComposerChange,
                        readOnly = state.hasPendingOutbound,
                        placeholder = {
                            Text(
                                text = if (state.pendingPhoto != null) "Add optional caption…" else "Encrypted message…",
                                color = colors.textTertiary,
                                fontSize = 14.sp,
                            )
                        },
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        colors = tunnelTextFieldColors(),
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.weight(1f),
                    )

                    Button(
                        onClick = onSend,
                        enabled = !state.isSending &&
                            !state.isAttachingPhoto &&
                            (state.hasPendingOutbound || state.composerText.isNotBlank() || state.pendingPhoto != null),
                        shape = RoundedCornerShape(TunnelRadius.pill),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (state.hasPendingOutbound) colors.dangerPrimary else colors.accentPrimary,
                            contentColor = if (state.hasPendingOutbound) colors.dangerOnPrimary else colors.accentOnPrimary,
                            disabledContainerColor = colors.bgElevated,
                            disabledContentColor = colors.textTertiary,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Icon(
                            imageVector = if (state.hasPendingOutbound) TunnelIcons.Refresh else TunnelIcons.Send,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (state.hasPendingOutbound) "Retry" else "Send",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubbleRow(
    msg: ChatBubble,
    nowElapsedMs: Long,
    peerAckSeq: Int,
    onPhotoClick: (ChatBubble) -> Unit,
) {
    val colors = TunnelTheme.colors
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val timeStr = remember(msg.tsMs) { timeFmt.format(Date(msg.tsMs)) }
    val vanishLeftSec = msg.vanishAtElapsedMs?.let { ((it - nowElapsedMs + 999L) / 1000L).coerceAtLeast(0L) }
    val burnedOffRelay = msg.isMe && peerAckSeq >= msg.seq
    val primaryTextColor = if (msg.isMe) colors.bubbleMeText else colors.bubblePeerText
    val secondaryMetaColor = if (msg.isMe) {
        colors.bubbleMeText.copy(alpha = 0.72f)
    } else {
        colors.textSecondary
    }
    val validBitmap = msg.imageBitmap?.takeIf { !it.isRecycled }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (msg.isMe) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color = if (msg.isMe) colors.bubbleMe else colors.bubblePeer,
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (msg.isMe) 18.dp else 5.dp,
                bottomEnd = if (msg.isMe) 5.dp else 18.dp,
            ),
            border = BorderStroke(
                1.dp,
                if (msg.isMe) colors.bubbleMeBorder else colors.bubblePeerBorder,
            ),
            modifier = Modifier.widthIn(max = 310.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (validBitmap != null) {
                    val ratio = if (validBitmap.width > 0 && validBitmap.height > 0) {
                        (validBitmap.width.toFloat() / validBitmap.height.toFloat()).coerceIn(0.65f, 1.85f)
                    } else {
                        1.33f
                    }
                    Image(
                        bitmap = validBitmap.asImageBitmap(),
                        contentDescription = "Encrypted photo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 260.dp)
                            .aspectRatio(ratio)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onPhotoClick(msg) },
                    )
                }

                if (msg.text.isNotEmpty() || validBitmap == null) {
                    Text(
                        text = msg.text,
                        color = primaryTextColor,
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${if (msg.isMe) "You" else "Peer"} · $timeStr",
                        color = secondaryMetaColor,
                        fontSize = 11.sp,
                    )
                    if (msg.isMe) {
                        Text(
                            text = if (burnedOffRelay) "✓✓ Burned off relay" else "✓ Sent",
                            color = if (burnedOffRelay) colors.accentBright else secondaryMetaColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (vanishLeftSec != null) {
                    Surface(
                        color = colors.dangerSoft,
                        shape = RoundedCornerShape(TunnelRadius.pill),
                        border = BorderStroke(1.dp, colors.dangerPrimary.copy(alpha = 0.45f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = TunnelIcons.Flame,
                                contentDescription = null,
                                tint = colors.dangerPrimary,
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                text = "burns in ${vanishLeftSec}s",
                                color = colors.dangerPrimary,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}
