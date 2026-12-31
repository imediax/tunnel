package com.imediax.tunnel.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import com.imediax.tunnel.security.NotificationHelper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

sealed class UpdateInstallEvent {
    data object PendingUserAction : UpdateInstallEvent()
    data object Success : UpdateInstallEvent()
    data object Cancelled : UpdateInstallEvent()
    data class Failed(val message: String) : UpdateInstallEvent()
}

object UpdateInstallEvents {
    private val _events = MutableSharedFlow<UpdateInstallEvent>(replay = 1, extraBufferCapacity = 8)
    val events: SharedFlow<UpdateInstallEvent> = _events.asSharedFlow()

    internal fun emit(event: UpdateInstallEvent) {
        _events.tryEmit(event)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun consumeReplay() {
        _events.resetReplayCache()
    }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = IntentCompat.getParcelableExtra(
                    intent,
                    Intent.EXTRA_INTENT,
                    Intent::class.java,
                )
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    UpdateInstallEvents.emit(UpdateInstallEvent.PendingUserAction)
                    try {
                        context.startActivity(confirmIntent)
                    } catch (_: Exception) {
                        // Android 14+ BAL restriction fallback: post clickable confirmation notification.
                        NotificationHelper.postInstallConfirmationNotification(context, confirmIntent)
                    }
                } else {
                    UpdateInstallEvents.emit(UpdateInstallEvent.Failed("Missing system installer confirmation intent."))
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                AppUpdater.cleanupStaleUpdates(context)
                UpdateInstallEvents.emit(UpdateInstallEvent.Success)
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                AppUpdater.cleanupStaleUpdates(context)
                UpdateInstallEvents.emit(UpdateInstallEvent.Cancelled)
            }

            else -> {
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                AppUpdater.cleanupStaleUpdates(context)
                UpdateInstallEvents.emit(
                    UpdateInstallEvent.Failed(detail?.takeIf { it.isNotBlank() } ?: "Update installation failed ($status)."),
                )
            }
        }
    }
}
