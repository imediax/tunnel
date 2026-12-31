package com.imediax.tunnel

import com.imediax.tunnel.security.SessionKeepAliveBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SessionKeepAliveBridgeTest {
    @After
    fun tearDown() {
        SessionKeepAliveBridge.clear()
    }

    @Test
    fun updateSessionTracksMultiRoomCountAndClampsMinimum() {
        SessionKeepAliveBridge.updateSession(
            active = true,
            waitingForPeer = true,
            roomCount = 3,
            onBurnRequested = {},
        )
        assertTrue(SessionKeepAliveBridge.hasActiveSession)
        assertTrue(SessionKeepAliveBridge.isWaitingForPeer)
        assertEquals(3, SessionKeepAliveBridge.activeRoomCount)

        // When active is true, roomCount is clamped to at least 1.
        SessionKeepAliveBridge.updateSession(
            active = true,
            waitingForPeer = false,
            roomCount = 0,
            onBurnRequested = {},
        )
        assertTrue(SessionKeepAliveBridge.hasActiveSession)
        assertFalse(SessionKeepAliveBridge.isWaitingForPeer)
        assertEquals(1, SessionKeepAliveBridge.activeRoomCount)

        // When active is false, all flags and roomCount reset to zero.
        SessionKeepAliveBridge.updateSession(
            active = false,
            waitingForPeer = true,
            roomCount = 4,
            onBurnRequested = {},
        )
        assertFalse(SessionKeepAliveBridge.hasActiveSession)
        assertFalse(SessionKeepAliveBridge.isWaitingForPeer)
        assertEquals(0, SessionKeepAliveBridge.activeRoomCount)
    }

    @Test
    fun clearAndTriggerBurnResetRoomCountAndInvokeHandlerOnce() {
        val burnCalls = AtomicInteger(0)
        SessionKeepAliveBridge.updateSession(
            active = true,
            waitingForPeer = false,
            roomCount = 5,
            onBurnRequested = { burnCalls.incrementAndGet() },
        )
        assertEquals(5, SessionKeepAliveBridge.activeRoomCount)

        SessionKeepAliveBridge.clear()
        assertFalse(SessionKeepAliveBridge.hasActiveSession)
        assertFalse(SessionKeepAliveBridge.isWaitingForPeer)
        assertEquals(0, SessionKeepAliveBridge.activeRoomCount)

        // Clearing dropped the handler, so triggerBurn must be a no-op.
        SessionKeepAliveBridge.triggerBurn()
        assertEquals(0, burnCalls.get())

        SessionKeepAliveBridge.updateSession(
            active = true,
            waitingForPeer = true,
            roomCount = 2,
            onBurnRequested = { burnCalls.incrementAndGet() },
        )
        SessionKeepAliveBridge.triggerBurn()
        SessionKeepAliveBridge.triggerBurn()
        assertEquals(1, burnCalls.get())
        assertFalse(SessionKeepAliveBridge.hasActiveSession)
        assertFalse(SessionKeepAliveBridge.isWaitingForPeer)
        assertEquals(0, SessionKeepAliveBridge.activeRoomCount)
    }

    @Test
    fun triggerBurnAndAwaitWaitsForAsyncCompletionAndResetsState() {
        val completed = AtomicBoolean(false)
        val syncInvoked = AtomicBoolean(false)
        SessionKeepAliveBridge.updateSession(
            active = true,
            waitingForPeer = false,
            roomCount = 4,
            onBurnRequested = { syncInvoked.set(true) },
            onBurnAsync = { done ->
                Thread {
                    Thread.sleep(30L)
                    completed.set(true)
                    done()
                }.start()
            },
        )

        SessionKeepAliveBridge.triggerBurnAndAwait(timeoutMs = 1_000L)
        assertTrue(completed.get())
        assertFalse(syncInvoked.get())
        assertFalse(SessionKeepAliveBridge.hasActiveSession)
        assertFalse(SessionKeepAliveBridge.isWaitingForPeer)
        assertEquals(0, SessionKeepAliveBridge.activeRoomCount)
    }
}
