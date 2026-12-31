package com.imediax.tunnel.contacts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.imediax.tunnel.BuildConfig
import com.imediax.tunnel.data.TunnelApiClient
import com.imediax.tunnel.security.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class RingActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_DECLINE_RING = "com.imediax.tunnel.ACTION_DECLINE_RING"
        const val ACTION_ACCEPT_RING = "com.imediax.tunnel.ACTION_ACCEPT_RING"
        const val ACTION_VIEW_RING = "com.imediax.tunnel.ACTION_VIEW_RING"
        const val EXTRA_RING_ID = "extra_ring_id"
        const val EXTRA_RING_NONCE = "extra_ring_nonce"

        private const val DECLINE_TIMEOUT_MS = 6_000L
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_DECLINE_RING) return
        val nonce = intent.getStringExtra(EXTRA_RING_NONCE).orEmpty()
        if (nonce != IncomingRingStore.ringActionNonce) return
        val ringId = intent.getStringExtra(EXTRA_RING_ID)?.trim().orEmpty()
        if (ringId.isNotEmpty()) {
            IncomingRingStore.markTombstoned(ringId)
            NotificationHelper.cancelRingNotification(context, ringId)
        } else {
            NotificationHelper.cancelRingNotification(context)
            return
        }

        val pendingResult = goAsync()
        scope.launch {
            try {
                withTimeoutOrNull(DECLINE_TIMEOUT_MS) {
                    val vault = try {
                        ContactVault.load(context)
                    } catch (_: VaultLoadException) {
                        null
                    } ?: return@withTimeoutOrNull
                    val baseUrl = context.getSharedPreferences("tunnel_settings", Context.MODE_PRIVATE)
                        .getString("server_url", BuildConfig.DEFAULT_BASE_URL)
                        ?.let {
                            try {
                                TunnelApiClient.normalizeBaseUrl(it, allowCleartextLocal = BuildConfig.DEBUG)
                            } catch (_: Exception) {
                                BuildConfig.DEFAULT_BASE_URL
                            }
                        } ?: BuildConfig.DEFAULT_BASE_URL
                    TunnelApiClient.pollMailbox(
                        baseUrl = baseUrl,
                        mailboxId = vault.identity.mailboxId,
                        authToken = vault.identity.authToken,
                        ackRingIds = listOf(ringId),
                    )
                }
            } catch (_: Exception) {
                // Best-effort ack-burn; TTL also expires the ring in 5 minutes
            } finally {
                pendingResult.finish()
            }
        }
    }
}
