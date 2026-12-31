package com.imediax.tunnel

import com.imediax.tunnel.security.AppLockController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockControllerTest {
    @Test
    fun lockLifecycleLocksOnBackgroundAndPromptsOnForeground() {
        val ctrl = AppLockController(initialEnabled = true)
        assertTrue(ctrl.snapshot().isLocked)
        assertTrue(ctrl.tryBeginAutoPrompt())
        assertFalse(ctrl.tryBeginAutoPrompt())

        ctrl.onUnlockSucceeded()
        assertFalse(ctrl.snapshot().isLocked)

        ctrl.onAppBackgrounded()
        assertTrue(ctrl.snapshot().isLocked)

        val beforeTrigger = ctrl.snapshot().promptTrigger
        ctrl.onAppForegrounded()
        assertEquals(beforeTrigger + 1L, ctrl.snapshot().promptTrigger)
        assertTrue(ctrl.tryBeginAutoPrompt())
    }

    @Test
    fun suppressAutoLockOnceSkipsWithinWindowAndLocksWhenExpired() {
        var nowMs = 1_000L
        val ctrl = AppLockController(initialEnabled = true, elapsedClockMs = { nowMs })
        ctrl.tryBeginManualPrompt()
        ctrl.onUnlockSucceeded()

        // Inside 30s suppression window: does not lock
        ctrl.suppressNextAutoLockOnce(30_000L)
        ctrl.onAppBackgrounded()
        assertFalse(ctrl.snapshot().isLocked)
        nowMs += 5_000L
        ctrl.onAppForegrounded()
        assertFalse(ctrl.snapshot().isLocked)

        // Expired suppression window: backgrounded during window, returned after expiry -> must lock!
        ctrl.suppressNextAutoLockOnce(10_000L)
        ctrl.onAppBackgrounded()
        assertFalse(ctrl.snapshot().isLocked)
        nowMs += 15_000L
        val beforeTrigger = ctrl.snapshot().promptTrigger
        val snap = ctrl.onAppForegrounded()
        assertTrue(snap.isLocked)
        assertEquals(beforeTrigger + 1L, snap.promptTrigger)

        // Unlock again and verify clearSuppression + host destruction recovery
        ctrl.tryBeginAutoPrompt()
        assertFalse(ctrl.tryBeginManualPrompt())
        ctrl.onHostDestroyed()
        assertTrue(ctrl.tryBeginManualPrompt())
        ctrl.onUnlockSucceeded()

        ctrl.suppressNextAutoLockOnce(30_000L)
        ctrl.clearSuppression()
        ctrl.onAppBackgrounded()
        assertTrue(ctrl.snapshot().isLocked)
    }
}
