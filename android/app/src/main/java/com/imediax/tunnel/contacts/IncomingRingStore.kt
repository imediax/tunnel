package com.imediax.tunnel.contacts

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Tracks whether the app UI is currently visible so background FCM services
 * know whether to post an incoming ring notification.
 */
object AppForegroundTracker {
    private val foreground = AtomicBoolean(false)

    fun setForeground(isForeground: Boolean) {
        foreground.set(isForeground)
    }

    fun isForeground(): Boolean = foreground.get()
}

/**
 * Process-local RAM-only store of verified incoming Tunnel ring requests.
 * Zero plaintext ring payloads are ever persisted to disk.
 */
object IncomingRingStore {
    private const val MAX_STORED_RINGS = 20
    private const val TOMBSTONE_TTL_SEC = 600L

    private val storeLock = Any()
    private val tombstonedRings = LinkedHashMap<String, Long>()
    private val activeNotificationIds = LinkedHashSet<Int>()

    private val _rings = MutableStateFlow<List<VerifiedIncomingRing>>(emptyList())
    val rings: StateFlow<List<VerifiedIncomingRing>> = _rings.asStateFlow()

    val ringActionNonce: String by lazy {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun pruneTombstonesLocked(nowSec: Long) {
        val it = tombstonedRings.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value <= nowSec) {
                it.remove()
            }
        }
    }

    fun markTombstoned(ringId: String, nowSec: Long = System.currentTimeMillis() / 1000L) {
        val clean = ringId.trim()
        if (clean.isEmpty()) return
        synchronized(storeLock) {
            pruneTombstonesLocked(nowSec)
            tombstonedRings[clean] = nowSec + TOMBSTONE_TTL_SEC
            while (tombstonedRings.size > 128) {
                val first = tombstonedRings.keys.firstOrNull() ?: break
                tombstonedRings.remove(first)
            }
        }
        remove(clean)
    }

    fun isTombstoned(ringId: String, nowSec: Long = System.currentTimeMillis() / 1000L): Boolean =
        synchronized(storeLock) {
            pruneTombstonesLocked(nowSec)
            val exp = tombstonedRings[ringId] ?: return@synchronized false
            exp > nowSec
        }

    fun trackNotificationId(notificationId: Int) {
        synchronized(storeLock) {
            activeNotificationIds.add(notificationId)
        }
    }

    fun untrackNotificationId(notificationId: Int) {
        synchronized(storeLock) {
            activeNotificationIds.remove(notificationId)
        }
    }

    fun drainNotificationIds(): List<Int> = synchronized(storeLock) {
        val out = activeNotificationIds.toList()
        activeNotificationIds.clear()
        out
    }

    fun upsertAll(newRings: List<VerifiedIncomingRing>, nowSec: Long = System.currentTimeMillis() / 1000L) {
        if (newRings.isEmpty()) {
            pruneExpired(nowSec)
            return
        }
        synchronized(storeLock) {
            pruneTombstonesLocked(nowSec)
            _rings.update { current ->
                val byId = LinkedHashMap<String, VerifiedIncomingRing>()
                for (r in current) {
                    if (r.expiresAtSec > nowSec && r.ringId !in tombstonedRings) {
                        byId[r.ringId] = r
                    }
                }
                for (r in newRings) {
                    if (r.expiresAtSec > nowSec && r.ringId !in tombstonedRings) {
                        byId[r.ringId] = r
                    }
                }
                val list = byId.values.toList()
                if (list.size > MAX_STORED_RINGS) {
                    list.takeLast(MAX_STORED_RINGS)
                } else {
                    list
                }
            }
        }
    }

    fun get(ringId: String): VerifiedIncomingRing? =
        _rings.value.firstOrNull { it.ringId == ringId }

    fun remove(ringId: String) {
        _rings.update { current -> current.filterNot { it.ringId == ringId } }
    }

    fun pruneExpired(nowSec: Long = System.currentTimeMillis() / 1000L) {
        synchronized(storeLock) {
            pruneTombstonesLocked(nowSec)
        }
        _rings.update { current -> current.filter { it.expiresAtSec > nowSec } }
    }

    fun clearAll() {
        synchronized(storeLock) {
            tombstonedRings.clear()
        }
        _rings.value = emptyList()
    }
}
