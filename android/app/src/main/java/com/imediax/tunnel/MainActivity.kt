package com.imediax.tunnel

import android.app.Activity
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import com.imediax.tunnel.contacts.AppForegroundTracker
import com.imediax.tunnel.contacts.ContactCrypto
import com.imediax.tunnel.contacts.IncomingRingStore
import com.imediax.tunnel.contacts.RingActionReceiver
import com.imediax.tunnel.data.TunnelApiClient
import com.imediax.tunnel.ui.TunnelApp

class MainActivity : FragmentActivity() {
    private val incomingInviteUrl = mutableStateOf<String?>(null)
    private val inviteTrigger = mutableStateOf(0L)
    private val incomingContactCardUrl = mutableStateOf<String?>(null)
    private val contactCardTrigger = mutableStateOf(0L)
    private val incomingRingAction = mutableStateOf<Pair<String, String>?>(null)
    private val ringActionTrigger = mutableStateOf(0L)
    private val screenCaptureTrigger = mutableStateOf(0L)
    private var nextTriggerId = 1L
    private var nextContactTriggerId = 1L
    private var nextRingTriggerId = 1L
    private var nextCaptureTriggerId = 1L
    private var screenCaptureCallback: Activity.ScreenCaptureCallback? = null
    private var lastAppliedDarkTheme: Boolean? = null

    private fun applyEdgeToEdgeTheme(isDark: Boolean) {
        if (lastAppliedDarkTheme == isDark) return
        lastAppliedDarkTheme = isDark
        val barStyle = if (isDark) {
            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        }
        enableEdgeToEdge(
            statusBarStyle = barStyle,
            navigationBarStyle = barStyle,
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Always protect screen with FLAG_SECURE immediately before first composition
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        handleIncomingIntent(intent)

        enableEdgeToEdge()
        setContent {
            TunnelApp(
                modifier = Modifier.fillMaxSize(),
                incomingInviteUrl = incomingInviteUrl.value,
                inviteTrigger = inviteTrigger.value,
                incomingContactCardUrl = incomingContactCardUrl.value,
                contactCardTrigger = contactCardTrigger.value,
                incomingRingAction = incomingRingAction.value,
                ringActionTrigger = ringActionTrigger.value,
                screenCaptureTrigger = screenCaptureTrigger.value,
                onInviteConsumed = { incomingInviteUrl.value = null },
                onContactCardConsumed = { incomingContactCardUrl.value = null },
                onRingActionConsumed = { incomingRingAction.value = null },
                onEnsureFlagSecure = {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                },
                onThemeResolved = { isDark ->
                    applyEdgeToEdgeTheme(isDark)
                },
            )
        }
    }

    override fun onStart() {
        super.onStart()
        AppForegroundTracker.setForeground(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            registerScreenCaptureNotice()
        }
    }

    override fun onStop() {
        AppForegroundTracker.setForeground(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            unregisterScreenCaptureNotice()
        }
        super.onStop()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun registerScreenCaptureNotice() {
        if (screenCaptureCallback != null) return
        val cb = Activity.ScreenCaptureCallback {
            screenCaptureTrigger.value = nextCaptureTriggerId++
        }
        try {
            registerScreenCaptureCallback(mainExecutor, cb)
            screenCaptureCallback = cb
        } catch (_: SecurityException) {
            screenCaptureCallback = null
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterScreenCaptureNotice() {
        val cb = screenCaptureCallback ?: return
        screenCaptureCallback = null
        try {
            unregisterScreenCaptureCallback(cb)
        } catch (_: IllegalStateException) {
            // Already unregistered
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        when (action) {
            Intent.ACTION_VIEW -> {
                val uriString = (intent.data?.toString() ?: intent.dataString)?.take(2_048)
                if (!uriString.isNullOrBlank()) {
                    if (ContactCrypto.isLikelyContactCard(uriString)) {
                        incomingContactCardUrl.value = uriString
                        contactCardTrigger.value = nextContactTriggerId++
                    } else {
                        incomingInviteUrl.value = uriString
                        inviteTrigger.value = nextTriggerId++
                    }
                }
            }
            RingActionReceiver.ACTION_ACCEPT_RING,
            RingActionReceiver.ACTION_VIEW_RING,
            -> {
                val ringId = intent.getStringExtra(RingActionReceiver.EXTRA_RING_ID)?.trim().orEmpty()
                val nonce = intent.getStringExtra(RingActionReceiver.EXTRA_RING_NONCE).orEmpty()
                if (ringId.isNotEmpty() && nonce == IncomingRingStore.ringActionNonce) {
                    incomingRingAction.value = action to ringId
                    ringActionTrigger.value = nextRingTriggerId++
                }
            }
            Intent.ACTION_SEND -> {
                val rawText = (
                    intent.getStringExtra(Intent.EXTRA_TEXT)
                        ?: try {
                            intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
                        } catch (_: Exception) {
                            null
                        }
                    )?.take(8_192)
                if (!rawText.isNullOrBlank()) {
                    if (ContactCrypto.isLikelyContactCard(rawText)) {
                        val line = rawText.lineSequence().firstOrNull { ContactCrypto.isLikelyContactCard(it) }?.trim()
                            ?: rawText.trim()
                        incomingContactCardUrl.value = line.take(2_048)
                        contactCardTrigger.value = nextContactTriggerId++
                    } else {
                        val extracted = TunnelApiClient.extractInviteUrlFromText(rawText)
                        if (!extracted.isNullOrBlank()) {
                            incomingInviteUrl.value = extracted
                            inviteTrigger.value = nextTriggerId++
                        }
                    }
                }
            }
        }
        // Clear intent so rotation / recreation does not replay invite inspection
        intent.action = null
        intent.data = null
        intent.replaceExtras(Bundle())
    }
}
