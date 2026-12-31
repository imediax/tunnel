package com.imediax.tunnel.security

enum class NotificationEvent {
    NONE,
    PEER_CONNECTED,
    NEW_MESSAGE,
}

data class PollScheduleDecision(
    val shouldPoll: Boolean,
    val delayMs: Long,
)

/**
 * Pure Kotlin zero-knowledge notification gating and polling cadence policy.
 * Contains zero Android framework dependencies so it is directly JVM unit-testable.
 */
object NotificationPolicy {
    const val CHANNEL_ID = "tunnel_messages"
    const val CHANNEL_NAME = "Encrypted Messages"
    const val CHANNEL_DESCRIPTION = "Generic alerts with no message text, sender, or room details."

    const val KEEP_ALIVE_CHANNEL_ID = "tunnel_session_status"
    const val KEEP_ALIVE_CHANNEL_NAME = "Active Room Status"
    const val KEEP_ALIVE_CHANNEL_DESCRIPTION = "Silent indicator while keeping your private room alive in the background."

    const val INCOMING_RING_CHANNEL_ID = "tunnel_incoming_rings"
    const val INCOMING_RING_CHANNEL_NAME = "Incoming Contact Rings"
    const val INCOMING_RING_CHANNEL_DESCRIPTION = "High-priority alerts when a paired contact rings you for a private room."

    const val NOTIFICATION_ID_MESSAGE = 1001
    const val NOTIFICATION_ID_PAIRED = 1002
    const val NOTIFICATION_ID_KEEP_ALIVE = 1003
    const val NOTIFICATION_ID_RING = 1004

    const val NOTIFICATION_TITLE = "Tunnel"
    const val NOTIFICATION_TEXT_NEW_MESSAGE = "New encrypted message"
    const val NOTIFICATION_TEXT_PEER_CONNECTED = "Peer connected to your private room"
    const val NOTIFICATION_TEXT_LOCKSCREEN = "Encrypted notification"

    const val KEEP_ALIVE_TEXT_WAITING = "Waiting for peer to join"
    const val KEEP_ALIVE_TEXT_ACTIVE = "Encrypted room active"
    const val KEEP_ALIVE_TEXT_LOCKSCREEN = "Encrypted session active"

    const val BACKGROUND_POLL_INTERVAL_MS = 5_000L
    const val IMMEDIATE_ACK_DELAY_MS = 200L
    const val FOREGROUND_WAITING_POLL_MS = 3_000L
    const val FOREGROUND_ACTIVE_POLL_MS = 2_000L
    const val FOREGROUND_IDLE_POLL_MS = 4_000L
    const val FOREGROUND_DEEP_IDLE_POLL_MS = 6_000L
    const val ACTIVE_IDLE_THRESHOLD_MS = 30_000L
    const val DEEP_IDLE_THRESHOLD_MS = 120_000L

    fun resolveEffectiveNotificationsEnabled(
        prefEnabled: Boolean,
        permissionGranted: Boolean,
    ): Boolean = prefEnabled && permissionGranted

    fun shouldKeepBackgroundPolling(
        notificationsEnabled: Boolean,
        permissionGranted: Boolean,
        hasActiveRoom: Boolean,
        isRoomExpired: Boolean = false,
    ): Boolean = hasActiveRoom &&
        !isRoomExpired &&
        resolveEffectiveNotificationsEnabled(notificationsEnabled, permissionGranted)

    fun shouldRunKeepAliveService(
        notificationsEnabled: Boolean,
        permissionGranted: Boolean,
        hasActiveRoom: Boolean,
        isRoomExpired: Boolean = false,
    ): Boolean = shouldKeepBackgroundPolling(
        notificationsEnabled = notificationsEnabled,
        permissionGranted = permissionGranted,
        hasActiveRoom = hasActiveRoom,
        isRoomExpired = isRoomExpired,
    )

    fun decideNextPoll(
        isAppForeground: Boolean,
        notificationsEnabled: Boolean,
        permissionGranted: Boolean,
        hasActiveRoom: Boolean,
        isRoomExpired: Boolean,
        isPaired: Boolean,
        idleMs: Long,
        needsImmediateAck: Boolean,
    ): PollScheduleDecision {
        if (!hasActiveRoom || isRoomExpired) {
            return PollScheduleDecision(shouldPoll = false, delayMs = 0L)
        }
        val effectiveBgNotifs = resolveEffectiveNotificationsEnabled(notificationsEnabled, permissionGranted)
        if (!isAppForeground && !effectiveBgNotifs) {
            return PollScheduleDecision(shouldPoll = false, delayMs = 0L)
        }
        if (needsImmediateAck) {
            return PollScheduleDecision(shouldPoll = true, delayMs = IMMEDIATE_ACK_DELAY_MS)
        }
        if (!isAppForeground) {
            return PollScheduleDecision(shouldPoll = true, delayMs = BACKGROUND_POLL_INTERVAL_MS)
        }
        val delay = when {
            !isPaired -> FOREGROUND_WAITING_POLL_MS
            idleMs < ACTIVE_IDLE_THRESHOLD_MS -> FOREGROUND_ACTIVE_POLL_MS
            idleMs < DEEP_IDLE_THRESHOLD_MS -> FOREGROUND_IDLE_POLL_MS
            else -> FOREGROUND_DEEP_IDLE_POLL_MS
        }
        return PollScheduleDecision(shouldPoll = true, delayMs = delay)
    }

    fun selectBackgroundNotificationEvent(
        isAppForeground: Boolean,
        notificationsEnabled: Boolean,
        permissionGranted: Boolean,
        pairedJustCompleted: Boolean,
        newPeerMessagesCount: Int,
    ): NotificationEvent {
        if (isAppForeground || !resolveEffectiveNotificationsEnabled(notificationsEnabled, permissionGranted)) {
            return NotificationEvent.NONE
        }
        return when {
            newPeerMessagesCount > 0 -> NotificationEvent.NEW_MESSAGE
            pairedJustCompleted -> NotificationEvent.PEER_CONNECTED
            else -> NotificationEvent.NONE
        }
    }

    fun shouldCancelNotifications(
        isAppForeground: Boolean,
        notificationsEnabled: Boolean,
        sessionWiped: Boolean,
        viewModelCleared: Boolean,
    ): Boolean = isAppForeground || !notificationsEnabled || sessionWiped || viewModelCleared
}
