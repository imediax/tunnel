package com.imediax.tunnel.security

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.imediax.tunnel.MainActivity
import com.imediax.tunnel.R
import com.imediax.tunnel.contacts.IncomingRingStore
import com.imediax.tunnel.contacts.RingActionReceiver
import com.imediax.tunnel.contacts.VerifiedIncomingRing

/**
 * Privacy-minimizing Android notification publisher.
 *
 * Security invariants:
 * - Room message/pairing/keep-alive alerts never include message plaintext, sender info, room IDs, or tokens.
 * - Incoming ring notifications show only a local contact nickname (or generic unpaired label),
 *   keep VISIBILITY_PRIVATE with a generic lockscreen publicVersion, and carry only an opaque
 *   ring ID plus a process-local 256-bit action nonce in PendingIntent extras.
 * - Disables launcher badge counts to avoid leaking message counts.
 */
object NotificationHelper {
    const val CHANNEL_ID = NotificationPolicy.CHANNEL_ID

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                NotificationPolicy.CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = NotificationPolicy.CHANNEL_DESCRIPTION
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
        if (manager.getNotificationChannel(NotificationPolicy.KEEP_ALIVE_CHANNEL_ID) == null) {
            val statusChannel = NotificationChannel(
                NotificationPolicy.KEEP_ALIVE_CHANNEL_ID,
                NotificationPolicy.KEEP_ALIVE_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = NotificationPolicy.KEEP_ALIVE_CHANNEL_DESCRIPTION
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(false)
                enableVibration(false)
                enableLights(false)
            }
            manager.createNotificationChannel(statusChannel)
        }
        if (manager.getNotificationChannel(NotificationPolicy.INCOMING_RING_CHANNEL_ID) == null) {
            val ringChannel = NotificationChannel(
                NotificationPolicy.INCOMING_RING_CHANNEL_ID,
                NotificationPolicy.INCOMING_RING_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = NotificationPolicy.INCOMING_RING_CHANNEL_DESCRIPTION
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                enableVibration(true)
                setShowBadge(false)
            }
            manager.createNotificationChannel(ringChannel)
        }
    }

    fun buildKeepAliveNotification(
        context: Context,
        isWaitingForPeer: Boolean,
        burnActionPendingIntent: PendingIntent?,
        roomCount: Int = 1,
    ): Notification {
        ensureChannel(context)
        val contentIntent = createOpenAppPendingIntent(context)
        val text = if (isWaitingForPeer) {
            NotificationPolicy.KEEP_ALIVE_TEXT_WAITING
        } else {
            NotificationPolicy.KEEP_ALIVE_TEXT_ACTIVE
        }
        val publicNotification = NotificationCompat.Builder(context, NotificationPolicy.KEEP_ALIVE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tunnel)
            .setContentTitle(NotificationPolicy.NOTIFICATION_TITLE)
            .setContentText(NotificationPolicy.KEEP_ALIVE_TEXT_LOCKSCREEN)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .build()

        val builder = NotificationCompat.Builder(context, NotificationPolicy.KEEP_ALIVE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tunnel)
            .setContentTitle(NotificationPolicy.NOTIFICATION_TITLE)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setContentIntent(contentIntent)
        if (burnActionPendingIntent != null) {
            builder.addAction(0, if (roomCount > 1) "Burn All" else "Burn Room", burnActionPendingIntent)
        }
        return builder.build()
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun postEvent(context: Context, event: NotificationEvent) {
        when (event) {
            NotificationEvent.NONE -> Unit
            NotificationEvent.PEER_CONNECTED -> postPeerConnectedNotification(context)
            NotificationEvent.NEW_MESSAGE -> postNewMessageNotification(context)
        }
    }

    fun postNewMessageNotification(context: Context) {
        postGenericNotification(
            context = context,
            notificationId = NotificationPolicy.NOTIFICATION_ID_MESSAGE,
            contentText = NotificationPolicy.NOTIFICATION_TEXT_NEW_MESSAGE,
            category = NotificationCompat.CATEGORY_MESSAGE,
        )
    }

    fun postPeerConnectedNotification(context: Context) {
        postGenericNotification(
            context = context,
            notificationId = NotificationPolicy.NOTIFICATION_ID_PAIRED,
            contentText = NotificationPolicy.NOTIFICATION_TEXT_PEER_CONNECTED,
            category = NotificationCompat.CATEGORY_STATUS,
        )
    }

    private const val NOTIFICATION_ID_INSTALL_CONFIRM = 1099

    private fun ringNotificationId(ringId: String): Int =
        NotificationPolicy.NOTIFICATION_ID_RING + (ringId.hashCode() and 0x0FFF)

    fun cancelRingNotification(context: Context, ringId: String? = null) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try {
            if (!ringId.isNullOrBlank()) {
                val id = ringNotificationId(ringId)
                IncomingRingStore.untrackNotificationId(id)
                manager.cancel(id)
            } else {
                manager.cancel(NotificationPolicy.NOTIFICATION_ID_RING)
                for (id in IncomingRingStore.drainNotificationIds()) {
                    manager.cancel(id)
                }
            }
        } catch (_: SecurityException) {
            // Ignore platform cancellation errors
        }
    }

    fun postInstallConfirmationNotification(context: Context, confirmIntent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return
        }
        ensureChannel(context)
        val pi = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_INSTALL_CONFIRM,
            confirmIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, NotificationPolicy.INCOMING_RING_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tunnel)
            .setContentTitle("Tunnel update ready")
            .setContentText("Tap to confirm installation.")
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_INSTALL_CONFIRM, notification)
        } catch (_: SecurityException) {
            // Ignore if revoked concurrently
        }
    }

    fun postIncomingRingNotification(context: Context, ring: VerifiedIncomingRing) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return
        }
        ensureChannel(context)

        val notifId = ringNotificationId(ring.ringId)
        val baseReqCode = notifId * 4
        val nonce = IncomingRingStore.ringActionNonce

        val viewIntent = Intent(context, MainActivity::class.java).apply {
            action = RingActionReceiver.ACTION_VIEW_RING
            putExtra(RingActionReceiver.EXTRA_RING_ID, ring.ringId)
            putExtra(RingActionReceiver.EXTRA_RING_NONCE, nonce)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val viewPi = PendingIntent.getActivity(
            context,
            baseReqCode + 1,
            viewIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val acceptIntent = Intent(context, MainActivity::class.java).apply {
            action = RingActionReceiver.ACTION_ACCEPT_RING
            putExtra(RingActionReceiver.EXTRA_RING_ID, ring.ringId)
            putExtra(RingActionReceiver.EXTRA_RING_NONCE, nonce)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val acceptPi = PendingIntent.getActivity(
            context,
            baseReqCode + 2,
            acceptIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val declineIntent = Intent(context, RingActionReceiver::class.java).apply {
            action = RingActionReceiver.ACTION_DECLINE_RING
            putExtra(RingActionReceiver.EXTRA_RING_ID, ring.ringId)
            putExtra(RingActionReceiver.EXTRA_RING_NONCE, nonce)
            setPackage(context.packageName)
        }
        val declinePi = PendingIntent.getBroadcast(
            context,
            baseReqCode + 3,
            declineIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val publicNotification = NotificationCompat.Builder(context, NotificationPolicy.INCOMING_RING_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tunnel)
            .setContentTitle(NotificationPolicy.NOTIFICATION_TITLE)
            .setContentText(NotificationPolicy.NOTIFICATION_TEXT_LOCKSCREEN)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        val bodyText = if (ring.isKnownContact) {
            "From ${ring.contact.nickname}"
        } else {
            "${ring.contact.nickname} — tap to review"
        }

        val notification = NotificationCompat.Builder(context, NotificationPolicy.INCOMING_RING_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tunnel)
            .setContentTitle("Incoming Tunnel Request")
            .setContentText(bodyText)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setAutoCancel(true)
            .setTimeoutAfter(300_000L)
            .setContentIntent(viewPi)
            .addAction(0, "Accept", acceptPi)
            .addAction(0, "Decline", declinePi)
            .build()

        try {
            IncomingRingStore.trackNotificationId(notifId)
            NotificationManagerCompat.from(context).notify(notifId, notification)
        } catch (_: SecurityException) {
            IncomingRingStore.untrackNotificationId(notifId)
            // Permission may have been revoked between check and notify
        }
    }

    fun cancelAllNotifications(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try {
            // Cancel only alert notifications so the ongoing keep-alive status notification remains intact while active.
            manager.cancel(NotificationPolicy.NOTIFICATION_ID_MESSAGE)
            manager.cancel(NotificationPolicy.NOTIFICATION_ID_PAIRED)
        } catch (_: SecurityException) {
            // Ignore platform cancellation errors if notification state changes concurrently
        }
    }

    private fun postGenericNotification(
        context: Context,
        notificationId: Int,
        contentText: String,
        category: String,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return
        }
        ensureChannel(context)

        val contentIntent = createOpenAppPendingIntent(context)
        val publicNotification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tunnel)
            .setContentTitle(NotificationPolicy.NOTIFICATION_TITLE)
            .setContentText(NotificationPolicy.NOTIFICATION_TEXT_LOCKSCREEN)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tunnel)
            .setContentTitle(NotificationPolicy.NOTIFICATION_TITLE)
            .setContentText(contentText)
            .setCategory(category)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        } catch (_: SecurityException) {
            // Permission may have been revoked between check and notify
        }
    }

    private fun createOpenAppPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
