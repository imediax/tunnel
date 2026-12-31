package com.imediax.tunnel

import com.imediax.tunnel.security.NotificationEvent
import com.imediax.tunnel.security.NotificationPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPolicyTest {
    @Test
    fun effectiveNotificationsRequireBothPreferenceAndPermission() {
        assertFalse(NotificationPolicy.resolveEffectiveNotificationsEnabled(prefEnabled = false, permissionGranted = false))
        assertFalse(NotificationPolicy.resolveEffectiveNotificationsEnabled(prefEnabled = false, permissionGranted = true))
        assertFalse(NotificationPolicy.resolveEffectiveNotificationsEnabled(prefEnabled = true, permissionGranted = false))
        assertTrue(NotificationPolicy.resolveEffectiveNotificationsEnabled(prefEnabled = true, permissionGranted = true))
    }

    @Test
    fun backgroundPollingRequiresOptInPermissionActiveRoomAndUnexpiredTtl() {
        assertTrue(
            NotificationPolicy.shouldKeepBackgroundPolling(
                notificationsEnabled = true,
                permissionGranted = true,
                hasActiveRoom = true,
                isRoomExpired = false,
            ),
        )
        assertFalse(
            NotificationPolicy.shouldKeepBackgroundPolling(
                notificationsEnabled = false,
                permissionGranted = true,
                hasActiveRoom = true,
            ),
        )
        assertFalse(
            NotificationPolicy.shouldKeepBackgroundPolling(
                notificationsEnabled = true,
                permissionGranted = false,
                hasActiveRoom = true,
            ),
        )
        assertFalse(
            NotificationPolicy.shouldKeepBackgroundPolling(
                notificationsEnabled = true,
                permissionGranted = true,
                hasActiveRoom = false,
            ),
        )
        assertFalse(
            NotificationPolicy.shouldKeepBackgroundPolling(
                notificationsEnabled = true,
                permissionGranted = true,
                hasActiveRoom = true,
                isRoomExpired = true,
            ),
        )
    }

    @Test
    fun decideNextPollCoversForegroundBackgroundAckAndExpiry() {
        val expired = NotificationPolicy.decideNextPoll(
            isAppForeground = true,
            notificationsEnabled = true,
            permissionGranted = true,
            hasActiveRoom = true,
            isRoomExpired = true,
            isPaired = true,
            idleMs = 0L,
            needsImmediateAck = false,
        )
        assertFalse(expired.shouldPoll)

        val bgDisabled = NotificationPolicy.decideNextPoll(
            isAppForeground = false,
            notificationsEnabled = false,
            permissionGranted = true,
            hasActiveRoom = true,
            isRoomExpired = false,
            isPaired = true,
            idleMs = 0L,
            needsImmediateAck = false,
        )
        assertFalse(bgDisabled.shouldPoll)

        val bgCadence = NotificationPolicy.decideNextPoll(
            isAppForeground = false,
            notificationsEnabled = true,
            permissionGranted = true,
            hasActiveRoom = true,
            isRoomExpired = false,
            isPaired = true,
            idleMs = 5_000L,
            needsImmediateAck = false,
        )
        assertTrue(bgCadence.shouldPoll)
        assertEquals(NotificationPolicy.BACKGROUND_POLL_INTERVAL_MS, bgCadence.delayMs)

        val bgImmediateAck = NotificationPolicy.decideNextPoll(
            isAppForeground = false,
            notificationsEnabled = true,
            permissionGranted = true,
            hasActiveRoom = true,
            isRoomExpired = false,
            isPaired = true,
            idleMs = 5_000L,
            needsImmediateAck = true,
        )
        assertTrue(bgImmediateAck.shouldPoll)
        assertEquals(NotificationPolicy.IMMEDIATE_ACK_DELAY_MS, bgImmediateAck.delayMs)

        val fgWaiting = NotificationPolicy.decideNextPoll(
            isAppForeground = true,
            notificationsEnabled = false,
            permissionGranted = false,
            hasActiveRoom = true,
            isRoomExpired = false,
            isPaired = false,
            idleMs = 0L,
            needsImmediateAck = false,
        )
        assertTrue(fgWaiting.shouldPoll)
        assertEquals(NotificationPolicy.FOREGROUND_WAITING_POLL_MS, fgWaiting.delayMs)

        val fgActive = NotificationPolicy.decideNextPoll(
            isAppForeground = true,
            notificationsEnabled = false,
            permissionGranted = false,
            hasActiveRoom = true,
            isRoomExpired = false,
            isPaired = true,
            idleMs = 10_000L,
            needsImmediateAck = false,
        )
        assertEquals(NotificationPolicy.FOREGROUND_ACTIVE_POLL_MS, fgActive.delayMs)

        val fgIdle = NotificationPolicy.decideNextPoll(
            isAppForeground = true,
            notificationsEnabled = false,
            permissionGranted = false,
            hasActiveRoom = true,
            isRoomExpired = false,
            isPaired = true,
            idleMs = 60_000L,
            needsImmediateAck = false,
        )
        assertEquals(NotificationPolicy.FOREGROUND_IDLE_POLL_MS, fgIdle.delayMs)

        val fgDeepIdle = NotificationPolicy.decideNextPoll(
            isAppForeground = true,
            notificationsEnabled = false,
            permissionGranted = false,
            hasActiveRoom = true,
            isRoomExpired = false,
            isPaired = true,
            idleMs = 180_000L,
            needsImmediateAck = false,
        )
        assertEquals(NotificationPolicy.FOREGROUND_DEEP_IDLE_POLL_MS, fgDeepIdle.delayMs)
    }

    @Test
    fun selectBackgroundNotificationEventRespectsZeroKnowledgeAndForegroundSuppression() {
        assertEquals(
            NotificationEvent.NONE,
            NotificationPolicy.selectBackgroundNotificationEvent(
                isAppForeground = true,
                notificationsEnabled = true,
                permissionGranted = true,
                pairedJustCompleted = true,
                newPeerMessagesCount = 2,
            ),
        )
        assertEquals(
            NotificationEvent.NONE,
            NotificationPolicy.selectBackgroundNotificationEvent(
                isAppForeground = false,
                notificationsEnabled = false,
                permissionGranted = true,
                pairedJustCompleted = true,
                newPeerMessagesCount = 1,
            ),
        )
        assertEquals(
            NotificationEvent.NONE,
            NotificationPolicy.selectBackgroundNotificationEvent(
                isAppForeground = false,
                notificationsEnabled = true,
                permissionGranted = false,
                pairedJustCompleted = true,
                newPeerMessagesCount = 1,
            ),
        )
        assertEquals(
            NotificationEvent.PEER_CONNECTED,
            NotificationPolicy.selectBackgroundNotificationEvent(
                isAppForeground = false,
                notificationsEnabled = true,
                permissionGranted = true,
                pairedJustCompleted = true,
                newPeerMessagesCount = 0,
            ),
        )
        assertEquals(
            NotificationEvent.NEW_MESSAGE,
            NotificationPolicy.selectBackgroundNotificationEvent(
                isAppForeground = false,
                notificationsEnabled = true,
                permissionGranted = true,
                pairedJustCompleted = false,
                newPeerMessagesCount = 3,
            ),
        )
        assertEquals(
            NotificationEvent.NEW_MESSAGE,
            NotificationPolicy.selectBackgroundNotificationEvent(
                isAppForeground = false,
                notificationsEnabled = true,
                permissionGranted = true,
                pairedJustCompleted = true,
                newPeerMessagesCount = 1,
            ),
        )
        assertEquals(
            NotificationEvent.NONE,
            NotificationPolicy.selectBackgroundNotificationEvent(
                isAppForeground = false,
                notificationsEnabled = true,
                permissionGranted = true,
                pairedJustCompleted = false,
                newPeerMessagesCount = 0,
            ),
        )
    }

    @Test
    fun notificationCopyAndCancelTriggersAreStrictlyGeneric() {
        assertEquals("tunnel_messages", NotificationPolicy.CHANNEL_ID)
        assertEquals("tunnel_session_status", NotificationPolicy.KEEP_ALIVE_CHANNEL_ID)
        assertEquals("Tunnel", NotificationPolicy.NOTIFICATION_TITLE)
        assertEquals("New encrypted message", NotificationPolicy.NOTIFICATION_TEXT_NEW_MESSAGE)
        assertEquals("Peer connected to your private room", NotificationPolicy.NOTIFICATION_TEXT_PEER_CONNECTED)
        assertEquals("Encrypted notification", NotificationPolicy.NOTIFICATION_TEXT_LOCKSCREEN)
        assertEquals("Waiting for peer to join", NotificationPolicy.KEEP_ALIVE_TEXT_WAITING)
        assertEquals("Encrypted room active", NotificationPolicy.KEEP_ALIVE_TEXT_ACTIVE)
        assertEquals("Encrypted session active", NotificationPolicy.KEEP_ALIVE_TEXT_LOCKSCREEN)

        assertTrue(NotificationPolicy.shouldCancelNotifications(true, true, false, false))
        assertTrue(NotificationPolicy.shouldCancelNotifications(false, false, false, false))
        assertTrue(NotificationPolicy.shouldCancelNotifications(false, true, true, false))
        assertTrue(NotificationPolicy.shouldCancelNotifications(false, true, false, true))
        assertFalse(NotificationPolicy.shouldCancelNotifications(false, true, false, false))

        assertTrue(NotificationPolicy.shouldRunKeepAliveService(true, true, true, false))
        assertFalse(NotificationPolicy.shouldRunKeepAliveService(false, true, true, false))
        assertFalse(NotificationPolicy.shouldRunKeepAliveService(true, false, true, false))
        assertFalse(NotificationPolicy.shouldRunKeepAliveService(true, true, false, false))
        assertFalse(NotificationPolicy.shouldRunKeepAliveService(true, true, true, true))
    }
}
