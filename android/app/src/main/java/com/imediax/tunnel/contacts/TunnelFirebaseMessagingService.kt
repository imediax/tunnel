package com.imediax.tunnel.contacts

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.imediax.tunnel.BuildConfig
import com.imediax.tunnel.data.TunnelApiClient
import com.imediax.tunnel.security.NotificationHelper
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class TunnelFirebaseMessagingService : FirebaseMessagingService() {
    companion object {
        private const val TAG = "TunnelFcm"
        private const val PREFS_NAME = "tunnel_settings"
        const val KEY_ALLOW_UNPAIRED_RINGS = "allow_unpaired_rings"
        private const val FCM_WORK_TIMEOUT_MS = 8_000L
        private const val MIN_SPAM_ACK_REMAINING_MS = 1_500L

        private val tokenSyncMutex = Mutex()
        private val pendingFcmToken = AtomicReference<String?>(null)

        internal fun resolveServerBaseUrl(context: Context): String {
            val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString("server_url", null)
            return if (!saved.isNullOrBlank()) {
                try {
                    TunnelApiClient.normalizeBaseUrl(saved, allowCleartextLocal = BuildConfig.DEBUG)
                } catch (_: Exception) {
                    BuildConfig.DEFAULT_BASE_URL
                }
            } else {
                BuildConfig.DEFAULT_BASE_URL
            }
        }

        internal fun allowUnpairedRings(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ALLOW_UNPAIRED_RINGS, false)
    }

    override fun onNewToken(token: String) {
        val clean = token.trim()
        if (clean.isEmpty()) return
        val appContext = applicationContext
        pendingFcmToken.set(clean)
        runBlocking {
            withTimeoutOrNull(FCM_WORK_TIMEOUT_MS) {
                tokenSyncMutex.withLock {
                    val latest = pendingFcmToken.getAndSet(null) ?: return@withLock
                    val epoch = ContactVault.currentEpoch(appContext)
                    val vault = try {
                        ContactVault.load(appContext)
                    } catch (_: VaultLoadException) {
                        null
                    } ?: return@withLock
                    val baseUrl = resolveServerBaseUrl(appContext)
                    try {
                        val (popSig, ts) = ContactCrypto.signMailboxRegistration(vault.identity, latest)
                        TunnelApiClient.registerMailbox(
                            baseUrl = baseUrl,
                            mailboxId = vault.identity.mailboxId,
                            authToken = vault.identity.authToken,
                            fcmToken = latest,
                            sigPub = vault.identity.sigPubB64u,
                            boxPub = vault.identity.boxPubB64u,
                            ts = ts,
                            popSig = popSig,
                        )
                        if (ContactVault.currentEpoch(appContext) == epoch) {
                            ContactVault.updateSyncedState(appContext, latest, baseUrl)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "fcm_token_sync_failed type=${e.javaClass.simpleName}")
                    }
                }
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        if (remoteMessage.data["type"] != "ring") return
        val appContext = applicationContext
        val startElapsed = SystemClock.elapsedRealtime()
        val epoch = ContactVault.currentEpoch(appContext)
        val vault = try {
            ContactVault.load(appContext)
        } catch (_: VaultLoadException) {
            null
        } ?: return
        val allowUnpaired = allowUnpairedRings(appContext)
        val blockedHashes = vault.blockedSigPubHashes.toSet()
        // Hold FCM worker thread (and wakelock) until mailbox poll + ring notification finish.
        runBlocking {
            withTimeoutOrNull(FCM_WORK_TIMEOUT_MS) {
                try {
                    val baseUrl = resolveServerBaseUrl(appContext)
                    val polled = TunnelApiClient.pollMailbox(
                        baseUrl = baseUrl,
                        mailboxId = vault.identity.mailboxId,
                        authToken = vault.identity.authToken,
                    )
                    if (ContactVault.currentEpoch(appContext) != epoch) return@withTimeoutOrNull
                    val nowSec = if (polled.serverTime > 0L) polled.serverTime else (System.currentTimeMillis() / 1000L)
                    val validRings = mutableListOf<VerifiedIncomingRing>()
                    val invalidRingIds = mutableListOf<String>()
                    for (env in polled.rings) {
                        if (IncomingRingStore.isTombstoned(env.ringId, nowSec)) {
                            continue
                        }
                        val res = ContactCrypto.openAndVerifyRingDetailed(
                            recipientIdentity = vault.identity,
                            contacts = vault.contacts,
                            ringId = env.ringId,
                            ephemPubB64u = env.ephemPub,
                            ciphertext = env.ciphertext,
                            iv = env.iv,
                            expiresAtSec = env.expiresAt,
                            nowSec = nowSec,
                            allowCleartextLocal = BuildConfig.DEBUG,
                            allowUnknownSenders = allowUnpaired,
                            blockedSigPubHashes = blockedHashes,
                        )
                        val verified = res.ring
                        if (verified != null) {
                            validRings.add(verified)
                        } else {
                            Log.w(TAG, "ring_rejected reason=${res.rejectReason}")
                            invalidRingIds.add(env.ringId)
                        }
                    }
                    val remainingMs = FCM_WORK_TIMEOUT_MS - (SystemClock.elapsedRealtime() - startElapsed)
                    if (invalidRingIds.isNotEmpty() && remainingMs >= MIN_SPAM_ACK_REMAINING_MS) {
                        try {
                            TunnelApiClient.pollMailbox(
                                baseUrl = baseUrl,
                                mailboxId = vault.identity.mailboxId,
                                authToken = vault.identity.authToken,
                                ackRingIds = invalidRingIds,
                            )
                        } catch (_: Exception) {
                            // Best-effort spam ring burn
                        }
                    }
                    if (validRings.isNotEmpty() && ContactVault.currentEpoch(appContext) == epoch) {
                        IncomingRingStore.upsertAll(validRings, nowSec = nowSec)
                        if (!AppForegroundTracker.isForeground()) {
                            for (ring in validRings) {
                                NotificationHelper.postIncomingRingNotification(appContext, ring)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "ring_poll_failed type=${e.javaClass.simpleName}")
                }
            }
        }
    }
}
