package com.imediax.tunnel.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.imediax.tunnel.BuildConfig
import com.imediax.tunnel.contacts.ContactCrypto
import com.imediax.tunnel.contacts.PairedContact
import com.imediax.tunnel.security.NotificationHelper
import com.imediax.tunnel.security.SecureCaptureActivity
import com.imediax.tunnel.security.authenticateForAppUnlock
import com.imediax.tunnel.security.canAuthenticateDeviceOrBiometric
import com.imediax.tunnel.security.copyToClipboard
import com.imediax.tunnel.security.isChangingConfigurations
import com.imediax.tunnel.security.shareInviteText
import com.imediax.tunnel.theme.TunnelSpacing
import com.imediax.tunnel.theme.TunnelTheme
import com.imediax.tunnel.update.AppUpdater
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
fun TunnelApp(
    modifier: Modifier = Modifier,
    incomingInviteUrl: String?,
    inviteTrigger: Long,
    incomingContactCardUrl: String? = null,
    contactCardTrigger: Long = 0L,
    incomingRingAction: Pair<String, String>? = null,
    ringActionTrigger: Long = 0L,
    screenCaptureTrigger: Long = 0L,
    onInviteConsumed: () -> Unit = {},
    onContactCardConsumed: () -> Unit = {},
    onRingActionConsumed: () -> Unit = {},
    onEnsureFlagSecure: () -> Unit,
    onThemeResolved: (Boolean) -> Unit = {},
    vm: TunnelViewModel = viewModel(),
) {
    val state by vm.uiState.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var showSettingsDialog by remember { mutableStateOf(false) }
    var showSafetyDialog by remember { mutableStateOf(false) }
    var showBurnConfirmDialog by remember { mutableStateOf(false) }
    var showBurnAllConfirmDialog by remember { mutableStateOf(false) }
    var showMyCardDialog by remember { mutableStateOf(false) }
    var showWipeContactsDialog by remember { mutableStateOf(false) }
    var contactPendingRemoval by remember { mutableStateOf<PairedContact?>(null) }
    var viewingPhotoBubbleId by remember { mutableStateOf<String?>(null) }
    var hasNotificationPermission by remember {
        mutableStateOf(NotificationHelper.hasNotificationPermission(context))
    }
    var notificationPermissionDenied by remember { mutableStateOf(false) }
    var lastVisibleError by remember { mutableStateOf("") }

    if (!state.errorMessage.isNullOrBlank()) {
        lastVisibleError = state.errorMessage.orEmpty()
    }

    // Always reinforce FLAG_SECURE when entering sensitive views and clear photo lightbox on room switch/burn
    LaunchedEffect(state.screen, state.activeRoomId) {
        onEnsureFlagSecure()
        viewingPhotoBubbleId = null
    }

    // Coordinate polling, notifications & App Lock across background/foreground transitions
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    if (!context.isChangingConfigurations()) {
                        vm.onAppBackgrounded()
                    }
                }
                Lifecycle.Event.ON_START -> {
                    vm.onAppForegrounded()
                }
                Lifecycle.Event.ON_RESUME -> {
                    vm.clearAutoLockSuppression()
                    vm.refreshUnknownSourcesPermission()
                    val granted = NotificationHelper.hasNotificationPermission(context)
                    hasNotificationPermission = granted
                    if (granted) {
                        notificationPermissionDenied = false
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Ensure BiometricPrompt state cannot stay wedged across activity recreation
    DisposableEffect(context) {
        onDispose { vm.onBiometricHostDestroyed() }
    }

    // Trigger Biometric/PIN prompt automatically when locked
    LaunchedEffect(state.appLock.isLocked, state.appLock.promptTrigger) {
        if (state.appLock.isLocked && vm.tryBeginAutoUnlockPrompt()) {
            authenticateForAppUnlock(
                context = context,
                onSuccess = { vm.onUnlockSucceeded() },
                onErrorOrCancel = { err -> vm.onUnlockFailed(err) },
            )
        }
    }

    // Handle App Links or shared invite URLs once unlocked and consume immediately
    LaunchedEffect(inviteTrigger, state.appLock.isLocked, incomingInviteUrl) {
        if (!state.appLock.isLocked && inviteTrigger > 0L && !incomingInviteUrl.isNullOrBlank()) {
            val pendingUrl = incomingInviteUrl
            onInviteConsumed()
            vm.inspectInviteFromRaw(pendingUrl)
        }
    }

    LaunchedEffect(contactCardTrigger, state.appLock.isLocked, incomingContactCardUrl) {
        if (!state.appLock.isLocked && contactCardTrigger > 0L && !incomingContactCardUrl.isNullOrBlank()) {
            val pendingCardUrl = incomingContactCardUrl
            onContactCardConsumed()
            vm.inspectContactCardFromRaw(pendingCardUrl)
        }
    }

    LaunchedEffect(ringActionTrigger, state.appLock.isLocked, incomingRingAction) {
        if (!state.appLock.isLocked && ringActionTrigger > 0L && incomingRingAction != null) {
            val (action, ringId) = incomingRingAction
            onRingActionConsumed()
            vm.handleNotificationRingAction(action, ringId)
        }
    }

    LaunchedEffect(screenCaptureTrigger) {
        if (screenCaptureTrigger > 0L) {
            vm.onScreenCaptureDetected()
        }
    }

    // ZXing QR Scanner launcher (auto-routes contact cards vs room invites)
    val qrScannerLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        vm.clearAutoLockSuppression()
        val contents = result.contents
        if (!contents.isNullOrBlank()) {
            if (ContactCrypto.isLikelyContactCard(contents)) {
                vm.inspectContactCardFromRaw(contents)
            } else {
                vm.inspectInviteFromRaw(contents)
            }
        }
    }

    fun launchQrScanner() {
        vm.suppressNextAutoLockOnce()
        val options = ScanOptions().apply {
            setCaptureActivity(SecureCaptureActivity::class.java)
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan Tunnel Invite or Contact QR")
            setBeepEnabled(false)
            setOrientationLocked(true)
        }
        try {
            qrScannerLauncher.launch(options)
        } catch (_: Exception) {
            vm.clearAutoLockSuppression()
        }
    }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchQrScanner()
        } else {
            vm.clearAutoLockSuppression()
            vm.clearError()
        }
    }

    fun requestAndLaunchQrScanner() {
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            launchQrScanner()
        } else {
            vm.suppressNextAutoLockOnce()
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        vm.clearAutoLockSuppression()
        if (uri != null) {
            vm.attachPhotoFromUri(uri)
        }
    }

    fun launchPhotoPicker() {
        vm.suppressNextAutoLockOnce()
        try {
            photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        } catch (_: Exception) {
            vm.clearAutoLockSuppression()
        }
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        vm.clearAutoLockSuppression()
        val enabledInSystem = granted && NotificationHelper.hasNotificationPermission(context)
        hasNotificationPermission = enabledInSystem
        notificationPermissionDenied = !enabledInSystem
        vm.setNotificationsEnabled(enabledInSystem)
    }

    fun handleToggleNotifications(requestedEnabled: Boolean) {
        if (!requestedEnabled) {
            notificationPermissionDenied = false
            vm.setNotificationsEnabled(false)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val runtimeGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!runtimeGranted) {
                vm.suppressNextAutoLockOnce()
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        val available = NotificationHelper.hasNotificationPermission(context)
        hasNotificationPermission = available
        notificationPermissionDenied = !available
        vm.setNotificationsEnabled(available)
    }

    TunnelTheme(themeMode = state.themeMode) {
        val colors = TunnelTheme.colors
        LaunchedEffect(colors.isDark) {
            onThemeResolved(colors.isDark)
        }

        val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

        Box(
            modifier = modifier
                .fillMaxSize()
                .tunnelAmbientBackground(colors),
        ) {
            if (state.appLock.isLocked) {
                AppLockOverlay(
                    modifier = Modifier
                        .fillMaxSize()
                        .safeDrawingPadding(),
                    errorMessage = state.appLock.errorMessage,
                    deviceLockAvailable = canAuthenticateDeviceOrBiometric(context),
                    onUnlockClick = {
                        if (vm.tryBeginManualUnlockPrompt()) {
                            authenticateForAppUnlock(
                                context = context,
                                onSuccess = { vm.onUnlockSucceeded() },
                                onErrorOrCancel = { err -> vm.onUnlockFailed(err) },
                            )
                        }
                    },
                    onDisableWhenUnavailable = { vm.disableAppLockWhenUnavailable() },
                )
                return@Box
            }

            BackHandler(enabled = state.inSensitiveRoom && !state.appLock.isLocked) {
                vm.openLobbyKeepRooms()
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding(),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    TunnelTopBar(
                        inRoom = state.inSensitiveRoom,
                        activeTab = state.activeTab,
                        remainingLabel = state.remainingLabel,
                        contactsCount = state.contacts.size,
                        activeRoomLabel = state.activeRoomLabel,
                        activeRoomsCount = state.activeRooms.size,
                        onBrandClick = {
                            if (state.inSensitiveRoom) {
                                vm.openLobbyKeepRooms()
                            } else {
                                vm.returnToLobby()
                            }
                        },
                        onSettingsClick = {
                            hasNotificationPermission = NotificationHelper.hasNotificationPermission(context)
                            showSettingsDialog = true
                        },
                        onBurnClick = { showBurnConfirmDialog = true },
                        onBurnAllClick = { showBurnAllConfirmDialog = true },
                    )

                    AnimatedVisibility(
                        visible = state.activeRooms.isNotEmpty(),
                        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(140)) + shrinkVertically(tween(160)),
                    ) {
                        ActiveRoomsStrip(
                            rooms = state.activeRooms,
                            selectedRoomId = state.activeRoomId,
                            inRoom = state.inSensitiveRoom,
                            canAddMore = state.activeRooms.size < TunnelViewModel.MAX_CONCURRENT_ROOMS,
                            onSelectRoom = vm::selectRoom,
                            onNewRoomClick = { vm.openLobbyKeepRooms(TunnelTab.HOME) },
                            onBurnAllPanic = { vm.burnAllRooms() },
                        )
                    }

                    AnimatedVisibility(
                        visible = !state.errorMessage.isNullOrBlank(),
                        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(140)) + shrinkVertically(tween(160)),
                    ) {
                        ErrorBanner(
                            message = state.errorMessage ?: lastVisibleError,
                            onDismiss = vm::clearError,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        AnimatedContent(
                            targetState = state.screen,
                            transitionSpec = {
                                (fadeIn(tween(220)) + scaleIn(
                                    initialScale = 0.985f,
                                    animationSpec = tween(220),
                                )).togetherWith(fadeOut(tween(150)))
                            },
                            label = "TunnelScreenTransition",
                        ) { currentScreen ->
                            when (currentScreen) {
                                TunnelScreen.LOBBY -> {
                                    AnimatedContent(
                                        targetState = state.activeTab,
                                        transitionSpec = {
                                            val forward = targetState == TunnelTab.CONTACTS
                                            val enterSlide = slideInHorizontally(
                                                animationSpec = spring(
                                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                                    stiffness = Spring.StiffnessMediumLow,
                                                ),
                                                initialOffsetX = { width ->
                                                    if (forward) width / 8 else -width / 8
                                                },
                                            )
                                            val exitSlide = slideOutHorizontally(
                                                animationSpec = tween(160),
                                                targetOffsetX = { width ->
                                                    if (forward) -width / 10 else width / 10
                                                },
                                            )
                                            (fadeIn(tween(200)) + enterSlide)
                                                .togetherWith(fadeOut(tween(140)) + exitSlide)
                                        },
                                        label = "LobbyTabTransition",
                                    ) { currentTab ->
                                        when (currentTab) {
                                            TunnelTab.HOME -> LobbyView(
                                                state = state,
                                                onSelectTtl = vm::setTtlSeconds,
                                                onSelectVanish = vm::setVanishSeconds,
                                                onSelectIdleBurn = vm::setIdleBurnSeconds,
                                                onTogglePassphrase = vm::setUsePassphrase,
                                                onCreatePassphraseChange = vm::setCreatePassphrase,
                                                onCreateRoom = vm::createRoom,
                                                onJoinInputChange = vm::setJoinLinkInput,
                                                onJoinLink = { vm.inspectInviteFromRaw(state.joinLinkInput) },
                                                onJoinCodeChange = vm::setJoinCodeInput,
                                                onJoinShortCode = vm::lookupShortCode,
                                                onScanQr = { requestAndLaunchQrScanner() },
                                            )

                                            TunnelTab.CONTACTS -> ContactsScreen(
                                                state = state,
                                                hasNotificationPermission = hasNotificationPermission,
                                                onSearchQueryChange = vm::setContactSearchQuery,
                                                onEnableContacts = {
                                                    vm.enablePairedContacts()
                                                    if (!NotificationHelper.hasNotificationPermission(context)) {
                                                        handleToggleNotifications(true)
                                                    }
                                                },
                                                onEnableNotifications = { handleToggleNotifications(true) },
                                                onOpenMyCard = { showMyCardDialog = true },
                                                onOpenAddContact = vm::openAddContactDialog,
                                                onRingContact = vm::ringContact,
                                                onRemoveContact = { contactPendingRemoval = it },
                                                onOpenSettings = {
                                                    hasNotificationPermission =
                                                        NotificationHelper.hasNotificationPermission(context)
                                                    showSettingsDialog = true
                                                },
                                            )
                                        }
                                    }
                                }

                                TunnelScreen.JOIN_CONFIRM -> JoinConfirmView(
                                    state = state,
                                    onPassphraseChange = vm::setJoinPassphrase,
                                    onSelectVanish = vm::setJoinVanishSeconds,
                                    onConfirmJoin = vm::confirmJoin,
                                    onCancel = vm::cancelPendingJoin,
                                )

                                TunnelScreen.WAITING -> WaitingRoomView(
                                    state = state,
                                    notificationsActive = state.notificationsEnabled && hasNotificationPermission,
                                    onEnableNotifications = { handleToggleNotifications(true) },
                                    onCopyInvite = {
                                        copyToClipboard(context, "Tunnel Invite", state.inviteUrl, sensitive = true)
                                        vm.markSensitiveClipboardCopied()
                                    },
                                    onShareInvite = {
                                        vm.suppressNextAutoLockOnce()
                                        shareInviteText(context, state.inviteUrl)
                                    },
                                    onGenerateShortCode = vm::generateShortCode,
                                    onCopyShortCode = {
                                        copyToClipboard(
                                            context,
                                            "Tunnel Pairing Code",
                                            state.shortCodeDisplay,
                                            sensitive = true,
                                        )
                                        vm.markSensitiveClipboardCopied()
                                    },
                                    onCancelBurn = { vm.burnActiveRoom() },
                                )

                                TunnelScreen.CHAT -> ActiveChatView(
                                    state = state,
                                    onSafetyCodeClick = { showSafetyDialog = true },
                                    onPanicBurn = { vm.burnActiveRoom() },
                                    onDismissSasReminder = vm::dismissShortCodeSasReminder,
                                    onDismissScreenCaptureNotice = vm::dismissScreenCaptureNotice,
                                    onComposerChange = vm::setComposerText,
                                    onAttachPhoto = { launchPhotoPicker() },
                                    onClearPendingPhoto = vm::clearPendingPhoto,
                                    onPhotoClick = { bubble -> viewingPhotoBubbleId = bubble.id },
                                    onSend = vm::sendMessage,
                                )

                                TunnelScreen.BURNED -> BurnedView(
                                    reason = state.burnedReason,
                                    onNewChat = vm::returnToLobby,
                                )
                            }
                        }
                    }
                }

                // Floating Glass Bottom Navigation Bar — visible strictly on LOBBY (hidden inside rooms)
                AnimatedVisibility(
                    visible = state.screen == TunnelScreen.LOBBY && !isImeVisible,
                    enter = fadeIn(tween(200)) + slideInVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                        initialOffsetY = { it / 2 },
                    ),
                    exit = fadeOut(tween(140)) + slideOutVertically(
                        animationSpec = tween(150),
                        targetOffsetY = { it / 2 },
                    ),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = TunnelSpacing.xl, vertical = 14.dp),
                ) {
                    TunnelFloatingNavBar(
                        activeTab = state.activeTab,
                        contactsCount = state.contacts.size,
                        incomingRingsCount = state.incomingRings.size,
                        contactsEnabled = state.contactsEnabled,
                        activeRoomsCount = state.activeRooms.size,
                        totalUnreadCount = state.activeRooms.sumOf { it.unreadCount },
                        onSelectTab = vm::setActiveTab,
                    )
                }
            }

            val viewingBubble = viewingPhotoBubbleId?.let { id ->
                state.messages.firstOrNull { it.id == id }
            }
            val viewingBitmap = viewingBubble?.imageBitmap
            if (viewingBubble != null && viewingBitmap != null && !viewingBitmap.isRecycled) {
                PhotoViewerDialog(
                    bitmap = viewingBitmap,
                    caption = viewingBubble.text,
                    onDismiss = { viewingPhotoBubbleId = null },
                )
            }

            if (showSafetyDialog) {
                SafetyCodeDialog(
                    safetyCode = state.safetyCode,
                    onDismiss = { showSafetyDialog = false },
                )
            }

            val untrustedPrompt = state.untrustedOriginPrompt
            if (untrustedPrompt != null) {
                UntrustedOriginDialog(
                    defaultServerUrl = state.serverBaseUrl,
                    inviteServerOrigin = untrustedPrompt.parsed.serverOrigin,
                    onConfirm = vm::confirmUntrustedOrigin,
                    onDismiss = vm::dismissUntrustedOrigin,
                )
            }

            if (showBurnConfirmDialog) {
                BurnConfirmDialog(
                    activeRoomLabel = state.activeRoomLabel,
                    totalActiveRooms = state.activeRooms.size,
                    onConfirm = {
                        showBurnConfirmDialog = false
                        vm.burnActiveRoom()
                    },
                    onBurnAll = {
                        showBurnConfirmDialog = false
                        vm.burnAllRooms()
                    },
                    onDismiss = { showBurnConfirmDialog = false },
                )
            }

            if (showBurnAllConfirmDialog) {
                BurnAllConfirmDialog(
                    roomCount = state.activeRooms.size,
                    onConfirm = {
                        showBurnAllConfirmDialog = false
                        vm.burnAllRooms()
                    },
                    onDismiss = { showBurnAllConfirmDialog = false },
                )
            }

            if (showSettingsDialog) {
                SettingsDialog(
                    serverUrl = state.serverBaseUrl,
                    themeMode = state.themeMode,
                    appLockEnabled = state.appLock.enabled,
                    deviceLockAvailable = canAuthenticateDeviceOrBiometric(context),
                    notificationsEnabled = state.notificationsEnabled,
                    hasNotificationPermission = hasNotificationPermission,
                    notificationPermissionDenied = notificationPermissionDenied,
                    isCheckingForUpdate = state.isCheckingForUpdate,
                    updateCheckNotice = state.updateCheckNotice,
                    contactsEnabled = state.contactsEnabled,
                    allowUnpairedRings = state.allowUnpairedRings,
                    blockedSendersCount = state.blockedSendersCount,
                    onSelectThemeMode = vm::setThemeMode,
                    onToggleAppLock = vm::setAppLockEnabled,
                    onToggleNotifications = { handleToggleNotifications(it) },
                    onToggleAllowUnpairedRings = vm::setAllowUnpairedRings,
                    onClearBlockedSenders = vm::clearBlockedSenders,
                    onCheckForUpdates = { vm.checkForUpdates(manual = true) },
                    onRequestWipeContacts = {
                        showSettingsDialog = false
                        showWipeContactsDialog = true
                    },
                    onSaveServerUrl = vm::updateServerUrl,
                    onResetServerUrl = vm::resetServerUrlToDefault,
                    onDismiss = { showSettingsDialog = false },
                )
            }

            if (showMyCardDialog && state.contactsEnabled) {
                MyContactCardDialog(
                    cardUrl = state.myContactCardUrl,
                    shortIdentity = state.myShortIdentity,
                    pushReady = state.contactPushReady,
                    addCodeDisplay = state.contactAddCodeDisplay,
                    addCodeRemainingLabel = state.contactAddCodeRemainingLabel,
                    isGeneratingCode = state.isGeneratingContactCode,
                    onCopyLink = {
                        copyToClipboard(context, "Tunnel Contact Card", state.myContactCardUrl, sensitive = true)
                        vm.markSensitiveClipboardCopied()
                    },
                    onShareCard = {
                        vm.suppressNextAutoLockOnce()
                        shareInviteText(context, state.myContactCardUrl)
                    },
                    onGenerateAddCode = vm::generateContactAddCode,
                    onCopyAddCode = {
                        copyToClipboard(
                            context,
                            "Tunnel Contact Add Code",
                            state.contactAddCodeDisplay,
                            sensitive = true,
                        )
                        vm.markSensitiveClipboardCopied()
                    },
                    onRequestWipe = {
                        showMyCardDialog = false
                        showWipeContactsDialog = true
                    },
                    onDismiss = { showMyCardDialog = false },
                )
            }

            if (state.showAddContactDialog) {
                AddContactDialog(
                    pendingCard = state.pendingContactCard,
                    isBusy = state.isContactsBusy,
                    errorMessage = state.contactsError,
                    onScanQr = { requestAndLaunchQrScanner() },
                    onParseLink = vm::inspectContactCardFromRaw,
                    onLookupCode = vm::lookupContactAddCode,
                    onSaveContact = vm::savePendingContact,
                    onClearPending = vm::clearPendingContactCard,
                    onDismiss = vm::closeAddContactDialog,
                )
            }

            if (showWipeContactsDialog) {
                WipeContactsConfirmDialog(
                    onConfirm = {
                        showWipeContactsDialog = false
                        vm.wipeContactsAndIdentity()
                    },
                    onDismiss = { showWipeContactsDialog = false },
                )
            }

            val pendingRemoval = contactPendingRemoval
            if (pendingRemoval != null) {
                RemoveContactConfirmDialog(
                    contact = pendingRemoval,
                    onConfirm = {
                        contactPendingRemoval = null
                        vm.removeContact(pendingRemoval)
                    },
                    onDismiss = { contactPendingRemoval = null },
                )
            }

            val pendingRelaySwitch = state.pendingRelaySwitchUrl
            if (pendingRelaySwitch != null) {
                RelaySwitchConfirmDialog(
                    currentUrl = state.serverBaseUrl,
                    targetUrl = pendingRelaySwitch,
                    onConfirm = vm::confirmRelaySwitch,
                    onDismiss = vm::dismissRelaySwitchPrompt,
                )
            }

            val topIncomingRing = state.incomingRings.firstOrNull()
            if (topIncomingRing != null &&
                !state.isUpdateForced &&
                state.activeRooms.size < TunnelViewModel.MAX_CONCURRENT_ROOMS
            ) {
                IncomingRingDialog(
                    ring = topIncomingRing,
                    onAccept = { saveNickname -> vm.acceptIncomingRing(topIncomingRing, saveNickname) },
                    onDecline = { vm.declineIncomingRing(topIncomingRing) },
                    onBlockSender = { vm.blockIncomingRingSender(topIncomingRing) },
                )
            }

            val updateManifest = state.updateManifest
            if (updateManifest != null) {
                UpdateAvailableDialog(
                    manifest = updateManifest,
                    isForced = state.isUpdateForced,
                    isDownloading = state.isUpdatingApp,
                    progress = state.updateProgress,
                    statusLabel = state.updateStatusLabel,
                    needsUnknownSourcesPermission = state.updateNeedsPermission,
                    errorMessage = state.updateError,
                    canResetRelay = state.serverBaseUrl != BuildConfig.DEFAULT_BASE_URL,
                    onStartUpdate = vm::startAppUpdate,
                    onOpenPermissionSettings = {
                        vm.suppressNextAutoLockOnce()
                        AppUpdater.openUnknownAppsSettings(context)
                    },
                    onCancelDownload = vm::cancelAppUpdate,
                    onResetRelay = vm::resetRelayFromUpdateDialog,
                    onDismiss = vm::dismissUpdateDialog,
                )
            }
        }
    }
}
