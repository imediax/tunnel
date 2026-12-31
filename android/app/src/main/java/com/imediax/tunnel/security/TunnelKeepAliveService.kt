package com.imediax.tunnel.security

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * In-RAM bridge between TunnelViewModel and TunnelKeepAliveService.
 * Holds zero room IDs, keys, tokens, or message text.
 */
object SessionKeepAliveBridge {
    private val lock = Any()
    private var burnHandler: (() -> Unit)? = null
    private var burnAsyncHandler: (((() -> Unit) -> Unit))? = null

    @Volatile
    var isWaitingForPeer: Boolean = false
        private set

    @Volatile
    var hasActiveSession: Boolean = false
        private set

    @Volatile
    var activeRoomCount: Int = 0
        private set

    fun updateSession(
        active: Boolean,
        waitingForPeer: Boolean,
        roomCount: Int = if (active) 1 else 0,
        onBurnRequested: (() -> Unit)?,
        onBurnAsync: (((() -> Unit) -> Unit))? = null,
    ) {
        synchronized(lock) {
            hasActiveSession = active
            activeRoomCount = if (active) roomCount.coerceAtLeast(1) else 0
            isWaitingForPeer = active && waitingForPeer
            burnHandler = if (active) onBurnRequested else null
            burnAsyncHandler = if (active) onBurnAsync else null
        }
    }

    fun clear() {
        synchronized(lock) {
            hasActiveSession = false
            activeRoomCount = 0
            isWaitingForPeer = false
            burnHandler = null
            burnAsyncHandler = null
        }
    }

    fun triggerBurn() {
        val handler: (() -> Unit)?
        synchronized(lock) {
            handler = burnHandler
            hasActiveSession = false
            activeRoomCount = 0
            isWaitingForPeer = false
            burnHandler = null
            burnAsyncHandler = null
        }
        handler?.invoke()
    }

    fun triggerBurnAndAwait(timeoutMs: Long = 1_500L) {
        val asyncHandler: (((() -> Unit) -> Unit))?
        val syncHandler: (() -> Unit)?
        synchronized(lock) {
            asyncHandler = burnAsyncHandler
            syncHandler = burnHandler
            hasActiveSession = false
            activeRoomCount = 0
            isWaitingForPeer = false
            burnHandler = null
            burnAsyncHandler = null
        }
        if (asyncHandler != null) {
            val latch = CountDownLatch(1)
            try {
                asyncHandler.invoke { latch.countDown() }
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                // Best effort bounded wait before task removal finishes
            }
        } else {
            syncHandler?.invoke()
        }
    }
}

/**
 * Zero-knowledge foreground service that keeps the app process alive while the user waits
 * for a peer to join or receives background notifications during an active room.
 *
 * Uses START_NOT_STICKY because all session keys live strictly in RAM.
 */
class TunnelKeepAliveService : Service() {
    companion object {
        private const val ACTION_START_OR_UPDATE = "com.imediax.tunnel.action.KEEP_ALIVE_SYNC"
        private const val ACTION_BURN_SESSION = "com.imediax.tunnel.action.KEEP_ALIVE_BURN"
        private val serviceLock = Any()

        @Volatile
        private var isRunning: Boolean = false

        fun startOrUpdate(context: Context, isWaitingForPeer: Boolean, roomCount: Int = 1) {
            val appCtx = context.applicationContext
            synchronized(serviceLock) {
                if (!SessionKeepAliveBridge.hasActiveSession) return
                if (isRunning && NotificationHelper.hasNotificationPermission(appCtx)) {
                    val manager = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    if (manager != null) {
                        val notification = NotificationHelper.buildKeepAliveNotification(
                            context = appCtx,
                            isWaitingForPeer = isWaitingForPeer,
                            burnActionPendingIntent = buildBurnPendingIntent(appCtx),
                            roomCount = roomCount.coerceAtLeast(1),
                        )
                        try {
                            manager.notify(NotificationPolicy.NOTIFICATION_ID_KEEP_ALIVE, notification)
                            return
                        } catch (_: SecurityException) {
                            // Fall through to stop cleanly if permission was revoked
                            stopLocked(appCtx)
                            return
                        }
                    }
                }
                val intent = Intent(appCtx, TunnelKeepAliveService::class.java).apply {
                    action = ACTION_START_OR_UPDATE
                }
                try {
                    ContextCompat.startForegroundService(appCtx, intent)
                } catch (_: SecurityException) {
                    isRunning = false
                } catch (_: IllegalStateException) {
                    // Ignore if OS rejects foreground service start from background
                    isRunning = false
                }
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            synchronized(serviceLock) {
                stopLocked(appCtx)
            }
        }

        private fun stopLocked(appCtx: Context) {
            isRunning = false
            try {
                appCtx.stopService(Intent(appCtx, TunnelKeepAliveService::class.java))
            } catch (_: Exception) {
                // Best effort stop
            }
        }

        private fun buildBurnPendingIntent(context: Context): PendingIntent {
            val burnIntent = Intent(context, TunnelKeepAliveService::class.java).apply {
                action = ACTION_BURN_SESSION
            }
            return PendingIntent.getService(
                context,
                1,
                burnIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val notification = NotificationHelper.buildKeepAliveNotification(
            context = this,
            isWaitingForPeer = SessionKeepAliveBridge.isWaitingForPeer,
            burnActionPendingIntent = buildBurnPendingIntent(this),
            roomCount = SessionKeepAliveBridge.activeRoomCount.coerceAtLeast(1),
        )
        // Always enter foreground before checking stop conditions to avoid ForegroundServiceDidNotStartInTimeException.
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NotificationPolicy.NOTIFICATION_ID_KEEP_ALIVE,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
                )
            } else {
                startForeground(NotificationPolicy.NOTIFICATION_ID_KEEP_ALIVE, notification)
            }
            synchronized(serviceLock) {
                isRunning = true
            }
        } catch (_: SecurityException) {
            synchronized(serviceLock) { isRunning = false }
            stopSelf()
            return START_NOT_STICKY
        } catch (_: IllegalStateException) {
            synchronized(serviceLock) { isRunning = false }
            stopSelf()
            return START_NOT_STICKY
        }

        if (action == ACTION_BURN_SESSION) {
            SessionKeepAliveBridge.triggerBurn()
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }
        if (!SessionKeepAliveBridge.hasActiveSession) {
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping Tunnel away from Recents ends the RAM-only room; never leave an orphaned notification.
        SessionKeepAliveBridge.triggerBurnAndAwait(1_500L)
        stopForegroundAndSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        synchronized(serviceLock) {
            isRunning = false
        }
        super.onDestroy()
    }

    private fun stopForegroundAndSelf() {
        synchronized(serviceLock) {
            isRunning = false
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
            // Best effort removal
        }
        stopSelf()
    }
}
