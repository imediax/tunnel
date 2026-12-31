package com.imediax.tunnel.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.messaging.FirebaseMessaging
import com.imediax.tunnel.BuildConfig
import com.imediax.tunnel.contacts.ContactCrypto
import com.imediax.tunnel.contacts.ContactVault
import com.imediax.tunnel.contacts.IncomingRingStore
import com.imediax.tunnel.contacts.PairedContact
import com.imediax.tunnel.contacts.ParsedContactCard
import com.imediax.tunnel.contacts.RingInvitePayload
import com.imediax.tunnel.contacts.TunnelFirebaseMessagingService
import com.imediax.tunnel.contacts.VaultData
import com.imediax.tunnel.contacts.VaultLoadException
import com.imediax.tunnel.contacts.VerifiedIncomingRing
import com.imediax.tunnel.crypto.DecryptedImage
import com.imediax.tunnel.crypto.EncryptedEnvelope
import com.imediax.tunnel.crypto.EphemeralKeyPair
import com.imediax.tunnel.crypto.ImageCodec
import com.imediax.tunnel.crypto.SecretCrypto
import com.imediax.tunnel.crypto.ShortCodeCrypto
import com.imediax.tunnel.crypto.TunnelCryptoException
import com.imediax.tunnel.data.TunnelApiClient
import com.imediax.tunnel.data.TunnelHttpException
import com.imediax.tunnel.data.ParsedInviteLink
import com.imediax.tunnel.security.AppLockController
import com.imediax.tunnel.security.AppLockSnapshot
import com.imediax.tunnel.security.TunnelKeepAliveService
import com.imediax.tunnel.security.NotificationHelper
import com.imediax.tunnel.security.NotificationPolicy
import com.imediax.tunnel.security.SessionKeepAliveBridge
import com.imediax.tunnel.security.clearClipboard
import com.imediax.tunnel.security.generateQrBitmap
import com.imediax.tunnel.theme.ThemeMode
import com.imediax.tunnel.update.AppUpdater
import com.imediax.tunnel.update.UpdateInstallEvent
import com.imediax.tunnel.update.UpdateInstallEvents
import com.imediax.tunnel.update.UpdateManifest
import com.imediax.tunnel.update.UpdateStatus
import kotlin.coroutines.resume
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

enum class TunnelScreen {
    LOBBY,
    JOIN_CONFIRM,
    WAITING,
    CHAT,
    BURNED,
}

enum class TunnelTab {
    HOME,
    CONTACTS,
}

enum class ConnectionState {
    CONNECTED,
    RECONNECTING,
    OFFLINE,
}

data class ChatBubble(
    val id: String,
    val seq: Int,
    val text: String,
    val tsMs: Long,
    val isMe: Boolean,
    val vanishDurationSec: Int = 0,
    val vanishAtElapsedMs: Long? = null,
    val imageBitmap: Bitmap? = null,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
)

data class PendingPhotoUi(
    val previewBitmap: Bitmap,
    val mime: String,
    val width: Int,
    val height: Int,
    val byteSize: Int,
)

data class PendingInviteUi(
    val parsed: ParsedInviteLink,
    val passphraseRequired: Boolean,
    val expiresAtSec: Long,
    val fromShortCode: Boolean = false,
    val contactLabel: String = "",
)

data class ActiveRoomSummary(
    val roomId: String,
    val label: String,
    val isPaired: Boolean,
    val unreadCount: Int,
    val remainingLabel: String,
    val connectionState: ConnectionState,
    val hasPendingOutbound: Boolean,
)

data class PendingUntrustedOrigin(
    val rawInvite: String,
    val parsed: ParsedInviteLink,
    val contactLabel: String = "",
)

data class TunnelUiState(
    val screen: TunnelScreen = TunnelScreen.LOBBY,
    val activeTab: TunnelTab = TunnelTab.HOME,
    val contactSearchQuery: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val serverBaseUrl: String = BuildConfig.DEFAULT_BASE_URL,
    val appLock: AppLockSnapshot = AppLockSnapshot(false, false, 0L, null),
    val notificationsEnabled: Boolean = false,
    val errorMessage: String? = null,
    val isBusy: Boolean = false,
    val busyLabel: String = "",
    // Lobby create options
    val ttlSeconds: Int = 3600,
    val vanishSeconds: Int = 0,
    val idleBurnSeconds: Int = 0,
    val usePassphrase: Boolean = false,
    val createPassphrase: String = "",
    val joinLinkInput: String = "",
    val joinCodeInput: String = "",
    // Untrusted origin confirmation prompt
    val untrustedOriginPrompt: PendingUntrustedOrigin? = null,
    // Join confirm options
    val pendingInvite: PendingInviteUi? = null,
    val joinPassphrase: String = "",
    val joinVanishSeconds: Int = 0,
    // Waiting / Active room state (strictly RAM-only)
    val activeRoomId: String? = null,
    val activeRoomLabel: String = "",
    val activeRooms: List<ActiveRoomSummary> = emptyList(),
    val inviteUrl: String = "",
    val inviteQrBitmap: Bitmap? = null,
    val shortCodeDisplay: String = "",
    val shortCodeRemainingLabel: String = "",
    val isGeneratingShortCode: Boolean = false,
    val shortCodeSasReminderVisible: Boolean = false,
    val screenCaptureNoticeVisible: Boolean = false,
    val connectionState: ConnectionState = ConnectionState.CONNECTED,
    val peerAckSeq: Int = 0,
    val clipboardClearRemainingSec: Int = 0,
    val safetyCode: String = "",
    val remainingLabel: String = "",
    val messages: List<ChatBubble> = emptyList(),
    val composerText: String = "",
    val pendingPhoto: PendingPhotoUi? = null,
    val isAttachingPhoto: Boolean = false,
    val isSending: Boolean = false,
    val hasPendingOutbound: Boolean = false,
    val burnedReason: String = "",
    val nowElapsedMs: Long = 0L,
    // In-app auto-updater state
    val updateManifest: UpdateManifest? = null,
    val isUpdateForced: Boolean = false,
    val isUpdatingApp: Boolean = false,
    val updateProgress: Float = 0f,
    val updateStatusLabel: String = "",
    val updateNeedsPermission: Boolean = false,
    val updateError: String? = null,
    val isCheckingForUpdate: Boolean = false,
    val updateCheckNotice: String? = null,
    // Opt-in Zero-Knowledge Paired Contacts + FCM Ring state
    val contactsEnabled: Boolean = false,
    val allowUnpairedRings: Boolean = false,
    val blockedSendersCount: Int = 0,
    val contacts: List<PairedContact> = emptyList(),
    val myShortIdentity: String = "",
    val myContactCardUrl: String = "",
    val contactPushReady: Boolean = false,
    val contactAddCodeDisplay: String = "",
    val contactAddCodeRemainingLabel: String = "",
    val isGeneratingContactCode: Boolean = false,
    val isContactsBusy: Boolean = false,
    val contactsError: String? = null,
    val pendingContactCard: ParsedContactCard? = null,
    val showAddContactDialog: Boolean = false,
    val pendingRelaySwitchUrl: String? = null,
    val incomingRings: List<VerifiedIncomingRing> = emptyList(),
    val ringingContactName: String = "",
) {
    val inSensitiveRoom: Boolean
        get() = screen == TunnelScreen.WAITING || screen == TunnelScreen.CHAT
}

/**
 * Strictly RAM-only ViewModel for Tunnel.
 * Zero room keys, tokens, or messages are ever written to disk, SharedPreferences, or SQLite.
 * Only non-sensitive app settings (App Lock boolean, notifications boolean, idle burn, server URL) are stored in prefs.
 */
class TunnelViewModel(application: Application) : AndroidViewModel(application) {
    companion object {
        const val MAX_CONCURRENT_ROOMS = 5
        private const val MAX_IMAGES_PER_ROOM = 20
        private const val PREFS_NAME = "tunnel_settings"
        private const val KEY_APP_LOCK_ENABLED = "app_lock_enabled"
        private const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
        private const val KEY_IDLE_BURN_SECONDS = "idle_burn_seconds"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val MAX_COMPOSER_CHARS = 16_000
        private const val MAX_PASSPHRASE_CHARS = 512
        private const val MAX_INVITE_INPUT_CHARS = 2_048
        private const val MAX_RENDERED_BUBBLES = 500
        private const val MAX_TOTAL_BUBBLE_CHARS = 2_000_000
        private const val FCM_RESYNC_INTERVAL_SEC = 12L * 3600L
        private const val CLIPBOARD_CLEAR_DELAY_MS = 60_000L
        private val ALLOWED_IDLE_BURN_VALUES = setOf(0, 300, 900, 1800)
        private val burnScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    private data class PendingPhotoMemory(
        val image: DecryptedImage,
        val ui: PendingPhotoUi,
    )

    private data class PendingOutbound(
        val text: String,
        val nowMs: Long,
        val envelope: EncryptedEnvelope,
        val imageBitmap: Bitmap? = null,
        val imageWidth: Int = 0,
        val imageHeight: Int = 0,
        val pendingPhotoUi: PendingPhotoUi? = null,
    )

    private class ActiveRoomMemory(
        val serverBaseUrl: String,
        val roomId: String,
        val label: String,
        val role: String,
        var authToken: String,
        var joinToken: String = "",
        val passphraseRequired: Boolean = false,
        var hostPubB64u: String,
        var guestPubB64u: String?,
        var keyPair: EphemeralKeyPair?,
        var passphrase: String,
        var expiresAtElapsedMs: Long,
        val vanishSec: Int,
        var session: SecretCrypto.RatchetSession? = null,
        var lastAckSeq: Int = 0,
        var lastActivityElapsedMs: Long = SystemClock.elapsedRealtime(),
        var lastUserInteractionElapsedMs: Long = SystemClock.elapsedRealtime(),
        var pollFailureCount: Int = 0,
        var consecutiveDecryptErrors: Int = 0,
        var pollHalted: Boolean = false,
        var shortCodeExpiresAtElapsedMs: Long = 0L,
        var isPollingNow: Boolean = false,
        var pendingPhoto: PendingPhotoMemory? = null,
        var isAttachingPhoto: Boolean = false,
        var pendingOutbound: PendingOutbound? = null,
        var inviteUrl: String = "",
        var inviteQrBitmap: Bitmap? = null,
        var shortCodeDisplay: String = "",
        var shortCodeRemainingLabel: String = "",
        var isGeneratingShortCode: Boolean = false,
        var shortCodeSasReminderVisible: Boolean = false,
        var screenCaptureNoticeVisible: Boolean = false,
        var connectionState: ConnectionState = ConnectionState.CONNECTED,
        var peerAckSeq: Int = 0,
        var safetyCode: String = "",
        var messages: List<ChatBubble> = emptyList(),
        var composerText: String = "",
        var isSending: Boolean = false,
        var ringingContactName: String = "",
        var unreadCount: Int = 0,
        var pollJob: Job? = null,
    )

    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lockController = AppLockController(prefs.getBoolean(KEY_APP_LOCK_ENABLED, false))

    private val initialIdleBurnSeconds: Int =
        prefs.getInt(KEY_IDLE_BURN_SECONDS, 0).takeIf { it in ALLOWED_IDLE_BURN_VALUES } ?: 0

    private val initialThemeMode: ThemeMode = when (prefs.getString(KEY_THEME_MODE, null)) {
        ThemeMode.DARK.name -> ThemeMode.DARK
        ThemeMode.LIGHT.name -> ThemeMode.LIGHT
        else -> ThemeMode.SYSTEM
    }

    private val initialServerUrl: String = run {
        val saved = prefs.getString(KEY_SERVER_URL, null)
        if (!saved.isNullOrBlank()) {
            try {
                TunnelApiClient.normalizeBaseUrl(saved, allowCleartextLocal = BuildConfig.DEBUG)
            } catch (_: Exception) {
                BuildConfig.DEFAULT_BASE_URL
            }
        } else {
            BuildConfig.DEFAULT_BASE_URL
        }
    }

    private val _uiState = MutableStateFlow(
        TunnelUiState(
            themeMode = initialThemeMode,
            serverBaseUrl = initialServerUrl,
            appLock = lockController.snapshot(),
            notificationsEnabled = prefs.getBoolean(KEY_NOTIFICATIONS_ENABLED, false),
            idleBurnSeconds = initialIdleBurnSeconds,
            allowUnpairedRings = prefs.getBoolean(TunnelFirebaseMessagingService.KEY_ALLOW_UNPAIRED_RINGS, false),
        ),
    )
    val uiState: StateFlow<TunnelUiState> = _uiState.asStateFlow()

    private val rooms = LinkedHashMap<String, ActiveRoomMemory>()
    private var selectedRoomId: String? = null
    private var nextRoomNumber: Int = 1
    private var inspectJob: Job? = null
    private var inspectRequestSeq: Long = 0L
    private var tickerJob: Job? = null
    private var contactCodeTickerJob: Job? = null
    private var mailboxSyncJob: Job? = null
    private var updateJob: Job? = null
    private var clipboardClearJob: Job? = null
    private var clipboardClearAtElapsedMs: Long = 0L
    private var lastDownloadedApkFile: java.io.File? = null
    @Volatile
    private var isAppForeground: Boolean = true

    init {
        AppUpdater.cleanupStaleUpdates(application)
        viewModelScope.launch {
            IncomingRingStore.rings.collect { rings ->
                _uiState.update { it.copy(incomingRings = rings) }
            }
        }
        viewModelScope.launch {
            UpdateInstallEvents.events.collect { event ->
                UpdateInstallEvents.consumeReplay()
                when (event) {
                    is UpdateInstallEvent.PendingUserAction -> {
                        suppressNextAutoLockOnce()
                        _uiState.update {
                            it.copy(
                                isUpdatingApp = false,
                                updateStatusLabel = "Confirm update in system dialog…",
                            )
                        }
                    }
                    is UpdateInstallEvent.Success -> {
                        lastDownloadedApkFile = null
                        _uiState.update {
                            it.copy(
                                updateManifest = null,
                                isUpdateForced = false,
                                isUpdatingApp = false,
                                updateProgress = 0f,
                                updateStatusLabel = "",
                                updateError = null,
                                updateCheckNotice = "Update installed.",
                            )
                        }
                    }
                    is UpdateInstallEvent.Cancelled -> {
                        lastDownloadedApkFile = null
                        _uiState.update {
                            it.copy(
                                isUpdatingApp = false,
                                updateProgress = 0f,
                                updateStatusLabel = "",
                                updateError = "Update cancelled.",
                            )
                        }
                    }
                    is UpdateInstallEvent.Failed -> {
                        lastDownloadedApkFile = null
                        _uiState.update {
                            it.copy(
                                isUpdatingApp = false,
                                updateProgress = 0f,
                                updateStatusLabel = "",
                                updateError = event.message,
                            )
                        }
                    }
                }
            }
        }
        loadExistingVaultAndSync()
        checkForUpdates(manual = false)
    }

    // --- In-App Auto-Updater ---

    fun checkForUpdates(manual: Boolean = false) {
        if (_uiState.value.isCheckingForUpdate || _uiState.value.isUpdatingApp) return
        val baseUrl = _uiState.value.serverBaseUrl
        _uiState.update {
            it.copy(
                isCheckingForUpdate = true,
                updateCheckNotice = if (manual) "Checking for updates…" else it.updateCheckNotice,
            )
        }
        viewModelScope.launch {
            try {
                val manifest = AppUpdater.fetchLatestManifest(baseUrl)
                when (manifest.evaluate(BuildConfig.VERSION_CODE, serverBaseUrl = baseUrl)) {
                    UpdateStatus.UP_TO_DATE -> {
                        _uiState.update {
                            it.copy(
                                isCheckingForUpdate = false,
                                updateCheckNotice = if (manual) "You're up to date (v${BuildConfig.VERSION_NAME})." else null,
                            )
                        }
                    }
                    UpdateStatus.OPTIONAL_UPDATE -> {
                        _uiState.update {
                            it.copy(
                                isCheckingForUpdate = false,
                                updateManifest = manifest,
                                isUpdateForced = false,
                                updateError = null,
                                updateNeedsPermission = false,
                                updateCheckNotice = if (manual) "Update v${manifest.versionName} available." else null,
                            )
                        }
                    }
                    UpdateStatus.FORCE_UPDATE -> {
                        _uiState.update {
                            it.copy(
                                isCheckingForUpdate = false,
                                updateManifest = manifest,
                                isUpdateForced = true,
                                updateError = null,
                                updateNeedsPermission = false,
                                updateCheckNotice = null,
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.update {
                    it.copy(
                        isCheckingForUpdate = false,
                        updateCheckNotice = if (manual) (e.message ?: "Update check failed.") else null,
                    )
                }
            }
        }
    }

    fun dismissUpdateDialog() {
        val state = _uiState.value
        if (state.isUpdateForced || state.isUpdatingApp) return
        _uiState.update {
            it.copy(
                updateManifest = null,
                updateProgress = 0f,
                updateStatusLabel = "",
                updateError = null,
                updateNeedsPermission = false,
            )
        }
    }

    fun refreshUnknownSourcesPermission() {
        if (_uiState.value.updateNeedsPermission && AppUpdater.canInstallPackages(getApplication())) {
            _uiState.update { it.copy(updateNeedsPermission = false, updateError = null) }
        }
    }

    fun startAppUpdate() {
        val manifest = _uiState.value.updateManifest ?: return
        if (_uiState.value.isUpdatingApp) return
        val app = getApplication<Application>()
        if (!AppUpdater.canInstallPackages(app)) {
            _uiState.update { it.copy(updateNeedsPermission = true, updateError = null) }
            return
        }
        _uiState.update {
            it.copy(
                isUpdatingApp = true,
                updateNeedsPermission = false,
                updateProgress = 0f,
                updateStatusLabel = "Downloading v${manifest.versionName}…",
                updateError = null,
            )
        }
        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            var downloadedFile: java.io.File? = null
            try {
                val apkFile = AppUpdater.downloadVerifiedApk(app, manifest) { frac ->
                    _uiState.update {
                        it.copy(
                            updateProgress = frac,
                            updateStatusLabel = if (frac >= 1f) {
                                "SHA-256 verified · preparing installer…"
                            } else {
                                "Downloading ${(frac * 100).toInt()}%…"
                            },
                        )
                    }
                }
                downloadedFile = apkFile
                lastDownloadedApkFile = apkFile
                suppressNextAutoLockOnce()
                AppUpdater.installApk(app, apkFile)
            } catch (e: Exception) {
                downloadedFile?.delete()
                if (lastDownloadedApkFile === downloadedFile) lastDownloadedApkFile = null
                if (e is CancellationException) {
                    clearAutoLockSuppression()
                    _uiState.update {
                        it.copy(
                            isUpdatingApp = false,
                            updateProgress = 0f,
                            updateStatusLabel = "",
                            updateError = "Download cancelled.",
                        )
                    }
                    throw e
                }
                clearAutoLockSuppression()
                _uiState.update {
                    it.copy(
                        isUpdatingApp = false,
                        updateProgress = 0f,
                        updateStatusLabel = "",
                        updateError = e.message ?: "Update failed.",
                    )
                }
            }
        }
    }

    fun cancelAppUpdate() {
        updateJob?.cancel()
        updateJob = null
        lastDownloadedApkFile?.delete()
        lastDownloadedApkFile = null
        clearAutoLockSuppression()
        _uiState.update {
            it.copy(
                isUpdatingApp = false,
                updateProgress = 0f,
                updateStatusLabel = "",
                updateError = "Download cancelled.",
            )
        }
    }

    // --- Opt-In Zero-Knowledge Paired Contacts + FCM Ring ---

    private suspend fun fetchFcmTokenOrEmpty(): String =
        withTimeoutOrNull(5_000L) {
            suspendCancellableCoroutine { cont ->
                try {
                    FirebaseMessaging.getInstance().token
                        .addOnSuccessListener { token ->
                            if (cont.isActive) cont.resume(token?.trim().orEmpty())
                        }
                        .addOnFailureListener {
                            if (cont.isActive) cont.resume("")
                        }
                        .addOnCanceledListener {
                            if (cont.isActive) cont.resume("")
                        }
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume("")
                }
            }
        }.orEmpty()

    private fun applyVaultToState(vault: VaultData?) {
        if (vault == null) {
            _uiState.update {
                it.copy(
                    contactsEnabled = false,
                    contacts = emptyList(),
                    blockedSendersCount = 0,
                    myShortIdentity = "",
                    myContactCardUrl = "",
                    contactPushReady = false,
                    contactAddCodeDisplay = "",
                    contactAddCodeRemainingLabel = "",
                )
            }
            return
        }
        val baseUrl = _uiState.value.serverBaseUrl
        _uiState.update {
            it.copy(
                contactsEnabled = true,
                contacts = vault.contacts,
                blockedSendersCount = vault.blockedSigPubHashes.size,
                myShortIdentity = ContactCrypto.shortIdentityCode(vault.identity.mailboxId),
                myContactCardUrl = ContactCrypto.buildContactCardUrl(baseUrl, vault.identity),
                contactPushReady = vault.identity.lastSyncedFcmToken.isNotBlank() &&
                    vault.identity.registeredServerUrl == baseUrl,
            )
        }
    }

    private fun loadExistingVaultAndSync() {
        mailboxSyncJob?.cancel()
        mailboxSyncJob = viewModelScope.launch {
            val vault = try {
                withContext(Dispatchers.IO) { ContactVault.load(getApplication()) }
            } catch (e: VaultLoadException) {
                _uiState.update { it.copy(errorMessage = e.message) }
                return@launch
            } ?: return@launch
            applyVaultToState(vault)
            syncMailboxAndPoll(vault, forceSync = false)
        }
    }

    fun enablePairedContacts() {
        if (_uiState.value.isContactsBusy) return
        _uiState.update { it.copy(isContactsBusy = true, contactsError = null) }
        mailboxSyncJob?.cancel()
        mailboxSyncJob = viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val vault = withContext(Dispatchers.IO) { ContactVault.getOrCreate(app) }
                applyVaultToState(vault)
                syncMailboxAndPoll(vault, forceSync = true)
                _uiState.update { it.copy(isContactsBusy = false) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.update {
                    it.copy(isContactsBusy = false, errorMessage = e.message ?: "Could not enable paired contacts.")
                }
            }
        }
    }

    private suspend fun syncMailboxAndPoll(vault: VaultData, forceSync: Boolean) {
        val app = getApplication<Application>()
        val baseUrl = _uiState.value.serverBaseUrl
        val epoch = withContext(Dispatchers.IO) { ContactVault.currentEpoch(app) }
        try {
            val fcmToken = fetchFcmTokenOrEmpty()
            val nowSec = System.currentTimeMillis() / 1000L
            val stale = nowSec - vault.identity.lastFcmSyncAtSec > FCM_RESYNC_INTERVAL_SEC
            val originChanged = vault.identity.registeredServerUrl != baseUrl
            val shouldRegister = forceSync ||
                originChanged ||
                vault.identity.lastSyncedFcmToken.isBlank() ||
                (fcmToken.isNotBlank() && fcmToken != vault.identity.lastSyncedFcmToken) ||
                stale
            if (shouldRegister) {
                val (popSig, ts) = withContext(Dispatchers.Default) {
                    ContactCrypto.signMailboxRegistration(vault.identity, fcmToken)
                }
                if (withContext(Dispatchers.IO) { ContactVault.currentEpoch(app) } != epoch) return
                TunnelApiClient.registerMailbox(
                    baseUrl = baseUrl,
                    mailboxId = vault.identity.mailboxId,
                    authToken = vault.identity.authToken,
                    fcmToken = fcmToken,
                    sigPub = vault.identity.sigPubB64u,
                    boxPub = vault.identity.boxPubB64u,
                    ts = ts,
                    popSig = popSig,
                )
                if (withContext(Dispatchers.IO) { ContactVault.currentEpoch(app) } != epoch) return
                val updated = withContext(Dispatchers.IO) {
                    try {
                        ContactVault.updateSyncedState(app, fcmToken, baseUrl)
                    } catch (_: VaultLoadException) {
                        null
                    }
                }
                if (updated != null && withContext(Dispatchers.IO) { ContactVault.currentEpoch(app) } == epoch) {
                    applyVaultToState(updated)
                } else {
                    _uiState.update { it.copy(contactPushReady = fcmToken.isNotBlank()) }
                }
            }
        } catch (_: Exception) {
            // Non-fatal: polling fallback and next foreground retry will catch up
        }
        if (withContext(Dispatchers.IO) { ContactVault.currentEpoch(app) } == epoch) {
            pollMailboxOnce()
        }
    }

    fun setAllowUnpairedRings(enabled: Boolean) {
        prefs.edit().putBoolean(TunnelFirebaseMessagingService.KEY_ALLOW_UNPAIRED_RINGS, enabled).apply()
        _uiState.update { it.copy(allowUnpairedRings = enabled) }
    }

    fun pollMailboxOnce() {
        val app = getApplication<Application>()
        val baseUrl = _uiState.value.serverBaseUrl
        val allowUnpaired = _uiState.value.allowUnpairedRings
        viewModelScope.launch {
            val epoch = withContext(Dispatchers.IO) { ContactVault.currentEpoch(app) }
            val vault = try {
                withContext(Dispatchers.IO) { ContactVault.load(app) }
            } catch (_: VaultLoadException) {
                null
            } ?: return@launch
            val blockedHashes = vault.blockedSigPubHashes.toSet()
            try {
                val polled = TunnelApiClient.pollMailbox(
                    baseUrl = baseUrl,
                    mailboxId = vault.identity.mailboxId,
                    authToken = vault.identity.authToken,
                )
                if (withContext(Dispatchers.IO) { ContactVault.currentEpoch(app) } != epoch) return@launch
                val nowSec = if (polled.serverTime > 0L) polled.serverTime else (System.currentTimeMillis() / 1000L)
                val validRings = mutableListOf<VerifiedIncomingRing>()
                val invalidIds = mutableListOf<String>()
                for (env in polled.rings) {
                    if (IncomingRingStore.isTombstoned(env.ringId, nowSec)) {
                        continue
                    }
                    val verified = withContext(Dispatchers.Default) {
                        ContactCrypto.openAndVerifyRing(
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
                    }
                    if (verified != null) validRings.add(verified) else invalidIds.add(env.ringId)
                }
                if (invalidIds.isNotEmpty()) {
                    try {
                        TunnelApiClient.pollMailbox(
                            baseUrl = baseUrl,
                            mailboxId = vault.identity.mailboxId,
                            authToken = vault.identity.authToken,
                            ackRingIds = invalidIds,
                        )
                    } catch (_: Exception) {
                        // Best-effort spam ring burn
                    }
                }
                if (withContext(Dispatchers.IO) { ContactVault.currentEpoch(app) } == epoch) {
                    IncomingRingStore.upsertAll(validRings, nowSec = nowSec)
                }
            } catch (_: Exception) {
                // Silent offline tolerance
            }
        }
    }

    fun clearBlockedSenders() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                val updated = withContext(Dispatchers.IO) { ContactVault.clearBlockedSenders(app) }
                if (updated != null) applyVaultToState(updated)
            } catch (e: VaultLoadException) {
                _uiState.update { it.copy(errorMessage = e.message) }
            }
        }
    }

    fun blockIncomingRingSender(ring: VerifiedIncomingRing) {
        IncomingRingStore.markTombstoned(ring.ringId)
        NotificationHelper.cancelRingNotification(getApplication(), ring.ringId)
        ackBurnRingInBackground(ring.ringId)
        val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                val sigHash = withContext(Dispatchers.Default) {
                    ContactCrypto.sigPubHash(ring.contact.sigPubB64u)
                }
                val updated = withContext(Dispatchers.IO) {
                    ContactVault.blockSenderSigHash(app, sigHash)
                }
                if (updated != null) applyVaultToState(updated)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not block sender.") }
            }
        }
    }

    fun generateContactAddCode() {
        if (_uiState.value.isGeneratingContactCode) return
        val app = getApplication<Application>()
        val baseUrl = _uiState.value.serverBaseUrl
        _uiState.update { it.copy(isGeneratingContactCode = true, contactsError = null) }
        viewModelScope.launch {
            try {
                val vault = withContext(Dispatchers.IO) { ContactVault.getOrCreate(app) }
                applyVaultToState(vault)
                repeat(2) { attempt ->
                    val code = ShortCodeCrypto.generateShortCode()
                    val enc = withContext(Dispatchers.Default) {
                        ContactCrypto.encryptContactAddCode(code, vault.identity)
                    }
                    try {
                        val resp = TunnelApiClient.registerContactCode(
                            baseUrl = baseUrl,
                            lookupId = enc.lookupId,
                            payload = enc.payload,
                            iv = enc.iv,
                        )
                        val expElapsed = computeExpiresAtElapsedMs(resp.expiresAt, resp.serverTime)
                        _uiState.update {
                            it.copy(
                                isGeneratingContactCode = false,
                                contactAddCodeDisplay = enc.displayCode,
                                contactAddCodeRemainingLabel = formatRemainingElapsed(expElapsed),
                            )
                        }
                        contactCodeTickerJob?.cancel()
                        contactCodeTickerJob = viewModelScope.launch {
                            while (isActive) {
                                val nowEl = SystemClock.elapsedRealtime()
                                if (nowEl >= expElapsed) {
                                    _uiState.update {
                                        it.copy(contactAddCodeDisplay = "", contactAddCodeRemainingLabel = "")
                                    }
                                    break
                                }
                                _uiState.update {
                                    it.copy(contactAddCodeRemainingLabel = formatRemainingElapsed(expElapsed, nowEl))
                                }
                                delay(1000L)
                            }
                        }
                        return@launch
                    } catch (e: TunnelHttpException) {
                        if (e.statusCode == 409 && attempt == 0) return@repeat
                        throw e
                    }
                }
                _uiState.update {
                    it.copy(isGeneratingContactCode = false, errorMessage = "Contact code collision. Please retry.")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.update {
                    it.copy(
                        isGeneratingContactCode = false,
                        errorMessage = e.message ?: "Could not generate contact add code.",
                    )
                }
            }
        }
    }

    fun openAddContactDialog() {
        _uiState.update { it.copy(showAddContactDialog = true, contactsError = null) }
    }

    fun closeAddContactDialog() {
        _uiState.update {
            it.copy(showAddContactDialog = false, pendingContactCard = null, contactsError = null)
        }
    }

    fun clearPendingContactCard() {
        _uiState.update { it.copy(pendingContactCard = null, contactsError = null) }
    }

    fun inspectContactCardFromRaw(raw: String) {
        val parsed = ContactCrypto.parseContactCard(raw, allowCleartextLocal = BuildConfig.DEBUG)
        if (parsed == null) {
            _uiState.update {
                it.copy(
                    activeTab = if (!it.inSensitiveRoom) TunnelTab.CONTACTS else it.activeTab,
                    showAddContactDialog = true,
                    contactsError = "Invalid Tunnel contact card link or QR code.",
                )
            }
            return
        }
        viewModelScope.launch {
            val vault = try {
                withContext(Dispatchers.IO) { ContactVault.getOrCreate(getApplication()) }
            } catch (e: VaultLoadException) {
                _uiState.update {
                    it.copy(
                        activeTab = if (!it.inSensitiveRoom) TunnelTab.CONTACTS else it.activeTab,
                        showAddContactDialog = true,
                        contactsError = e.message,
                    )
                }
                return@launch
            }
            applyVaultToState(vault)
            if (parsed.mailboxId == vault.identity.mailboxId) {
                _uiState.update {
                    it.copy(
                        activeTab = if (!it.inSensitiveRoom) TunnelTab.CONTACTS else it.activeTab,
                        showAddContactDialog = true,
                        contactsError = "That's your own contact card.",
                    )
                }
                return@launch
            }
            _uiState.update {
                it.copy(
                    activeTab = if (!it.inSensitiveRoom) TunnelTab.CONTACTS else it.activeTab,
                    showAddContactDialog = true,
                    pendingContactCard = parsed,
                    contactsError = null,
                )
            }
        }
    }

    fun lookupContactAddCode(rawCode: String) {
        val norm = ShortCodeCrypto.normalizeShortCode(rawCode)
        if (norm.isEmpty()) {
            _uiState.update { it.copy(contactsError = "Enter a valid 10-character contact add code (no 0/O/1/I/L).") }
            return
        }
        val baseUrl = _uiState.value.serverBaseUrl
        _uiState.update { it.copy(isContactsBusy = true, contactsError = null) }
        viewModelScope.launch {
            try {
                val lookupId = withContext(Dispatchers.Default) { ContactCrypto.deriveContactCodeLookupId(norm) }
                val found = TunnelApiClient.lookupContactCode(baseUrl = baseUrl, lookupId = lookupId)
                val parsed = withContext(Dispatchers.Default) {
                    ContactCrypto.decryptContactAddCode(norm, found.payload, found.iv)
                }
                val vault = withContext(Dispatchers.IO) { ContactVault.getOrCreate(getApplication()) }
                applyVaultToState(vault)
                if (parsed.mailboxId == vault.identity.mailboxId) {
                    _uiState.update {
                        it.copy(isContactsBusy = false, contactsError = "That's your own contact add code.")
                    }
                    return@launch
                }
                _uiState.update {
                    it.copy(isContactsBusy = false, pendingContactCard = parsed, contactsError = null)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.update {
                    it.copy(
                        isContactsBusy = false,
                        contactsError = e.message ?: "Contact add code not found, already used, or expired.",
                    )
                }
            }
        }
    }

    fun savePendingContact(nickname: String) {
        val card = _uiState.value.pendingContactCard ?: return
        val cleanName = nickname.trim().take(32)
        if (cleanName.isEmpty()) {
            _uiState.update { it.copy(contactsError = "Enter a nickname for this contact.") }
            return
        }
        viewModelScope.launch {
            try {
                val contact = PairedContact(
                    mailboxId = card.mailboxId,
                    nickname = cleanName,
                    sigPubB64u = card.sigPubB64u,
                    boxPubB64u = card.boxPubB64u,
                    addedAtSec = System.currentTimeMillis() / 1000L,
                )
                val updated = withContext(Dispatchers.IO) {
                    ContactVault.addOrUpdateContact(getApplication(), contact)
                }
                applyVaultToState(updated)
                _uiState.update {
                    it.copy(showAddContactDialog = false, pendingContactCard = null, contactsError = null)
                }
            } catch (e: VaultLoadException) {
                _uiState.update { it.copy(contactsError = e.message) }
            }
        }
    }

    fun removeContact(contact: PairedContact) {
        viewModelScope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    ContactVault.removeContact(getApplication(), contact.mailboxId)
                }
                applyVaultToState(updated)
            } catch (e: VaultLoadException) {
                _uiState.update { it.copy(errorMessage = e.message) }
            }
        }
    }

    fun ringContact(contact: PairedContact) {
        if (rooms.size >= MAX_CONCURRENT_ROOMS) {
            _uiState.update {
                it.copy(errorMessage = "Maximum of $MAX_CONCURRENT_ROOMS open rooms reached. Burn a room or tap Burn All first.")
            }
            return
        }
        val state = _uiState.value
        if (state.isBusy) return
        val pass = if (state.usePassphrase) state.createPassphrase.trim() else ""
        if (state.usePassphrase && pass.isEmpty()) {
            _uiState.update {
                it.copy(errorMessage = "Enter a shared passphrase or disable the passphrase option.")
            }
            return
        }

        inspectJob?.cancel()
        inspectJob = null
        inspectRequestSeq += 1L

        _uiState.update {
            it.copy(
                isBusy = true,
                busyLabel = "Ringing ${contact.nickname}…",
                errorMessage = null,
                untrustedOriginPrompt = null,
            )
        }
        val baseUrl = state.serverBaseUrl
        val ttl = state.ttlSeconds
        val vanish = state.vanishSeconds
        val usePass = state.usePassphrase

        viewModelScope.launch {
            var createdRoomId: String? = null
            var createdHostToken: String? = null
            var assignedActiveRoom = false
            try {
                val app = getApplication<Application>()
                val vault = withContext(Dispatchers.IO) { ContactVault.getOrCreate(app) }
                val kp = withContext(Dispatchers.Default) { SecretCrypto.generateKeyPair() }
                val created = TunnelApiClient.createRoom(
                    baseUrl = baseUrl,
                    hostPubFp = kp.pubFingerprint,
                    ttlSeconds = ttl,
                    passphraseRequired = usePass,
                )
                createdRoomId = created.roomId
                createdHostToken = created.hostToken
                val nowSec = if (created.serverTime > 0L) created.serverTime else (System.currentTimeMillis() / 1000L)
                val sealed = withContext(Dispatchers.Default) {
                    ContactCrypto.sealRing(
                        senderIdentity = vault.identity,
                        recipient = contact,
                        invite = RingInvitePayload(
                            origin = baseUrl,
                            roomId = created.roomId,
                            joinToken = created.joinToken,
                            hostPubB64u = kp.publicKeyB64u,
                            passphraseRequired = usePass,
                            ts = nowSec,
                        ),
                    )
                }
                TunnelApiClient.sendRing(
                    baseUrl = baseUrl,
                    mailboxId = contact.mailboxId,
                    ringId = sealed.ringId,
                    ephemPub = sealed.ephemPub,
                    ciphertext = sealed.ciphertext,
                    iv = sealed.iv,
                )
                val inviteUrl = TunnelApiClient.buildInviteUrl(
                    baseUrl = baseUrl,
                    roomId = created.roomId,
                    joinToken = created.joinToken,
                    hostPubB64u = kp.publicKeyB64u,
                    passphraseRequired = usePass,
                )
                val qrBmp = withContext(Dispatchers.Default) { generateQrBitmap(inviteUrl) }
                if (rooms.size >= MAX_CONCURRENT_ROOMS) {
                    destroyKeyPair(kp)
                    burnRoomInBackground(baseUrl, created.roomId, created.hostToken)
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyLabel = "",
                            errorMessage = "Maximum of $MAX_CONCURRENT_ROOMS open rooms reached.",
                        )
                    }
                    return@launch
                }
                val expiresAtElapsed = computeExpiresAtElapsedMs(created.expiresAt, created.serverTime)
                val newRoom = ActiveRoomMemory(
                    serverBaseUrl = baseUrl,
                    roomId = created.roomId,
                    label = allocateRoomLabel(contact.nickname),
                    role = "host",
                    authToken = created.hostToken,
                    joinToken = created.joinToken,
                    passphraseRequired = usePass,
                    hostPubB64u = kp.publicKeyB64u,
                    guestPubB64u = null,
                    keyPair = kp,
                    passphrase = pass,
                    expiresAtElapsedMs = expiresAtElapsed,
                    vanishSec = vanish,
                    inviteUrl = inviteUrl,
                    inviteQrBitmap = qrBmp,
                    ringingContactName = contact.nickname,
                )
                rooms[newRoom.roomId] = newRoom
                selectedRoomId = newRoom.roomId
                assignedActiveRoom = true
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = "",
                        createPassphrase = "",
                    )
                }
                syncSelectedRoomToUi(screenOverride = TunnelScreen.WAITING, clearError = true)
                startTicker()
                syncKeepAliveService()
                scheduleNextPollFor(newRoom, 1500L)
            } catch (e: Exception) {
                if (!assignedActiveRoom && createdRoomId != null && createdHostToken != null) {
                    burnRoomInBackground(baseUrl, createdRoomId, createdHostToken)
                }
                if (e is CancellationException) throw e
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = "",
                        errorMessage = e.message ?: "Could not ring contact.",
                    )
                }
            }
        }
    }

    private fun burnRoomInBackground(baseUrl: String, roomId: String, authToken: String, onDone: (() -> Unit)? = null) {
        burnScope.launch {
            try {
                val delays = longArrayOf(0L, 300L, 900L)
                for (d in delays) {
                    if (d > 0L) delay(d)
                    try {
                        TunnelApiClient.burnRoom(baseUrl = baseUrl, roomId = roomId, authToken = authToken)
                        return@launch
                    } catch (e: TunnelHttpException) {
                        if (e.statusCode == 404 || e.statusCode == 401 || e.statusCode == 403) {
                            return@launch
                        }
                    } catch (_: Exception) {
                        // Retry transient network failure
                    }
                }
            } finally {
                onDone?.invoke()
            }
        }
    }

    private fun ackBurnRingInBackground(ringId: String) {
        val app = getApplication<Application>()
        val baseUrl = _uiState.value.serverBaseUrl
        burnScope.launch {
            val vault = try {
                ContactVault.load(app)
            } catch (_: VaultLoadException) {
                null
            } ?: return@launch
            try {
                TunnelApiClient.pollMailbox(
                    baseUrl = baseUrl,
                    mailboxId = vault.identity.mailboxId,
                    authToken = vault.identity.authToken,
                    ackRingIds = listOf(ringId),
                )
            } catch (_: Exception) {
                // Best-effort ack-burn; TTL expires in 5m
            }
        }
    }

    fun declineIncomingRing(ring: VerifiedIncomingRing) {
        IncomingRingStore.markTombstoned(ring.ringId)
        NotificationHelper.cancelRingNotification(getApplication(), ring.ringId)
        ackBurnRingInBackground(ring.ringId)
    }

    fun handleNotificationRingAction(action: String, ringId: String) {
        val app = getApplication<Application>()
        val cached = IncomingRingStore.get(ringId)
        if (cached != null) {
            if (action == com.imediax.tunnel.contacts.RingActionReceiver.ACTION_ACCEPT_RING) {
                acceptIncomingRing(cached, fromNotificationAction = true)
            }
            return
        }
        viewModelScope.launch {
            val vault = try {
                withContext(Dispatchers.IO) { ContactVault.load(app) }
            } catch (_: VaultLoadException) {
                null
            } ?: return@launch
            val baseUrl = _uiState.value.serverBaseUrl
            val allowUnpaired = _uiState.value.allowUnpairedRings
            val blockedHashes = vault.blockedSigPubHashes.toSet()
            try {
                val polled = TunnelApiClient.pollMailbox(
                    baseUrl = baseUrl,
                    mailboxId = vault.identity.mailboxId,
                    authToken = vault.identity.authToken,
                )
                val nowSec = if (polled.serverTime > 0L) polled.serverTime else (System.currentTimeMillis() / 1000L)
                val validRings = polled.rings.mapNotNull { env ->
                    if (IncomingRingStore.isTombstoned(env.ringId, nowSec)) return@mapNotNull null
                    withContext(Dispatchers.Default) {
                        ContactCrypto.openAndVerifyRing(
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
                    }
                }
                IncomingRingStore.upsertAll(validRings, nowSec = nowSec)
                val match = validRings.firstOrNull { it.ringId == ringId } ?: return@launch
                if (action == com.imediax.tunnel.contacts.RingActionReceiver.ACTION_ACCEPT_RING) {
                    acceptIncomingRing(match, fromNotificationAction = true)
                }
            } catch (_: Exception) {
                // Silent ignore
            }
        }
    }

    fun acceptIncomingRing(
        ring: VerifiedIncomingRing,
        saveNickname: String = "",
        fromNotificationAction: Boolean = false,
    ) {
        if (rooms.containsKey(ring.invite.roomId)) {
            IncomingRingStore.markTombstoned(ring.ringId)
            NotificationHelper.cancelRingNotification(getApplication(), ring.ringId)
            ackBurnRingInBackground(ring.ringId)
            selectRoom(ring.invite.roomId)
            return
        }
        if (rooms.size >= MAX_CONCURRENT_ROOMS) {
            _uiState.update {
                it.copy(errorMessage = "Maximum of $MAX_CONCURRENT_ROOMS open rooms reached. Burn a room or tap Burn All before accepting.")
            }
            return
        }
        // Never auto-join an unpaired sender directly from a notification action button.
        if (fromNotificationAction && !ring.isKnownContact) {
            NotificationHelper.cancelRingNotification(getApplication(), ring.ringId)
            return
        }

        val cleanSaveName = saveNickname.trim().take(32)
        if (!ring.isKnownContact && ring.senderBoxPubB64u.isNotBlank() && cleanSaveName.isNotEmpty()) {
            val app = getApplication<Application>()
            viewModelScope.launch {
                try {
                    val newContact = PairedContact(
                        mailboxId = ring.contact.mailboxId,
                        nickname = cleanSaveName,
                        sigPubB64u = ring.contact.sigPubB64u,
                        boxPubB64u = ring.senderBoxPubB64u,
                        addedAtSec = System.currentTimeMillis() / 1000L,
                    )
                    val updated = withContext(Dispatchers.IO) {
                        ContactVault.addOrUpdateContact(app, newContact)
                    }
                    applyVaultToState(updated)
                } catch (e: VaultLoadException) {
                    _uiState.update { it.copy(errorMessage = e.message) }
                }
            }
        }

        val preferredLabel = if (cleanSaveName.isNotEmpty()) cleanSaveName else ring.contact.nickname
        val inviteUrl = TunnelApiClient.buildInviteUrl(
            baseUrl = ring.invite.origin,
            roomId = ring.invite.roomId,
            joinToken = ring.invite.joinToken,
            hostPubB64u = ring.invite.hostPubB64u,
            passphraseRequired = ring.invite.passphraseRequired,
        )
        if (ring.invite.origin != _uiState.value.serverBaseUrl || ring.invite.passphraseRequired) {
            IncomingRingStore.markTombstoned(ring.ringId)
            NotificationHelper.cancelRingNotification(getApplication(), ring.ringId)
            ackBurnRingInBackground(ring.ringId)
            inspectInviteFromRaw(inviteUrl, contactLabel = preferredLabel)
            return
        }
        _uiState.update { it.copy(isBusy = true, busyLabel = "Joining $preferredLabel…", errorMessage = null) }
        val vanish = _uiState.value.vanishSeconds
        viewModelScope.launch {
            var kp: EphemeralKeyPair? = null
            var joinedGuestToken: String? = null
            var assignedActiveRoom = false
            try {
                val meta = TunnelApiClient.getRoomMeta(
                    baseUrl = ring.invite.origin,
                    roomId = ring.invite.roomId,
                    joinToken = ring.invite.joinToken,
                )
                if (meta.status != "waiting") {
                    throw IllegalStateException("This ring request has already been claimed or expired.")
                }
                val fp = withContext(Dispatchers.Default) {
                    SecretCrypto.computeFingerprint(ring.invite.hostPubB64u)
                }
                if (!fp.equals(meta.hostPubFp, ignoreCase = true)) {
                    throw SecurityException("Invite fingerprint mismatch — request rejected.")
                }
                if (meta.passphraseRequired) {
                    val parsed = ParsedInviteLink(
                        serverOrigin = ring.invite.origin,
                        roomId = ring.invite.roomId,
                        joinToken = ring.invite.joinToken,
                        hostPubB64u = ring.invite.hostPubB64u,
                        passphraseHint = true,
                    )
                    IncomingRingStore.markTombstoned(ring.ringId)
                    NotificationHelper.cancelRingNotification(getApplication(), ring.ringId)
                    ackBurnRingInBackground(ring.ringId)
                    _uiState.update {
                        it.copy(
                            screen = TunnelScreen.JOIN_CONFIRM,
                            isBusy = false,
                            busyLabel = "",
                            joinPassphrase = "",
                            pendingInvite = PendingInviteUi(
                                parsed = parsed,
                                passphraseRequired = true,
                                expiresAtSec = meta.expiresAt,
                                fromShortCode = false,
                                contactLabel = preferredLabel,
                            ),
                        )
                    }
                    return@launch
                }
                kp = withContext(Dispatchers.Default) { SecretCrypto.generateKeyPair() }
                val joined = TunnelApiClient.joinRoom(
                    baseUrl = ring.invite.origin,
                    roomId = ring.invite.roomId,
                    joinToken = ring.invite.joinToken,
                    guestPub = kp.publicKeyB64u,
                )
                joinedGuestToken = joined.guestToken
                val session = withContext(Dispatchers.Default) {
                    SecretCrypto.createRatchetSession(
                        role = "guest",
                        roomId = ring.invite.roomId,
                        selfPrivateKey = kp.privateKey,
                        hostPubB64u = ring.invite.hostPubB64u,
                        guestPubB64u = kp.publicKeyB64u,
                        passphrase = "",
                    )
                }
                destroyKeyPair(kp)
                kp = null
                if (rooms.size >= MAX_CONCURRENT_ROOMS) {
                    session.wipe()
                    burnRoomInBackground(ring.invite.origin, ring.invite.roomId, joined.guestToken)
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyLabel = "",
                            errorMessage = "Maximum of $MAX_CONCURRENT_ROOMS open rooms reached.",
                        )
                    }
                    return@launch
                }
                val expiresAtElapsed = computeExpiresAtElapsedMs(joined.expiresAt, joined.serverTime)
                val newRoom = ActiveRoomMemory(
                    serverBaseUrl = ring.invite.origin,
                    roomId = ring.invite.roomId,
                    label = allocateRoomLabel(preferredLabel),
                    role = "guest",
                    authToken = joined.guestToken,
                    hostPubB64u = "",
                    guestPubB64u = null,
                    keyPair = null,
                    passphrase = "",
                    expiresAtElapsedMs = expiresAtElapsed,
                    vanishSec = vanish,
                    session = session,
                    safetyCode = session.safetyCode,
                )
                rooms[newRoom.roomId] = newRoom
                selectedRoomId = newRoom.roomId
                assignedActiveRoom = true
                IncomingRingStore.markTombstoned(ring.ringId)
                NotificationHelper.cancelRingNotification(getApplication(), ring.ringId)
                ackBurnRingInBackground(ring.ringId)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = "",
                        pendingInvite = null,
                        joinPassphrase = "",
                    )
                }
                syncSelectedRoomToUi(screenOverride = TunnelScreen.CHAT, clearError = true)
                startTicker()
                syncKeepAliveService()
                scheduleNextPollFor(newRoom, 800L)
            } catch (e: Exception) {
                destroyKeyPair(kp)
                if (!assignedActiveRoom && joinedGuestToken != null) {
                    burnRoomInBackground(ring.invite.origin, ring.invite.roomId, joinedGuestToken)
                }
                if (e is CancellationException) throw e
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = "",
                        errorMessage = e.message ?: "Request expired or could not be joined.",
                    )
                }
            }
        }
    }

    fun wipeContactsAndIdentity() {
        contactCodeTickerJob?.cancel()
        contactCodeTickerJob = null
        mailboxSyncJob?.cancel()
        mailboxSyncJob = null
        val app = getApplication<Application>()
        val baseUrl = _uiState.value.serverBaseUrl
        viewModelScope.launch {
            withContext(Dispatchers.IO) { ContactVault.incrementEpoch(app) }
            val vault = try {
                withContext(Dispatchers.IO) { ContactVault.load(app) }
            } catch (_: VaultLoadException) {
                null
            }
            if (vault != null) {
                val targetUrl = vault.identity.registeredServerUrl.ifBlank { baseUrl }
                burnScope.launch {
                    try {
                        TunnelApiClient.deleteMailbox(
                            baseUrl = targetUrl,
                            mailboxId = vault.identity.mailboxId,
                            authToken = vault.identity.authToken,
                        )
                    } catch (_: Exception) {
                        // Best-effort remote deletion; TTL expires mailbox
                    }
                }
            }
            withContext(Dispatchers.IO) { ContactVault.wipeAll(app) }
            IncomingRingStore.clearAll()
            NotificationHelper.cancelRingNotification(app)
            applyVaultToState(null)
            _uiState.update {
                it.copy(
                    showAddContactDialog = false,
                    pendingContactCard = null,
                    contactsError = null,
                    pendingRelaySwitchUrl = null,
                    ringingContactName = "",
                )
            }
        }
    }

    // --- App Lock & Lifecycle ---

    fun setAppLockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_APP_LOCK_ENABLED, enabled).apply()
        val snap = lockController.setEnabled(enabled)
        _uiState.update { it.copy(appLock = snap) }
    }

    fun disableAppLockWhenUnavailable() {
        prefs.edit().putBoolean(KEY_APP_LOCK_ENABLED, false).apply()
        val snap = lockController.disableWhenUnavailable()
        _uiState.update { it.copy(appLock = snap) }
    }

    fun suppressNextAutoLockOnce() {
        lockController.suppressNextAutoLockOnce()
    }

    fun clearAutoLockSuppression() {
        lockController.clearSuppression()
    }

    fun onBiometricHostDestroyed() {
        lockController.onHostDestroyed()
    }

    private fun isBackgroundNotificationActive(): Boolean =
        NotificationPolicy.resolveEffectiveNotificationsEnabled(
            prefEnabled = _uiState.value.notificationsEnabled,
            permissionGranted = NotificationHelper.hasNotificationPermission(getApplication()),
        )

    private fun syncKeepAliveService() {
        val now = SystemClock.elapsedRealtime()
        val liveRooms = rooms.values.filter { now < it.expiresAtElapsedMs }
        val app = getApplication<Application>()
        val shouldRun = NotificationPolicy.shouldRunKeepAliveService(
            notificationsEnabled = _uiState.value.notificationsEnabled,
            permissionGranted = NotificationHelper.hasNotificationPermission(app),
            hasActiveRoom = liveRooms.isNotEmpty(),
            isRoomExpired = false,
        )
        if (shouldRun && liveRooms.isNotEmpty()) {
            val anyWaiting = liveRooms.any { it.session == null }
            val count = liveRooms.size
            SessionKeepAliveBridge.updateSession(
                active = true,
                waitingForPeer = anyWaiting,
                roomCount = count,
                onBurnRequested = { burnAllRooms() },
                onBurnAsync = { done ->
                    burnAllRooms("App removed from recents; all rooms burned.", onDone = done)
                },
            )
            TunnelKeepAliveService.startOrUpdate(app, isWaitingForPeer = anyWaiting, roomCount = count)
        } else {
            SessionKeepAliveBridge.clear()
            TunnelKeepAliveService.stop(app)
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFICATIONS_ENABLED, enabled).apply()
        _uiState.update { it.copy(notificationsEnabled = enabled) }
        if (enabled) {
            NotificationHelper.ensureChannel(getApplication())
            syncKeepAliveService()
            if (!isAppForeground) {
                for (room in rooms.values.toList()) {
                    if (!room.isPollingNow) {
                        scheduleNextPollFor(room, NotificationPolicy.BACKGROUND_POLL_INTERVAL_MS)
                    }
                }
            }
        } else {
            syncKeepAliveService()
            NotificationHelper.cancelAllNotifications(getApplication())
            if (!isAppForeground) {
                for (room in rooms.values) {
                    room.pollJob?.cancel()
                    room.pollJob = null
                }
            }
        }
    }

    fun onAppBackgrounded() {
        isAppForeground = false
        val now = SystemClock.elapsedRealtime()
        val hasLiveRoom = rooms.values.any { now < it.expiresAtElapsedMs }
        val keepPolling = NotificationPolicy.shouldKeepBackgroundPolling(
            notificationsEnabled = _uiState.value.notificationsEnabled,
            permissionGranted = NotificationHelper.hasNotificationPermission(getApplication()),
            hasActiveRoom = hasLiveRoom,
            isRoomExpired = false,
        )
        if (keepPolling) {
            for (room in rooms.values.toList()) {
                if (!room.isPollingNow) {
                    scheduleNextPollFor(room, NotificationPolicy.BACKGROUND_POLL_INTERVAL_MS)
                }
            }
        } else {
            for (room in rooms.values) {
                room.pollJob?.cancel()
                room.pollJob = null
            }
        }
        val snap = lockController.onAppBackgrounded()
        _uiState.update { it.copy(appLock = snap) }
    }

    fun onAppForegrounded() {
        isAppForeground = true
        NotificationHelper.cancelAllNotifications(getApplication())
        syncKeepAliveService()
        val snap = lockController.onAppForegrounded()
        _uiState.update { it.copy(appLock = snap) }
        if (!snap.isLocked) {
            armDeferredVanishTimers()
        }
        for (room in rooms.values.toList()) {
            if (!room.isPollingNow) {
                scheduleNextPollFor(room, 150L)
            }
        }
        if (_uiState.value.contactsEnabled) {
            mailboxSyncJob?.cancel()
            mailboxSyncJob = viewModelScope.launch {
                val vault = try {
                    withContext(Dispatchers.IO) { ContactVault.load(getApplication()) }
                } catch (_: VaultLoadException) {
                    null
                } ?: return@launch
                syncMailboxAndPoll(vault, forceSync = false)
            }
        }
    }

    fun tryBeginAutoUnlockPrompt(): Boolean = lockController.tryBeginAutoPrompt()
    fun tryBeginManualUnlockPrompt(): Boolean = lockController.tryBeginManualPrompt()

    fun onUnlockSucceeded() {
        val snap = lockController.onUnlockSucceeded()
        _uiState.update { it.copy(appLock = snap) }
        if (isAppForeground) {
            armDeferredVanishTimers()
        }
    }

    fun onUnlockFailed(message: String) {
        _uiState.update { it.copy(appLock = lockController.onUnlockFailed(message)) }
    }

    // --- Settings ---

    fun updateServerUrl(rawUrl: String): String? {
        return try {
            val normalized = TunnelApiClient.normalizeBaseUrl(rawUrl, allowCleartextLocal = BuildConfig.DEBUG)
            if (normalized == _uiState.value.serverBaseUrl) return null
            if (_uiState.value.contactsEnabled) {
                _uiState.update { it.copy(pendingRelaySwitchUrl = normalized, errorMessage = null) }
            } else {
                prefs.edit().putString(KEY_SERVER_URL, normalized).apply()
                _uiState.update { it.copy(serverBaseUrl = normalized, errorMessage = null) }
            }
            null
        } catch (e: Exception) {
            e.message ?: "Invalid server URL."
        }
    }

    fun resetServerUrlToDefault() {
        val defaultUrl = BuildConfig.DEFAULT_BASE_URL
        if (defaultUrl == _uiState.value.serverBaseUrl) return
        if (_uiState.value.contactsEnabled) {
            _uiState.update { it.copy(pendingRelaySwitchUrl = defaultUrl, errorMessage = null) }
        } else {
            prefs.edit().remove(KEY_SERVER_URL).apply()
            _uiState.update { it.copy(serverBaseUrl = defaultUrl, errorMessage = null) }
        }
    }

    fun dismissRelaySwitchPrompt() {
        _uiState.update { it.copy(pendingRelaySwitchUrl = null) }
    }

    fun confirmRelaySwitch() {
        val targetUrl = _uiState.value.pendingRelaySwitchUrl ?: return
        val app = getApplication<Application>()
        val oldUrl = _uiState.value.serverBaseUrl
        mailboxSyncJob?.cancel()
        if (targetUrl == BuildConfig.DEFAULT_BASE_URL) {
            prefs.edit().remove(KEY_SERVER_URL).apply()
        } else {
            prefs.edit().putString(KEY_SERVER_URL, targetUrl).apply()
        }
        _uiState.update {
            it.copy(
                serverBaseUrl = targetUrl,
                pendingRelaySwitchUrl = null,
                contactPushReady = false,
                errorMessage = null,
            )
        }
        mailboxSyncJob = viewModelScope.launch {
            val vault = try {
                withContext(Dispatchers.IO) { ContactVault.load(app) }
            } catch (_: VaultLoadException) {
                null
            } ?: return@launch
            val oldMailboxUrl = vault.identity.registeredServerUrl.ifBlank { oldUrl }
            if (oldMailboxUrl != targetUrl) {
                burnScope.launch {
                    try {
                        TunnelApiClient.deleteMailbox(
                            baseUrl = oldMailboxUrl,
                            mailboxId = vault.identity.mailboxId,
                            authToken = vault.identity.authToken,
                        )
                    } catch (_: Exception) {
                        // Best-effort cleanup of old relay mailbox
                    }
                }
            }
            val cleared = try {
                withContext(Dispatchers.IO) {
                    ContactVault.updateSyncedState(app, token = "", serverUrl = "", syncedAtSec = 0L)
                }
            } catch (_: VaultLoadException) {
                null
            } ?: vault
            applyVaultToState(cleared)
            syncMailboxAndPoll(cleared, forceSync = true)
        }
    }

    // --- Navigation, Search & Theme Preferences ---

    fun setActiveTab(tab: TunnelTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun setContactSearchQuery(query: String) {
        _uiState.update { it.copy(contactSearchQuery = query.take(64)) }
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
        _uiState.update { it.copy(themeMode = mode) }
    }

    // --- Lobby Form Inputs ---

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun setTtlSeconds(ttl: Int) {
        _uiState.update { it.copy(ttlSeconds = ttl) }
    }

    fun setVanishSeconds(sec: Int) {
        _uiState.update { it.copy(vanishSeconds = sec) }
    }

    fun setIdleBurnSeconds(sec: Int) {
        val safe = if (sec in ALLOWED_IDLE_BURN_VALUES) sec else 0
        prefs.edit().putInt(KEY_IDLE_BURN_SECONDS, safe).apply()
        _uiState.update { it.copy(idleBurnSeconds = safe) }
    }

    fun setUsePassphrase(enabled: Boolean) {
        _uiState.update {
            it.copy(
                usePassphrase = enabled,
                createPassphrase = if (enabled) it.createPassphrase else "",
            )
        }
    }

    fun setCreatePassphrase(value: String) {
        _uiState.update { it.copy(createPassphrase = value.take(MAX_PASSPHRASE_CHARS)) }
    }

    fun setJoinLinkInput(value: String) {
        _uiState.update { it.copy(joinLinkInput = value.take(MAX_INVITE_INPUT_CHARS)) }
    }

    fun setJoinCodeInput(value: String) {
        val cleaned = value.uppercase().filter { it.isLetterOrDigit() || it == '-' }.take(13)
        _uiState.update { it.copy(joinCodeInput = cleaned) }
    }

    fun setJoinPassphrase(value: String) {
        _uiState.update { it.copy(joinPassphrase = value.take(MAX_PASSPHRASE_CHARS)) }
    }

    fun setJoinVanishSeconds(sec: Int) {
        _uiState.update { it.copy(joinVanishSeconds = sec) }
    }

    fun setComposerText(value: String) {
        val clipped = value.take(MAX_COMPOSER_CHARS)
        val room = currentRoom()
        if (room != null) {
            room.lastUserInteractionElapsedMs = SystemClock.elapsedRealtime()
            room.composerText = clipped
        }
        _uiState.update { it.copy(composerText = clipped) }
    }

    fun markSensitiveClipboardCopied() {
        clipboardClearAtElapsedMs = SystemClock.elapsedRealtime() + CLIPBOARD_CLEAR_DELAY_MS
        _uiState.update { it.copy(clipboardClearRemainingSec = 60) }
        clipboardClearJob?.cancel()
        clipboardClearJob = viewModelScope.launch {
            delay(CLIPBOARD_CLEAR_DELAY_MS)
            clipboardClearAtElapsedMs = 0L
            clearClipboard(getApplication())
            _uiState.update { it.copy(clipboardClearRemainingSec = 0) }
        }
    }

    fun onScreenCaptureDetected() {
        val room = currentRoom()
        if (room != null) {
            room.screenCaptureNoticeVisible = true
            syncSelectedRoomToUi()
        }
    }

    fun dismissScreenCaptureNotice() {
        val room = currentRoom()
        if (room != null) {
            room.screenCaptureNoticeVisible = false
            syncSelectedRoomToUi()
        } else {
            _uiState.update { it.copy(screenCaptureNoticeVisible = false) }
        }
    }

    fun dismissShortCodeSasReminder() {
        val room = currentRoom()
        if (room != null) {
            room.shortCodeSasReminderVisible = false
            syncSelectedRoomToUi()
        } else {
            _uiState.update { it.copy(shortCodeSasReminderVisible = false) }
        }
    }

    private fun destroyKeyPair(keyPair: EphemeralKeyPair?) {
        try {
            keyPair?.privateKey?.destroy()
        } catch (_: Throwable) {
            // Best-effort JVM private key cleanup
        }
    }

    private fun computeExpiresAtElapsedMs(expiresAtSec: Long, serverTimeSec: Long): Long {
        val baseNowSec = if (serverTimeSec > 0L) serverTimeSec else (System.currentTimeMillis() / 1000L)
        val remainingSec = (expiresAtSec - baseNowSec).coerceAtLeast(1L)
        return SystemClock.elapsedRealtime() + remainingSec * 1000L
    }

    private fun currentRoom(): ActiveRoomMemory? = selectedRoomId?.let { rooms[it] }

    private fun allocateRoomLabel(preferred: String = ""): String {
        val clean = preferred.trim().take(24)
        return if (clean.isNotEmpty()) clean else "Room ${nextRoomNumber++}"
    }

    private fun buildRoomSummaries(nowElapsedMs: Long = SystemClock.elapsedRealtime()): List<ActiveRoomSummary> =
        rooms.values.map { r ->
            ActiveRoomSummary(
                roomId = r.roomId,
                label = r.label,
                isPaired = r.session != null,
                unreadCount = r.unreadCount,
                remainingLabel = formatRemainingElapsed(r.expiresAtElapsedMs, nowElapsedMs),
                connectionState = r.connectionState,
                hasPendingOutbound = r.pendingOutbound != null,
            )
        }

    private fun syncSelectedRoomToUi(
        screenOverride: TunnelScreen? = null,
        errorMessageOverride: String? = null,
        clearError: Boolean = false,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ) {
        val room = currentRoom()
        val summaries = buildRoomSummaries(nowElapsedMs)
        _uiState.update { state ->
            val nextError = when {
                errorMessageOverride != null -> errorMessageOverride
                clearError -> null
                else -> state.errorMessage
            }
            if (room == null) {
                state.copy(
                    screen = screenOverride ?: state.screen,
                    activeRoomId = null,
                    activeRoomLabel = "",
                    activeRooms = summaries,
                    inviteUrl = "",
                    inviteQrBitmap = null,
                    shortCodeDisplay = "",
                    shortCodeRemainingLabel = "",
                    isGeneratingShortCode = false,
                    shortCodeSasReminderVisible = false,
                    screenCaptureNoticeVisible = false,
                    connectionState = ConnectionState.CONNECTED,
                    peerAckSeq = 0,
                    safetyCode = "",
                    remainingLabel = "",
                    messages = emptyList(),
                    composerText = "",
                    pendingPhoto = null,
                    isAttachingPhoto = false,
                    isSending = false,
                    hasPendingOutbound = false,
                    ringingContactName = "",
                    errorMessage = nextError,
                )
            } else {
                val hasVanish = room.messages.any { it.vanishAtElapsedMs != null }
                state.copy(
                    screen = screenOverride ?: state.screen,
                    activeRoomId = room.roomId,
                    activeRoomLabel = room.label,
                    activeRooms = summaries,
                    inviteUrl = room.inviteUrl,
                    inviteQrBitmap = room.inviteQrBitmap,
                    shortCodeDisplay = room.shortCodeDisplay,
                    shortCodeRemainingLabel = room.shortCodeRemainingLabel,
                    isGeneratingShortCode = room.isGeneratingShortCode,
                    shortCodeSasReminderVisible = room.shortCodeSasReminderVisible,
                    screenCaptureNoticeVisible = room.screenCaptureNoticeVisible,
                    connectionState = room.connectionState,
                    peerAckSeq = room.peerAckSeq,
                    safetyCode = room.safetyCode,
                    remainingLabel = formatRemainingElapsed(room.expiresAtElapsedMs, nowElapsedMs),
                    messages = room.messages,
                    composerText = room.composerText,
                    pendingPhoto = room.pendingOutbound?.pendingPhotoUi ?: room.pendingPhoto?.ui,
                    isAttachingPhoto = room.isAttachingPhoto,
                    isSending = room.isSending,
                    hasPendingOutbound = room.pendingOutbound != null,
                    ringingContactName = room.ringingContactName,
                    nowElapsedMs = if (hasVanish) nowElapsedMs else state.nowElapsedMs,
                    errorMessage = nextError,
                )
            }
        }
    }

    fun selectRoom(roomId: String) {
        val room = rooms[roomId] ?: return
        val now = SystemClock.elapsedRealtime()
        selectedRoomId = room.roomId
        room.unreadCount = 0
        room.lastUserInteractionElapsedMs = now
        val targetScreen = if (room.session != null) TunnelScreen.CHAT else TunnelScreen.WAITING
        syncSelectedRoomToUi(screenOverride = targetScreen, clearError = true, nowElapsedMs = now)
        if (targetScreen == TunnelScreen.CHAT && isAppForeground && !_uiState.value.appLock.isLocked) {
            armDeferredVanishTimers(now)
        }
        if (!room.isPollingNow && !room.pollHalted) {
            scheduleNextPollFor(room, 150L)
        }
    }

    fun openLobbyKeepRooms(targetTab: TunnelTab = TunnelTab.HOME) {
        selectedRoomId = null
        val summaries = buildRoomSummaries()
        _uiState.update {
            it.copy(
                screen = TunnelScreen.LOBBY,
                activeTab = targetTab,
                activeRoomId = null,
                activeRoomLabel = "",
                activeRooms = summaries,
                inviteUrl = "",
                inviteQrBitmap = null,
                shortCodeDisplay = "",
                shortCodeRemainingLabel = "",
                isGeneratingShortCode = false,
                shortCodeSasReminderVisible = false,
                screenCaptureNoticeVisible = false,
                connectionState = ConnectionState.CONNECTED,
                peerAckSeq = 0,
                safetyCode = "",
                remainingLabel = "",
                messages = emptyList(),
                composerText = "",
                isSending = false,
                hasPendingOutbound = false,
                ringingContactName = "",
                errorMessage = null,
            )
        }
    }

    fun cancelPendingJoin() {
        inspectJob?.cancel()
        inspectJob = null
        inspectRequestSeq += 1L
        val active = currentRoom()
        _uiState.update {
            it.copy(
                isBusy = false,
                busyLabel = "",
                pendingInvite = null,
                untrustedOriginPrompt = null,
                joinPassphrase = "",
                errorMessage = null,
            )
        }
        if (active != null) {
            syncSelectedRoomToUi(
                screenOverride = if (active.session != null) TunnelScreen.CHAT else TunnelScreen.WAITING,
                clearError = true,
            )
        } else {
            openLobbyKeepRooms(TunnelTab.HOME)
        }
    }

    fun returnToLobby() {
        openLobbyKeepRooms(TunnelTab.HOME)
        _uiState.update {
            it.copy(
                pendingInvite = null,
                joinPassphrase = "",
            )
        }
    }

    // --- Room Creation (Host) ---

    fun createRoom() {
        if (rooms.size >= MAX_CONCURRENT_ROOMS) {
            _uiState.update {
                it.copy(errorMessage = "Maximum of $MAX_CONCURRENT_ROOMS open rooms reached. Burn a room or tap Burn All first.")
            }
            return
        }
        val state = _uiState.value
        if (state.isBusy) return
        val pass = if (state.usePassphrase) state.createPassphrase.trim() else ""
        if (state.usePassphrase && pass.isEmpty()) {
            _uiState.update {
                it.copy(errorMessage = "Enter a shared passphrase or disable the passphrase option.")
            }
            return
        }

        inspectJob?.cancel()
        inspectJob = null
        inspectRequestSeq += 1L

        _uiState.update {
            it.copy(isBusy = true, busyLabel = "Generating E2EE keys…", errorMessage = null, untrustedOriginPrompt = null)
        }
        val baseUrl = state.serverBaseUrl
        val ttl = state.ttlSeconds
        val vanish = state.vanishSeconds
        val usePass = state.usePassphrase

        viewModelScope.launch {
            var createdRoomId: String? = null
            var createdHostToken: String? = null
            var assignedActiveRoom = false
            try {
                val kp = withContext(Dispatchers.Default) { SecretCrypto.generateKeyPair() }
                val created = TunnelApiClient.createRoom(
                    baseUrl = baseUrl,
                    hostPubFp = kp.pubFingerprint,
                    ttlSeconds = ttl,
                    passphraseRequired = usePass,
                )
                createdRoomId = created.roomId
                createdHostToken = created.hostToken
                val inviteUrl = TunnelApiClient.buildInviteUrl(
                    baseUrl = baseUrl,
                    roomId = created.roomId,
                    joinToken = created.joinToken,
                    hostPubB64u = kp.publicKeyB64u,
                    passphraseRequired = usePass,
                )
                val qrBmp = withContext(Dispatchers.Default) { generateQrBitmap(inviteUrl) }
                if (rooms.size >= MAX_CONCURRENT_ROOMS) {
                    destroyKeyPair(kp)
                    burnRoomInBackground(baseUrl, created.roomId, created.hostToken)
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyLabel = "",
                            errorMessage = "Maximum of $MAX_CONCURRENT_ROOMS open rooms reached.",
                        )
                    }
                    return@launch
                }

                val expiresAtElapsed = computeExpiresAtElapsedMs(created.expiresAt, created.serverTime)
                val newRoom = ActiveRoomMemory(
                    serverBaseUrl = baseUrl,
                    roomId = created.roomId,
                    label = allocateRoomLabel(),
                    role = "host",
                    authToken = created.hostToken,
                    joinToken = created.joinToken,
                    passphraseRequired = usePass,
                    hostPubB64u = kp.publicKeyB64u,
                    guestPubB64u = null,
                    keyPair = kp,
                    passphrase = pass,
                    expiresAtElapsedMs = expiresAtElapsed,
                    vanishSec = vanish,
                    inviteUrl = inviteUrl,
                    inviteQrBitmap = qrBmp,
                )
                rooms[newRoom.roomId] = newRoom
                selectedRoomId = newRoom.roomId
                assignedActiveRoom = true

                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = "",
                        createPassphrase = "",
                    )
                }
                syncSelectedRoomToUi(screenOverride = TunnelScreen.WAITING, clearError = true)
                startTicker()
                syncKeepAliveService()
                scheduleNextPollFor(newRoom, 1500L)
            } catch (e: Exception) {
                if (!assignedActiveRoom && createdRoomId != null && createdHostToken != null) {
                    burnRoomInBackground(baseUrl, createdRoomId, createdHostToken)
                }
                if (e is CancellationException) throw e
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = "",
                        errorMessage = e.message ?: "Could not create room.",
                    )
                }
            }
        }
    }

    // --- Short Pairing Code (Zero-Knowledge) ---

    fun generateShortCode() {
        val room = currentRoom() ?: return
        if (room.role != "host" || room.session != null || room.joinToken.isBlank()) return
        if (room.isGeneratingShortCode) return

        room.lastUserInteractionElapsedMs = SystemClock.elapsedRealtime()
        room.isGeneratingShortCode = true
        syncSelectedRoomToUi(clearError = true)
        viewModelScope.launch {
            try {
                repeat(2) { attempt ->
                    val code = ShortCodeCrypto.generateShortCode()
                    val enc = withContext(Dispatchers.Default) {
                        ShortCodeCrypto.encryptBundle(
                            code = code,
                            roomId = room.roomId,
                            joinToken = room.joinToken,
                            hostPubB64u = room.hostPubB64u,
                            passphraseRequired = room.passphraseRequired,
                        )
                    }
                    try {
                        val resp = TunnelApiClient.registerShortCode(
                            baseUrl = room.serverBaseUrl,
                            roomId = room.roomId,
                            hostToken = room.authToken,
                            lookupId = enc.lookupId,
                            payload = enc.payload,
                            iv = enc.iv,
                        )
                        if (rooms[room.roomId] !== room || room.session != null) return@launch
                        val expElapsed = computeExpiresAtElapsedMs(resp.expiresAt, resp.serverTime)
                        room.shortCodeExpiresAtElapsedMs = expElapsed
                        room.shortCodeDisplay = enc.displayCode
                        room.shortCodeRemainingLabel = formatRemainingElapsed(expElapsed)
                        room.shortCodeSasReminderVisible = true
                        room.isGeneratingShortCode = false
                        if (selectedRoomId == room.roomId) syncSelectedRoomToUi()
                        return@launch
                    } catch (e: TunnelHttpException) {
                        if (e.statusCode == 409 && attempt == 0) {
                            return@repeat
                        }
                        throw e
                    }
                }
                room.isGeneratingShortCode = false
                if (selectedRoomId == room.roomId) {
                    syncSelectedRoomToUi(errorMessageOverride = "Short code collision. Please try again.")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                room.isGeneratingShortCode = false
                if (selectedRoomId == room.roomId) {
                    syncSelectedRoomToUi(errorMessageOverride = e.message ?: "Could not generate short pairing code.")
                }
            }
        }
    }

    fun lookupShortCode() {
        if (rooms.size >= MAX_CONCURRENT_ROOMS) {
            _uiState.update {
                it.copy(errorMessage = "Maximum of $MAX_CONCURRENT_ROOMS open rooms reached. Burn a room or tap Burn All first.")
            }
            return
        }
        val state = _uiState.value
        if (state.isBusy) return
        val norm = ShortCodeCrypto.normalizeShortCode(state.joinCodeInput)
        if (norm.isEmpty()) {
            _uiState.update {
                it.copy(errorMessage = "Enter a valid 10-character pairing code (omitting 0/O/1/I/L).")
            }
            return
        }
        val baseUrl = state.serverBaseUrl
        inspectJob?.cancel()
        val reqId = ++inspectRequestSeq
        _uiState.update {
            it.copy(
                isBusy = true,
                busyLabel = "Looking up pairing code…",
                errorMessage = null,
                untrustedOriginPrompt = null,
            )
        }
        inspectJob = viewModelScope.launch {
            try {
                val lookupId = withContext(Dispatchers.Default) { ShortCodeCrypto.deriveLookupId(norm) }
                val record = TunnelApiClient.lookupShortCode(baseUrl = baseUrl, lookupId = lookupId)
                if (inspectRequestSeq != reqId) return@launch
                val bundle = withContext(Dispatchers.Default) {
                    ShortCodeCrypto.decryptBundle(code = norm, payload = record.payload, iv = record.iv)
                }
                withContext(Dispatchers.Default) {
                    SecretCrypto.validatePublicKeyB64u(bundle.hostPubB64u)
                }
                if (inspectRequestSeq != reqId) return@launch
                val parsed = ParsedInviteLink(
                    serverOrigin = baseUrl,
                    roomId = bundle.roomId,
                    joinToken = bundle.joinToken,
                    hostPubB64u = bundle.hostPubB64u,
                    passphraseHint = bundle.passphraseHint,
                )
                inspectParsedInvite(parsed, fromShortCode = true, existingReqId = reqId)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (inspectRequestSeq != reqId) return@launch
                _uiState.update {
                    it.copy(
                        screen = if (currentRoom() != null) it.screen else TunnelScreen.LOBBY,
                        isBusy = false,
                        busyLabel = "",
                        errorMessage = e.message ?: "Short pairing code not found, already used, or expired.",
                    )
                }
            }
        }
    }

    // --- Invite Inspection & Join (Guest) ---

    fun dismissUntrustedOrigin() {
        _uiState.update { it.copy(untrustedOriginPrompt = null) }
    }

    fun confirmUntrustedOrigin() {
        val prompt = _uiState.value.untrustedOriginPrompt ?: return
        _uiState.update { it.copy(untrustedOriginPrompt = null) }
        inspectInviteFromRaw(
            raw = prompt.rawInvite,
            allowDifferentOrigin = true,
            contactLabel = prompt.contactLabel,
        )
    }

    fun inspectInviteFromRaw(raw: String, allowDifferentOrigin: Boolean = false, contactLabel: String = "") {
        if (raw.length > MAX_INVITE_INPUT_CHARS) {
            _uiState.update { it.copy(errorMessage = "Invite link exceeds maximum allowed length.") }
            return
        }
        val extracted = TunnelApiClient.extractInviteUrlFromText(raw) ?: raw.trim()
        val parsed = TunnelApiClient.parseInviteUrl(extracted)
        if (parsed == null) {
            _uiState.update { it.copy(errorMessage = "Invalid Tunnel invite link format.") }
            return
        }
        if (rooms.containsKey(parsed.roomId)) {
            selectRoom(parsed.roomId)
            return
        }
        if (rooms.size >= MAX_CONCURRENT_ROOMS) {
            _uiState.update {
                it.copy(errorMessage = "Maximum of $MAX_CONCURRENT_ROOMS open rooms reached. Burn a room or tap Burn All first.")
            }
            return
        }
        val safeOrigin = try {
            TunnelApiClient.normalizeBaseUrl(parsed.serverOrigin, allowCleartextLocal = BuildConfig.DEBUG)
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = e.message ?: "Insecure invite URL rejected.") }
            return
        }
        val safeParsed = parsed.copy(serverOrigin = safeOrigin)

        if (!allowDifferentOrigin && safeOrigin != _uiState.value.serverBaseUrl) {
            _uiState.update {
                it.copy(
                    untrustedOriginPrompt = PendingUntrustedOrigin(
                        rawInvite = extracted,
                        parsed = safeParsed,
                        contactLabel = contactLabel,
                    ),
                    errorMessage = null,
                )
            }
            return
        }

        inspectJob?.cancel()
        val reqId = ++inspectRequestSeq
        _uiState.update {
            it.copy(
                isBusy = true,
                busyLabel = "Verifying invite…",
                errorMessage = null,
                untrustedOriginPrompt = null,
            )
        }
        inspectJob = viewModelScope.launch {
            inspectParsedInvite(safeParsed, fromShortCode = false, existingReqId = reqId, contactLabel = contactLabel)
        }
    }

    private suspend fun inspectParsedInvite(
        safeParsed: ParsedInviteLink,
        fromShortCode: Boolean,
        existingReqId: Long,
        contactLabel: String = "",
    ) {
        if (rooms.containsKey(safeParsed.roomId)) {
            _uiState.update { it.copy(isBusy = false, busyLabel = "") }
            selectRoom(safeParsed.roomId)
            return
        }
        try {
            val meta = TunnelApiClient.getRoomMeta(
                baseUrl = safeParsed.serverOrigin,
                roomId = safeParsed.roomId,
                joinToken = safeParsed.joinToken,
            )
            if (inspectRequestSeq != existingReqId) return
            if (meta.status != "waiting") {
                throw IllegalStateException("This invite link has already been claimed.")
            }
            val computedFp = withContext(Dispatchers.Default) {
                SecretCrypto.computeFingerprint(safeParsed.hostPubB64u)
            }
            if (inspectRequestSeq != existingReqId) return
            if (!computedFp.equals(meta.hostPubFp, ignoreCase = true)) {
                throw SecurityException("Invite public key fingerprint mismatch — link may be tampered.")
            }
            _uiState.update {
                it.copy(
                    screen = TunnelScreen.JOIN_CONFIRM,
                    isBusy = false,
                    busyLabel = "",
                    joinLinkInput = "",
                    joinCodeInput = "",
                    joinPassphrase = "",
                    pendingInvite = PendingInviteUi(
                        parsed = safeParsed,
                        passphraseRequired = meta.passphraseRequired || safeParsed.passphraseHint,
                        expiresAtSec = meta.expiresAt,
                        fromShortCode = fromShortCode,
                        contactLabel = contactLabel,
                    ),
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (inspectRequestSeq != existingReqId) return
            _uiState.update {
                it.copy(
                    screen = if (currentRoom() != null) it.screen else TunnelScreen.LOBBY,
                    isBusy = false,
                    busyLabel = "",
                    pendingInvite = null,
                    errorMessage = e.message ?: "Invite room not found or expired.",
                )
            }
        }
    }

    fun confirmJoin() {
        val state = _uiState.value
        val pending = state.pendingInvite ?: return
        if (state.isBusy) return
        if (rooms.containsKey(pending.parsed.roomId)) {
            _uiState.update { it.copy(pendingInvite = null, joinPassphrase = "") }
            selectRoom(pending.parsed.roomId)
            return
        }
        if (rooms.size >= MAX_CONCURRENT_ROOMS) {
            _uiState.update {
                it.copy(errorMessage = "Maximum of $MAX_CONCURRENT_ROOMS open rooms reached. Burn a room or tap Burn All first.")
            }
            return
        }
        val pass = if (pending.passphraseRequired) state.joinPassphrase.trim() else ""
        if (pending.passphraseRequired && pass.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "This room requires the shared passphrase.") }
            return
        }

        _uiState.update {
            it.copy(isBusy = true, busyLabel = "Establishing E2EE ratchet…", errorMessage = null)
        }
        val vanish = state.joinVanishSeconds

        viewModelScope.launch {
            var kp: EphemeralKeyPair? = null
            var joinedGuestToken: String? = null
            var assignedActiveRoom = false
            try {
                kp = withContext(Dispatchers.Default) { SecretCrypto.generateKeyPair() }
                val joined = TunnelApiClient.joinRoom(
                    baseUrl = pending.parsed.serverOrigin,
                    roomId = pending.parsed.roomId,
                    joinToken = pending.parsed.joinToken,
                    guestPub = kp.publicKeyB64u,
                )
                joinedGuestToken = joined.guestToken
                val session = withContext(Dispatchers.Default) {
                    SecretCrypto.createRatchetSession(
                        role = "guest",
                        roomId = pending.parsed.roomId,
                        selfPrivateKey = kp.privateKey,
                        hostPubB64u = pending.parsed.hostPubB64u,
                        guestPubB64u = kp.publicKeyB64u,
                        passphrase = pass,
                    )
                }
                destroyKeyPair(kp)
                kp = null

                if (rooms.size >= MAX_CONCURRENT_ROOMS) {
                    session.wipe()
                    burnRoomInBackground(pending.parsed.serverOrigin, pending.parsed.roomId, joined.guestToken)
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyLabel = "",
                            errorMessage = "Maximum of $MAX_CONCURRENT_ROOMS open rooms reached.",
                        )
                    }
                    return@launch
                }

                val expiresAtElapsed = computeExpiresAtElapsedMs(joined.expiresAt, joined.serverTime)
                val newRoom = ActiveRoomMemory(
                    serverBaseUrl = pending.parsed.serverOrigin,
                    roomId = pending.parsed.roomId,
                    label = allocateRoomLabel(pending.contactLabel),
                    role = "guest",
                    authToken = joined.guestToken,
                    hostPubB64u = "",
                    guestPubB64u = null,
                    keyPair = null,
                    passphrase = "",
                    expiresAtElapsedMs = expiresAtElapsed,
                    vanishSec = vanish,
                    session = session,
                    shortCodeSasReminderVisible = pending.fromShortCode,
                    safetyCode = session.safetyCode,
                )
                rooms[newRoom.roomId] = newRoom
                selectedRoomId = newRoom.roomId
                assignedActiveRoom = true

                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = "",
                        pendingInvite = null,
                        joinPassphrase = "",
                    )
                }
                syncSelectedRoomToUi(screenOverride = TunnelScreen.CHAT, clearError = true)
                startTicker()
                syncKeepAliveService()
                scheduleNextPollFor(newRoom, 800L)
            } catch (e: Exception) {
                destroyKeyPair(kp)
                if (!assignedActiveRoom && joinedGuestToken != null) {
                    burnRoomInBackground(pending.parsed.serverOrigin, pending.parsed.roomId, joinedGuestToken)
                }
                if (e is CancellationException) throw e
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = "",
                        errorMessage = e.message ?: "Could not join room.",
                    )
                }
            }
        }
    }

    // --- Sending & Polling ---

    private fun estimateWirePayloadBytes(text: String): Int {
        // Account for {"t":"...","ts":1700000000000} JSON escaping worst-case overhead
        var total = 28
        for (ch in text) {
            total += when {
                ch == '"' || ch == '\\' || ch == '\b' || ch == '\u000C' || ch == '\n' || ch == '\r' || ch == '\t' -> 2
                ch.code < 0x20 -> 6
                ch.code <= 0x7F -> 1
                ch.code <= 0x7FF -> 2
                ch in '\uD800'..'\uDBFF' || ch in '\uDC00'..'\uDFFF' -> 2 // surrogate pair = 4 UTF-8 bytes
                else -> 3
            }
        }
        return total
    }

    fun attachPhotoFromUri(uri: Uri) {
        val room = currentRoom() ?: return
        if (room.session == null || room.isSending || room.pendingOutbound != null || room.isAttachingPhoto) return
        room.lastUserInteractionElapsedMs = SystemClock.elapsedRealtime()
        room.isAttachingPhoto = true
        syncSelectedRoomToUi(clearError = true)
        viewModelScope.launch {
            try {
                val encoded = withContext(Dispatchers.IO) {
                    ImageCodec.encodeUriToPhoto(getApplication(), uri, SecretCrypto.MAX_IMAGE_BYTES)
                }
                val thumb = withContext(Dispatchers.Default) {
                    ImageCodec.decodePhotoBitmap(encoded, maxEdgePx = 512)
                }
                if (thumb == null) {
                    encoded.wipe()
                    throw IllegalStateException("Could not decode compressed photo preview.")
                }
                if (rooms[room.roomId] !== room || room.session == null || room.pendingOutbound != null) {
                    encoded.wipe()
                    return@launch
                }
                room.pendingPhoto?.image?.wipe()
                room.pendingPhoto = PendingPhotoMemory(
                    image = encoded,
                    ui = PendingPhotoUi(
                        previewBitmap = thumb,
                        mime = encoded.mime,
                        width = encoded.width,
                        height = encoded.height,
                        byteSize = encoded.bytes.size,
                    ),
                )
                room.isAttachingPhoto = false
                if (selectedRoomId == room.roomId) syncSelectedRoomToUi()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (rooms[room.roomId] !== room) return@launch
                room.isAttachingPhoto = false
                if (selectedRoomId == room.roomId) {
                    syncSelectedRoomToUi(errorMessageOverride = e.message ?: "Could not attach photo.")
                }
            }
        }
    }

    fun clearPendingPhoto() {
        val room = currentRoom() ?: return
        if (room.isSending || room.pendingOutbound != null) return
        room.pendingPhoto?.image?.wipe()
        room.pendingPhoto = null
        syncSelectedRoomToUi()
    }

    fun sendMessage() {
        val room = currentRoom() ?: return
        val session = room.session ?: return
        if (room.isSending || room.isAttachingPhoto) return
        val existingPendingSnapshot = room.pendingOutbound
        val text = existingPendingSnapshot?.text ?: room.composerText.trim()
        val attachedPhoto = if (existingPendingSnapshot == null) room.pendingPhoto else null
        if (existingPendingSnapshot == null && text.isEmpty() && attachedPhoto == null) return
        room.lastUserInteractionElapsedMs = SystemClock.elapsedRealtime()
        if (existingPendingSnapshot == null && estimateWirePayloadBytes(text) > SecretCrypto.MAX_TEXT_PLAINTEXT_BYTES) {
            _uiState.update { it.copy(errorMessage = "Message exceeds the 48 KB encrypted text limit.") }
            return
        }

        room.isSending = true
        syncSelectedRoomToUi(clearError = true)
        viewModelScope.launch {
            try {
                // Never overwrite or discard an unsent pendingOutbound envelope (prevents permanent seq gap).
                val existingPending = room.pendingOutbound
                if (existingPending != null) {
                    val sentPending = TunnelApiClient.sendMessage(
                        baseUrl = room.serverBaseUrl,
                        roomId = room.roomId,
                        authToken = room.authToken,
                        envelope = existingPending.envelope,
                    )
                    if (rooms[room.roomId] !== room) return@launch
                    room.pendingOutbound = null
                    room.lastActivityElapsedMs = SystemClock.elapsedRealtime()
                    if (sentPending.expiresAt > 0L) {
                        room.expiresAtElapsedMs = computeExpiresAtElapsedMs(sentPending.expiresAt, sentPending.serverTime)
                    }
                    appendBubblesToRoom(
                        room = room,
                        newBubbles = listOf(
                            makeBubbleForRoom(
                                room = room,
                                text = existingPending.text,
                                tsMs = existingPending.nowMs,
                                isMe = true,
                                seq = existingPending.envelope.seq,
                                vanishSec = room.vanishSec,
                                imageBitmap = existingPending.imageBitmap,
                                imageWidth = existingPending.imageWidth,
                                imageHeight = existingPending.imageHeight,
                            ),
                        ),
                    )
                    room.composerText = ""
                    room.isSending = false
                    if (selectedRoomId == room.roomId) syncSelectedRoomToUi()
                    scheduleNextPollFor(room, 1500L)
                    return@launch
                }

                val nowMs = System.currentTimeMillis()
                val displayBitmap: Bitmap? = if (attachedPhoto != null) {
                    withContext(Dispatchers.Default) {
                        ImageCodec.decodePhotoBitmap(attachedPhoto.image, maxEdgePx = 2048)
                    } ?: attachedPhoto.ui.previewBitmap
                } else {
                    null
                }
                val envelope = withContext(Dispatchers.Default) {
                    session.encryptMessage(text, nowMs = nowMs, image = attachedPhoto?.image)
                }
                // Wipe raw photo bytes immediately after encryption (only display bitmap remains in RAM)
                attachedPhoto?.image?.wipe()
                val currentPending = PendingOutbound(
                    text = text,
                    nowMs = nowMs,
                    envelope = envelope,
                    imageBitmap = displayBitmap,
                    imageWidth = attachedPhoto?.image?.width ?: 0,
                    imageHeight = attachedPhoto?.image?.height ?: 0,
                    pendingPhotoUi = attachedPhoto?.ui,
                )
                if (rooms[room.roomId] !== room) return@launch
                if (room.pendingPhoto === attachedPhoto) {
                    room.pendingPhoto = null
                }
                room.pendingOutbound = currentPending
                if (selectedRoomId == room.roomId) syncSelectedRoomToUi()

                val sent = TunnelApiClient.sendMessage(
                    baseUrl = room.serverBaseUrl,
                    roomId = room.roomId,
                    authToken = room.authToken,
                    envelope = currentPending.envelope,
                )
                if (rooms[room.roomId] !== room) return@launch
                if (room.pendingOutbound === currentPending) {
                    room.pendingOutbound = null
                }
                room.lastActivityElapsedMs = SystemClock.elapsedRealtime()
                if (sent.expiresAt > 0L) {
                    room.expiresAtElapsedMs = computeExpiresAtElapsedMs(sent.expiresAt, sent.serverTime)
                }
                appendBubblesToRoom(
                    room = room,
                    newBubbles = listOf(
                        makeBubbleForRoom(
                            room = room,
                            text = text,
                            tsMs = currentPending.nowMs,
                            isMe = true,
                            seq = currentPending.envelope.seq,
                            vanishSec = room.vanishSec,
                            imageBitmap = currentPending.imageBitmap,
                            imageWidth = currentPending.imageWidth,
                            imageHeight = currentPending.imageHeight,
                        ),
                    ),
                )
                room.composerText = ""
                room.isSending = false
                if (selectedRoomId == room.roomId) syncSelectedRoomToUi()
                scheduleNextPollFor(room, 1500L)
            } catch (e: TunnelCryptoException) {
                if (rooms[room.roomId] !== room) return@launch
                room.isSending = false
                if (selectedRoomId == room.roomId) {
                    syncSelectedRoomToUi(errorMessageOverride = e.message ?: "Failed to encrypt message.")
                }
            } catch (e: TunnelHttpException) {
                if (rooms[room.roomId] !== room) return@launch
                if (e.statusCode == 404 || e.statusCode == 401 || e.statusCode == 403) {
                    removeAndWipeRoom(room.roomId, "${room.label} was burned or expired while sending.")
                } else {
                    // Keep pendingOutbound intact (including on 409) so we never skip a ratchet sequence number.
                    room.isSending = false
                    if (selectedRoomId == room.roomId) {
                        syncSelectedRoomToUi(errorMessageOverride = e.message)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (rooms[room.roomId] !== room) return@launch
                room.isSending = false
                if (selectedRoomId == room.roomId) {
                    syncSelectedRoomToUi(errorMessageOverride = e.message ?: "Failed to send message.")
                }
            }
        }
    }

    private fun armDeferredVanishTimers(nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        val room = currentRoom() ?: return
        if (!isAppForeground || _uiState.value.appLock.isLocked || _uiState.value.screen != TunnelScreen.CHAT) return
        if (room.messages.none { it.vanishDurationSec > 0 && it.vanishAtElapsedMs == null }) return
        room.messages = room.messages.map { msg ->
            if (msg.vanishDurationSec > 0 && msg.vanishAtElapsedMs == null) {
                msg.copy(vanishAtElapsedMs = nowElapsedMs + msg.vanishDurationSec * 1000L)
            } else {
                msg
            }
        }
        syncSelectedRoomToUi(nowElapsedMs = nowElapsedMs)
    }

    private fun makeBubbleForRoom(
        room: ActiveRoomMemory,
        text: String,
        tsMs: Long,
        isMe: Boolean,
        seq: Int,
        vanishSec: Int,
        imageBitmap: Bitmap? = null,
        imageWidth: Int = 0,
        imageHeight: Int = 0,
    ): ChatBubble {
        val isRoomVisible = isAppForeground &&
            !_uiState.value.appLock.isLocked &&
            selectedRoomId == room.roomId &&
            _uiState.value.screen == TunnelScreen.CHAT
        val canStartTimer = isMe || isRoomVisible
        val vanishAtElapsed = if (vanishSec > 0 && canStartTimer) {
            SystemClock.elapsedRealtime() + vanishSec * 1000L
        } else {
            null
        }
        return ChatBubble(
            id = "${if (isMe) "me" else "peer"}-$seq-$tsMs",
            seq = seq,
            text = text,
            tsMs = tsMs,
            isMe = isMe,
            vanishDurationSec = vanishSec.coerceAtLeast(0),
            vanishAtElapsedMs = vanishAtElapsed,
            imageBitmap = imageBitmap,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
        )
    }

    private fun appendBubblesToRoom(room: ActiveRoomMemory, newBubbles: List<ChatBubble>) {
        if (newBubbles.isEmpty()) return
        var combined = (room.messages + newBubbles).takeLast(MAX_RENDERED_BUBBLES)
        var totalChars = combined.sumOf { it.text.length }
        if (totalChars > MAX_TOTAL_BUBBLE_CHARS && combined.size > 1) {
            var dropIdx = 0
            while (totalChars > MAX_TOTAL_BUBBLE_CHARS && dropIdx < combined.size - 1) {
                totalChars -= combined[dropIdx].text.length
                dropIdx += 1
            }
            combined = combined.subList(dropIdx, combined.size)
        }
        val imageCount = combined.count { it.imageBitmap != null }
        if (imageCount > MAX_IMAGES_PER_ROOM) {
            var excess = imageCount - MAX_IMAGES_PER_ROOM
            combined = combined.map { bubble ->
                if (excess > 0 && bubble.imageBitmap != null) {
                    excess -= 1
                    bubble.copy(
                        imageBitmap = null,
                        imageWidth = 0,
                        imageHeight = 0,
                        text = bubble.text.ifBlank { "[Photo expired from RAM]" },
                    )
                } else {
                    bubble
                }
            }
        }
        room.messages = combined
        if (selectedRoomId == room.roomId) {
            syncSelectedRoomToUi()
        } else {
            _uiState.update { it.copy(activeRooms = buildRoomSummaries()) }
        }
    }

    private fun scheduleNextPollFor(room: ActiveRoomMemory, delayMs: Long) {
        room.pollJob?.cancel()
        if (rooms[room.roomId] !== room || room.pollHalted) return
        val isExpired = SystemClock.elapsedRealtime() >= room.expiresAtElapsedMs
        val keepBg = NotificationPolicy.shouldKeepBackgroundPolling(
            notificationsEnabled = _uiState.value.notificationsEnabled,
            permissionGranted = NotificationHelper.hasNotificationPermission(getApplication()),
            hasActiveRoom = true,
            isRoomExpired = isExpired,
        )
        if (isExpired || (!isAppForeground && !keepBg)) return
        room.pollJob = viewModelScope.launch {
            delay(delayMs)
            runPollOnceFor(room)
        }
    }

    private suspend fun runPollOnceFor(room: ActiveRoomMemory) {
        if (rooms[room.roomId] !== room) return
        val nowBeforePoll = SystemClock.elapsedRealtime()
        if (nowBeforePoll >= room.expiresAtElapsedMs) {
            removeAndWipeRoom(room.roomId, "${room.label} lifetime expired. Keys and messages were wiped.")
            return
        }
        val bgAllowed = isBackgroundNotificationActive()
        if ((!isAppForeground && !bgAllowed) || room.isPollingNow) return
        room.isPollingNow = true
        var needsImmediateAck = false
        var pairedJustCompleted = false
        var newPeerMessagesCount = 0
        try {
            val resp = TunnelApiClient.pollRoom(
                baseUrl = room.serverBaseUrl,
                roomId = room.roomId,
                authToken = room.authToken,
                ackSeq = room.lastAckSeq,
            )
            if (rooms[room.roomId] !== room) return
            room.pollFailureCount = 0
            if (resp.expiresAt > 0L) {
                room.expiresAtElapsedMs = computeExpiresAtElapsedMs(resp.expiresAt, resp.serverTime)
            }
            val nextAck = maxOf(room.peerAckSeq, resp.peerAckSeq)
            val statusChanged = room.connectionState != ConnectionState.CONNECTED || nextAck != room.peerAckSeq
            room.connectionState = ConnectionState.CONNECTED
            room.peerAckSeq = nextAck
            if (statusChanged) {
                if (selectedRoomId == room.roomId) {
                    syncSelectedRoomToUi()
                } else {
                    _uiState.update { it.copy(activeRooms = buildRoomSummaries()) }
                }
            }

            // Host completes pairing once guest_pub arrives
            if (resp.status == "paired" && room.session == null && !resp.guestPub.isNullOrBlank()) {
                val kp = room.keyPair
                if (kp == null) {
                    removeAndWipeRoom(room.roomId, "${room.label} pairing state invalidated.")
                    return
                }
                val guestPub = resp.guestPub
                val session = try {
                    withContext(Dispatchers.Default) {
                        SecretCrypto.createRatchetSession(
                            role = "host",
                            roomId = room.roomId,
                            selfPrivateKey = kp.privateKey,
                            hostPubB64u = room.hostPubB64u,
                            guestPubB64u = guestPub,
                            passphrase = room.passphrase,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    burnSingleRoom(room.roomId, "Peer sent an invalid public key; ${room.label} burned for safety.")
                    return
                }
                if (rooms[room.roomId] !== room) {
                    session.wipe()
                    return
                }
                destroyKeyPair(room.keyPair)
                room.keyPair = null
                room.joinToken = ""
                room.hostPubB64u = ""
                room.guestPubB64u = null
                room.passphrase = ""
                room.shortCodeExpiresAtElapsedMs = 0L
                room.inviteQrBitmap = null
                room.inviteUrl = ""
                room.shortCodeDisplay = ""
                room.shortCodeRemainingLabel = ""
                room.ringingContactName = ""
                room.session = session
                room.safetyCode = session.safetyCode
                room.lastActivityElapsedMs = SystemClock.elapsedRealtime()
                room.lastUserInteractionElapsedMs = room.lastActivityElapsedMs
                pairedJustCompleted = true
                if (selectedRoomId == room.roomId && _uiState.value.inSensitiveRoom) {
                    clipboardClearAtElapsedMs = 0L
                    clearClipboard(getApplication())
                    _uiState.update { it.copy(clipboardClearRemainingSec = 0) }
                    syncSelectedRoomToUi(screenOverride = TunnelScreen.CHAT)
                } else {
                    room.unreadCount += 1
                    _uiState.update { it.copy(activeRooms = buildRoomSummaries()) }
                }
                syncKeepAliveService()
            }

            val session = room.session
            if (session != null && resp.messages.isNotEmpty()) {
                var highestAck = room.lastAckSeq
                val decryptedBatch = mutableListOf<ChatBubble>()
                for (msg in resp.messages) {
                    if (msg.seq <= session.getRecvSeq()) {
                        highestAck = maxOf(highestAck, msg.seq)
                        continue
                    }
                    try {
                        val dec = withContext(Dispatchers.Default) { session.decryptMessage(msg) }
                        val decodedBmp: Bitmap? = if (dec.image != null) {
                            try {
                                withContext(Dispatchers.Default) {
                                    ImageCodec.decodePhotoBitmap(dec.image, maxEdgePx = 2048)
                                }
                            } finally {
                                dec.image.wipe()
                            }
                        } else {
                            null
                        }
                        if (rooms[room.roomId] !== room) return
                        decryptedBatch.add(
                            makeBubbleForRoom(
                                room = room,
                                text = dec.text,
                                tsMs = dec.ts,
                                isMe = false,
                                seq = dec.seq,
                                vanishSec = room.vanishSec,
                                imageBitmap = decodedBmp,
                                imageWidth = dec.image?.width ?: 0,
                                imageHeight = dec.image?.height ?: 0,
                            ),
                        )
                        highestAck = maxOf(highestAck, dec.seq)
                        newPeerMessagesCount += 1
                        room.consecutiveDecryptErrors = 0
                        room.lastActivityElapsedMs = SystemClock.elapsedRealtime()
                    } catch (e: TunnelCryptoException) {
                        if (rooms[room.roomId] !== room) return
                        if (
                            e.code == com.imediax.tunnel.crypto.CryptoErrorCode.DECRYPT_ERROR ||
                            e.code == com.imediax.tunnel.crypto.CryptoErrorCode.SEQUENCE_ERROR
                        ) {
                            room.consecutiveDecryptErrors += 1
                            if (room.consecutiveDecryptErrors >= 3) {
                                room.pollHalted = true
                                _uiState.update {
                                    it.copy(
                                        errorMessage = "${room.label}: Polling stopped after 3 consecutive decryption or sequence errors. Verify passphrase or burn this room.",
                                    )
                                }
                                break
                            }
                        }
                        _uiState.update {
                            it.copy(
                                errorMessage = "${room.label}: ${e.message ?: "Decryption failed — verify your shared passphrase matches."}",
                            )
                        }
                        break
                    }
                }
                if (decryptedBatch.isNotEmpty() && rooms[room.roomId] === room) {
                    val isCurrentlyViewing = selectedRoomId == room.roomId &&
                        _uiState.value.screen == TunnelScreen.CHAT
                    if (!isCurrentlyViewing) {
                        room.unreadCount += newPeerMessagesCount
                    }
                    appendBubblesToRoom(room, decryptedBatch)
                }
                if (!room.pollHalted && highestAck > room.lastAckSeq) {
                    room.lastAckSeq = highestAck
                    // Immediate ack-and-burn poll so delivered ciphertexts vanish from server immediately
                    needsImmediateAck = true
                }
            }

            if (rooms[room.roomId] === room) {
                val notifEvent = NotificationPolicy.selectBackgroundNotificationEvent(
                    isAppForeground = isAppForeground,
                    notificationsEnabled = _uiState.value.notificationsEnabled,
                    permissionGranted = NotificationHelper.hasNotificationPermission(getApplication()),
                    pairedJustCompleted = pairedJustCompleted,
                    newPeerMessagesCount = newPeerMessagesCount,
                )
                NotificationHelper.postEvent(getApplication(), notifEvent)
            }
        } catch (e: TunnelHttpException) {
            if (rooms[room.roomId] !== room) return
            if (e.statusCode == 404 || e.statusCode == 401 || e.statusCode == 403) {
                removeAndWipeRoom(room.roomId, "Peer burned ${room.label} (or it expired). Local keys and messages were wiped.")
                return
            }
            room.pollFailureCount = (room.pollFailureCount + 1).coerceAtMost(10)
            room.connectionState = if (room.pollFailureCount >= 3) ConnectionState.OFFLINE else ConnectionState.RECONNECTING
            if (selectedRoomId == room.roomId) {
                syncSelectedRoomToUi()
            } else {
                _uiState.update { it.copy(activeRooms = buildRoomSummaries()) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (rooms[room.roomId] !== room) return
            // Transient network error: retry with jittered exponential backoff without wiping RAM
            room.pollFailureCount = (room.pollFailureCount + 1).coerceAtMost(10)
            room.connectionState = if (room.pollFailureCount >= 3) ConnectionState.OFFLINE else ConnectionState.RECONNECTING
            if (selectedRoomId == room.roomId) {
                syncSelectedRoomToUi()
            } else {
                _uiState.update { it.copy(activeRooms = buildRoomSummaries()) }
            }
        } finally {
            room.isPollingNow = false
            if (rooms[room.roomId] === room && !room.pollHalted) {
                val nowAfterPoll = SystemClock.elapsedRealtime()
                val decision = NotificationPolicy.decideNextPoll(
                    isAppForeground = isAppForeground,
                    notificationsEnabled = _uiState.value.notificationsEnabled,
                    permissionGranted = NotificationHelper.hasNotificationPermission(getApplication()),
                    hasActiveRoom = true,
                    isRoomExpired = nowAfterPoll >= room.expiresAtElapsedMs,
                    isPaired = room.session != null,
                    idleMs = nowAfterPoll - room.lastActivityElapsedMs,
                    needsImmediateAck = needsImmediateAck,
                )
                if (decision.shouldPoll) {
                    val delayMs = if (room.pollFailureCount > 0 && !needsImmediateAck) {
                        val exp = (2_000L shl (room.pollFailureCount - 1).coerceAtMost(4)).coerceAtMost(30_000L)
                        exp + Random.nextLong(0L, 500L)
                    } else {
                        decision.delayMs
                    }
                    scheduleNextPollFor(room, delayMs)
                }
            }
        }
    }

    // --- Burn & Wipe ---

    private fun destroyRoomMemory(r: ActiveRoomMemory) {
        r.pollJob?.cancel()
        r.pollJob = null
        r.isPollingNow = false
        r.session?.wipe()
        r.session = null
        destroyKeyPair(r.keyPair)
        r.keyPair = null
        r.joinToken = ""
        r.hostPubB64u = ""
        r.guestPubB64u = null
        r.passphrase = ""
        r.authToken = ""
        r.shortCodeExpiresAtElapsedMs = 0L
        r.pendingPhoto?.image?.wipe()
        r.pendingPhoto = null
        r.isAttachingPhoto = false
        r.pendingOutbound = null
        r.inviteUrl = ""
        r.inviteQrBitmap = null
        r.shortCodeDisplay = ""
        r.shortCodeRemainingLabel = ""
        r.safetyCode = ""
        r.messages = emptyList()
        r.composerText = ""
        r.ringingContactName = ""
    }

    private fun removeAndWipeRoom(roomId: String, reasonText: String) {
        val room = rooms.remove(roomId) ?: return
        val wasSelected = selectedRoomId == roomId
        destroyRoomMemory(room)

        if (rooms.isEmpty()) {
            selectedRoomId = null
            tickerJob?.cancel()
            tickerJob = null
            clipboardClearJob?.cancel()
            clipboardClearJob = null
            clipboardClearAtElapsedMs = 0L
            SessionKeepAliveBridge.clear()
            TunnelKeepAliveService.stop(getApplication())
            NotificationHelper.cancelAllNotifications(getApplication())
            clearClipboard(getApplication())
            _uiState.update {
                it.copy(
                    screen = TunnelScreen.BURNED,
                    activeRoomId = null,
                    activeRoomLabel = "",
                    activeRooms = emptyList(),
                    isBusy = false,
                    busyLabel = "",
                    isSending = false,
                    isAttachingPhoto = false,
                    pendingPhoto = null,
                    hasPendingOutbound = false,
                    pendingInvite = null,
                    untrustedOriginPrompt = null,
                    createPassphrase = "",
                    joinPassphrase = "",
                    inviteUrl = "",
                    inviteQrBitmap = null,
                    shortCodeDisplay = "",
                    shortCodeRemainingLabel = "",
                    ringingContactName = "",
                    isGeneratingShortCode = false,
                    shortCodeSasReminderVisible = false,
                    screenCaptureNoticeVisible = false,
                    connectionState = ConnectionState.CONNECTED,
                    peerAckSeq = 0,
                    clipboardClearRemainingSec = 0,
                    safetyCode = "",
                    remainingLabel = "",
                    messages = emptyList(),
                    composerText = "",
                    errorMessage = null,
                    burnedReason = reasonText.ifBlank {
                        "All messages, ratchet keys, and server ciphertexts have been permanently destroyed."
                    },
                )
            }
            return
        }

        syncKeepAliveService()
        if (wasSelected) {
            val next = rooms.values.first()
            selectedRoomId = next.roomId
            next.unreadCount = 0
            val nextScreen = if (next.session != null) TunnelScreen.CHAT else TunnelScreen.WAITING
            syncSelectedRoomToUi(
                screenOverride = nextScreen,
                errorMessageOverride = reasonText.ifBlank { null },
            )
            if (nextScreen == TunnelScreen.CHAT && isAppForeground && !_uiState.value.appLock.isLocked) {
                armDeferredVanishTimers()
            }
        } else {
            syncSelectedRoomToUi(errorMessageOverride = reasonText.ifBlank { null })
        }
    }

    private fun burnSingleRoom(roomId: String, reasonText: String, onDone: (() -> Unit)? = null) {
        val room = rooms[roomId]
        if (room == null) {
            onDone?.invoke()
            return
        }
        val baseUrl = room.serverBaseUrl
        val targetId = room.roomId
        val token = room.authToken
        removeAndWipeRoom(targetId, reasonText)
        burnRoomInBackground(baseUrl, targetId, token, onDone)
    }

    fun burnActiveRoom(roomId: String? = selectedRoomId) {
        val target = roomId?.let { rooms[it] } ?: return
        burnSingleRoom(target.roomId, "Burned ${target.label}. All messages and keys have been destroyed.")
    }

    fun burnAllRooms(reasonText: String = "", onDone: (() -> Unit)? = null) {
        inspectJob?.cancel()
        inspectJob = null
        inspectRequestSeq += 1L
        tickerJob?.cancel()
        tickerJob = null
        clipboardClearJob?.cancel()
        clipboardClearJob = null
        clipboardClearAtElapsedMs = 0L

        val targets = rooms.values.map { Triple(it.serverBaseUrl, it.roomId, it.authToken) }
        val hadRooms = targets.isNotEmpty()
        for (r in rooms.values) {
            destroyRoomMemory(r)
        }
        rooms.clear()
        selectedRoomId = null

        SessionKeepAliveBridge.clear()
        TunnelKeepAliveService.stop(getApplication())
        NotificationHelper.cancelAllNotifications(getApplication())
        if (hadRooms) {
            clearClipboard(getApplication())
        }

        val resolvedReason = reasonText.ifBlank {
            if (targets.size > 1) {
                "Panic Burn All: all ${targets.size} rooms, ratchet keys, and messages were permanently destroyed."
            } else {
                "All messages, ratchet keys, and server ciphertexts have been permanently destroyed."
            }
        }
        _uiState.update {
            it.copy(
                screen = TunnelScreen.BURNED,
                activeRoomId = null,
                activeRoomLabel = "",
                activeRooms = emptyList(),
                isBusy = false,
                busyLabel = "",
                isSending = false,
                isAttachingPhoto = false,
                pendingPhoto = null,
                hasPendingOutbound = false,
                pendingInvite = null,
                untrustedOriginPrompt = null,
                createPassphrase = "",
                joinPassphrase = "",
                inviteUrl = "",
                inviteQrBitmap = null,
                shortCodeDisplay = "",
                shortCodeRemainingLabel = "",
                ringingContactName = "",
                isGeneratingShortCode = false,
                shortCodeSasReminderVisible = false,
                screenCaptureNoticeVisible = false,
                connectionState = ConnectionState.CONNECTED,
                peerAckSeq = 0,
                clipboardClearRemainingSec = 0,
                safetyCode = "",
                remainingLabel = "",
                messages = emptyList(),
                composerText = "",
                errorMessage = null,
                burnedReason = resolvedReason,
            )
        }

        if (targets.isEmpty()) {
            onDone?.invoke()
            return
        }
        val remaining = AtomicInteger(targets.size)
        for ((baseUrl, roomId, token) in targets) {
            burnRoomInBackground(baseUrl, roomId, token) {
                if (remaining.decrementAndGet() == 0) {
                    onDone?.invoke()
                }
            }
        }
    }

    fun resetRelayFromUpdateDialog() {
        cancelAppUpdate()
        _uiState.update {
            it.copy(
                updateManifest = null,
                isUpdateForced = false,
                updateError = null,
                updateNeedsPermission = false,
            )
        }
        resetServerUrlToDefault()
    }

    fun wipeLocalSession(reasonText: String = "", goToBurned: Boolean = true) {
        if (!goToBurned && rooms.isNotEmpty()) {
            cancelPendingJoin()
            return
        }
        inspectJob?.cancel()
        inspectJob = null
        inspectRequestSeq += 1L
        tickerJob?.cancel()
        tickerJob = null
        clipboardClearJob?.cancel()
        clipboardClearJob = null

        val hadActiveRooms = rooms.isNotEmpty()
        for (r in rooms.values) {
            destroyRoomMemory(r)
        }
        rooms.clear()
        selectedRoomId = null
        clipboardClearAtElapsedMs = 0L
        SessionKeepAliveBridge.clear()
        TunnelKeepAliveService.stop(getApplication())
        NotificationHelper.cancelAllNotifications(getApplication())
        // Skip clobbering unrelated clipboard content when merely cancelling JOIN_CONFIRM.
        if (hadActiveRooms || goToBurned) {
            clearClipboard(getApplication())
        }

        _uiState.update {
            it.copy(
                screen = if (goToBurned) TunnelScreen.BURNED else TunnelScreen.LOBBY,
                activeRoomId = null,
                activeRoomLabel = "",
                activeRooms = emptyList(),
                isBusy = false,
                busyLabel = "",
                isSending = false,
                hasPendingOutbound = false,
                pendingInvite = null,
                untrustedOriginPrompt = null,
                createPassphrase = "",
                joinPassphrase = "",
                inviteUrl = "",
                inviteQrBitmap = null,
                shortCodeDisplay = "",
                shortCodeRemainingLabel = "",
                ringingContactName = "",
                isGeneratingShortCode = false,
                shortCodeSasReminderVisible = false,
                screenCaptureNoticeVisible = false,
                connectionState = ConnectionState.CONNECTED,
                peerAckSeq = 0,
                clipboardClearRemainingSec = 0,
                safetyCode = "",
                remainingLabel = "",
                messages = emptyList(),
                composerText = "",
                errorMessage = null,
                burnedReason = reasonText.ifBlank {
                    "All messages, ratchet keys, and server ciphertexts have been permanently destroyed."
                },
            )
        }
    }

    private fun startTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = viewModelScope.launch {
            while (isActive && rooms.isNotEmpty()) {
                val nowElapsedMs = SystemClock.elapsedRealtime()
                val idleLimitSec = _uiState.value.idleBurnSeconds
                var stateChangedByRoomRemoval = false

                for (room in rooms.values.toList()) {
                    if (rooms[room.roomId] !== room) continue
                    if (nowElapsedMs >= room.expiresAtElapsedMs) {
                        removeAndWipeRoom(room.roomId, "${room.label} lifetime expired. Keys and messages were wiped.")
                        stateChangedByRoomRemoval = true
                        continue
                    }
                    if (idleLimitSec > 0 && room.session != null &&
                        nowElapsedMs - room.lastUserInteractionElapsedMs >= idleLimitSec * 1000L
                    ) {
                        burnSingleRoom(room.roomId, "${room.label} auto-burned after idle timeout.")
                        stateChangedByRoomRemoval = true
                        continue
                    }
                    if (room.shortCodeExpiresAtElapsedMs > 0L) {
                        if (nowElapsedMs >= room.shortCodeExpiresAtElapsedMs) {
                            room.shortCodeExpiresAtElapsedMs = 0L
                            room.shortCodeDisplay = ""
                            room.shortCodeRemainingLabel = ""
                        } else {
                            room.shortCodeRemainingLabel = formatRemainingElapsed(room.shortCodeExpiresAtElapsedMs, nowElapsedMs)
                        }
                    }
                    val isCurrentlyVisible = isAppForeground &&
                        !_uiState.value.appLock.isLocked &&
                        selectedRoomId == room.roomId &&
                        _uiState.value.screen == TunnelScreen.CHAT
                    if (isCurrentlyVisible && room.messages.any {
                            it.vanishDurationSec > 0 && it.vanishAtElapsedMs == null
                        }
                    ) {
                        room.messages = room.messages.map {
                            if (it.vanishDurationSec > 0 && it.vanishAtElapsedMs == null) {
                                it.copy(vanishAtElapsedMs = nowElapsedMs + it.vanishDurationSec * 1000L)
                            } else {
                                it
                            }
                        }
                    }
                    if (room.messages.any { it.vanishAtElapsedMs != null && nowElapsedMs >= it.vanishAtElapsedMs }) {
                        room.messages = room.messages.filter {
                            it.vanishAtElapsedMs == null || nowElapsedMs < it.vanishAtElapsedMs
                        }
                    }
                }

                if (rooms.isEmpty()) break

                if (clipboardClearAtElapsedMs > 0L && nowElapsedMs >= clipboardClearAtElapsedMs) {
                    clipboardClearAtElapsedMs = 0L
                    clearClipboard(getApplication())
                }
                val clipRemSec = if (clipboardClearAtElapsedMs > 0L) {
                    ((clipboardClearAtElapsedMs - nowElapsedMs + 999L) / 1000L).toInt().coerceAtLeast(0)
                } else {
                    0
                }
                if (!stateChangedByRoomRemoval || rooms.isNotEmpty()) {
                    _uiState.update { it.copy(clipboardClearRemainingSec = clipRemSec) }
                    syncSelectedRoomToUi(nowElapsedMs = nowElapsedMs)
                }
                delay(1000L)
            }
            tickerJob = null
        }
    }

    private fun formatRemainingElapsed(
        expiresAtElapsedMs: Long,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): String {
        val remSec = ((expiresAtElapsedMs - nowElapsedMs + 999L) / 1000L).coerceAtLeast(0L)
        val hrs = remSec / 3600L
        val mins = (remSec % 3600L) / 60L
        val secs = remSec % 60L
        return if (hrs > 0) {
            "${hrs}h %02dm".format(mins)
        } else {
            "%02d:%02d".format(mins, secs)
        }
    }

    override fun onCleared() {
        for (r in rooms.values) {
            destroyRoomMemory(r)
        }
        rooms.clear()
        selectedRoomId = null
        inspectJob?.cancel()
        inspectRequestSeq += 1L
        tickerJob?.cancel()
        contactCodeTickerJob?.cancel()
        updateJob?.cancel()
        mailboxSyncJob?.cancel()
        clipboardClearJob?.cancel()
        lastDownloadedApkFile?.delete()
        lastDownloadedApkFile = null
        SessionKeepAliveBridge.clear()
        TunnelKeepAliveService.stop(getApplication())
        NotificationHelper.cancelAllNotifications(getApplication())
        super.onCleared()
    }
}
