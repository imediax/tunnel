package com.imediax.tunnel.security

data class AppLockSnapshot(
    val enabled: Boolean,
    val isLocked: Boolean,
    val promptTrigger: Long,
    val errorMessage: String?,
)

/**
 * Pure Kotlin state machine coordinating optional Biometric / Device PIN App Lock
 * across cold starts, background/foreground transitions, and QR scanner launches.
 */
class AppLockController(
    initialEnabled: Boolean,
    private val elapsedClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    companion object {
        const val DEFAULT_SUPPRESS_WINDOW_MS = 30_000L
    }

    private var enabled: Boolean = initialEnabled
    private var isLocked: Boolean = initialEnabled
    private var promptTrigger: Long = if (initialEnabled) 1L else 0L
    private var errorMessage: String? = null
    private var isBiometricPromptActive: Boolean = false
    private var suppressUntilElapsedMs: Long = Long.MIN_VALUE
    private var wasSuppressedOnBackground: Boolean = false
    private var shouldPromptOnForeground: Boolean = false
    private var lastAutoPromptedTrigger: Long = 0L

    private fun isSuppressionActiveNow(): Boolean {
        if (suppressUntilElapsedMs == Long.MIN_VALUE) return false
        return if (elapsedClockMs() <= suppressUntilElapsedMs) {
            true
        } else {
            suppressUntilElapsedMs = Long.MIN_VALUE
            false
        }
    }

    fun snapshot(): AppLockSnapshot =
        AppLockSnapshot(
            enabled = enabled,
            isLocked = isLocked,
            promptTrigger = promptTrigger,
            errorMessage = errorMessage,
        )

    fun setEnabled(newEnabled: Boolean): AppLockSnapshot {
        enabled = newEnabled
        if (!newEnabled) {
            isLocked = false
            errorMessage = null
            shouldPromptOnForeground = false
            wasSuppressedOnBackground = false
            suppressUntilElapsedMs = Long.MIN_VALUE
        }
        return snapshot()
    }

    fun disableWhenUnavailable(): AppLockSnapshot {
        enabled = false
        isLocked = false
        errorMessage = null
        shouldPromptOnForeground = false
        wasSuppressedOnBackground = false
        suppressUntilElapsedMs = Long.MIN_VALUE
        isBiometricPromptActive = false
        return snapshot()
    }

    fun suppressNextAutoLockOnce(windowMs: Long = DEFAULT_SUPPRESS_WINDOW_MS) {
        suppressUntilElapsedMs = elapsedClockMs() + windowMs.coerceAtLeast(0L)
    }

    fun clearSuppression() {
        suppressUntilElapsedMs = Long.MIN_VALUE
        wasSuppressedOnBackground = false
    }

    fun onHostDestroyed() {
        isBiometricPromptActive = false
    }

    fun onAppBackgrounded(): AppLockSnapshot {
        if (isBiometricPromptActive) {
            return snapshot()
        }
        if (isSuppressionActiveNow()) {
            wasSuppressedOnBackground = true
            return snapshot()
        }
        wasSuppressedOnBackground = false
        if (enabled) {
            isLocked = true
            errorMessage = null
            shouldPromptOnForeground = true
        }
        return snapshot()
    }

    fun onAppForegrounded(): AppLockSnapshot {
        val withinWindow = isSuppressionActiveNow()
        suppressUntilElapsedMs = Long.MIN_VALUE
        if (withinWindow) {
            wasSuppressedOnBackground = false
            return snapshot()
        }
        if (wasSuppressedOnBackground) {
            wasSuppressedOnBackground = false
            if (enabled) {
                isLocked = true
                errorMessage = null
                shouldPromptOnForeground = true
            }
        }
        if (isBiometricPromptActive) {
            return snapshot()
        }
        if (isLocked && shouldPromptOnForeground) {
            shouldPromptOnForeground = false
            promptTrigger += 1L
        }
        return snapshot()
    }

    fun tryBeginAutoPrompt(): Boolean {
        if (!isLocked || isBiometricPromptActive || promptTrigger <= lastAutoPromptedTrigger) {
            return false
        }
        lastAutoPromptedTrigger = promptTrigger
        isBiometricPromptActive = true
        errorMessage = null
        return true
    }

    fun tryBeginManualPrompt(): Boolean {
        if (!isLocked || isBiometricPromptActive) {
            return false
        }
        lastAutoPromptedTrigger = maxOf(lastAutoPromptedTrigger, promptTrigger)
        isBiometricPromptActive = true
        errorMessage = null
        return true
    }

    fun onUnlockSucceeded(): AppLockSnapshot {
        isBiometricPromptActive = false
        isLocked = false
        errorMessage = null
        shouldPromptOnForeground = false
        return snapshot()
    }

    fun onUnlockFailed(message: String): AppLockSnapshot {
        isBiometricPromptActive = false
        errorMessage = message
        return snapshot()
    }
}
