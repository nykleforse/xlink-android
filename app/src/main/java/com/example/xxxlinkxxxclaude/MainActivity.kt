package com.example.p2pcodec2

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PackageInstaller
import android.media.*
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.util.Log
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.appcompat.app.AppCompatActivity
import com.example.xxxlinkxxx.BuildConfig
import com.example.xxxlinkxxx.R
import com.example.xxxlinkxxx.databinding.ActivityMainBinding
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.security.spec.ECGenParameterSpec
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.text.InputType
import android.provider.Settings
import android.view.Gravity
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.view.GravityCompat
import androidx.core.widget.doAfterTextChanged
import androidx.drawerlayout.widget.DrawerLayout
import java.io.File
import java.io.FileInputStream
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlin.math.absoluteValue
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import kotlin.coroutines.resume
import com.example.p2pcodec2.StructuredChatEntry.id as lineMsgId
import com.example.p2pcodec2.StructuredChatEntry.authorAndBody as parseLineAuthorText

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var db: FirebaseFirestore? = null
    private lateinit var peerConnection: PeerConnection
    @Volatile private var callPeerDisposed = true
    private lateinit var peerFactory: PeerConnectionFactory
    private var eglBase: EglBase? = null
    private var videoCaptureSession: VideoCaptureSession? = null
    private var videoRendererController: VideoRendererController? = null
    private var remoteVideoTrack: VideoTrack? = null
    private var videoPeerGeneration = 0L
    private var videoPausedByLifecycle = false
    private var voiceChannel: DataChannel? = null
    private var messageChannel: DataChannel? = null
    private lateinit var codec2: Codec2Bridge
    private lateinit var prefs: android.content.SharedPreferences
    private val onboardingPreferences by lazy { OnboardingPreferences(this) }
    private var onboardingDialog: OnboardingDialog? = null
    private var secureInitializationStarted = false
    private var secureUiInitializationComplete = false
    private var securePrefsUnavailableDialog: AlertDialog? = null
    private var activityStarted = false
    private var foregroundGeneration = 0L
    private var activityResumed = false
    private val identityKeyDeriver: IdentityKeyDeriver = LegacyIdentityKeyDeriver()
    private val backupRepository = BackupRepository()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var updateJob: Job? = null
    private val updateJobGate: UpdateJobGate
        get() = PROCESS_UPDATE_JOB_GATE
    private var updatePromptDialog: AlertDialog? = null
    private var updateProgressDialog: AlertDialog? = null
    private var updateUiOwner: Any? = null
    private var installPermissionSettingsOpen = false
    private var installPermissionOwner: Any? = null
    private var installPermissionContinuation: CancellableContinuation<Boolean>? = null
    private var restoredUpdateKind: UpdateCheckKind? = null
    private var restoredUpdateRetryJob: Job? = null
    private val turnCredentialProvider by lazy {
        TurnCredentialProvider(TurnCredentialFetcher {
            @Suppress("UNCHECKED_CAST")
            (com.google.firebase.functions.FirebaseFunctions.getInstance()
                .getHttpsCallable("getTurnCredentials")
                .call()
                .await()
                .data as? Map<*, *>) ?: error("invalid TURN response")
        })
    }
    @Volatile private var callIceRenewal: PeerIceRenewal? = null
    @Volatile private var photoIceRenewal: PeerIceRenewal? = null
    @Volatile private var photoRecoveryJob: Job? = null
    private val listeners = mutableListOf<ListenerRegistration>()
    private var incomingListener: ListenerRegistration? = null
    private var messageInboxListener: ListenerRegistration? = null
    private var messagePollJob: Job? = null
    private var callTimerJob: Job? = null
    private var callTimeoutJob: Job? = null
    private var appInForeground = false
    private var unreadNotificationCount = 0
    private var pendingMicAction: PendingMicAction? = null
    private var pendingMicRequest: PendingMicRequest? = null

    private var localId = ""
    private var remoteId = ""
    @Volatile private var authUid: String? = null
    @Volatile private var currentCallId: String? = null
    private var pendingIncomingCall: IncomingCall? = null
    private var currentCallMediaMode = VideoCallMediaMode.AUDIO

    @Volatile
    private var recording = false
    private var recordJob: Job? = null
    private var playJob: Job? = null
    @Volatile
    private var codec2AudioSession: Codec2AudioSession? = null
    private var foregroundCallOwner: IdentityOperationOwner? = null
    private val audioServiceFailureReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != CallForegroundService.ACTION_AUDIO_FAILED) return
            val operation = intent.getStringExtra(CallForegroundService.EXTRA_OWNER) ?: return
            val generation = intent.getLongExtra(CallForegroundService.EXTRA_GENERATION, 0L)
            val owner = IdentityOperationOwner(IdentityNetworkLease(generation), operation)
            if (ownerIsValid(owner, callOwnerId())) audioFailed(IllegalStateException("Foreground audio service unavailable"))
        }
    }
    private var localWebRtcAudioSource: AudioSource? = null
    private var localWebRtcAudioTrack: org.webrtc.AudioTrack? = null
    private var audioManager: AudioManager? = null
    @Volatile
    private var micMuted = false
    private var speakerEnabled = true
    private var callStartedAtMs = 0L
    @Volatile
    private var voiceSession = VoiceSession()
    private enum class MsgStatus { SENT, DELIVERED, READ }
    private enum class PhotoState { OK, PENDING, FAILED }

    // ConcurrentHashMap: these maps are mutated from main thread (UI events,
    // sendMessage callbacks), signaling thread (DataChannel handleMessagePacket),
    // and Firestore listener thread (processReceiptDoc). Plain mutableMapOf would
    // throw ConcurrentModificationException during renderChatMessages iteration.
    private val messageLogs = java.util.concurrent.ConcurrentHashMap<String, StringBuilder>()
    private var chatDividerLineIndex = -1   // index where "new messages" start; -1 = no divider
    private val messageStatuses = java.util.concurrent.ConcurrentHashMap<String, MsgStatus>()
    private val incomingMsgIds  = java.util.concurrent.ConcurrentHashMap<String, MutableList<String>>()
    private val pendingCloudReadReceipts = mutableMapOf<String, MutableSet<String>>()
    private val pendingCloudReadReceiptsLock = Any()
    private val deletedCloudMessageIdsLock = Any()
    private val receivedMessageIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val processingCloudMessages = CloudWorkGate<String>()
    private val processingCloudCanonicalMessages = CloudWorkGate<Pair<String, String>>()
    private val cloudMessageSyncLock = Any()
    private var cloudMessageSyncJob: Job? = null
    private var cloudInboxProgress: InboxReconciliation<DocumentSnapshot>? = null
    private val deliveryCommitLock = Any()
    // Main-thread state. The durable queue contains only recipients still awaiting confirmation.
    private val groupRetryAfter = mutableMapOf<String, Long>()
    private val groupWritesInFlight = mutableSetOf<String>()
    private val cloudDeliveryReceiptOutbox by lazy {
        CloudDeliveryReceiptOutbox(
            read = { prefs.getString(KEY_CLOUD_DELIVERY_RECEIPT_OUTBOX, null) },
            store = CloudReceiptStateStore { encoded ->
                prefs.edit().putString(KEY_CLOUD_DELIVERY_RECEIPT_OUTBOX, encoded).commit()
            }
        )
    }
    private val messageSeqCounter = AtomicInteger(0)
    private fun incomingTextMessageProcessor(lease: IdentityNetworkLease) =
        IncomingTextMessageProcessor(
            decoder = IncomingTextPayloadDecoder { encoded ->
                String(Base64.decode(encoded, Base64.NO_WRAP), Charsets.UTF_8)
            },
            persistedLookup = IncomingTextPersistedLookup { chatId, messageId ->
                hasPersistedChatMessage(chatId, messageId)
            },
            persistence = IncomingMessagePersistence { request ->
                appendMessage(
                    request.chatId,
                    request.author,
                    request.text,
                    request.messageId,
                    replyToMsgId = request.replyToMessageId,
                    requireCommit = true
                )
            },
            replayGate = IncomingTextReplayGate(::isAcceptedByReplayCounter),
            postCommitMarker = IncomingTextPostCommitMarker(::markIncomingTextCommitted),
            packetSender = IncomingTextPacketSender { packet -> sendMessagePacket(packet) },
            onPersisted = { request -> onIncomingTextPersisted(request, lease) },
            operationAllowed = { identityLeaseIsValid(lease) }
        )
    private val incomingPhotoFileStore by lazy {
        DurableIncomingPhotoFileStore(File(filesDir, "photos"))
    }
    private fun incomingPhotoCompletionProcessor(lease: IdentityNetworkLease) =
        IncomingPhotoCompletionProcessor(
            persistedLookup = IncomingPhotoPersistedLookup { chatId, transferId ->
                hasPersistedChatMessage(chatId, transferId)
            },
            historyPersistence = IncomingPhotoHistoryPersistence { request ->
                appendMessage(
                    request.chatId,
                    contactName(request.chatId),
                    "[PHOTO:${request.finalPath}]",
                    msgId = request.transferId,
                    requireCommit = true
                )
            },
            // Best-effort as before: sendPhotoControlPacket logs/swallows channel failure.
            // ACK_SEND_FAILED is observable only with a transport that throws (unit tests).
            packetSender = IncomingPhotoPacketSender(::sendPhotoControlPacket),
            onPersisted = { request -> onIncomingPhotoPersisted(request, lease) },
            operationAllowed = { identityLeaseIsValid(lease) }
        )
    private var coreStarted = false
    private val authAttempt = AuthAttemptGate()
    private val pendingNotification = PendingNotificationNavigation()
    private val composerState = MessageComposerState()
    private val chatDrafts = ChatDraftStore()
    private var composerChatId: String? = null
    private var tokenRequestGeneration = 0L
    private var syncedFcmToken: String? = null
    private var publishedMessageKey = false
    private val tokenRefreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == XxxFirebaseMessagingService.ACTION_TOKEN_REFRESHED) {
                syncFcmRegistrationToken()
            }
        }
    }
    private var composerFeedback: Int? = null
    private var identityStatusMessage = R.string.identity_connecting
    private var identityRetryAvailable = false
    private var currentVoiceMode = VoiceMode.COMFY

    // ── Reply-to state ────────────────────────────────────────────────────────
    /** msgId of the message currently being replied to, or null. */
    private var replyingToMsgId: String? = null

    // ── Chat list filter ──────────────────────────────────────────────────────
    /** Search query for the chat list — empty string disables filtering. */
    private var chatListQuery: String = ""

    // ── In-app incoming-call ringer ───────────────────────────────────────────
    // When app is foreground the FCM channel notification is suppressed, so the
    // OS does not play the channel sound. Play the ringtone ourselves on the
    // RINGTONE audio stream and vibrate. Stopped on accept/decline/cancel.
    private var incomingRingPlayer: MediaPlayer? = null
    private var incomingVibrator: android.os.Vibrator? = null

    // ── App lock ──────────────────────────────────────────────────────────────
    private var appUnlocked = false

    // ── Chat search ───────────────────────────────────────────────────────────
    private var chatSearchQuery = ""

    @Volatile private var answerProcessed = false
    @Volatile private var offerProcessed = false
    @Volatile private var myEcKeyPair: KeyPair? = null
    @Volatile private var identityPublicKeyPair: KeyPair? = null
    @Volatile private var identityDecryptionKeyPairs: List<KeyPair> = emptyList()
    @Volatile private var identityMigrationReady = false
    private val identityNetworkLifecycle = IdentityNetworkLifecycle()
    private var identityMigrationRuntime: IdentityMigrationRuntime? = null
    private var identityMigrationJob: Job? = null
    private val processedCandidateIds: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())
    @Volatile private var currentSessionId: String? = null
    @Volatile private var pendingCallSetupOwnerId: String? = null
    private val dismissedIncomingSessions = mutableSetOf<String>()
    private val photoAuthPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { authenticateWithPhoto(it) }
    }

    // ── Photo transfer ────────────────────────────────────────────────────────
    // Mutated from main (UI), Firestore listener thread, and WebRTC signaling
    // thread. @Volatile fixes memory-visibility races on multi-core ARM.
    @Volatile private var photoTransferPc: PeerConnection? = null
    @Volatile private var photoTransferDc: DataChannel? = null
    @Volatile private var outgoingPhotoTransferId: String? = null
    @Volatile private var outgoingPhotoChatId: String? = null
    private var incomingTransferListener: ListenerRegistration? = null
    // Lock for cleanupPhotoTransfer to prevent concurrent double-dispose
    // from main (PHO_END), IO scope (send catch), and WebRTC signaling threads.
    private val photoTransferLock = Any()
    // Listeners for the active photo transfer — kept separate from `listeners` so
    // removeListeners() (called on call setup/teardown) cannot kill a mid-transfer.
    private val photoTransferListeners = mutableListOf<ListenerRegistration>()
    // Guard against double-send (observer + polling both triggering sendPhotoOverChannel)
    @Volatile private var photoSendInProgress = false
    @Volatile private var outgoingPhotoCompletionHandled = false

    // Incoming assembly
    private var assemblingTransferId: String? = null
    private var assemblingChatId: String? = null
    private var assemblingChunks: Array<ByteArray?>? = null
    private var assemblingExpected: Int = 0
    private var assemblingEncryptedBytes: Int = 0
    private var assemblingKey: ByteArray? = null
    private var assemblingIv: ByteArray? = null
    // Watchdog: aborts a stalled receive after PHOTO_RECEIVE_TIMEOUT_MS of inactivity
    // (no PHO_CHUNK / PHO_END seen). Resets the receiver back to idle so subsequent
    // incoming transfers can be accepted.
    @Volatile private var assemblingWatchdog: Runnable? = null
    /** Snapshot of when this session started; rejects stale `pending` offers older than this. */
    private val appSessionStartMs: Long = System.currentTimeMillis()
    private var assemblingReceived: Int = 0

    private data class PhotoSelection(val chatId: String, val lease: IdentityNetworkLease)
    private var pendingPhotoSelection: PhotoSelection? = null
    private var pendingPickedPhoto: Pair<PhotoSelection, Uri>? = null
    private var preparingPhoto = false

    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        val selection = pendingPhotoSelection
        pendingPhotoSelection = null
        if (uri != null) {
            if (selection == null) {
                Toast.makeText(this, R.string.photo_selection_expired, Toast.LENGTH_SHORT).show()
            } else {
                pendingPickedPhoto = selection to uri
                drainPickedPhoto()
            }
        }
    }

    private fun drainPickedPhoto() {
        if (!activityStarted || isAccountLocked()) return
        val (selection, uri) = pendingPickedPhoto ?: return
        pendingPickedPhoto = null
        if (!canUsePhotoSelection(selection)) {
            Toast.makeText(this, R.string.photo_selection_expired, Toast.LENGTH_SHORT).show()
            return
        }
        preparingPhoto = true
        ioScope.launch(Dispatchers.Main) {
            try {
                withContext(Dispatchers.IO) { prepareAndSendPhoto(uri, selection) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Photo preparation failed: ${error.javaClass.simpleName}")
                Toast.makeText(this@MainActivity, R.string.photo_prepare_failed, Toast.LENGTH_SHORT).show()
            } finally {
                preparingPhoto = false
            }
        }
    }

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val content = result.contents ?: return@registerForActivityResult
        val scannedId = content.trim().uppercase(Locale.US)
        if (InteractionValidation.isContactId(scannedId) && scannedId != localId) {
            binding.addContactIdInput.setText(scannedId)
            showAddContactScreen()
        } else {
            Toast.makeText(this, "Invalid QR code", Toast.LENGTH_SHORT).show()
        }
    }

    private var pendingBackupSecret: ByteArray? = null
    private var pendingRestoreUri: android.net.Uri? = null

    private val backupFileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val secret = pendingBackupSecret
        pendingBackupSecret = null
        if (uri != null && secret != null) {
            doExportBackup(uri, secret)
        } else {
            secret?.fill(0)
        }
    }

    private val restoreFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            pendingRestoreUri = it
            promptRestoreCredential()
        }
    }

    private val backupRestorePhotoLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { photoUri ->
            if (::prefs.isInitialized && prefs.getBoolean(KEY_RECOVERY_PENDING, false)) {
                promptRecoveryPassword(photoUri)
                return@let
            }
            val restoreUri = pendingRestoreUri ?: return@let
            pendingRestoreUri = null
            ioScope.launch {
                val material = runCatching { photoAuthMaterial(photoUri) }.getOrElse {
                    runOnUiThread { Toast.makeText(this@MainActivity, "Photo read failed", Toast.LENGTH_LONG).show() }
                    return@launch
                }
                doImportBackup(restoreUri, material.secret)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(this, audioServiceFailureReceiver,
            IntentFilter(CallForegroundService.ACTION_AUDIO_FAILED), ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, tokenRefreshReceiver,
            IntentFilter(XxxFirebaseMessagingService.ACTION_TOKEN_REFRESHED), ContextCompat.RECEIVER_NOT_EXPORTED)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        createNotificationChannel()
        savedInstanceState?.let {
            pendingNotification.restore(PendingNotificationNavigation.Snapshot(
                it.getString(STATE_PENDING_CHAT), it.getString(STATE_PENDING_MESSAGE)
            ))
            restoredUpdateKind = it.getString(STATE_PENDING_UPDATE_KIND)?.let { value ->
                runCatching { UpdateCheckKind.valueOf(value) }.getOrNull()
            }
        }
        captureNotificationNavigation(intent)

        // Hardware/gesture back: navigate up within app instead of exiting
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    binding.drawerLayout.isDrawerOpen(GravityCompat.START) ->
                        binding.drawerLayout.closeDrawer(GravityCompat.START)
                    binding.chatScreen.visibility == View.VISIBLE ->
                        showContactList()
                    binding.addContactScreen.visibility == View.VISIBLE ->
                        showContactList()
                    else -> finish()
                }
            }
        })

        openSecurePrefsAndInitialize()
    }

    private fun showOnboarding(onFinished: () -> Unit = {}) {
        if (isFinishing || onboardingDialog?.isShowing == true) return
        onboardingDialog = OnboardingDialog(this) {
            onboardingDialog = null
            onFinished()
        }.also { dialog ->
            dialog.setOnDismissListener { onboardingDialog = null }
            dialog.show()
        }
    }

    private fun openSecurePrefsAndInitialize() {
        when (val result = SecurePrefs.open(this)) {
            is SecurePrefsResult.Open -> {
                securePrefsUnavailableDialog?.dismiss()
                securePrefsUnavailableDialog = null
                if (!secureInitializationStarted) {
                    secureInitializationStarted = true
                    initializeAfterSecurePrefs(result.prefs)
                }
            }
            is SecurePrefsResult.Unavailable -> showSecurePrefsUnavailable()
        }
    }

    private fun showSecurePrefsUnavailable() {
        if (securePrefsUnavailableDialog?.isShowing == true || isFinishing) return
        securePrefsUnavailableDialog = AlertDialog.Builder(this)
            .setTitle("Secure storage unavailable")
            .setMessage("Your account data is locked. No data was changed. Retry after unlocking the device, or close the app.")
            .setCancelable(false)
            .setPositiveButton("Retry", null)
            .setNegativeButton("Close") { _, _ -> finish() }
            .create()
            .also { dialog ->
                dialog.show()
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    openSecurePrefsAndInitialize()
                }
            }
    }

    private fun initializeAfterSecurePrefs(openPrefs: android.content.SharedPreferences) {
        prefs = openPrefs
        val savedId = openPrefs.getString(KEY_LOCAL_ID, null)
        val savedV1Secret = openPrefs.getString(KEY_PHOTO_ACCOUNT_SECRET, null)
        val savedV2Secret = openPrefs.getString(KEY_V2_CRYPTO_SECRET, null)
        val authVersion = openPrefs.getInt(KEY_AUTH_VERSION, 1)
        val hasExistingAccount = !savedId.isNullOrBlank() &&
            ((authVersion >= 2 && !savedV2Secret.isNullOrBlank()) || !savedV1Secret.isNullOrBlank())

        // Existing installs must not be surprised by a guide added in a later app version.
        // A brand-new install has no account data yet, so it gets the guide before Firebase/auth.
        if (OnboardingVisibilityPolicy.shouldShowAutomatically(
                onboardingPreferences.isCompleted(), hasExistingAccount
            )) {
            showOnboarding { initializeAfterSecurePrefsReady(openPrefs) }
            return
        }
        if (hasExistingAccount && !onboardingPreferences.isCompleted()) {
            onboardingPreferences.markCompleted()
        }
        initializeAfterSecurePrefsReady(openPrefs)
    }

    private fun initializeAfterSecurePrefsReady(openPrefs: android.content.SharedPreferences) {
        prefs = openPrefs
        binding.btnChooseAuthPhoto.setOnClickListener {
            photoAuthPicker.launch("image/*")
        }
        binding.btnLoginWithPassword.setOnClickListener { loginWithPhotoAndPassword() }
        binding.btnUnlock.setOnClickListener { attemptPinUnlock(binding.pinInput.text.toString()) }
        binding.btnUseBiometric.setOnClickListener { showBiometricPrompt() }
        binding.btnRecoverData.setOnClickListener { startRecoveryRestore() }
        binding.authPasswordInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { updateLoginButtonEnabled() }
        })

        if (prefs.getBoolean(KEY_RECOVERY_PENDING, false)) {
            showRecoveryShell()
            secureUiInitializationComplete = true
            if (activityStarted) applyStartedStateAfterSecureInitialization()
            return
        }

        initFirebase()
        currentVoiceMode.codec2Mode?.let { codec2 = Codec2Bridge(it) }

        val storedId = prefs.getString(KEY_LOCAL_ID, null)
        val savedV1Secret = prefs.getString(KEY_PHOTO_ACCOUNT_SECRET, null)
        val savedV2Secret = prefs.getString(KEY_V2_CRYPTO_SECRET, null)
        val authVersion = prefs.getInt(KEY_AUTH_VERSION, 1)
        val savedId = restoreLegacyLocalIdIfNeeded(storedId, authVersion, savedV2Secret)

        when {
            // Already on v2 — go straight in.
            !savedId.isNullOrBlank() && authVersion >= 2 && !savedV2Secret.isNullOrBlank() -> {
                continueWithLocalIdentity(savedId)
            }
            // v1 user — force migration via the password screen.
            !savedId.isNullOrBlank() && !savedV1Secret.isNullOrBlank() -> {
                migratingV1 = true
                showPhotoAuthScreen()
            }
            // Brand-new install.
            else -> {
                migratingV1 = false
                showPhotoAuthScreen()
            }
        }
        secureUiInitializationComplete = true
        if (activityStarted) applyStartedStateAfterSecureInitialization()
    }

    private fun applyStartedStateAfterSecureInitialization() {
        appInForeground = true
        NotificationForegroundState.onStarted(this)
        clearNotificationBadges()
        checkAndShowLockScreen()
        retryIdentityConnection()
        drainNotificationNavigation()
        markVisibleChatRead(remoteId)
    }

    private fun continueWithLocalIdentity(id: String) {
        localId = id
        prefs.edit().putString(KEY_LOCAL_ID, localId).apply()
        receivedMessageIds += prefs.getStringSet(KEY_SEEN_MESSAGE_IDS, emptySet()).orEmpty()
        binding.myId.text = localId
        val authVersion = prefs.getInt(KEY_AUTH_VERSION, 1)
        val encoded = if (authVersion >= 2) prefs.getString(KEY_V2_CRYPTO_SECRET, null)
            else prefs.getString(KEY_PHOTO_ACCOUNT_SECRET, null)
        if (encoded.isNullOrBlank()) {
            showPhotoAuthScreen()
            return
        }

        loginInProgress = true
        binding.photoAuthScreen.visibility = View.VISIBLE
        binding.contactListScreen.visibility = View.GONE
        binding.photoAuthStatus.setText(R.string.identity_loading_local)
        updateLoginButtonEnabled()
        ioScope.launch(Dispatchers.Main) {
            val keyPair = try {
                withContext(Dispatchers.IO) { identityKeyDeriver.deriveEcKeyPair(b64decode(encoded)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Local identity load failed: ${error.javaClass.simpleName}")
                binding.photoAuthStatus.setText(R.string.identity_start_failed)
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(R.string.identity_start_failed)
                    .setCancelable(false)
                    .setPositiveButton(R.string.retry_identity) { _, _ -> continueWithLocalIdentity(id) }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
                    .show()
                return@launch
            }
            myEcKeyPair = keyPair
            identityDecryptionKeyPairs = listOf(keyPair)
            loginInProgress = false
            binding.photoAuthScreen.visibility = View.GONE
            startCore()
        }
    }

    /**
     * Keep the pre-v3 identity format for every existing account. The v3
     * self-enrollment ID was introduced for migration, but it changed the
     * public identifier of accounts that already had a stable localid-v2.
     * The v2 crypto secret is enough to deterministically recover that ID.
     */
    private fun restoreLegacyLocalIdIfNeeded(
        storedId: String?,
        authVersion: Int,
        encodedCryptoSecret: String?
    ): String? {
        if (authVersion < 2 || storedId.isNullOrBlank() || encodedCryptoSecret.isNullOrBlank()) {
            return storedId
        }
        val legacyId = runCatching {
            val cryptoSecret = b64decode(encodedCryptoSecret)
            sha256("localid-v2:".toByteArray(Charsets.UTF_8) + cryptoSecret)
                .take(4)
                .joinToString("") { "%02X".format(it) }
        }.getOrNull() ?: return storedId
        if (storedId == legacyId) return storedId

        // This is a format rollback only. Preserve messages and account keys;
        // discard migration markers that belong to the v3 identity format.
        val editor = prefs.edit().putString(KEY_LOCAL_ID, legacyId)
        SecureIdentityMigrationStore.metadataKeys.forEach(editor::remove)
        check(editor.commit()) { "legacy identity rollback was not persisted" }
        return legacyId
    }

    private fun showPhotoAuthScreen() {
        binding.photoAuthScreen.visibility = View.VISIBLE
        binding.contactListScreen.visibility = View.GONE
        binding.addContactScreen.visibility = View.GONE
        binding.chatScreen.visibility = View.GONE
        binding.incomingCallScreen.visibility = View.GONE
        binding.outgoingCallScreen.visibility = View.GONE
        binding.activeCallScreen.visibility = View.GONE
        if (migratingV1) {
            binding.photoAuthStatus.text = "Set an account password to continue\n(your existing account stays the same)"
            binding.btnChooseAuthPhoto.visibility = View.GONE
            binding.authPhotoChosen.visibility = View.GONE
        } else {
            binding.photoAuthStatus.text = "Select photo, then enter password"
            binding.btnChooseAuthPhoto.visibility = View.VISIBLE
            binding.btnChooseAuthPhoto.isEnabled = !loginInProgress && !photoReading
            binding.authPhotoChosen.visibility = View.GONE
        }
        updateLoginButtonEnabled()
    }

    private fun doLogout() {
        pendingNotification.clear()
        authAttempt.reset()
        // Stop ongoing background work
        identityMigrationJob?.cancel()
        identityMigrationJob = null
        identityMigrationRuntime = null
        deactivateIdentityNetwork()
        messagePollJob?.cancel()
        messagePollJob = null
        cancelCallTimeout()
        removeListeners()
        incomingListener?.remove()
        incomingListener = null
        messageInboxListener?.remove()
        messageInboxListener = null
        incomingTransferListener?.remove()
        incomingTransferListener = null
        cleanupPhotoTransfer()

        // Wipe all local SharedPreferences
        prefs.edit().clear().apply()

        // Delete saved photos from internal storage
        runCatching { java.io.File(filesDir, "photos").deleteRecursively() }

        // Restart Activity — onCreate will find no saved ID and show auth screen
        recreate()
    }

    override fun onStart() {
        super.onStart()
        activityStarted = true
        resumeInstallPermissionIfNeeded()
        if (!::prefs.isInitialized || !secureUiInitializationComplete) return
        applyStartedStateAfterSecureInitialization()
        if (identityNetworkLifecycle.isActive) {
            if (!publishedMessageKey) publishPublicMessageKey()
            syncFcmRegistrationToken()
            requestCloudMessageSync(captureIdentityLease())
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        if (videoPausedByLifecycle && currentCallMediaMode.includesVideo && callOwnerId() != null &&
            !isAccountLocked() && hasCameraPermission() && identityNetworkLifecycle.isActive) {
            videoPausedByLifecycle = false
            videoCaptureSession?.setEnabled(true)
            updateVideoControls()
        }
        resumeInstallPermissionIfNeeded()
        resumeRestoredUpdateIfNeeded()
    }

    override fun onPause() {
        activityResumed = false
        if (currentCallMediaMode.includesVideo && videoCaptureSession?.isEnabled == true) {
            videoPausedByLifecycle = true
            videoCaptureSession?.setEnabled(false)
            updateVideoControls()
        }
        super.onPause()
    }

    private fun resumeInstallPermissionIfNeeded() {
        val owner = installPermissionOwner
        val continuation = installPermissionContinuation
        if (!UpdateInstallPolicy.shouldResumeAfterSettings(
                settingsOpen = installPermissionSettingsOpen,
                activityResumed = activityResumed,
                ownerActive = owner != null && updateJobGate.isOwner(owner),
                continuationActive = continuation?.isActive == true
            )
        ) return
        val activeContinuation = continuation ?: return

        installPermissionSettingsOpen = false
        installPermissionOwner = null
        installPermissionContinuation = null
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            packageManager.canRequestPackageInstalls()
        activeContinuation.resume(allowed)
    }

    private fun resumeRestoredUpdateIfNeeded() {
        val kind = restoredUpdateKind ?: return
        if (!activityResumed) return
        if (updateJob != null || updateJobGate.isBusy()) {
            if (restoredUpdateRetryJob == null) {
                restoredUpdateRetryJob = ioScope.launch(Dispatchers.Main) {
                    delay(250)
                    restoredUpdateRetryJob = null
                    if (activityResumed) resumeRestoredUpdateIfNeeded()
                }
            }
            return
        }
        startUpdateOperation(kind, fromUser = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == CallForegroundService.ACTION_END_CALL) {
            if (coreStarted) disconnectCall()
            return
        }
        captureNotificationNavigation(intent)
        drainNotificationNavigation()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val pending = pendingNotification.snapshot()
        outState.putString(STATE_PENDING_CHAT, pending.chatId)
        outState.putString(STATE_PENDING_MESSAGE, pending.messageId)
        val pendingUpdateKind = if (installPermissionSettingsOpen) {
            installPermissionOwner?.let { updateJobGate.kind(it)?.name } ?: restoredUpdateKind?.name
        } else {
            restoredUpdateKind?.name
        }
        outState.putString(STATE_PENDING_UPDATE_KIND, pendingUpdateKind)
        super.onSaveInstanceState(outState)
    }

    private fun captureNotificationNavigation(source: Intent?) {
        if (source == null) return
        pendingNotification.offer(
            source.getStringExtra("openChatId")?.takeIf(InteractionValidation::isChatId),
            source.getStringExtra("messageId")?.takeIf { it.isNotBlank() && '/' !in it }
        )
        source.removeExtra("openChatId")
        source.removeExtra("messageId")
    }

    private fun drainNotificationNavigation() {
        if (!activityStarted || !coreStarted || !::prefs.isInitialized || isFinishing || isDestroyed) return
        if (currentCallId != null || pendingIncomingCall != null || pendingCallSetupOwnerId != null) return
        val locallySignedIn = localId.isNotBlank() && myEcKeyPair != null
        val locked = isAccountLocked()
        pendingNotification.takeChat(coreStarted, locallySignedIn, !locked)?.let { id ->
            if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            }
            if (!isGroup(id) && id !in savedContactIds()) rememberContact(id)
            openChat(id)
        }
        pendingNotification.takeMessage(identityNetworkLifecycle.isActive, coreStarted, locallySignedIn, !locked)
            ?.let(::fetchCloudMessage)
        drainPickedPhoto()
    }

    private fun isAccountLocked(): Boolean = ::prefs.isInitialized &&
        prefs.getBoolean(KEY_APP_LOCK_ENABLED, false) &&
        prefs.getString(KEY_APP_PIN_HASH, null) != null && !appUnlocked

    override fun onStop() {
        NotificationForegroundState.onStopped(this)
        activityStarted = false
        foregroundGeneration++
        if (!installPermissionSettingsOpen) cancelUpdateOperation()
        if (!::prefs.isInitialized) {
            super.onStop()
            return
        }
        appInForeground = false
        // Lock app when going to background (require PIN/biometric on next foreground)
        if (prefs.getBoolean(KEY_APP_LOCK_ENABLED, false)) {
            appUnlocked = false
        }
        // Stop in-app ringtone — backgrounded app means FCM channel takes over
        // and would otherwise stack on top of our MediaPlayer.
        stopIncomingRing()
        super.onStop()
    }

    private fun initFirebase() {
        val app = FirebaseApp.initializeApp(this)
        if (app == null) {
            binding.status.text = "Missing Firebase config"
            updateIdentityStatus(R.string.identity_service_unavailable)
            return
        }
        db = FirebaseFirestore.getInstance(app).apply {
            firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setPersistenceEnabled(false)
                .build()
        }
        signInAnonymouslyIfNeeded()
    }

    /**
     * Ensure the client has a Firebase Auth uid. Anonymous sign-in must be enabled
     * in Firebase Console → Authentication → Sign-in method. The uid persists in
     * Firebase Auth state across app launches; we only call signIn when there's
     * no current user. After sign-in, [authUid] is set and subsequent Firestore
     * writes carry the auth context (used by the v2 security rules).
     */
    private fun signInAnonymouslyIfNeeded() {
        val auth = com.google.firebase.auth.FirebaseAuth.getInstance()
        val existing = auth.currentUser
        if (existing != null) {
            authUid = existing.uid
            if (BuildConfig.DEBUG) Log.d(TAG, "Firebase Auth: existing uid=$authUid")
            onAuthReady()
            return
        }
        val attempt = authAttempt.begin() ?: return
        updateIdentityStatus(R.string.identity_connecting)
        auth.signInAnonymously()
            .addOnSuccessListener { result ->
                if (!authAttempt.finish(attempt) || isDestroyed || isFinishing) return@addOnSuccessListener
                authUid = result.user?.uid
                if (authUid != null) onAuthReady()
                else updateIdentityStatus(R.string.identity_connection_failed, retry = true)
            }
            .addOnFailureListener { e ->
                if (!authAttempt.finish(attempt) || isDestroyed || isFinishing) return@addOnFailureListener
                Log.w(TAG, "Firebase Auth sign-in failed: ${e.javaClass.simpleName}")
                updateIdentityStatus(R.string.identity_connection_failed, retry = true)
            }
    }

    private fun retryIdentityConnection() {
        if (db == null || isFinishing || isDestroyed) return
        if (authUid == null) signInAnonymouslyIfNeeded() else onAuthReady()
    }

    private fun updateIdentityStatus(message: Int, retry: Boolean = false) {
        identityStatusMessage = message
        identityRetryAvailable = retry
        renderIdentityStatus()
    }

    private fun renderIdentityStatus() {
        val ready = identityNetworkLifecycle.isActive
        binding.identityStatusRow.visibility = if (ready) View.GONE else View.VISIBLE
        binding.identityStatus.setText(identityStatusMessage)
        binding.btnRetryIdentity.visibility = if (identityRetryAvailable) View.VISIBLE else View.GONE
        renderComposer()
    }

    /**
     * Installs a default uncaught-exception handler that appends the crash
     * stack trace to the beta log file before delegating to the system handler
     * (which kills the process). Idempotent across calls — chains to whatever
     * was installed before.
     */
    private fun installCrashLogger() {
        val prior = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val file = com.example.p2pcodec2.BetaLogger.currentLogFile(this)
                file.parentFile?.mkdirs()
                java.io.FileOutputStream(file, true).use { out ->
                    val ts = System.currentTimeMillis()
                    out.write("\n=== UNCAUGHT EXCEPTION $ts thread=${t.name} ===\n".toByteArray())
                    val sw = java.io.StringWriter()
                    e.printStackTrace(java.io.PrintWriter(sw))
                    out.write(sw.toString().toByteArray())
                    out.write("\n".toByteArray())
                }
            }
            prior?.uncaughtException(t, e)
        }
    }

    private fun shareBetaLog() {
        ioScope.launch {
            val file = com.example.p2pcodec2.BetaLogger.snapshot(this@MainActivity)
            withContext(Dispatchers.Main) {
                if (!file.exists() || file.length() == 0L) {
                    Toast.makeText(this@MainActivity, "No beta logs yet", Toast.LENGTH_SHORT).show()
                    return@withContext
                }
                val uri = FileProvider.getUriForFile(
                    this@MainActivity,
                    "${packageName}.fileprovider",
                    file
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "X-link beta log ${BuildConfig.VERSION_NAME}")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Share beta log"))
            }
        }
    }

    /** Called once auth is established. Triggers bindLocalId if we have an identity. */
    private fun onAuthReady() {
        if (authUid == null || localId.isBlank() || myEcKeyPair == null) return
        if (identityMigrationJob?.isActive == true || identityMigrationReady) return
        updateIdentityStatus(R.string.identity_connecting)
        val runtime = identityMigrationRuntime ?: createIdentityMigrationRuntime().also {
            identityMigrationRuntime = it
        }
        identityMigrationJob = ioScope.launch {
            while (isActive && !identityMigrationReady) {
                val uid = authUid ?: return@launch
                val legacy = myEcKeyPair ?: return@launch
                val accountMaster = prefs.getString(KEY_V2_CRYPTO_SECRET, null)
                    ?.let { encoded -> runCatching { b64decode(encoded) }.getOrNull() }
                    ?.takeIf { it.size == 32 }
                val result = runtime.run(accountMaster, localId, uid, legacy)
                if (result.isNetworkReady) {
                    withContext(Dispatchers.Main) {
                        // Publish one coherent identity snapshot, then issue its lease.
                        identityPublicKeyPair = result.publicKeyPair
                        identityDecryptionKeyPairs = result.decryptionKeyPairs
                        identityMigrationReady = true
                        localIdBound = true
                        activateIdentityNetwork()
                        binding.status.setText(R.string.identity_verified)
                    }
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    deactivateIdentityNetwork()
                    binding.status.text = if (result.migration.outcome == IdentityMigrationOutcome.LOCKED) {
                        "Identity verification locked. Restore account access, then retry."
                    } else {
                        "Identity verification unavailable. Retrying..."
                    }
                    val locked = result.migration.outcome == IdentityMigrationOutcome.LOCKED
                    updateIdentityStatus(
                        if (locked) R.string.identity_verification_locked
                        else R.string.identity_verification_unavailable_retrying,
                        retry = locked
                    )
                }
                if (result.migration.outcome == IdentityMigrationOutcome.LOCKED) return@launch
                delay(IDENTITY_MIGRATION_RETRY_MS)
            }
        }
    }

    @Volatile private var localIdBound = false

    private fun startCore() {
        if (coreStarted) return
        coreStarted = true
        // Beta-only diagnostics: capture this app's logcat output to a rotating
        // file under filesDir/beta_logs/log.txt + install a crash hook that
        // appends the stack trace to the same file before the process dies.
        if (BuildConfig.VERSION_NAME.contains("beta", ignoreCase = true)) {
            com.example.p2pcodec2.BetaLogger.start(this, ioScope)
            installCrashLogger()
        }
        // Bind localId to current Firebase Auth uid (idempotent for same uid,
        // also re-binds to a new uid when the user logs in on a fresh install).
        onAuthReady()
        initAudio()
        initPeerFactory()
        resetPeerConnection(createLocalChannels = false)
        bindUI()
        if (activityStarted) checkAndShowLockScreen()
        requestNotificationPermissionIfNeeded()
        if (identityMigrationReady) activateIdentityNetwork()
        BackupWorker.schedule(this)
        drainNotificationNavigation()
        startUpdateOperation(UpdateCheckKind.AUTO, fromUser = false, delayMs = 8_000L)
    }

    private fun activateIdentityNetwork() {
        if (!coreStarted || !identityMigrationReady || identityPublicKeyPair == null) return
        if (identityNetworkLifecycle.update(true) != IdentityNetworkTransition.ATTACH) return
        publishPublicMessageKey()
        syncFcmRegistrationToken()
        listenIncomingCalls()
        listenIncomingPhotoTransfers()
        startMessagePolling()
        resumeAllGroupListeners()
        renderIdentityStatus()
        drainNotificationNavigation()
    }

    private fun deactivateIdentityNetwork() {
        // Invalidate secrets and identity lease first. Queued TURN/network callbacks become stale.
        turnCredentialProvider.invalidate()
        val transition = identityNetworkLifecycle.reset()
        callIceRenewal?.close()
        callIceRenewal = null
        closePhotoIceRenewal()
        identityMigrationReady = false
        identityPublicKeyPair = null
        identityDecryptionKeyPairs = emptyList()
        localIdBound = false
        pendingPhotoSelection = null
        pendingPickedPhoto = null
        syncedFcmToken = null
        publishedMessageKey = false
        composerState.reset()
        composerFeedback = null
        renderComposer()
        synchronized(cloudMessageSyncLock) {
            cloudMessageSyncJob?.cancel()
            cloudMessageSyncJob = null
            cloudInboxProgress = null
        }
        if (transition != IdentityNetworkTransition.DETACH) return
        incomingListener?.remove()
        incomingListener = null
        incomingTransferListener?.remove()
        incomingTransferListener = null
        messageInboxListener?.remove()
        messageInboxListener = null
        messagePollJob?.cancel()
        messagePollJob = null
        groupListeners.values.forEach { it.remove() }
        groupListeners.clear()
        cancelCallTimeout()
        stopIncomingRing()
        stopAudio()
        disposeLocalWebRtcAudio()
        removeListeners()
        pendingIncomingCall = null
        pendingCallSetupOwnerId = null
        pendingMicAction = null
        pendingMicRequest = null
        offerProcessed = false
        dismissedIncomingSessions.clear()
        voiceChannel?.close()
        messageChannel?.close()
        voiceChannel = null
        messageChannel = null
        disposeCallPeer()
        clearCallState()
        cleanupPhotoTransfer()
    }

    private fun captureIdentityLease(): IdentityNetworkLease? = identityNetworkLifecycle.capture()

    private fun identityLeaseIsValid(lease: IdentityNetworkLease?): Boolean =
        identityNetworkLifecycle.isValid(lease)

    private fun callOwnerId(callId: String? = currentCallId, sessionId: String? = currentSessionId): String? =
        if (callId == null || sessionId == null) null else "$callId/$sessionId"

    private fun ownerIsValid(owner: IdentityOperationOwner, currentId: String?): Boolean =
        owner.isValid(identityNetworkLifecycle, currentId)

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission()) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQ_POST_NOTIFICATIONS
            )
        }
    }

    private fun requestRecordAudioPermission() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.RECORD_AUDIO),
            REQ_RECORD_AUDIO
        )
    }

    private fun requestCallPermissions(mode: VideoCallMediaMode) {
        val missing = buildList {
            if (!hasRecordAudioPermission()) add(Manifest.permission.RECORD_AUDIO)
            if (mode.includesVideo && !hasCameraPermission()) add(Manifest.permission.CAMERA)
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQ_CALL_MEDIA)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_CALL_MEDIA -> {
                val action = pendingMicAction
                val request = pendingMicRequest
                pendingMicAction = null
                pendingMicRequest = null
                val granted = hasRecordAudioPermission() &&
                    (request?.mediaMode != VideoCallMediaMode.VIDEO || hasCameraPermission())
                if (!granted) {
                    binding.status.text = if (request?.mediaMode == VideoCallMediaMode.VIDEO) {
                        getString(R.string.call_camera_permission_required)
                    } else "Microphone permission is required for calls"
                    return
                }
                when (action) {
                    PendingMicAction.OUTGOING_CALL -> {
                        val target = selectedContactId()
                        if (request == null || !request.matches(identityNetworkLifecycle, action, target, null, null)) {
                            binding.status.text = "Call request expired"
                        } else call(request.mediaMode)
                    }
                    PendingMicAction.ACCEPT_INCOMING -> {
                        val incoming = pendingIncomingCall
                        if (request == null || incoming == null || !request.matches(
                                identityNetworkLifecycle, action, null, incoming.callId, incoming.sessionId
                            )) binding.status.text = "Incoming call expired" else acceptPendingIncoming(request.mediaMode)
                    }
                    null -> {}
                }
            }
            REQ_RECORD_AUDIO -> {
                val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
                val action = pendingMicAction
                pendingMicAction = null
                val request = pendingMicRequest
                pendingMicRequest = null
                if (!granted) {
                    binding.status.text = "Microphone permission is required for calls"
                    return
                }
                when (action) {
                    PendingMicAction.OUTGOING_CALL -> {
                        val target = selectedContactId()
                        if (request == null || !request.matches(
                                identityNetworkLifecycle, action, target, null, null
                            )) {
                            binding.status.text = "Call request expired"
                        } else call(request?.mediaMode ?: VideoCallMediaMode.AUDIO)
                    }
                    PendingMicAction.ACCEPT_INCOMING -> {
                        val incoming = pendingIncomingCall
                        if (request == null || incoming == null || !request.matches(
                                identityNetworkLifecycle, action, null, incoming.callId, incoming.sessionId
                            )) {
                            binding.status.text = "Incoming call expired"
                        } else acceptPendingIncoming(request.mediaMode)
                    }
                    null -> {}
                }
            }
            REQ_POST_NOTIFICATIONS -> {
                // Result is silently OK — we just continue running. If denied,
                // notification-based features (incoming-call alerts, message badges)
                // are degraded but the app still works.
                val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    Log.i(TAG, "POST_NOTIFICATIONS denied — notifications disabled")
                }
            }
        }
    }

    private fun initAudio() {
        // Only cache the AudioManager reference — do NOT change mode or speakerphone here.
        // Audio mode is set in configureAudioForCall() when a call actually begins,
        // and restored in restoreAudioAfterCall() when it ends.
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
    }

    private fun configureAudioForCall() {
        val am = audioManager ?: getSystemService(AUDIO_SERVICE) as AudioManager
        audioManager = am
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        applyAudioRoute()
    }

    private fun applyAudioRoute() {
        val am = audioManager ?: return
        am.isSpeakerphoneOn = speakerEnabled
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (speakerEnabled) {
                val speaker = am.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speaker != null) am.setCommunicationDevice(speaker)
            } else {
                am.clearCommunicationDevice()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val preferredType = if (speakerEnabled) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            } else {
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            }
            findOutputDevice(preferredType)?.let { codec2AudioSession?.track?.preferredDevice = it }
        }
        Log.d(
            LOG_TAG,
            "route speaker=$speakerEnabled mode=${am.mode} speakerphone=${am.isSpeakerphoneOn} trackDevice=${codec2AudioSession?.track?.preferredDevice?.type}"
        )
        updateActiveCallButtons()
    }

    private fun findOutputDevice(type: Int): AudioDeviceInfo? {
        val am = audioManager ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == type }
    }

    private fun restoreAudioAfterCall() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.clearCommunicationDevice()
        }
        am.isSpeakerphoneOn = false
        am.mode = AudioManager.MODE_NORMAL
    }

    private fun initPeerFactory() {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(this).createInitializationOptions()
        )
        eglBase = EglBase.create()
        val encoderFactory = DefaultVideoEncoderFactory(eglBase!!.eglBaseContext, true, true)
        val decoderFactory = DefaultVideoDecoderFactory(eglBase!!.eglBaseContext)
        peerFactory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
        videoRendererController = runCatching {
            VideoRendererController(
                eglBase!!.eglBaseContext,
                binding.localVideoRenderer,
                binding.remoteVideoRenderer
            )
        }.onFailure { Log.w(TAG, "video renderer init failed", it) }.getOrNull()
    }

    private fun stunIceServers(): List<PeerConnection.IceServer> = listOf(
        PeerConnection.IceServer.builder("stun:stun.relay.metered.ca:80").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun2.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun3.l.google.com:19302").createIceServer()
    )

    private fun iceServers(result: TurnCredentialResult?): List<PeerConnection.IceServer> {
        val bundle = (result as? TurnCredentialResult.RelayAvailable)?.bundle
        val relay = bundle?.urls
            ?.map { url ->
                PeerConnection.IceServer.builder(url)
                    .setUsername(bundle.username)
                    .setPassword(bundle.credential)
                    .createIceServer()
            }
            .orEmpty()
        return relay + stunIceServers()
    }

    private fun peerIceConfig(
        result: TurnCredentialResult?,
        candidatePoolSize: Int = 0
    ) = PeerConnection.RTCConfiguration(iceServers(result)).apply {
        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        iceCandidatePoolSize = candidatePoolSize
    }

    private fun showRelayOutcomeIfUnavailable(result: TurnCredentialResult) {
        val unavailable = result as? TurnCredentialResult.RelayUnavailable ?: return
        Log.w(TAG, "TURN relay unavailable: ${unavailable.reason}; using STUN-only")
        Toast.makeText(this, "Relay unavailable — trying direct connection", Toast.LENGTH_SHORT).show()
    }

    private fun initPeerConnection(
        createLocalChannels: Boolean,
        lease: IdentityNetworkLease? = captureIdentityLease(),
        callOwner: IdentityOperationOwner? = null,
        turnResult: TurnCredentialResult? = null
    ): Boolean {
        val firestore = db
        val rtcConfig = peerIceConfig(turnResult, candidatePoolSize = 4)
        val peerGeneration = videoPeerGeneration
        var attachedPeer: PeerConnection? = null

        val pc = peerFactory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onDataChannel(dc: DataChannel) {
                if (!identityLeaseIsValid(lease) ||
                    (callOwner != null && !ownerIsValid(callOwner, callOwnerId()))) {
                    dc.close()
                    return
                }
                when (dc.label()) {
                    "voice" -> {
                        voiceChannel = dc
                        setupVoiceReceiver(dc, callOwner)
                    }
                    "messages" -> {
                        messageChannel = dc
                        setupMessageReceiver(dc, lease, callOwner)
                    }
                }
            }
            override fun onIceCandidate(cand: IceCandidate) {
                if (!identityLeaseIsValid(lease)) return
                if (callOwner != null && !ownerIsValid(callOwner, callOwnerId())) return
                if (callIceRenewal?.usesCompleteSdp == true) return
                val sessionId = currentSessionId ?: return
                val callId = currentCallId ?: return
                firestore?.collection("calls")?.document(callId)
                    ?.collection("candidates")
                    ?.add(
                        SignalingDocuments.callCandidate(
                            sessionId = sessionId,
                            sender = localId,
                            sdpMid = cand.sdpMid,
                            sdpMLineIndex = cand.sdpMLineIndex,
                            candidate = cand.sdp
                        )
                    )
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(p0: PeerConnection.IceConnectionState?) {
                if (!identityLeaseIsValid(lease)) return
                if (callOwner == null || !ownerIsValid(callOwner, callOwnerId())) return
                updateDebugStatus("ice=$p0")
            }
            override fun onConnectionChange(p0: PeerConnection.PeerConnectionState?) {
                if (!identityLeaseIsValid(lease)) return
                if (callOwner != null && !ownerIsValid(callOwner, callOwnerId())) return
                if (p0 == PeerConnection.PeerConnectionState.CONNECTED) {
                    runOnUiThread {
                        val connectedPeer = attachedPeer ?: return@runOnUiThread
                        if (callOwner == null || peerConnection !== connectedPeer ||
                            !ownerIsValid(callOwner, callOwnerId())
                        ) return@runOnUiThread
                        cancelCallTimeout()
                        if (currentVoiceMode.webRtcAudio) startAudio() else showActiveCallScreen()
                        val callId = currentCallId
                        if (callIceRenewal == null && callId != null && firestore != null && turnResult != null) {
                            callIceRenewal = PeerIceRenewal(
                                ioScope, connectedPeer, firestore.collection("calls").document(callId),
                                "answered", createLocalChannels, turnCredentialProvider,
                                callOwner.lease.generation, turnResult,
                                isCurrent = { peerConnection === connectedPeer && ownerIsValid(callOwner, callOwnerId()) },
                                configuration = { result -> peerIceConfig(result, candidatePoolSize = 4) }
                            )
                        }
                    }
                }
                updateDebugStatus("pc=$p0")
            }
            override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onAddStream(p0: MediaStream?) {}
            override fun onRemoveStream(p0: MediaStream?) {}
            override fun onAddTrack(p0: RtpReceiver?, p1: Array<out MediaStream>?) {
                if (!identityLeaseIsValid(lease)) return
                if (callOwner != null && !ownerIsValid(callOwner, callOwnerId())) return
                if (peerGeneration != videoPeerGeneration) return
                val track = p0?.track()
                (track as? org.webrtc.AudioTrack)?.setEnabled(true)
                if (track is VideoTrack && currentCallMediaMode.includesVideo) {
                    runOnUiThread {
                        if (callOwner == null || !ownerIsValid(callOwner, callOwnerId())) return@runOnUiThread
                        remoteVideoTrack?.removeSink(binding.remoteVideoRenderer)
                        remoteVideoTrack = track
                        videoRendererController?.showRemote(track)
                        binding.remoteVideoRenderer.visibility = View.VISIBLE
                    }
                }
            }
            override fun onRenegotiationNeeded() {}
        }) ?: run {
            Log.e(TAG, "initPeerConnection: createPeerConnection returned null")
            runOnUiThread { Toast.makeText(this, "WebRTC init failed", Toast.LENGTH_SHORT).show() }
            return false
        }
        attachedPeer = pc
        peerConnection = pc
        callPeerDisposed = false

        if (callOwner != null && currentVoiceMode.webRtcAudio) {
            try {
                attachLocalWebRtcAudio()
            } catch (error: Exception) {
                Log.w(TAG, "Could not attach call audio", error)
                disposeCallPeer()
                runOnUiThread { Toast.makeText(this, R.string.call_audio_unavailable, Toast.LENGTH_SHORT).show() }
                return false
            }
        }

        if (callOwner != null && currentCallMediaMode.includesVideo) {
            try {
                val eglContext = checkNotNull(eglBase?.eglBaseContext) { "WebRTC EGL is unavailable" }
                val capture = VideoCaptureSession.open(
                    this,
                    peerFactory,
                    eglContext,
                    onChanged = { updateVideoControls() },
                    onError = { onVideoCaptureError() }
                )
                videoCaptureSession = capture
                checkNotNull(peerConnection.addTrack(capture.track, listOf("stream-$localId"))) {
                    "Could not attach WebRTC video"
                }
                videoRendererController?.showLocal(capture.track, capture.isFrontFacing)
                capture.setEnabled(true)
            } catch (error: Exception) {
                Log.w(TAG, "Could not attach call video", error)
                closeVideoResources()
                currentCallMediaMode = VideoCallMediaMode.AUDIO
                runOnUiThread { Toast.makeText(this, R.string.call_camera_unavailable, Toast.LENGTH_SHORT).show() }
            }
        }

        if (createLocalChannels) {
            if (!currentVoiceMode.webRtcAudio) {
                val voiceInit = DataChannel.Init().apply {
                    ordered = true
                    maxRetransmits = 2
                }
                val vc = peerConnection.createDataChannel("voice", voiceInit)
                if (vc == null) {
                    Log.e(TAG, "createDataChannel(voice) returned null — aborting setup")
                    runOnUiThread { Toast.makeText(this, "Voice channel init failed", Toast.LENGTH_SHORT).show() }
                    disposeCallPeer()
                    return false
                }
                voiceChannel = vc
                setupVoiceReceiver(vc, callOwner)
            }

            val messageInit = DataChannel.Init().apply {
                ordered = true
            }
            val mc = peerConnection.createDataChannel("messages", messageInit)
            if (mc == null) {
                Log.e(TAG, "createDataChannel(messages) returned null — aborting setup")
                runOnUiThread { Toast.makeText(this, "Message channel init failed", Toast.LENGTH_SHORT).show() }
                disposeCallPeer()
                return false
            }
            messageChannel = mc
            setupMessageReceiver(mc, lease, callOwner)
        }
        return true
    }

    private fun onVideoCaptureError() {
        runOnUiThread {
            if (currentCallMediaMode.includesVideo) {
                videoCaptureSession?.setEnabled(false)
                binding.localVideoRenderer.visibility = View.GONE
                updateDebugStatus("camera unavailable; audio continues")
                Toast.makeText(this, R.string.call_camera_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun closeVideoResources() {
        if (::binding.isInitialized) {
            remoteVideoTrack?.let { runCatching { it.removeSink(binding.remoteVideoRenderer) } }
        }
        remoteVideoTrack = null
        videoCaptureSession?.close()
        videoCaptureSession = null
        videoRendererController?.showLocal(null, false)
        videoRendererController?.showRemote(null)
        if (::binding.isInitialized) {
            binding.localVideoRenderer.visibility = View.GONE
            binding.remoteVideoRenderer.visibility = View.GONE
        }
    }

    private fun updateVideoControls() {
        if (!::binding.isInitialized) return
        val active = currentCallMediaMode.includesVideo && videoCaptureSession != null
        binding.localVideoRenderer.visibility = if (active && videoCaptureSession?.isEnabled == true) View.VISIBLE else View.GONE
        binding.btnToggleCamera.visibility = if (active) View.VISIBLE else View.GONE
        binding.btnSwitchCamera.visibility = if (active) View.VISIBLE else View.GONE
        binding.btnToggleCamera.text = if (videoCaptureSession?.isEnabled == true) {
            getString(R.string.call_camera)
        } else {
            getString(R.string.call_camera_off)
        }
        binding.btnSwitchCamera.isEnabled = videoCaptureSession?.canSwitch == true
    }

    private fun createPhotoPeerConnection(
        label: String,
        observer: PeerConnection.Observer,
        turnResult: TurnCredentialResult
    ): PeerConnection? {
        val primaryConfig = peerIceConfig(turnResult)
        val primary = runCatching {
            peerFactory.createPeerConnection(primaryConfig, observer)
        }.getOrElse { e ->
            Log.w(TAG, "$label: primary photo PeerConnection threw: ${e.message}")
            null
        }
        if (primary != null) return primary

        Log.w(TAG, "$label: primary photo PeerConnection returned null, retrying with STUN-only config")
        val fallbackConfig = peerIceConfig(null)
        return runCatching {
            peerFactory.createPeerConnection(fallbackConfig, observer)
        }.getOrElse { e ->
            Log.w(TAG, "$label: fallback photo PeerConnection threw: ${e.message}")
            null
        }
    }

    private fun showMyQrCode() {
        if (localId.isBlank()) return
        val bitmap = runCatching { generateQrBitmap(localId) }.getOrElse {
            Toast.makeText(this, "QR generation failed", Toast.LENGTH_SHORT).show()
            return
        }
        val dp = resources.displayMetrics.density
        val sizePx = (260 * dp).toInt()
        val iv = ImageView(this).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val tv = android.widget.TextView(this).apply {
            text = localId
            gravity = Gravity.CENTER
            textSize = 20f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, (12 * dp).toInt(), 0, 0)
        }
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding((24 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt(), (8 * dp).toInt())
            addView(iv, android.widget.LinearLayout.LayoutParams(sizePx, sizePx))
            addView(tv)
        }
        AlertDialog.Builder(this)
            .setView(container)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun generateQrBitmap(content: String, sizePx: Int = 600): Bitmap {
        val hints = mapOf(EncodeHintType.MARGIN to 2)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
        }
        return bmp
    }

    private fun bindUI() {
        binding.btnRetryIdentity.setOnClickListener { retryIdentityConnection() }
        binding.messageInput.doAfterTextChanged { renderComposer() }
        binding.btnBack.setOnClickListener { showContactList() }
        binding.btnBackFromAddContact.setOnClickListener { showContactList() }

        // Drawer
        binding.btnMenu.setOnClickListener { binding.drawerLayout.openDrawer(GravityCompat.START) }
        binding.btnDrawerClose.setOnClickListener { binding.drawerLayout.closeDrawer(GravityCompat.START) }
        binding.btnCopyMyId.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            copyLocalId()
        }
        binding.btnDrawerShowQr.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            showMyQrCode()
        }
        binding.btnDrawerScanQr.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            qrScanLauncher.launch(
                ScanOptions().apply {
                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    setBeepEnabled(false)
                    setOrientationLocked(false)
                }
            )
        }
        binding.btnNewGroup.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            showNewGroupDialog()
        }
        binding.btnOpenOnboarding.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            if (binding.incomingCallScreen.visibility == View.VISIBLE ||
                binding.outgoingCallScreen.visibility == View.VISIBLE ||
                binding.activeCallScreen.visibility == View.VISIBLE
            ) return@setOnClickListener
            showOnboarding()
        }
        // Live chat-list filter.
        binding.chatListSearchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                chatListQuery = s?.toString().orEmpty()
                renderContacts()
            }
        })
        // Chat title row:
        // - group: open group info / management.
        // - 1:1: toggle peer ID visibility (so user can tap the name to read
        //   the underlying localId for QR sharing / verification).
        binding.chatTitle.setOnClickListener {
            if (isGroup(remoteId)) {
                showGroupInfo(remoteId)
            } else if (remoteId.isNotBlank()) {
                togglePeerIdVisibility()
            }
        }

        binding.btnCall.setOnClickListener {
            call(VideoCallMediaMode.AUDIO)
        }
        binding.btnVideoCall.setOnClickListener { call(VideoCallMediaMode.VIDEO) }
        binding.btnAccept.setOnClickListener {
            accept()
        }
        binding.btnAcceptIncoming.setOnClickListener {
            acceptPendingIncoming()
        }
        binding.btnAcceptIncomingVideo.setOnClickListener {
            acceptPendingIncoming(VideoCallMediaMode.VIDEO)
        }
        binding.btnDeclineIncoming.setOnClickListener {
            declinePendingIncoming()
        }
        binding.btnCancelOutgoingCall.setOnClickListener { disconnectCall() }
        binding.btnDisconnect.setOnClickListener { disconnectCall() }
        binding.btnEndActiveCall.setOnClickListener { disconnectCall() }
        binding.btnToggleCamera.setOnClickListener {
            videoCaptureSession?.let { session ->
                session.setEnabled(!session.isEnabled)
                updateVideoControls()
            }
        }
        binding.btnSwitchCamera.setOnClickListener {
            videoCaptureSession?.switchCamera()
        }
        binding.btnMuteMic.setOnClickListener {
            micMuted = !micMuted
            localWebRtcAudioTrack?.setEnabled(!micMuted)
            Log.d(LOG_TAG, "mic toggled muted=$micMuted recording=$recording sent=${voiceSession.sent} recv=${voiceSession.received} played=${voiceSession.played}")
            updateDebugStatus(if (micMuted) "mic muted" else "mic on")
            updateActiveCallButtons()
        }
        binding.btnToggleSpeaker.setOnClickListener {
            speakerEnabled = !speakerEnabled
            Log.d(LOG_TAG, "speaker toggled speaker=$speakerEnabled recording=$recording")
            applyAudioRoute()
            updateDebugStatus(if (speakerEnabled) "speaker on" else "phone audio")
        }
        binding.btnSend.setOnClickListener { sendMessage() }
        binding.btnCancelReply.setOnClickListener { cancelReply() }
        binding.btnAttachPhoto.setOnClickListener {
            if (!identityReadyForSend()) return@setOnClickListener
            val targetId = composerChatId ?: return@setOnClickListener
            if (isGroup(targetId)) {
                Toast.makeText(this, R.string.photo_direct_chat_only, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (pendingPhotoSelection != null || pendingPickedPhoto != null || preparingPhoto ||
                outgoingPhotoTransferId != null) {
                Toast.makeText(this, R.string.photo_in_progress, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val lease = captureIdentityLease() ?: return@setOnClickListener
            pendingPhotoSelection = PhotoSelection(targetId, lease)
            try {
                photoPickerLauncher.launch("image/*")
            } catch (error: android.content.ActivityNotFoundException) {
                pendingPhotoSelection = null
                Toast.makeText(this, R.string.photo_prepare_failed, Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnBannerAddContact.setOnClickListener { showAddContactFromBannerDialog(remoteId) }
        binding.btnAddContact.setOnClickListener { saveCurrentContact(openAfterSave = true) }
        binding.btnExportBackup.setOnClickListener { exportBackupWithCurrentAccountKey() }
        binding.btnImportBackup.setOnClickListener {
            restoreFileLauncher.launch(arrayOf("application/octet-stream", "*/*"))
        }

        // Search in chat
        binding.btnSearch.setOnClickListener {
            if (binding.chatSearchBar.visibility == View.VISIBLE) {
                binding.chatSearchBar.visibility = View.GONE
                chatSearchQuery = ""
                binding.chatSearchInput.text?.clear()
                refreshChatDisplay(remoteId)
            } else {
                binding.chatSearchBar.visibility = View.VISIBLE
                binding.chatSearchInput.requestFocus()
            }
        }
        binding.btnClearSearch.setOnClickListener {
            binding.chatSearchInput.text?.clear()
            chatSearchQuery = ""
            refreshChatDisplay(remoteId)
        }
        binding.chatSearchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                chatSearchQuery = s?.toString() ?: ""
                refreshChatDisplay(remoteId)
            }
        })

        // App lock button
        binding.btnAppLock.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            showAppLockSettings()
        }
        updateAppLockButton()

        binding.btnCheckUpdates.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            checkForUpdates(fromUser = true)
        }
        binding.btnCheckBeta.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            checkForBeta()
        }
        binding.btnShareBetaLog.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            shareBetaLog()
        }
        binding.btnLogout.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            AlertDialog.Builder(this)
                .setTitle("Log out?")
                .setMessage("All local data (chats, contacts, account key) will be erased from this device. Export a backup first if you want to restore later.")
                .setPositiveButton("Log out") { _, _ -> doLogout() }
                .setNegativeButton("Cancel", null)
                .show()
        }
        renderContacts()
        showContactList()
        showCallControls(false)
        updateActiveCallButtons()
        updateModeStatus()
        updateFirebaseControls()
        renderIdentityStatus()
    }

    /** Show/hide the inline "+ Add" pill in the chat top bar for unsaved contacts. */
    private fun updateAddContactBanner(id: String) {
        // Show only when the user has NOT explicitly added this contact.
        // rememberContact() adds IDs to savedContactIds without setting contactNameKey —
        // we distinguish by checking whether contactNameKey was explicitly written.
        val explicitlySaved = prefs.contains(contactNameKey(id))
        binding.btnBannerAddContact.visibility = if (explicitlySaved) View.GONE else View.VISIBLE
    }

    private fun showAddContactFromBannerDialog(id: String) {
        if (!InteractionValidation.isContactId(id) || id == localId) {
            Toast.makeText(this, R.string.invalid_contact_id, Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply {
            hint = "Name (optional)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setPadding(
                (24 * resources.displayMetrics.density).toInt(), 0,
                (24 * resources.displayMetrics.density).toInt(), 0
            )
        }
        AlertDialog.Builder(this)
            .setTitle("Add contact")
            .setMessage("ID: $id")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                prefs.edit()
                    .putString(contactNameKey(id), name)
                    .putStringSet(KEY_CONTACT_IDS, savedContactIds() + id)
                    .apply()
                if (name.isNotBlank()) binding.chatTitle.text = name
                updateAddContactBanner(id)
                renderContacts()
                Toast.makeText(this, "Contact saved", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun copyLocalId() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Your ID", localId))
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, R.string.id_copied, Toast.LENGTH_SHORT).show()
    }

    /**
     * NEW USER FLOW: photo picked from device, password typed.
     * Both required. Cached in memory until [btnLoginWithPassword] is tapped.
     * For an existing v1 user, [chosenPhotoBytes] stays null because we already
     * have v1 secret in prefs — migration only needs the password.
     */
    @Volatile private var chosenPhotoBytes: ByteArray? = null
    /** True iff prefs hold v1 secret but no v2 — user must migrate by adding a password. */
    private var migratingV1: Boolean = false

    private var loginInProgress = false
    private var photoReading = false

    private fun authenticateWithPhoto(uri: Uri) {
        if (loginInProgress || photoReading) return
        photoReading = true
        chosenPhotoBytes?.fill(0)
        chosenPhotoBytes = null
        binding.authPhotoChosen.visibility = View.GONE
        binding.photoAuthStatus.text = "Reading photo"
        updateLoginButtonEnabled()
        ioScope.launch(Dispatchers.Main) {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?.takeIf { it.isNotEmpty() } ?: error("empty photo")
                }
                chosenPhotoBytes = bytes
                binding.photoAuthStatus.text = "Now enter your password"
                binding.authPhotoChosen.text = "✓ Photo loaded (${bytes.size / 1024} KB)"
                binding.authPhotoChosen.visibility = View.VISIBLE
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                binding.photoAuthStatus.text = "Photo read failed"
            } finally {
                photoReading = false
                updateLoginButtonEnabled()
            }
        }
    }

    private fun updateLoginButtonEnabled() {
        val passwordOk = !binding.authPasswordInput.text.isNullOrEmpty()
        val photoOk = chosenPhotoBytes != null || migratingV1
        val idle = !loginInProgress && !photoReading
        binding.btnChooseAuthPhoto.isEnabled = idle
        binding.btnLoginWithPassword.isEnabled = idle && passwordOk && photoOk
    }

    private fun deriveLegacyLocalId(cryptoSecret: ByteArray): String {
        return sha256("localid-v2:".toByteArray(Charsets.UTF_8) + cryptoSecret)
            .take(4).joinToString("") { "%02X".format(it) }
    }

    /**
     * Photo+password authentication is an explicit account re-entry. Any
     * previous migration lock belongs to the prior derived identity (or to a
     * failed attempt) and must not poison the account being opened now.
     * Message/account data is kept; only the four encrypted migration markers
     * are discarded so migration/enrollment can be evaluated again.
     */
    private fun resetIdentityMigrationMetadataAfterAccountAuth() {
        val editor = prefs.edit()
        SecureIdentityMigrationStore.metadataKeys.forEach(editor::remove)
        check(editor.commit()) { "identity migration reset was not persisted" }
        identityMigrationJob?.cancel()
        identityMigrationJob = null
        identityMigrationRuntime = null
        identityMigrationReady = false
        identityPublicKeyPair = null
        identityDecryptionKeyPairs = emptyList()
        localIdBound = false
        deactivateIdentityNetwork()
    }

    /** Derive and store the account secret without sending photo or password to the server. */
    private fun loginWithPhotoAndPassword() {
        val password = binding.authPasswordInput.text?.toString().orEmpty()
        val photo = chosenPhotoBytes
        val migrate = migratingV1
        if (loginInProgress || photoReading || password.isEmpty() || (!migrate && photo == null)) return
        loginInProgress = true
        updateLoginButtonEnabled()
        binding.photoAuthStatus.text = "Deriving keys (this takes a moment)…"

        ioScope.launch(Dispatchers.Main) {
            val (id, cryptoSecret) = try {
                withContext(Dispatchers.IO) {
                    val salt = if (migrate) {
                        b64decode(requireNotNull(prefs.getString(KEY_PHOTO_ACCOUNT_SECRET, null)))
                    } else {
                        requireNotNull(photo)
                    }
                    val master = identityKeyDeriver.pbkdf2(password.toByteArray(Charsets.UTF_8), salt, V2_PBKDF2_ITERS, 32)
                    val accountId = if (migrate) {
                        requireNotNull(prefs.getString(KEY_LOCAL_ID, null))
                    } else {
                        val candidateCrypto = sha256("crypto-v2:".toByteArray(Charsets.UTF_8) + master)
                        deriveLegacyLocalId(candidateCrypto)
                    }
                    val crypto = sha256("crypto-v2:".toByteArray(Charsets.UTF_8) + master)
                    accountId to crypto
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Local login failed: ${error.javaClass.simpleName}")
                loginInProgress = false
                updateLoginButtonEnabled()
                binding.photoAuthStatus.setText(R.string.login_derivation_failed)
                return@launch
            }
            prefs.edit()
                .putString(KEY_LOCAL_ID, id)
                .putString(KEY_V2_CRYPTO_SECRET, b64(cryptoSecret))
                .putInt(KEY_AUTH_VERSION, 2)
                .apply()
            resetIdentityMigrationMetadataAfterAccountAuth()
            chosenPhotoBytes?.fill(0)
            chosenPhotoBytes = null
            migratingV1 = false
            binding.authPasswordInput.text?.clear()
            continueWithLocalIdentity(id)
        }
    }

    private fun photoAuthMaterial(uri: Uri): PhotoAuthMaterial {
        val photoBytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("empty photo")
        val photoHash = sha256(photoBytes)
        val secret = sha256("$PHOTO_ACCOUNT_KEY_SALT:${hex(photoHash)}".toByteArray(Charsets.UTF_8))
        return PhotoAuthMaterial(secret)
    }

    /**
     * Visual fingerprint of a peer's public key. Renders SHA-256 of the X.509 DER
     * pubkey as 8 emoji from a fixed alphabet — users can compare them out-of-band
     * (call/photo) to detect MITM key substitution. Equivalent to Signal "safety
     * numbers" but compact enough to fit in a chat title row.
     *
     * Returns empty string if the pubkey hasn't been fetched yet for this contact.
     */
    /**
     * Fetches peer's pubkey (cached) and shows the fingerprint emoji row in the
     * chat header. Hidden until the lookup resolves.
     */
    /**
     * Reveal the peer's localId in the chat header for 5 seconds (then revert to
     * the fingerprint row), and copy it to the clipboard so the user can paste
     * it elsewhere. Triggered by tapping the contact name in a 1:1 chat.
     */
    private fun togglePeerIdVisibility() {
        val id = remoteId.takeIf { it.isNotBlank() } ?: return
        val previous = binding.chatPeerId.text?.toString().orEmpty()
        val previouslyVisible = binding.chatPeerId.visibility == View.VISIBLE
        binding.chatPeerId.text = id
        binding.chatPeerId.visibility = View.VISIBLE
        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("contact id", id))
        }
        Toast.makeText(this, "ID скопирован", Toast.LENGTH_SHORT).show()
        binding.chatPeerId.postDelayed({
            // Don't stomp on a newer chat or a group switch.
            if (remoteId == id && !isGroup(id)) {
                binding.chatPeerId.text = previous
                binding.chatPeerId.visibility =
                    if (previouslyVisible && previous.isNotBlank()) View.VISIBLE else View.GONE
            }
        }, 5_000)
    }

    private fun loadPeerFingerprint(id: String) {
        binding.chatPeerId.visibility = View.GONE
        ioScope.launch {
            val pubkey = runCatching {
                db?.collection("users")?.document(id)?.get()?.await()
                    ?.getString("messagePublicKey")
            }.getOrNull()
            val print = pubkeyFingerprint(pubkey)
            withContext(Dispatchers.Main) {
                if (remoteId == id && print.isNotEmpty()) {
                    binding.chatPeerId.text = print
                    binding.chatPeerId.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun pubkeyFingerprint(pubkeyB64: String?): String {
        if (pubkeyB64.isNullOrBlank()) return ""
        val bytes = runCatching { b64decode(pubkeyB64) }.getOrNull() ?: return ""
        val hash = sha256(bytes)
        val sb = StringBuilder(8)
        for (i in 0 until 8) {
            val idx = hash[i].toInt() and (FINGERPRINT_ALPHABET.size - 1)
            sb.append(FINGERPRINT_ALPHABET[idx])
        }
        return sb.toString()
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString(separator = "") { "%02x".format(it) }


    private fun publishPublicMessageKey() {
        val lease = captureIdentityLease() ?: return
        val firestore = db ?: return
        val kp = identityPublicKeyPair ?: return showIdentityUnavailable()
        val publicKeyB64 = b64(kp.public.encoded)
        val userData = mutableMapOf<String, Any>(
            "id" to localId,
            "messagePublicKey" to publicKeyB64,
            "keyAlgorithm" to EC_KEY_ALGORITHM,
            "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
        )
        if (!identityLeaseIsValid(lease)) return
        // Full replacement scrubs legacy fcmToken/fcmUpdatedAt fields from this public doc.
        firestore.collection("users").document(localId).set(userData)
            .addOnSuccessListener {
                if (identityLeaseIsValid(lease)) publishedMessageKey = true
            }
            .addOnFailureListener { error ->
                if (!identityLeaseIsValid(lease)) return@addOnFailureListener
                updateDebugStatus("key publish failed: ${error.message}")
            }
    }


    private fun syncFcmRegistrationToken() {
        val lease = captureIdentityLease() ?: return
        val generation = ++tokenRequestGeneration
        FirebaseMessaging.getInstance().token
            .addOnSuccessListener { token ->
                if (!identityLeaseIsValid(lease) || generation != tokenRequestGeneration ||
                    token == syncedFcmToken) return@addOnSuccessListener
                val uid = authUid ?: return@addOnSuccessListener
                db?.collection("notificationTokens")?.document(localId)
                    ?.collection("devices")?.document(uid)?.set(
                    mapOf(
                        "token" to token,
                        "platform" to "android",
                        "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
                    ),
                    SetOptions.merge()
                )?.addOnSuccessListener {
                    if (identityLeaseIsValid(lease) && generation == tokenRequestGeneration) {
                        syncedFcmToken = token
                    }
                }?.addOnFailureListener { error ->
                    if (!identityLeaseIsValid(lease)) return@addOnFailureListener
                    updateDebugStatus("fcm token save failed: ${error.message}")
                }
            }
            .addOnFailureListener { error ->
                if (!identityLeaseIsValid(lease)) return@addOnFailureListener
                updateDebugStatus("fcm token failed: ${error.message}")
            }
    }

    private fun normalizeId(value: String): String =
        value.trim().replace(" ", "").uppercase(Locale.US)

    private fun selectedContactId(): String =
        remoteId

    private fun contactName(id: String): String =
        prefs.getString(contactNameKey(id), null)?.takeIf { it.isNotBlank() } ?: id

    private fun saveCurrentContact(openAfterSave: Boolean): Boolean {
        val id = normalizeId(binding.addContactIdInput.text?.toString().orEmpty())
        if (!InteractionValidation.isContactId(id)) {
            binding.addContactIdInput.error = getString(R.string.invalid_contact_id)
            return false
        }
        if (id == localId) {
            binding.addContactIdInput.error = getString(R.string.own_contact_id)
            return false
        }
        val name = binding.addContactNameInput.text?.toString()?.trim().orEmpty()
        val contacts = savedContactIds().toMutableSet()
        contacts += id
        prefs.edit()
            .putString(contactNameKey(id), name)
            .putStringSet(KEY_CONTACT_IDS, contacts)
            .apply()
        binding.addContactIdInput.text?.clear()
        binding.addContactNameInput.text?.clear()
        renderContacts()
        binding.status.text = "Saved: ${contactName(id)}"
        if (openAfterSave) openChat(id)
        return true
    }

    private fun contactNameKey(id: String): String = "$KEY_CONTACT_PREFIX$id"

    private fun chatLogKey(id: String): String = "$KEY_CHAT_LOG_PREFIX$id"

    private fun shouldAutoAcceptPhotoFrom(senderId: String): Boolean =
        prefs.contains(contactNameKey(senderId)) ||
            prefs.contains(chatLogKey(senderId)) ||
            remoteId == senderId

    /**
     * Timestamp of the most recent message in the chat log for [id], or 0
     * if the chat is empty / has no entries with timestamps. Used to sort
     * the contacts list so the latest-activity chat appears on top.
     */
    private fun lastChatActivity(id: String): Long {
        val lines = splitLogLines(messageLogFor(id).toString())
        if (lines.isEmpty()) return 0L
        return lineTimestamp(lines.last())
    }

    private fun messageLogFor(id: String): StringBuilder =
        messageLogs.getOrPut(id) {
            val raw = prefs.getString(chatLogKey(id), "").orEmpty()
            // Two-stage migration:
            //   1. trim leading whitespace from each entry (Codex v1.13.x
            //      corruption — caused outgoing msgs to render as incoming);
            //   2. drop entries whose displayable text is blank.
            val cleaned = stripBlankEntries(trimEntryWhitespace(raw))
            if (cleaned != raw) {
                prefs.edit().putString(chatLogKey(id), cleaned).apply()
                val readKey = "$KEY_CHAT_READ_PREFIX$id"
                val storedCount = prefs.getInt(readKey, 0)
                val newSize = splitLogLines(cleaned).size
                if (storedCount > newSize) {
                    prefs.edit().putInt(readKey, newSize).apply()
                }
            }
            StringBuilder(cleaned)
        }

    /**
     * Rewrites a raw log trimming leading whitespace from each entry.
     * Preserves the structural `\t{ts}\n` boundary that splitLogLines uses.
     * Fixes the Codex-build corruption where entries were stored as
     * "    Me|{id}: text\t{ts}\n" — the four leading spaces broke
     * parseLineAuthorText so all such entries rendered as incoming.
     */
    private fun trimEntryWhitespace(log: String): String {
        if (log.isEmpty()) return log
        val sb = StringBuilder(log.length)
        val re = Regex("""\t\d{10,}\n""")
        var pos = 0
        for (m in re.findAll(log)) {
            val end = m.range.last + 1
            val entry = log.substring(pos, end).trimEnd('\n')
            // Trim only leading whitespace (spaces, tabs other than the
            // boundary one before timestamp, and any zero-width junk).
            val trimmed = entry.trimStart()
            if (trimmed.isNotEmpty()) {
                sb.append(trimmed).append('\n')
            }
            pos = end
        }
        if (pos < log.length) {
            log.substring(pos).split('\n').forEach { line ->
                val trimmed = line.trimStart()
                if (trimmed.isNotEmpty()) sb.append(trimmed).append('\n')
            }
        }
        return sb.toString()
    }

    /**
     * Rewrites a raw log dropping entries whose displayable text is blank.
     * Preserves the structural `\t{ts}\n` boundary that splitLogLines relies on.
     */
    private fun stripBlankEntries(log: String): String {
        if (log.isEmpty()) return log
        val sb = StringBuilder(log.length)
        val re = Regex("""\t\d{10,}\n""")
        var pos = 0
        for (m in re.findAll(log)) {
            val end = m.range.last + 1
            // entry = "Me|abc: text\t1733262000000" (boundary tab+ts kept, trailing \n trimmed)
            val entry = log.substring(pos, end).trimEnd('\n')
            if (entry.isNotEmpty() && !isBlankEntry(entry)) {
                sb.append(entry).append('\n')
            }
            pos = end
        }
        // Legacy tail (no timestamp boundary) — keep non-blank lines as-is
        if (pos < log.length) {
            log.substring(pos).split('\n').forEach { line ->
                if (line.isNotEmpty() && !isBlankEntry(line)) {
                    sb.append(line).append('\n')
                }
            }
        }
        return sb.toString()
    }

    private fun newCallId(sessionId: String): String =
        "call_$sessionId"

    private fun savedContactIds(): Set<String> =
        prefs.getStringSet(KEY_CONTACT_IDS, emptySet()).orEmpty()

    /** Count contacts with unread messages and update the badge next to "Chats". */
    private fun updateUnreadBadge() {
        if (!::binding.isInitialized) return
        val count = savedContactIds().count { id ->
            val lines = splitLogLines(messageLogFor(id).toString()).size
            val read  = prefs.getInt("$KEY_CHAT_READ_PREFIX$id", 0)
            lines > read
        }
        if (count > 0) {
            binding.tvUnreadCount.text = count.toString()
            binding.tvUnreadCount.visibility = View.VISIBLE
        } else {
            binding.tvUnreadCount.visibility = View.GONE
        }
    }

    /**
     * Card displayed above the chat-list filter results when the query looks
     * like a contact ID we don't have yet. Tap → open the inline add-contact
     * banner dialog so the user can give the new contact a local name.
     */
    private fun addAddNewContactRow(id: String) {
        val dp = resources.displayMetrics.density
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_add_contact_card)
            val padH = (16 * dp).toInt()
            val padV = (14 * dp).toInt()
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.add_new_contact)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                textSize = 16f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            })
            addView(TextView(this@MainActivity).apply {
                text = id
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent))
                textSize = 13f
                typeface = android.graphics.Typeface.MONOSPACE
                setPadding(0, (2 * dp).toInt(), 0, 0)
            })
            setOnClickListener { showAddContactFromBannerDialog(id) }
        }
        binding.contactsList.addView(row, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (10 * dp).toInt() })
    }

    private fun renderContacts() {
        updateUnreadBadge()
        binding.contactsList.removeAllViews()
        // Merge contacts + groups into one list, sort by last activity.
        val query = chatListQuery.trim()
        val queryLower = query.lowercase(Locale.US)
        val all = (savedContactIds() + savedGroupIds())
            .sortedWith(
                compareByDescending<String> { lastChatActivity(it) }
                    .thenBy { (if (isGroup(it)) groupName(it) else contactName(it)).lowercase(Locale.US) }
                    .thenBy { it }
            )
        // Filter by query: matches name, raw id, or last-message preview.
        val contacts = if (query.isEmpty()) all else all.filter { id ->
            val name = (if (isGroup(id)) groupName(id) else contactName(id)).lowercase(Locale.US)
            name.contains(queryLower) ||
                id.lowercase(Locale.US).contains(queryLower)
        }
        // CTA row: query looks like an ID we don't have yet → offer to add it.
        if (query.isNotEmpty() && Regex("^[A-Z0-9]{4,32}$").matches(query.uppercase(Locale.US))) {
            val normalised = query.uppercase(Locale.US)
            if (normalised !in savedContactIds() && normalised != localId) {
                addAddNewContactRow(normalised)
            }
        }
        if (contacts.isEmpty()) {
            // An unknown ID already has its own action above the results.
            if (binding.contactsList.childCount > 0) return
            val dp = resources.displayMetrics.density
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((24 * dp).toInt(), (64 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt())
                addView(TextView(this@MainActivity).apply {
                    text = getString(if (query.isEmpty()) R.string.chat_list_empty_title else R.string.chat_list_no_results)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                    textSize = 20f
                    gravity = Gravity.CENTER
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                })
                addView(TextView(this@MainActivity).apply {
                    text = getString(if (query.isEmpty()) R.string.chat_list_empty_hint else R.string.chat_list_no_results_hint)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setLineSpacing(3 * dp, 1f)
                    setPadding(0, (12 * dp).toInt(), 0, 0)
                })
            }
            binding.contactsList.addView(empty)
            return
        }

        val dp = resources.displayMetrics.density
        contacts.forEach { id ->
            val hasUnread = run {
                val lines = splitLogLines(messageLogFor(id).toString()).size
                lines > prefs.getInt("$KEY_CHAT_READ_PREFIX$id", 0)
            }

            // Last message preview (first 60 chars of last line, stripped of author prefix).
            // Also expose the status of the last message IF it's outgoing — so the
            // contacts list shows ✓ / ✓✓ / ✓✓ (blue) without opening the chat.
            val lastLine: String? = run {
                val lines = splitLogLines(messageLogFor(id).toString())
                if (lines.isEmpty()) null else lines.last()
            }
            val lastMsg = if (lastLine == null) "" else {
                val (_, body) = parseLineAuthorText(lastLine)
                when {
                    body.startsWith("[PHOTO:") && body.endsWith("]") -> "📷 Photo"
                    body.startsWith("[PHOTO_PENDING:") && body.endsWith("]") -> "⏳ Sending photo"
                    body.startsWith("[PHOTO_FAILED:") && body.endsWith("]") -> "⚠️ Photo not delivered"
                    else -> body.take(60)
                }
            }
            val lastOutgoingStatus: MsgStatus? = lastLine?.let { line ->
                val (author, _) = parseLineAuthorText(line)
                if (author != "Me") return@let null
                val msgId = lineMsgId(line) ?: return@let MsgStatus.SENT
                getMessageStatus(msgId) ?: MsgStatus.SENT
            }

            val group = isGroup(id)
            val displayName = if (group) groupName(id) else contactName(id)
            val nameView = android.widget.TextView(this).apply {
                text = displayName
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                textSize = 16f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val dotView = android.view.View(this).apply {
                val size = (8 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    marginStart = (8 * dp).toInt()
                }
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(ContextCompat.getColor(this@MainActivity, R.color.accent))
                }
                visibility = if (hasUnread) View.VISIBLE else View.GONE
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(nameView)
                addView(dotView)
            }

            // Preview row: optional ✓/✓✓ status indicator (if last msg is outgoing)
            // + preview text. Hidden entirely if there's no last message.
            val previewRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * dp).toInt() }
                visibility = if (lastMsg.isNotEmpty()) View.VISIBLE else View.GONE

                if (lastOutgoingStatus != null) {
                    val gray = ContextCompat.getColor(this@MainActivity, R.color.text_metadata)
                    val blue = ContextCompat.getColor(this@MainActivity, R.color.accent)
                    val (mark, color) = when (lastOutgoingStatus) {
                        MsgStatus.SENT      -> "✓"  to gray
                        MsgStatus.DELIVERED -> "✓✓" to gray
                        MsgStatus.READ      -> "✓✓" to blue
                    }
                    addView(android.widget.TextView(this@MainActivity).apply {
                        text = mark
                        textSize = 12f
                        setTextColor(color)
                        includeFontPadding = false
                        letterSpacing = -0.18f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { rightMargin = (6 * dp).toInt() }
                    })
                }
                addView(android.widget.TextView(this@MainActivity).apply {
                    text = lastMsg
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                    textSize = 14f
                    setSingleLine(true)
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                })
            }

            val avatar = TextView(this).apply {
                text = if (group) "#" else displayName.firstOrNull { it.isLetterOrDigit() }
                    ?.uppercaseChar()?.toString() ?: "•"
                gravity = Gravity.CENTER
                textSize = 18f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_contact_avatar)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            val details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(topRow)
                addView(previewRow)
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (84 * dp).toInt()
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_contact_row)
                setPadding(0, (18 * dp).toInt(), 0, (18 * dp).toInt())
                isClickable = true
                isFocusable = true
                addView(avatar, LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt()).apply {
                    marginEnd = (14 * dp).toInt()
                })
                addView(details, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                setOnClickListener { openChat(id) }
                setOnLongClickListener { showContactContextMenu(id); true }
            }

            binding.contactsList.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
    }

    private fun showContactList() {
        binding.contactListScreen.visibility = View.VISIBLE
        binding.addContactScreen.visibility = View.GONE
        binding.chatScreen.visibility = View.GONE
        binding.incomingCallScreen.visibility = View.GONE
        binding.outgoingCallScreen.visibility = View.GONE
        binding.activeCallScreen.visibility = View.GONE
        showCallControls(false)
        renderContacts()   // also calls updateUnreadBadge()
    }

    private fun showAddContactScreen() {
        binding.contactListScreen.visibility = View.GONE
        binding.addContactScreen.visibility = View.VISIBLE
        binding.chatScreen.visibility = View.GONE
        binding.incomingCallScreen.visibility = View.GONE
        binding.outgoingCallScreen.visibility = View.GONE
        binding.activeCallScreen.visibility = View.GONE
        showCallControls(false)
        binding.addContactIdInput.requestFocus()
    }

    private fun returnToPostCallScreen() {
        if (remoteId.isNotBlank()) {
            openChat(remoteId)
        } else {
            showContactList()
        }
        drainNotificationNavigation()
    }

    private fun openChat(id: String) {
        val previousComposerChat = composerChatId
        val draft = chatDrafts.switchChat(
            previousComposerChat, ChatDraft(binding.messageInput.text.toString(), replyingToMsgId), id
        )
        composerChatId = id
        if (previousComposerChat != id) {
            composerFeedback = null
            binding.messageInput.setText(draft.text)
        }
        remoteId = id
        if (isGroup(id)) {
            val members = groupMembers(id)
            binding.chatTitle.text = "👥 ${groupName(id)}"
            binding.chatPeerId.text = "${members.size} members"
            binding.chatPeerId.visibility = View.VISIBLE
            // Hide add-contact pill + call button for groups (no 1:1 call).
            binding.btnBannerAddContact.visibility = View.GONE
            binding.btnCall.visibility = View.GONE
            binding.btnVideoCall.visibility = View.GONE
        } else {
            binding.chatTitle.text = contactName(id)
            binding.btnCall.visibility = View.VISIBLE
            binding.btnVideoCall.visibility = View.VISIBLE
            updateAddContactBanner(id)
            loadPeerFingerprint(id)
        }
        if (draft.replyTo == null) cancelReply() else showReplyPreview(draft.replyTo)
        // Reset search when switching chats
        chatSearchQuery = ""
        binding.chatSearchInput.text?.clear()
        binding.chatSearchBar.visibility = View.GONE
        // Dismiss any notification for this contact immediately
        notificationManager().cancel((NOTIFICATION_MESSAGE_ID_BASE + id.hashCode()).absoluteValue)

        val allText = messageLogFor(id).toString()
        val lines = splitLogLines(allText)
        val savedCount = prefs.getInt("$KEY_CHAT_READ_PREFIX$id", 0)
        val newCount = (lines.size - savedCount).coerceAtLeast(0)

        val dividerAt = if (newCount > 0 && savedCount > 0) savedCount else -1
        chatDividerLineIndex = dividerAt
        renderChatMessages(id, lines, dividerAt)
        if (dividerAt >= 0) {
            binding.messagesScroll.post {
                chatDividerView?.let { dv ->
                    binding.messagesScroll.smoothScrollTo(0, dv.top)
                } ?: binding.messagesScroll.fullScroll(android.view.View.FOCUS_DOWN)
            }
        } else {
            binding.messagesScroll.post { binding.messagesScroll.fullScroll(android.view.View.FOCUS_DOWN) }
        }

        binding.contactListScreen.visibility = View.GONE
        binding.addContactScreen.visibility = View.GONE
        binding.chatScreen.visibility = View.VISIBLE
        binding.incomingCallScreen.visibility = View.GONE
        binding.outgoingCallScreen.visibility = View.GONE
        binding.activeCallScreen.visibility = View.GONE
        renderComposer()
        showCallControls(false)
        updateDebugStatus("chat")
        markVisibleChatRead(id, lines.size)
    }

    private fun isChatVisibleToUser(chatId: String): Boolean =
        ChatReadVisibility.canRead(activityStarted && appInForeground, !isAccountLocked(),
            binding.chatScreen.visibility == View.VISIBLE, remoteId, chatId)

    private fun markVisibleChatRead(chatId: String, lineCount: Int? = null) {
        if (!isChatVisibleToUser(chatId)) return
        val count = lineCount ?: splitLogLines(messageLogFor(chatId).toString()).size
        prefs.edit().putInt("$KEY_CHAT_READ_PREFIX$chatId", count).apply()
        if (identityNetworkLifecycle.allowsReceiptWrite()) {
            incomingMsgIds.remove(chatId)?.toList()?.forEach(::sendRead)
            sendCloudReadReceipts(chatId)
        }
        updateUnreadBadge()
    }

    private fun showCallControls(@Suppress("UNUSED_PARAMETER") visible: Boolean) {
        binding.callControls.visibility = View.GONE
    }

    private fun ensureCallForeground(owner: IdentityOperationOwner): Boolean {
        if (!ownerIsValid(owner, callOwnerId())) return false
        if (foregroundCallOwner == owner) return true
        if (!hasRecordAudioPermission() || !CallForegroundService.start(this, contactName(remoteId), owner)) {
            audioFailed(IllegalStateException("Foreground audio service unavailable"))
            return false
        }
        foregroundCallOwner = owner
        return true
    }

    private fun showActiveCallScreen() {
        if (remoteId.isBlank()) return
        val lease = captureIdentityLease() ?: return
        val owner = IdentityOperationOwner(lease, callOwnerId() ?: return)
        if (!ensureCallForeground(owner)) return
        binding.contactListScreen.visibility = View.GONE
        binding.addContactScreen.visibility = View.GONE
        binding.chatScreen.visibility = View.GONE
        binding.incomingCallScreen.visibility = View.GONE
        binding.outgoingCallScreen.visibility = View.GONE
        binding.activeCallScreen.visibility = View.VISIBLE
        binding.activeCallName.text = contactName(remoteId)
        binding.activeCallStatus.text = if (recording) "Connected" else "Connecting"
        if (callStartedAtMs == 0L) binding.callTimer.text = "00:00"
        updateActiveCallButtons()
        updateVideoControls()
    }

    private fun showOutgoingCallScreen(secondsLeft: Int = CALL_SETUP_TIMEOUT_SECONDS) {
        if (remoteId.isBlank()) return
        binding.contactListScreen.visibility = View.GONE
        binding.addContactScreen.visibility = View.GONE
        binding.chatScreen.visibility = View.GONE
        binding.incomingCallScreen.visibility = View.GONE
        binding.activeCallScreen.visibility = View.GONE
        binding.outgoingCallScreen.visibility = View.VISIBLE
        binding.outgoingCallName.text = contactName(remoteId)
        binding.outgoingCallCountdown.text = secondsLeft.toString()
    }

    private fun updateOutgoingCallCountdown(secondsLeft: Int) {
        if (!::binding.isInitialized) return
        if (Thread.currentThread() != mainLooper.thread) {
            runOnUiThread { updateOutgoingCallCountdown(secondsLeft) }
            return
        }
        if (binding.outgoingCallScreen.visibility == View.VISIBLE) {
            binding.outgoingCallCountdown.text = secondsLeft.toString()
        }
    }

    private fun updateActiveCallButtons() {
        if (!::binding.isInitialized) return
        if (Thread.currentThread() != mainLooper.thread) {
            runOnUiThread { updateActiveCallButtons() }
            return
        }
        binding.btnMuteMic.text = if (micMuted) "Mic off" else "Mic"
        binding.btnToggleSpeaker.text = if (speakerEnabled) "Speaker" else "Phone"
        updateVideoControls()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        // Clean up dead v3 channels (cached broken sound URIs after the raw
        // resource rename incomming_* → incoming_* in v1.14.18).
        runCatching {
            notificationManager().deleteNotificationChannel(LEGACY_CALLS_CHANNEL_ID)
            notificationManager().deleteNotificationChannel(LEGACY_MESSAGES_CHANNEL_ID)
        }
        val callSound = notificationSound(R.raw.incoming_call)
        val messageSound = notificationSound(R.raw.incoming_message)
        val callAudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val messageAudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val callsChannel = NotificationChannel(
            NOTIFICATION_CALLS_CHANNEL_ID,
            "Calls",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Incoming call alerts"
            enableVibration(true)
            setSound(callSound, callAudioAttributes)
            setShowBadge(true)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        val messagesChannel = NotificationChannel(
            NOTIFICATION_MESSAGES_CHANNEL_ID,
            "Messages",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Incoming message alerts"
            enableVibration(true)
            setSound(messageSound, messageAudioAttributes)
            setShowBadge(true)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        notificationManager().createNotificationChannels(listOf(callsChannel, messagesChannel))
    }

    private fun notificationSound(resId: Int): Uri =
        Uri.parse("android.resource://$packageName/$resId")

    private fun notificationManager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun contentIntent(openChatId: String? = null): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!openChatId.isNullOrBlank()) putExtra("openChatId", openChatId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getActivity(this, openChatId?.hashCode() ?: 0, intent, flags)
    }

    private fun notifyIncomingCall(incoming: IncomingCall) {
        if (appInForeground || !hasNotificationPermission()) return
        val callerName = contactName(incoming.callerId)
        val intent = contentIntent()
        val notification = NotificationCompat.Builder(this, NOTIFICATION_CALLS_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Incoming call")
            .setContentText(callerName)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE)
            .setSound(notificationSound(R.raw.incoming_call))
            .setVibrate(longArrayOf(0L, 250L, 150L, 250L))
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setNumber(1)
            .setContentIntent(intent)
            .setFullScreenIntent(intent, true)
            .setAutoCancel(true)
            .setOngoing(true)
            .build()
        notificationManager().notify(NOTIFICATION_CALL_ID, notification)
    }

    /** Local notifications are only for direct P2P text/photo delivery.
     * Cloud messages are owned by FCM so the two paths cannot overwrite each other.
     */
    private fun notifyIncomingMessage(chatId: String, text: String) {
        if (appInForeground || !hasNotificationPermission()) return
        // Single source of truth: SharedPreferences. The in-memory mirror
        // diverged from the FCM-service-incremented value, causing wrong
        // badge numbers on notifications.
        val count = prefs.getInt(KEY_UNREAD_NOTIFICATION_COUNT, 0) + 1
        prefs.edit().putInt(KEY_UNREAD_NOTIFICATION_COUNT, count).apply()
        unreadNotificationCount = count
        val title = if (isGroup(chatId)) groupName(chatId) else contactName(chatId)
        val notification = NotificationCompat.Builder(this, NOTIFICATION_MESSAGES_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE)
            .setSound(notificationSound(R.raw.incoming_message))
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setNumber(count)
            .setContentIntent(contentIntent(chatId))
            .setAutoCancel(true)
            .build()
        notificationManager().notify((NOTIFICATION_MESSAGE_ID_BASE + chatId.hashCode()).absoluteValue, notification)
    }

    private fun clearNotificationBadges() {
        unreadNotificationCount = 0
        prefs.edit().putInt(KEY_UNREAD_NOTIFICATION_COUNT, 0).apply()
        cancelIncomingCallNotification()
        notificationManager().cancelAll()
    }

    private fun cancelIncomingCallNotification() {
        notificationManager().cancel(NOTIFICATION_CALL_ID)
        stopIncomingRing()
    }

    private fun startIncomingRing() {
        // Already ringing — don't double-start (parallel listener fires).
        if (incomingRingPlayer != null) return
        runCatching {
            val uri = Uri.parse("android.resource://$packageName/${R.raw.incoming_call}")
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(this@MainActivity, uri)
                isLooping = true
                prepare()
                start()
            }
            incomingRingPlayer = player
        }.onFailure { Log.w("XLINK_RING", "ring start failed: ${it.message}") }

        // Vibrate in parallel — respects user's vibrate-on-ring preference because
        // we use USAGE_NOTIFICATION_RINGTONE; if ringer is silent, OS skips audio
        // but vibration still alerts.
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE)
                    as android.os.VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
            }
            if (vib.hasVibrator()) {
                val pattern = longArrayOf(0L, 600L, 400L, 600L, 400L, 600L, 1000L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vib.vibrate(android.os.VibrationEffect.createWaveform(pattern, 0))
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(pattern, 0)
                }
                incomingVibrator = vib
            }
        }.onFailure { Log.w("XLINK_RING", "vibrate failed: ${it.message}") }
    }

    private fun stopIncomingRing() {
        incomingRingPlayer?.let { p ->
            runCatching { if (p.isPlaying) p.stop() }
            runCatching { p.release() }
        }
        incomingRingPlayer = null
        incomingVibrator?.let { runCatching { it.cancel() } }
        incomingVibrator = null
    }

    private fun updateFirebaseControls() {
        val firebaseReady = db != null
        binding.btnCall.isEnabled = firebaseReady
        binding.btnAccept.isEnabled = firebaseReady
        if (!firebaseReady) {
            binding.status.text = "Missing Firebase config"
        }
    }

    private fun updateModeSelectionFromRemote(mode: VoiceMode) {
        binding.status.text = "Incoming mode: ${mode.label}"
    }

    private fun updateModeStatus() {
        updateDebugStatus("mode=${currentVoiceMode.label}")
    }

    private fun call(mediaMode: VideoCallMediaMode = VideoCallMediaMode.AUDIO) = ioScope.launch {
        currentCallMediaMode = mediaMode
        if (!identityReadyForSend()) return@launch
        val lease = captureIdentityLease() ?: return@launch
        if (!hasRecordAudioPermission() || (mediaMode.includesVideo && !hasCameraPermission())) {
            pendingMicAction = PendingMicAction.OUTGOING_CALL
            pendingMicRequest = PendingMicRequest(
                PendingMicAction.OUTGOING_CALL, lease, selectedContactId(), null, null, mediaMode
            )
            runOnUiThread {
                binding.status.text = if (mediaMode.includesVideo) {
                    "Allow camera and microphone to start a video call"
                } else "Allow microphone to start a call"
                requestCallPermissions(mediaMode)
            }
            return@launch
        }
        val firestore = firestoreOrWarn() ?: return@launch
        val targetId = selectedContactId()
        if (targetId.isBlank()) {
            runOnUiThread { binding.status.text = "Enter contact ID" }
            return@launch
        }
        if (targetId == localId) {
            runOnUiThread { binding.status.text = "This is your own ID" }
            return@launch
        }

        val sessionId = "$localId-${System.currentTimeMillis()}"
        val callId = newCallId(sessionId)
        val owner = IdentityOperationOwner(lease, callOwnerId(callId, sessionId)!!)
        pendingCallSetupOwnerId = owner.operationId
        val turnResult = turnCredentialProvider.acquire(owner.lease.generation)
        if (!owner.isValid(identityNetworkLifecycle, pendingCallSetupOwnerId)) return@launch
        val setupOk = withContext(Dispatchers.Main) {
            if (!owner.isValid(identityNetworkLifecycle, pendingCallSetupOwnerId)) return@withContext false
            remoteId = targetId
            val initialized = resetPeerConnection(
                createLocalChannels = true,
                owner = owner,
                turnResult = turnResult,
                operationCallId = callId,
                operationSessionId = sessionId
            )
            showRelayOutcomeIfUnavailable(turnResult)
            initialized
        }
        if (!setupOk) {
            runOnUiThread {
                if (identityLeaseIsValid(lease)) {
                    Toast.makeText(this@MainActivity, R.string.call_setup_failed, Toast.LENGTH_SHORT).show()
                }
            }
            return@launch
        }
        if (!ownerIsValid(owner, callOwnerId())) return@launch
        runOnUiThread { showOutgoingCallScreen() }
        startCallSetupTimeout(callId, sessionId)
        listenCallEnd(owner)
        listenCandidates()
        peerConnection.createOffer(object : CallSetupSdpObserver(
            { ownerIsValid(owner, callOwnerId()) }, { failCallSetup(owner) }
        ) {
            override fun descriptionCreated(description: SessionDescription) {
                peerConnection.setLocalDescription(object : CallSetupSdpObserver(
                    { ownerIsValid(owner, callOwnerId()) }, { failCallSetup(owner) }
                ) {
                    override fun descriptionSet() {
                        firestore.collection("calls").document(callId).set(
                            SignalingDocuments.callOffer(
                                sessionId = sessionId,
                                callerId = localId,
                                calleeId = targetId,
                                offer = description.description,
                                mode = currentVoiceMode.label,
                                createdAt = com.google.firebase.firestore.FieldValue.serverTimestamp(),
                                mediaMode = currentCallMediaMode
                            )
                        ).addOnSuccessListener {
                            if (!ownerIsValid(owner, callOwnerId())) return@addOnSuccessListener
                            updateDebugStatus("offer saved")
                        }.addOnFailureListener { error ->
                            if (!ownerIsValid(owner, callOwnerId())) return@addOnFailureListener
                            updateDebugStatus("offer write failed: ${error.message}")
                            failCallSetup(owner)
                        }
                        updateDebugStatus("calling ${contactName(targetId)}")
                        listenAnswer(owner)
                    }

                }, description)
            }
        }, MediaConstraints())
    }

    private fun failCallSetup(owner: IdentityOperationOwner) {
        runOnUiThread {
            if (!ownerIsValid(owner, callOwnerId())) return@runOnUiThread
            Toast.makeText(this, R.string.call_setup_failed, Toast.LENGTH_SHORT).show()
            disconnectCall()
        }
    }

    private fun accept() = ioScope.launch {
        val lease = captureIdentityLease() ?: return@launch
        if (!hasRecordAudioPermission()) {
            pendingMicAction = PendingMicAction.ACCEPT_INCOMING
            pendingMicRequest = pendingIncomingCall?.let {
                PendingMicRequest(PendingMicAction.ACCEPT_INCOMING, lease, null, it.callId, it.sessionId)
            }
            runOnUiThread {
                binding.status.text = "Allow microphone to answer the call"
                requestRecordAudioPermission()
            }
            return@launch
        }
        pendingIncomingCall?.let {
            acceptPendingIncoming()
            return@launch
        }
        val firestore = firestoreOrWarn() ?: return@launch
        val selectedId = selectedContactId()
        val query = firestore.collection("calls").whereEqualTo("calleeId", localId)
        val listener = query.addSnapshotListener { snap, error ->
            if (!identityLeaseIsValid(lease)) return@addSnapshotListener
            if (error != null) {
                updateDebugStatus("offer listen failed: ${error.message}")
                return@addSnapshotListener
            }
            val document = snap?.documents
                ?.firstOrNull { doc ->
                    doc.getString("state") == "ringing" &&
                    doc.getString("offer") != null &&
                        doc.getString("calleeId") == localId &&
                        (selectedId.isBlank() || doc.getString("callerId") == selectedId)
                } ?: return@addSnapshotListener
            acceptIncomingDocument(document)
        }
        addListener(listener)
    }

    private fun listenIncomingCalls() {
        val lease = captureIdentityLease() ?: return
        val firestore = db ?: return
        incomingListener?.remove()
        incomingListener = firestore.collection("calls")
            .whereEqualTo("calleeId", localId)
            .whereEqualTo("state", "ringing")
            .addSnapshotListener { snap, error ->
                if (!identityLeaseIsValid(lease)) return@addSnapshotListener
                if (error != null) {
                    updateDebugStatus("incoming listen failed: ${error.message}")
                    return@addSnapshotListener
                }

                val document = snap?.documents
                    ?.firstOrNull { doc ->
                        val sessionId = doc.getString("sessionId")
                        doc.getString("offer") != null &&
                            doc.getString("callerId") != localId &&
                            sessionId != null &&
                            sessionId != currentSessionId &&
                            !dismissedIncomingSessions.contains(sessionId)
                    }

                if (document == null) {
                    if (pendingIncomingCall != null) {
                        val callerId = pendingIncomingCall?.callerId
                        pendingIncomingCall = null
                        pendingCallSetupOwnerId = null
                        offerProcessed = false
                        runOnUiThread {
                            if (!identityLeaseIsValid(lease)) return@runOnUiThread
                            cancelIncomingCallNotification()
                            if (!callerId.isNullOrBlank()) remoteId = callerId
                            binding.addContactScreen.visibility = View.GONE
                            binding.incomingCallScreen.visibility = View.GONE
                            binding.outgoingCallScreen.visibility = View.GONE
                            binding.activeCallScreen.visibility = View.GONE
                            returnToPostCallScreen()
                            binding.status.text = "Incoming call ended"
                            if (binding.chatScreen.visibility == View.VISIBLE) {
                                binding.chatStatus.text = "Incoming call ended"
                            }
                        }
                    }
                    return@addSnapshotListener
                }

                val incoming = IncomingCall(
                    callId = document.id,
                    sessionId = document.getString("sessionId") ?: return@addSnapshotListener,
                    callerId = document.getString("callerId") ?: return@addSnapshotListener,
                    offer = document.getString("offer") ?: return@addSnapshotListener,
                    mode = VoiceMode.fromLabel(document.getString("mode")),
                    mediaMode = VideoCallMediaMode.fromWireValue(document.getString("mediaMode"))
                )
                if (currentCallId != null || currentSessionId != null || callOwnerId() != null) {
                    return@addSnapshotListener
                }
                pendingIncomingCall = incoming
                runOnUiThread {
                    if (identityLeaseIsValid(lease)) showIncomingCall(incoming)
                }
            }
    }

    private fun showIncomingCall(incoming: IncomingCall) {
        remoteId = incoming.callerId
        val callerName = contactName(incoming.callerId)
        binding.incomingCallerName.text = callerName
        binding.incomingCallerId.text = incoming.callerId
        binding.contactListScreen.visibility = View.GONE
        binding.addContactScreen.visibility = View.GONE
        binding.chatScreen.visibility = View.GONE
        binding.activeCallScreen.visibility = View.GONE
        binding.outgoingCallScreen.visibility = View.GONE
        binding.incomingCallScreen.visibility = View.VISIBLE
        binding.status.text = "Incoming call from $callerName"
        binding.chatStatus.text = "Incoming call from $callerName"
        binding.btnAcceptIncoming.text = if (incoming.mediaMode.includesVideo) {
            getString(R.string.call_accept_audio)
        } else {
            getString(R.string.call_accept)
        }
        binding.btnAcceptIncomingVideo.visibility = if (incoming.mediaMode.includesVideo) View.VISIBLE else View.GONE
        notifyIncomingCall(incoming)
        // notifyIncomingCall early-returns when appInForeground, so the channel
        // sound never plays. Drive our own ringtone+vibrate while the incoming
        // screen is visible. stopIncomingRing() runs via cancelIncomingCallNotification.
        startIncomingRing()
    }

    private fun acceptPendingIncoming(requestedMode: VideoCallMediaMode? = null) {
        val incoming = pendingIncomingCall
        val incomingMode = requestedMode ?: incoming?.mediaMode ?: VideoCallMediaMode.AUDIO
        if (!hasRecordAudioPermission() || (incomingMode.includesVideo && !hasCameraPermission())) {
            pendingMicAction = PendingMicAction.ACCEPT_INCOMING
            pendingMicRequest = incoming?.let {
                val lease = captureIdentityLease()
                lease?.let { current ->
                    PendingMicRequest(
                        PendingMicAction.ACCEPT_INCOMING, current, null, it.callId, it.sessionId, incomingMode
                    )
                }
            }
            binding.status.text = if (incomingMode.includesVideo) {
                "Allow camera and microphone to answer the video call"
            } else "Allow microphone to answer the call"
            requestCallPermissions(incomingMode)
            return
        }
        val acceptedIncoming = incoming?.copy(mediaMode = incomingMode) ?: run {
            binding.status.text = "No incoming call"
            return
        }
        acceptIncoming(acceptedIncoming)
    }

    private fun acceptIncomingDocument(document: DocumentSnapshot) {
        val incoming = IncomingCall(
            callId = document.id,
            sessionId = document.getString("sessionId") ?: return,
            callerId = document.getString("callerId") ?: return,
            offer = document.getString("offer") ?: return,
            mode = VoiceMode.fromLabel(document.getString("mode")),
            mediaMode = VideoCallMediaMode.fromWireValue(document.getString("mediaMode"))
        )
        pendingIncomingCall = null
        acceptIncoming(incoming)
    }

    private fun acceptIncoming(incoming: IncomingCall) {
        if (!identityReadyForSend()) return
        val lease = captureIdentityLease() ?: return
        val owner = IdentityOperationOwner(lease, callOwnerId(incoming.callId, incoming.sessionId)!!)
        val firestore = firestoreOrWarn() ?: return
        if (offerProcessed) return
        offerProcessed = true
        pendingCallSetupOwnerId = owner.operationId
        ioScope.launch {
            val turnResult = turnCredentialProvider.acquire(owner.lease.generation)
            if (!owner.isValid(identityNetworkLifecycle, pendingCallSetupOwnerId)) return@launch
            withContext(Dispatchers.Main) {
                if (!owner.isValid(identityNetworkLifecycle, pendingCallSetupOwnerId)) return@withContext
                acceptIncomingWithIce(incoming, owner, firestore, turnResult)
            }
        }
    }

    private fun acceptIncomingWithIce(
        incoming: IncomingCall,
        owner: IdentityOperationOwner,
        firestore: FirebaseFirestore,
        turnResult: TurnCredentialResult
    ) {
        if (!ownerIsValid(owner, pendingCallSetupOwnerId)) return
        if (pendingIncomingCall?.callId == incoming.callId && pendingIncomingCall?.sessionId == incoming.sessionId) {
            pendingIncomingCall = null
        }
        cancelIncomingCallNotification()
        dismissedIncomingSessions += incoming.sessionId
        removeListeners()
        remoteId = incoming.callerId
        currentCallMediaMode = incoming.mediaMode
        if (incoming.mode != currentVoiceMode && !recording) {
            releaseSharedCodec()
            currentVoiceMode = incoming.mode
            incoming.mode.codec2Mode?.let { codec2 = Codec2Bridge(it) }
        }
        val initialized = resetPeerConnection(
            createLocalChannels = false,
            owner = owner,
            turnResult = turnResult,
            operationCallId = incoming.callId,
            operationSessionId = incoming.sessionId
        )
        if (!initialized) {
            offerProcessed = false
            if (identityLeaseIsValid(owner.lease)) {
                firestore.collection("calls").document(incoming.callId).update(mapOf(
                    "state" to "ended",
                    "endedBy" to localId,
                    "endedSessionId" to incoming.sessionId,
                    "endedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
                )).addOnFailureListener { Log.w(TAG, "Could not signal failed accepted call", it) }
                Toast.makeText(this, R.string.call_setup_failed, Toast.LENGTH_SHORT).show()
                returnToPostCallScreen()
            }
            return
        }
        offerProcessed = true
        showRelayOutcomeIfUnavailable(turnResult)
        listenCallEnd(owner)
        listenCandidates()
        runOnUiThread {
            if (!ownerIsValid(owner, callOwnerId())) return@runOnUiThread
            updateModeSelectionFromRemote(incoming.mode)
            rememberContact(incoming.callerId)
            binding.activeCallStatus.text = "Connecting"
            showActiveCallScreen()
        }

        val remoteOffer = SessionDescription(SessionDescription.Type.OFFER, incoming.offer)
        peerConnection.setRemoteDescription(object : CallSetupSdpObserver(
            { ownerIsValid(owner, callOwnerId()) }, { failCallSetup(owner) }
        ) {
            override fun descriptionSet() {
                peerConnection.createAnswer(object : CallSetupSdpObserver(
                    { ownerIsValid(owner, callOwnerId()) }, { failCallSetup(owner) }
                ) {
                    override fun descriptionCreated(description: SessionDescription) {
                        peerConnection.setLocalDescription(object : CallSetupSdpObserver(
                            { ownerIsValid(owner, callOwnerId()) }, { failCallSetup(owner) }
                        ) {
                            override fun descriptionSet() {
                                firestore.collection("calls").document(incoming.callId).update(
                                    SignalingDocuments.callAnswer(
                                        sessionId = incoming.sessionId,
                                        answer = description.description,
                                        mode = currentVoiceMode.label,
                                        answeredAt = com.google.firebase.firestore.FieldValue.serverTimestamp(),
                                        answerMediaMode = currentCallMediaMode
                                    )
                                ).addOnFailureListener { error ->
                                    if (!ownerIsValid(owner, callOwnerId())) return@addOnFailureListener
                                    updateDebugStatus("answer write failed: ${error.message}")
                                    failCallSetup(owner)
                                }
                                startCallSetupTimeout(incoming.callId, incoming.sessionId)
                                updateDebugStatus("accepted ${contactName(incoming.callerId)}")
                            }

                        }, description)
                    }
                }, MediaConstraints())
            }
        }, remoteOffer)
    }

    private fun declinePendingIncoming() {
        val incoming = pendingIncomingCall ?: run {
            pendingCallSetupOwnerId = null
            offerProcessed = false
            pendingMicAction = null
            pendingMicRequest = null
            binding.incomingCallScreen.visibility = View.GONE
            cancelIncomingCallNotification()
            returnToPostCallScreen()
            return
        }
        cancelIncomingCallNotification()
        pendingIncomingCall = null
        pendingCallSetupOwnerId = null
        offerProcessed = false
        pendingMicAction = null
        pendingMicRequest = null
        dismissedIncomingSessions += incoming.sessionId
        db?.collection("calls")?.document(incoming.callId)?.update(
            mapOf(
                "state" to "declined",
                "declinedBy" to localId,
                "declinedSessionId" to incoming.sessionId
            )
        )
        remoteId = incoming.callerId
        finishCallAndReturn("Declined ${contactName(incoming.callerId)}")
    }

    private fun rememberContact(id: String) {
        if (savedContactIds().contains(id)) return
        prefs.edit()
            .putStringSet(KEY_CONTACT_IDS, savedContactIds() + id)
            .apply()
        renderContacts()
        // Don't touch the banner here — updateAddContactBanner checks for a name, not just ID membership
    }

    private fun listenAnswer(owner: IdentityOperationOwner? = null) {
        val lease = owner?.lease ?: captureIdentityLease() ?: return
        val firestore = firestoreOrWarn() ?: return
        val callId = currentCallId ?: return
        val sessionId = currentSessionId ?: return
        val callbackOwner = owner ?: IdentityOperationOwner(lease, callOwnerId(callId, sessionId)!!)
        val listener = firestore.collection("calls").document(callId)
            .addSnapshotListener { snap, error ->
                if (!ownerIsValid(callbackOwner, callOwnerId())) return@addSnapshotListener
                if (error != null) {
                    updateDebugStatus("answer listen failed: ${error.message}")
                    return@addSnapshotListener
                }
                val state = snap?.getString("state") ?: return@addSnapshotListener
                if (state == "declined") {
                    val declinedSessionId = snap.getString("declinedSessionId")
                    if (declinedSessionId != null && declinedSessionId != currentSessionId) return@addSnapshotListener
                    runOnUiThread {
                        if (ownerIsValid(callbackOwner, callOwnerId())) finishCallAndReturn("Declined by ${contactName(remoteId)}")
                    }
                    return@addSnapshotListener
                }
                if (state == "ended" && snap.getString("endedBy") != localId) {
                    runOnUiThread { if (ownerIsValid(callbackOwner, callOwnerId())) endRemoteCall() }
                    return@addSnapshotListener
                }
                val ans = snap.getString("answer") ?: return@addSnapshotListener
                val answerSessionId = snap.getString("answerSessionId") ?: return@addSnapshotListener
                if (answerSessionId != currentSessionId) return@addSnapshotListener
                if (answerProcessed) return@addSnapshotListener
                answerProcessed = true
                currentCallMediaMode = SignalingDocuments.negotiatedMediaMode(
                    currentCallMediaMode,
                    snap.getString("answerMediaMode")
                )
                if (!currentCallMediaMode.includesVideo) closeVideoResources()
                peerConnection.setRemoteDescription(object : CallSetupSdpObserver(
                    { ownerIsValid(callbackOwner, callOwnerId()) }, { failCallSetup(callbackOwner) }
                ) {
                    override fun descriptionSet() {
                        updateDebugStatus("remote answer set")
                        runOnUiThread { if (ownerIsValid(callbackOwner, callOwnerId())) showActiveCallScreen() }
                        if (!ownerIsValid(callbackOwner, callOwnerId())) return
                        startAudio()
                    }

                }, SessionDescription(SessionDescription.Type.ANSWER, ans))
            }
        addListener(listener)
    }

    private fun listenCallEnd(owner: IdentityOperationOwner? = null) {
        val lease = owner?.lease ?: captureIdentityLease() ?: return
        val firestore = firestoreOrWarn() ?: return
        val callId = currentCallId ?: return
        val sessionId = currentSessionId ?: return
        val callbackOwner = owner ?: IdentityOperationOwner(lease, callOwnerId(callId, sessionId)!!)
        val listener = firestore.collection("calls").document(callId)
            .addSnapshotListener { snap, error ->
                if (!ownerIsValid(callbackOwner, callOwnerId())) return@addSnapshotListener
                if (error != null) {
                    updateDebugStatus("call end listen failed: ${error.message}")
                    return@addSnapshotListener
                }
                val state = snap?.getString("state") ?: return@addSnapshotListener
                if (state != "ended" && state != "declined") return@addSnapshotListener
                if (snap.getString("endedBy") == localId || snap.getString("declinedBy") == localId) return@addSnapshotListener
                val endedSessionId = snap.getString("endedSessionId")
                if (endedSessionId != null && sessionId != null && endedSessionId != sessionId) return@addSnapshotListener
                val declinedSessionId = snap.getString("declinedSessionId")
                if (declinedSessionId != null && sessionId != null && declinedSessionId != sessionId) return@addSnapshotListener
                runOnUiThread {
                    if (!ownerIsValid(callbackOwner, callOwnerId())) return@runOnUiThread
                    if (state == "declined") {
                        finishCallAndReturn("Call declined")
                    } else {
                        finishCallAndReturn("Call ended")
                    }
                }
            }
        addListener(listener)
    }

    private fun endRemoteCall() {
        finishCallAndReturn("Call ended")
    }

    private fun finishCallAndReturn(message: String) {
        cancelIncomingCallNotification()
        resetPeerConnection(createLocalChannels = false)
        binding.addContactScreen.visibility = View.GONE
        binding.incomingCallScreen.visibility = View.GONE
        binding.outgoingCallScreen.visibility = View.GONE
        binding.activeCallScreen.visibility = View.GONE
        returnToPostCallScreen()
        showCallControls(false)
        binding.status.text = message
        if (binding.chatScreen.visibility == View.VISIBLE) {
            binding.chatStatus.text = message
        }
        updateDebugStatus(message.lowercase(Locale.US))
    }

    private fun setupVoiceReceiver(dc: DataChannel, owner: IdentityOperationOwner?) {
        val packets = voiceSession
        val expectedPayloadBytes = currentVoiceMode.expectedPayloadBytes()
        dc.registerObserver(object : DataChannel.Observer {
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (owner == null || !ownerIsValid(owner, callOwnerId())) return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                if (packets.receive(bytes, expectedPayloadBytes) && packets.received % 25 == 0) {
                    updateDebugStatus("voice recv")
                }
            }
            override fun onStateChange() {
                if (owner == null || !ownerIsValid(owner, callOwnerId())) return
                if (dc.state() == DataChannel.State.OPEN) {
                    runOnUiThread {
                        if (!ownerIsValid(owner, callOwnerId())) return@runOnUiThread
                        updateDebugStatus("voice=${dc.state()}")
                        startAudio()
                    }
                } else {
                    updateDebugStatus("voice=${dc.state()}")
                }
            }
            override fun onBufferedAmountChange(p0: Long) {}
        })
    }

    private fun setupMessageReceiver(
        dc: DataChannel,
        lease: IdentityNetworkLease?,
        owner: IdentityOperationOwner?
    ) {
        dc.registerObserver(object : DataChannel.Observer {
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (!identityLeaseIsValid(lease)) return
                if (owner == null || !ownerIsValid(owner, callOwnerId())) return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                handleMessagePacket(bytes.toString(Charsets.UTF_8), lease)
            }
            override fun onStateChange() {
                if (owner == null || !ownerIsValid(owner, callOwnerId())) return
                updateDebugStatus("msg=${dc.state()}")
            }
            override fun onBufferedAmountChange(p0: Long) {}
        })
    }

    private fun renderComposer() {
        val ready = identityNetworkLifecycle.isActive
        binding.btnSend.isEnabled = composerState.canSend(ready, !binding.messageInput.text.isNullOrBlank()) &&
            remoteId.isNotBlank()
        val message = when {
            !ready -> identityStatusMessage
            composerState.isSending -> R.string.message_sending
            else -> composerFeedback
        }
        binding.composerStatus.visibility = if (message == null) View.GONE else View.VISIBLE
        if (message != null) binding.composerStatus.setText(message)
    }

    private fun sendMessage() {
        val draft = binding.messageInput.text.toString()
        val text = draft.trim()
        if (text.isEmpty() || !identityReadyForSend()) return
        val lease = captureIdentityLease() ?: return
        val targetId = composerChatId ?: return
        if (targetId.isBlank() || targetId == localId) {
            composerFeedback = if (targetId.isBlank()) R.string.message_choose_contact else R.string.message_own_contact
            renderComposer()
            return
        }
        if (!InteractionValidation.isChatId(targetId) || !InteractionValidation.isMessageWithinLimit(text)) {
            composerFeedback = if (!InteractionValidation.isChatId(targetId)) R.string.invalid_contact_id
                else R.string.message_too_long
            renderComposer()
            return
        }
        val firestore = firestoreOrWarn() ?: return
        val request = composerState.beginSend() ?: return
        val replyTo = replyingToMsgId
        composerFeedback = null
        renderComposer()

        if (isGroup(targetId)) {
            try {
                sendGroupMessage(targetId, text)
            } finally {
                composerState.finishSend(request)
                renderComposer()
            }
            return
        }

        val id = nextMessageId()
        val senderId = localId
        ioScope.launch(Dispatchers.Main) {
            var feedback: Int? = null
            try {
                val userDoc = firestore.collection("users").document(targetId).get(Source.SERVER).await()
                if (!identityLeaseIsValid(lease)) return@launch
                val publicKey = userDoc.getString("messagePublicKey")
                if (publicKey.isNullOrBlank()) {
                    feedback = R.string.message_key_unavailable
                    return@launch
                }
                val encrypted = withContext(Dispatchers.Default) { encryptMessageFor(text, publicKey) }
                if (!identityLeaseIsValid(lease)) return@launch

                val message = mutableMapOf<String, Any>(
                    "from" to senderId,
                    "to" to targetId,
                    "canonicalMessageId" to id,
                    "encryptedKey" to encrypted.encryptedKey,
                    "iv" to encrypted.iv,
                    "cipherText" to encrypted.cipherText,
                    "messageAlgorithm" to AES_MESSAGE_ALGORITHM,
                    "keyAlgorithm" to encrypted.keyAlgorithm,
                    "createdAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
                )
                if (replyTo != null) message["replyTo"] = replyTo
                firestore.collection("messages").document(id).set(message).await()
                if (!identityLeaseIsValid(lease)) return@launch
                markMessageSeen(id)
                saveMessageStatus(id, MsgStatus.SENT)
                appendMessage(targetId, "Me", text, id, replyToMsgId = replyTo)
                if (shouldClearSentDraft(targetId, composerChatId.orEmpty(), draft, binding.messageInput.text.toString(),
                        replyTo, replyingToMsgId)) {
                    binding.messageInput.text?.clear()
                    cancelReply()
                } else if (composerChatId != targetId) {
                    chatDrafts.clearIfUnchanged(targetId, ChatDraft(draft, replyTo))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Message send failed: ${error.javaClass.simpleName}")
                feedback = R.string.message_send_failed
            } finally {
                if (composerState.finishSend(request) && identityLeaseIsValid(lease)) {
                    if (remoteId == targetId) {
                        composerFeedback = feedback
                    } else if (feedback != null) {
                        Toast.makeText(this@MainActivity, feedback, Toast.LENGTH_SHORT).show()
                    }
                    renderComposer()
                }
            }
        }
    }

    private fun startMessagePolling() {
        val lease = captureIdentityLease() ?: return
        messageInboxListener?.remove()
        messageInboxListener = db?.collection("messages")
            ?.whereEqualTo("to", localId)
            ?.addSnapshotListener { snapshot, error ->
                if (!identityLeaseIsValid(lease)) return@addSnapshotListener
                if (error != null) {
                    updateDebugStatus("message listener failed: ${error.javaClass.simpleName}")
                    requestCloudMessageSync(lease)
                    return@addSnapshotListener
                }
                snapshot?.documentChanges?.forEach { change ->
                    if (change.type != com.google.firebase.firestore.DocumentChange.Type.REMOVED) {
                        try {
                            processCloudMessage(change.document, lease)
                        } catch (error: Exception) {
                            traceCloudDelivery("inbox-listener-process-failed", change.document.id)
                        }
                    }
                }
            }

        // The listener is the fast path. Reconciliation covers missed callbacks,
        // late inserts, and legacy timestamps independently of the listener.
        requestCloudMessageSync(lease)

        messagePollJob?.cancel()
        messagePollJob = ioScope.launch {
            var tick = 0
            var receiptPoll: Job? = null
            while (isActive) {
                if (!identityLeaseIsValid(lease)) break
                requestCloudMessageSync(lease)
                retryPendingCloudDeliveryReceipts(lease)
                if (receiptPoll?.isActive != true) receiptPoll = launch { pollReceipts(lease) }
                retryGroupFanout(lease, this)
                // Prune stale DELIVERED-only receipts once per hour (720 ticks @ 5s)
                if (++tick % 720 == 0) pruneOldReceipts(lease)
                delay(MESSAGE_POLL_MS)
            }
        }
    }

    private fun requestCloudMessageSync(lease: IdentityNetworkLease?) {
        if (!identityLeaseIsValid(lease)) return
        val firestore = db
        if (firestore == null) return
        val recipientId = localId
        synchronized(cloudMessageSyncLock) {
            if (cloudMessageSyncJob?.isActive == true) return
            val progress = cloudInboxProgress
                ?: InboxReconciliation<DocumentSnapshot>(60_000L, 5 * 60_000L)
                    .also { cloudInboxProgress = it }
            val job = ioScope.launch {
                val now = android.os.SystemClock.elapsedRealtime()
                val full = progress.fullPageDue(now)
                val floor = if (full) null else progress.incrementalFloor(now) ?: return@launch
                try {
                    var query = firestore.collection("messages").whereEqualTo("to", recipientId)
                    if (floor != null) {
                        query = query.whereGreaterThanOrEqualTo("createdAt", Timestamp(java.util.Date(floor)))
                            .orderBy("createdAt")
                    }
                    query = query.orderBy(FieldPath.documentId()).limit(CLOUD_MESSAGE_SYNC_PAGE_SIZE.toLong())
                    var cursor = if (full) progress.fullCursor else null
                    var maximum: Long? = null
                    do {
                        if (!identityLeaseIsValid(lease)) return@launch
                        val page = (cursor?.let { query.startAfter(it) } ?: query).get(Source.SERVER).await()
                        currentCoroutineContext().ensureActive()
                        if (!identityLeaseIsValid(lease)) return@launch
                        page.documents.forEach { document ->
                            val created = (document.get("createdAt") as? Timestamp)?.toDate()?.time
                            if (created != null && created >= 0) maximum = maxOf(maximum ?: created, created)
                            try {
                                processCloudMessage(document, lease)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                traceCloudDelivery("inbox-process-failed", document.id)
                            }
                        }
                        cursor = nextDeliveryPageCursor(page.size(), CLOUD_MESSAGE_SYNC_PAGE_SIZE, page.documents.lastOrNull())
                        if (full) progress.fullPageSucceeded(cursor, maximum, now)
                    } while (!full && cursor != null)
                    if (!full) progress.incrementalSucceeded(maximum)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (identityLeaseIsValid(lease)) {
                        if (!full) progress.incrementalFailed(now)
                        Log.w(TAG, "cloud inbox ${if (full) "recovery" else "incremental"} query failed: ${error.javaClass.simpleName}")
                    }
                }
            }
            cloudMessageSyncJob = job
            job.invokeOnCompletion {
                synchronized(cloudMessageSyncLock) {
                    if (cloudMessageSyncJob === job) cloudMessageSyncJob = null
                }
            }
        }
    }

    private fun fetchCloudMessage(messageId: String) {
        val lease = captureIdentityLease() ?: return
        val firestore = db ?: return
        traceCloudDelivery("fetch-start", messageId)
        firestore.collection("messages").document(messageId).get(Source.SERVER)
            .addOnSuccessListener { document ->
                if (!identityLeaseIsValid(lease)) return@addOnSuccessListener
                if (document.exists() && document.getString("to") == localId) {
                    traceCloudDelivery("fetch-found", messageId)
                    processCloudMessage(document, lease)
                }
            }
            .addOnFailureListener {
                if (!identityLeaseIsValid(lease)) return@addOnFailureListener
                traceCloudDelivery("fetch-failed", messageId)
                requestCloudMessageSync(lease)
            }
    }

    private fun createIdentityMigrationRuntime(): IdentityMigrationRuntime {
        val migrationPreferences = object : IdentityMigrationPreferences {
            override fun getString(key: String): String? = prefs.getString(key, null)
            override fun edit(): IdentityMigrationPreferencesEditor {
                val editor = prefs.edit()
                return object : IdentityMigrationPreferencesEditor {
                    override fun putString(key: String, value: String) = apply {
                        editor.putString(key, value)
                    }
                    override fun commit(): Boolean = editor.commit()
                }
            }
        }
        val store = SecureIdentityMigrationStore(migrationPreferences, ::b64, ::b64decode)
        val gateway = object : IdentityMigrationGateway {
            override suspend fun discover(localId: String): DiscoveredIdentityBinding {
                val snapshot = (db ?: error("Firestore unavailable"))
                    .collection("bindingPublicKeys").document(localId).get().await()
                if (!snapshot.exists()) return DiscoveredIdentityBinding.Missing
                val encoded = snapshot.getString("pubkey") ?: return DiscoveredIdentityBinding.Malformed
                val bytes = runCatching { b64decode(encoded) }.getOrNull()
                    ?: return DiscoveredIdentityBinding.Malformed
                return runCatching {
                    KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
                    DiscoveredIdentityBinding.PublicKey(bytes)
                }.getOrElse { DiscoveredIdentityBinding.Malformed }
            }

            override suspend fun bind(request: BindLocalIdRotationRequest): Boolean {
                val enrollmentKey = prefs.getString(KEY_ENROLLMENT_IDEMPOTENCY, null)
                    ?: java.util.UUID.randomUUID().toString().also {
                        prefs.edit().putString(KEY_ENROLLMENT_IDEMPOTENCY, it).commit()
                    }
                val data = hashMapOf<String, Any>(
                    "localId" to request.localId,
                    "pubkey" to b64(request.proposedPublicKey),
                    "signature" to b64(request.signature),
                    "ts" to request.timestampMillis,
                    "idempotencyKey" to enrollmentKey
                )
                request.previousSignature?.let { data["prevSignature"] = b64(it) }
                val response = com.google.firebase.functions.FirebaseFunctions.getInstance()
                    .getHttpsCallable(if (request.previousSignature == null) "enrollIdentity" else "bindLocalId")
                    .call(data).await()
                return (response.data as? Map<*, *>)?.get("ok") == true
            }

            override suspend fun refreshAndVerifyClaim(localId: String): Boolean {
                val user = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser ?: return false
                return user.getIdToken(true).await().claims["localId"] == localId
            }
        }
        return IdentityMigrationRuntime(store, gateway, System::currentTimeMillis)
    }

    private fun processCloudMessage(
        document: DocumentSnapshot,
        lease: IdentityNetworkLease? = captureIdentityLease()
    ) {
        if (!identityLeaseIsValid(lease)) return
        val id = document.id
        val releaseDocument = processingCloudMessages.acquire(id) ?: return
        var releaseCanonical: (() -> Unit)? = null
        var deferred = false
        try {
            val senderId = document.getString("from") ?: return
            if (senderId == localId) return

            // Optional group routing + reply linking.
            val groupId = document.getString("groupId")?.takeIf { it.isNotBlank() }
            val groupDocId = document.getString("groupDocId")?.takeIf { it.isNotBlank() }
            val replyTo = document.getString("replyTo")?.takeIf { it.isNotBlank() }
            // Auto-discover groups: if the message refers to a group we don't know
            // yet, pull /groups/{rawId} from Firestore and add it locally so the
            // chat shows up in the list with the right name + member count.
            if (groupId != null && groupId !in savedGroupIds()) discoverGroup(groupId)
            // The chatId for the local log: group conversations use the groupId so
            // every member's view of the same group is keyed identically; 1:1
            // conversations key on the sender's localId as before. The original
            // msgId of the fan-out is "{baseMsgId}-{recipient}" so strip the
            // recipient suffix to get the canonical sender-issued id when in group
            // context — keeps reply lookups and dedup consistent across recipients.
            val canonicalMsgId = document.getString("canonicalMessageId")?.takeIf { it.isNotBlank() }
                ?: canonicalCloudMessageId(id, localId, groupId)
            val chatId = groupId ?: senderId
            releaseCanonical = processingCloudCanonicalMessages.acquire(chatId to canonicalMsgId) ?: return
            val releaseOwnedCanonical = releaseCanonical

            if (isCloudMessageDeleted(id, canonicalMsgId)) {
                markMessageSeen(id)
                return
            }
            val isPersistedLocally = hasPersistedChatMessage(chatId, canonicalMsgId)
            if (!shouldProcessRetainedMessage(isPersistedLocally)) {
                // A successful local commit is the durable acknowledgement point.
                // Reconciliation can see the same Firestore document repeatedly;
                // do not recreate receipt work once this document was fully marked.
                runOnUiThread {
                    if (!identityLeaseIsValid(lease)) return@runOnUiThread
                    val readRequested = isChatVisibleToUser(chatId)
                    if (!hasSeenMessage(id)) {
                        if (enqueueAndSendCloudDeliveryReceipt(
                            PendingCloudDeliveryReceipt(
                                id, canonicalMsgId, localId, senderId, chatId, groupId, groupDocId,
                                readRequested
                            ),
                            lease
                        )) {
                            markMessageSeen(id)
                        }
                    }
                    // A cold notification tap can render the local chat before identity
                    // networking is active. Once reconciliation sees an already-persisted
                    // document, retry the READ path even when the delivery marker exists.
                    if (readRequested) sendCloudReadReceipts(chatId)
                }
                return
            }

            val text = decryptCloudMessage(document, lease)?.takeIf { it.isNotBlank() } ?: return

            runOnUiThread {
                try {
                    if (!identityLeaseIsValid(lease)) return@runOnUiThread
                    // The user may delete the chat while this retained document is
                    // waiting on the main thread. Re-check the tombstone immediately
                    // before the durable append so reconciliation cannot resurrect it.
                    if (isCloudMessageDeleted(id, canonicalMsgId)) return@runOnUiThread
                    if (groupId == null) rememberContact(senderId)
                    val persisted = hasPersistedChatMessage(chatId, canonicalMsgId) ||
                        appendMessage(chatId, contactName(senderId), text, canonicalMsgId,
                            replyToMsgId = replyTo, requireCommit = true)
                    if (!identityLeaseIsValid(lease)) return@runOnUiThread
                    if (!shouldAcknowledgeCloudMessage(persisted)) {
                        traceCloudDelivery("commit-failed", id)
                        return@runOnUiThread
                    }
                    traceCloudDelivery("commit-confirmed", id)
                    val readRequested = isChatVisibleToUser(chatId)
                    val receiptQueued = enqueueAndSendCloudDeliveryReceipt(
                        PendingCloudDeliveryReceipt(
                            id, canonicalMsgId, localId, senderId, chatId, groupId, groupDocId,
                            readRequested
                        ),
                        lease
                    )
                    if (receiptQueued) markMessageSeen(id)
                    binding.status.text = "Message from ${contactName(senderId)}"
                    if (readRequested) {
                        binding.chatStatus.text = "Message from ${contactName(senderId)}"
                    } else {
                        synchronized(pendingCloudReadReceiptsLock) {
                            pendingCloudReadReceipts.getOrPut(chatId) { mutableSetOf() }.add(id)
                        }
                    }
                } finally {
                    releaseOwnedCanonical()
                    releaseDocument()
                }
            }
            deferred = true
        } finally {
            if (!deferred) {
                releaseCanonical?.invoke()
                releaseDocument()
            }
        }
    }

    private fun traceCloudDelivery(stage: String, messageId: String) {
        val digest = sha256(messageId.toByteArray(Charsets.UTF_8))
        val trace = b64(digest.copyOf(9))
        Log.d(TAG, "cloud-delivery stage=$stage trace=$trace")
    }

    private fun enqueueAndSendCloudDeliveryReceipt(
        receipt: PendingCloudDeliveryReceipt,
        lease: IdentityNetworkLease?
    ): Boolean {
        if (!identityLeaseIsValid(lease)) return false
        if (!cloudDeliveryReceiptOutbox.enqueue(receipt)) {
            traceCloudDelivery("receipt-queue-commit-failed", receipt.receiptDocumentId)
            return false
        }
        sendPendingCloudDeliveryReceipt(receipt, lease)
        return true
    }

    private fun retryPendingCloudDeliveryReceipts(lease: IdentityNetworkLease?) {
        if (!identityLeaseIsValid(lease)) return
        cloudDeliveryReceiptOutbox.pending()
            .filter { !it.deliveredConfirmed || it.readRequested }
            .forEach { receipt ->
                traceCloudDelivery("receipt-retry", receipt.receiptDocumentId)
                sendPendingCloudDeliveryReceipt(receipt, lease)
            }
    }

    private fun sendPendingCloudDeliveryReceipt(
        receipt: PendingCloudDeliveryReceipt,
        lease: IdentityNetworkLease?
    ) {
        if (!identityLeaseIsValid(lease)) return
        val firestore = db ?: return
        val reference = firestore.collection("receipts").document(receipt.receiptDocumentId)
        val payload = mutableMapOf<String, Any>(
            "from" to receipt.from,
            "to" to receipt.to,
            "canonicalMessageId" to receipt.canonicalMessageId,
            "delivered" to true,
            "read" to false,
            "createdAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
        )
        receipt.groupId?.let { payload["groupId"] = it }
        receipt.groupDocId?.let { payload["groupDocId"] = it }
        // A missing receipt cannot be read under the rules because it has no
        // participant fields yet. Set first; if another attempt already
        // created it, the rules reject the update and the fallback read
        // confirms the existing idempotent receipt.
        reference.set(payload)
            .addOnSuccessListener {
                if (identityLeaseIsValid(lease)) {
                    finishPendingCloudDeliveryReceipt(reference, receipt, false, lease)
                }
            }
            .addOnFailureListener {
                if (!identityLeaseIsValid(lease)) return@addOnFailureListener
                traceCloudDelivery("receipt-set-needs-confirmation", receipt.receiptDocumentId)
                confirmExistingCloudDeliveryReceipt(reference, receipt, lease)
            }
    }

    private fun confirmExistingCloudDeliveryReceipt(
        reference: com.google.firebase.firestore.DocumentReference,
        receipt: PendingCloudDeliveryReceipt,
        lease: IdentityNetworkLease?
    ) {
        if (!identityLeaseIsValid(lease)) return
        reference.get()
            .addOnSuccessListener { existing ->
                if (!identityLeaseIsValid(lease)) return@addOnSuccessListener
                val sameReceipt = existing.exists() &&
                    existing.getString("from") == receipt.from &&
                    existing.getString("to") == receipt.to &&
                    (existing.getString("canonicalMessageId") == null ||
                        existing.getString("canonicalMessageId") == receipt.canonicalMessageId)
                if (sameReceipt) {
                    finishPendingCloudDeliveryReceipt(
                        reference, receipt, existing.getBoolean("read") == true, lease
                    )
                } else {
                    traceCloudDelivery("receipt-identity-mismatch", receipt.receiptDocumentId)
                }
            }
            .addOnFailureListener {
                if (identityLeaseIsValid(lease)) {
                    traceCloudDelivery("receipt-confirmation-failed", receipt.receiptDocumentId)
                }
            }
    }

    private fun finishPendingCloudDeliveryReceipt(
        reference: com.google.firebase.firestore.DocumentReference,
        receipt: PendingCloudDeliveryReceipt,
        alreadyRead: Boolean,
        lease: IdentityNetworkLease?
    ) {
        if (!identityLeaseIsValid(lease)) return
        val current = cloudDeliveryReceiptOutbox.markDelivered(receipt.receiptDocumentId) ?: return
        if (!current.readRequested) return
        if (alreadyRead) {
            cloudDeliveryReceiptOutbox.removeIfMatches(current)
            return
        }
        reference.update("read", true)
            .addOnSuccessListener {
                if (identityLeaseIsValid(lease)) {
                    cloudDeliveryReceiptOutbox.removeIfMatches(current)
                }
            }
            .addOnFailureListener {
                if (identityLeaseIsValid(lease)) {
                    traceCloudDelivery("receipt-read-write-failed", receipt.receiptDocumentId)
                }
            }
    }

    /** Mark a single cloud message as read in Firestore. */
    private fun sendCloudReadReceipt(
        msgId: String,
        contactId: String,
        onDurablyQueued: () -> Unit = {},
        lease: IdentityNetworkLease? = captureIdentityLease()
    ) {
        if (!identityLeaseIsValid(lease)) return
        val reference = db?.collection("receipts")?.document(msgId) ?: return
        reference.get()
            .addOnSuccessListener { existing ->
                if (!identityLeaseIsValid(lease) || !existing.exists()) return@addOnSuccessListener
                val from = existing.getString("from") ?: return@addOnSuccessListener
                val to = existing.getString("to") ?: return@addOnSuccessListener
                if (from != localId) return@addOnSuccessListener
                val groupId = existing.getString("groupId")
                    ?: contactId.takeIf(::isGroup)
                val canonicalId = receiptStatusMessageId(
                    msgId,
                    existing.getString("canonicalMessageId")
                        ?: canonicalCloudMessageId(msgId, localId, groupId)
                )
                val receipt = PendingCloudDeliveryReceipt(
                    receiptDocumentId = msgId,
                    canonicalMessageId = canonicalId,
                    from = from,
                    to = to,
                    chatId = groupId ?: contactId,
                    groupId = groupId,
                    groupDocId = existing.getString("groupDocId")
                        ?: groupId?.removePrefix(GROUP_ID_PREFIX),
                    readRequested = true,
                    deliveredConfirmed = true
                )
                if (cloudDeliveryReceiptOutbox.enqueue(receipt)) {
                    onDurablyQueued()
                    sendPendingCloudDeliveryReceipt(receipt, lease)
                }
            }
            .addOnFailureListener {
                if (identityLeaseIsValid(lease)) {
                    traceCloudDelivery("receipt-read-lookup-failed", msgId)
                }
            }
    }

    /** Send read receipts for all queued cloud messages from [contactId]. */
    private fun sendCloudReadReceipts(contactId: String) {
        if (!isChatVisibleToUser(contactId) || !identityNetworkLifecycle.allowsReceiptWrite()) return
        val lease = captureIdentityLease() ?: return
        val volatileIds = synchronized(pendingCloudReadReceiptsLock) {
            pendingCloudReadReceipts[contactId]?.toSet().orEmpty()
        }
        val durableIds = cloudDeliveryReceiptOutbox.pending()
            .filter { it.chatId == contactId }
            .mapTo(mutableSetOf()) { it.receiptDocumentId }
        (durableIds + volatileIds).forEach { msgId ->
            val requested = cloudDeliveryReceiptOutbox.requestRead(msgId)
            if (requested != null) {
                removePendingCloudReadReceipt(contactId, msgId)
                sendPendingCloudDeliveryReceipt(requested, lease)
            } else {
                sendCloudReadReceipt(
                    msgId,
                    contactId,
                    onDurablyQueued = { removePendingCloudReadReceipt(contactId, msgId) },
                    lease = lease
                )
            }
        }
    }

    private fun removePendingCloudReadReceipt(contactId: String, msgId: String) {
        synchronized(pendingCloudReadReceiptsLock) {
            val ids = pendingCloudReadReceipts[contactId] ?: return
            ids.remove(msgId)
            if (ids.isEmpty()) pendingCloudReadReceipts.remove(contactId)
        }
    }

    private suspend fun pollReceipts(lease: IdentityNetworkLease?) {
        if (!identityLeaseIsValid(lease)) return
        val firestore = db ?: return
        val query = firestore.collection("receipts").whereEqualTo("to", localId)
            .orderBy(FieldPath.documentId()).limit(CLOUD_MESSAGE_SYNC_PAGE_SIZE.toLong())
        try {
            var cursor: DocumentSnapshot? = null
            do {
                if (!identityLeaseIsValid(lease)) return
                val page = (cursor?.let { query.startAfter(it) } ?: query).get(Source.SERVER).await()
                withContext(Dispatchers.Main) {
                    page.documents.forEach {
                        try {
                            processReceiptDoc(it, lease)
                        } catch (error: Exception) {
                            traceCloudDelivery("receipt-process-failed", it.id)
                        }
                    }
                }
                cursor = nextDeliveryPageCursor(page.size(), CLOUD_MESSAGE_SYNC_PAGE_SIZE, page.documents.lastOrNull())
            } while (cursor != null)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "receipt query failed: ${error.javaClass.simpleName}")
        }
    }

    private fun processReceiptDoc(doc: DocumentSnapshot, lease: IdentityNetworkLease?, prune: Boolean = false) {
        if (!identityLeaseIsValid(lease) || doc.metadata.hasPendingWrites()) return
        val msgId = receiptStatusMessageId(doc.id, doc.getString("canonicalMessageId"))
        val fromId = doc.getString("from") ?: return
        val groupId = doc.getString("groupId")
        val receiptChatId = notificationChatId(fromId, groupId)
        val isRead = doc.getBoolean("read") ?: false
        val isDelivered = doc.getBoolean("delivered") ?: false

        val newStatus = when {
            isRead -> MsgStatus.READ
            isDelivered -> MsgStatus.DELIVERED
            else -> return
        }
        if (!saveMessageStatus(msgId, newStatus, requireCommit = true)) {
            traceCloudDelivery("receipt-status-commit-failed", doc.id)
            return
        }
        if (groupId != null && !confirmGroupFanout(groupId, msgId, doc.id, fromId)) {
            traceCloudDelivery("receipt-fanout-commit-failed", doc.id)
            return
        }
        refreshChatDisplay(receiptChatId)
        if (!identityLeaseIsValid(lease) || (!isRead && !prune)) return
        val deletion = if (isRead) {
            doc.reference.delete()
        } else {
            // Keep a READ upgrade that arrived after the prune query. The next poll
            // will commit that upgrade and delete the receipt.
            val firestore = db ?: return
            firestore.runTransaction { transaction ->
                if (identityLeaseIsValid(lease)) {
                    val current = transaction.get(doc.reference)
                    if (current.exists() && current.getBoolean("read") != true &&
                        current.get("createdAt") == doc.get("createdAt")) {
                        transaction.delete(doc.reference)
                    }
                }
            }
        }
        deletion.addOnFailureListener { traceCloudDelivery("receipt-delete-failed", doc.id) }
    }

    /**
     * Periodic GC: delete receipts older than 7 days whose READ has not been
     * confirmed, to reclaim server space when the peer never opens the chat.
     */
    private fun pruneOldReceipts(lease: IdentityNetworkLease? = captureIdentityLease()) {
        if (!identityLeaseIsValid(lease)) return
        val firestore = db ?: return
        val cutoff = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
        val cutoffs: List<Any> = listOf(
            com.google.firebase.Timestamp(java.util.Date(cutoff)),
            cutoff // read-only compatibility for pre-Timestamp receipt documents
        )
        cutoffs.forEach { typedCutoff ->
            firestore.collection("receipts")
                .whereEqualTo("to", localId)
                .whereLessThan("createdAt", typedCutoff)
                .limit(50)
                .get(Source.SERVER)
                .addOnSuccessListener { snap ->
                    if (!identityLeaseIsValid(lease)) return@addOnSuccessListener
                    snap.documents.forEach {
                        try {
                            processReceiptDoc(it, lease, prune = true)
                        } catch (error: Exception) {
                            traceCloudDelivery("receipt-prune-process-failed", it.id)
                        }
                    }
                }
                .addOnFailureListener { e ->
                    Log.w(TAG, "receipt prune query failed: ${e.javaClass.simpleName}")
                }
        }
    }

    private fun decryptCloudMessage(document: DocumentSnapshot, lease: IdentityNetworkLease?): String? {
        if (!identityLeaseIsValid(lease)) return null
        document.getString("text")?.let { return it }

        val encryptedKey = document.getString("encryptedKey") ?: return null
        val iv = document.getString("iv") ?: return null
        val cipherText = document.getString("cipherText") ?: return null
        val keyAlgorithm = document.getString("keyAlgorithm") ?: EC_KEY_ALGORITHM

        return runCatching {
            decryptMessage(encryptedKey, iv, cipherText, keyAlgorithm)
        }.getOrElse {
            traceCloudDelivery("decrypt-failed", document.id)
            null
        }
    }

    /**
     * ECIES: ephemeral ECDH key agreement + AES-256-GCM.
     * encryptedKey field carries the ephemeral EC public key (X.509 DER, base64).
     */
    private fun encryptMessageFor(text: String, recipientPublicKeyB64: String): EncryptedMessage {
        val kf = KeyFactory.getInstance("EC")
        val recipientPublicKey = kf.generatePublic(X509EncodedKeySpec(b64decode(recipientPublicKeyB64)))

        // Ephemeral keypair — fresh random per message
        val ephemKpg = KeyPairGenerator.getInstance("EC")
        ephemKpg.initialize(ECGenParameterSpec("secp256r1"))
        val ephemKp = ephemKpg.generateKeyPair()

        // ECDH shared secret
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(ephemKp.private)
        ka.doPhase(recipientPublicKey, true)
        val aesKey = SecretKeySpec(sha256(ka.generateSecret()), "AES")

        val iv = ByteArray(AES_GCM_IV_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(AES_MESSAGE_ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(AES_GCM_TAG_BITS, iv))
        val cipherText = cipher.doFinal(text.toByteArray(Charsets.UTF_8))

        return EncryptedMessage(
            encryptedKey = b64(ephemKp.public.encoded), // ephemeral EC public key
            iv = b64(iv),
            cipherText = b64(cipherText),
            keyAlgorithm = EC_KEY_ALGORITHM
        )
    }

    /** ECIES decryption: ECDH with ephemeral public key from sender + AES-256-GCM. */
    private fun decryptMessage(
        encryptedKeyB64: String, // ephemeral EC public key (X.509 DER, base64)
        ivB64: String,
        cipherTextB64: String,
        @Suppress("UNUSED_PARAMETER") keyAlgorithm: String
    ): String {
        check(identityNetworkLifecycle.allowsSensitiveInbound()) { "Identity network is not ready" }
        val kf = KeyFactory.getInstance("EC")
        val ephemPublicKey = kf.generatePublic(X509EncodedKeySpec(b64decode(encryptedKeyB64)))
        val keys = identityDecryptionKeyPairs
        var lastFailure: Throwable? = null
        for (kp in keys) {
            try {
                val ka = KeyAgreement.getInstance("ECDH")
                ka.init(kp.private)
                ka.doPhase(ephemPublicKey, true)
                val aesKey = SecretKeySpec(sha256(ka.generateSecret()), "AES")
                val cipher = Cipher.getInstance(AES_MESSAGE_ALGORITHM)
                cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(AES_GCM_TAG_BITS, b64decode(ivB64)))
                return String(cipher.doFinal(b64decode(cipherTextB64)), Charsets.UTF_8)
            } catch (failure: Throwable) {
                lastFailure = failure
            }
        }
        throw lastFailure ?: IllegalStateException("EC keypair not loaded")
    }

    private fun b64(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun b64decode(value: String): ByteArray =
        Base64.decode(value, Base64.NO_WRAP)

    private fun markMessageSeen(id: String) {
        synchronized(receivedMessageIds) {
            receivedMessageIds.add(id)
            if (receivedMessageIds.size > 500) {
                val excess = receivedMessageIds.size - 500
                val toRemove = receivedMessageIds.take(excess)
                receivedMessageIds.removeAll(toRemove.toSet())
            }
            prefs.edit().putStringSet(KEY_SEEN_MESSAGE_IDS, receivedMessageIds.toSet()).apply()
        }
    }

    private fun hasSeenMessage(id: String): Boolean = synchronized(receivedMessageIds) {
        id in receivedMessageIds
    }

    private fun isCloudMessageDeleted(documentId: String, canonicalMessageId: String): Boolean =
        synchronized(deletedCloudMessageIdsLock) {
            val tombstones = readCloudMessageDeletionTombstones(System.currentTimeMillis()).keys
            cloudMessageDeletionRecorded(documentId, canonicalMessageId, tombstones)
        }

    private fun deleteAfterCloudTombstones(messageIds: Collection<String>, delete: () -> Unit) {
        if (!deleteWithCloudTombstones(messageIds, ::rememberDeletedCloudMessages, delete)) {
            Toast.makeText(this, "Could not save deletion. Try again.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun rememberDeletedCloudMessages(ids: Collection<String>): Boolean =
        synchronized(deletedCloudMessageIdsLock) {
            val now = System.currentTimeMillis()
            // Retention cleanup may run in dry-run mode. Elapsed time cannot prove absence.
            val tombstones = readCloudMessageDeletionTombstones(now).toMutableMap()
            ids.forEach { if (!tombstones.containsKey(it)) tombstones[it] = now }
            val encoded = JSONObject().apply {
                tombstones.forEach { (id, timestamp) -> put(id, timestamp) }
            }
            commitDeliveryStrings(mapOf(KEY_DELETED_CLOUD_MESSAGE_TOMBSTONES to encoded.toString()))
        }
    private fun readCloudMessageDeletionTombstones(nowMillis: Long): Map<String, Long> {
        val tombstones = mutableMapOf<String, Long>()
        val encoded = prefs.getString(KEY_DELETED_CLOUD_MESSAGE_TOMBSTONES, null)
        if (!encoded.isNullOrBlank()) {
            runCatching {
                val json = JSONObject(encoded)
                val keys = json.keys()
                while (keys.hasNext()) {
                    val id = keys.next()
                    val timestamp = json.optLong(id, 0L)
                    if (id.isNotBlank() && timestamp > 0L) tombstones[id] = timestamp
                }
            }
        }
        // Migrate the short-lived StringSet format written by the first version
        // of the deletion marker without allowing those tombstones to expire
        // immediately during an app upgrade.
        val legacy = runCatching {
            prefs.getStringSet(KEY_DELETED_CLOUD_MESSAGE_IDS, emptySet()).orEmpty()
        }.getOrDefault(emptySet())
        legacy.filter { it.isNotBlank() }.forEach {
            if (!tombstones.containsKey(it)) tombstones[it] = nowMillis
        }
        return tombstones
    }

    private fun handleMessagePacket(packet: String, lease: IdentityNetworkLease?) {
        if (!identityLeaseIsValid(lease)) return
        val activeLease = lease ?: return
        when (val parsed = MessagePacketCodec.parse(packet)) {
            is MessagePacket.Ack -> {
                val id = parsed.id
                saveMessageStatus(id, MsgStatus.DELIVERED)
                runOnUiThread { refreshChatDisplay(remoteId) }
            }
            is MessagePacket.Read -> {
                val id = parsed.id
                saveMessageStatus(id, MsgStatus.READ)
                runOnUiThread { refreshChatDisplay(remoteId) }
            }
            is MessagePacket.Text -> {
                val chatId = remoteId.takeIf { it.isNotBlank() } ?: "unknown"
                val author = contactName(chatId)
                if (Thread.currentThread() == mainLooper.thread) {
                    processIncomingTextPacket(packet, parsed.id, chatId, author, activeLease)
                } else {
                    runOnUiThread {
                        if (identityLeaseIsValid(activeLease)) {
                            processIncomingTextPacket(packet, parsed.id, chatId, author, activeLease)
                        }
                    }
                }
            }
            null -> Unit
        }
    }

    /**
     * Replay-protection check. msgId format is `<peerId>-<tsMs>-<seq>` set by
     * [nextMessageId]. Per-peer max (ts, seq) is persisted in encrypted prefs.
     *
     * Pure check: the stored max advances only after durable message persistence.
     */
    private fun isAcceptedByReplayCounter(msgId: String): Boolean {
        val candidate = replayCounterCandidate(msgId) ?: return true
        val stored = prefs.getString(candidate.key, null)
        val (storedTs, storedSeq) = if (stored != null) {
            val sp = stored.split(":")
            (sp.getOrNull(0)?.toLongOrNull() ?: 0L) to (sp.getOrNull(1)?.toIntOrNull() ?: 0)
        } else 0L to 0
        return candidate.timestamp > storedTs ||
            (candidate.timestamp == storedTs && candidate.sequence > storedSeq)
    }

    private data class ReplayCounterCandidate(
        val key: String,
        val timestamp: Long,
        val sequence: Int
    ) {
        val encoded: String get() = "$timestamp:$sequence"
    }

    private fun replayCounterCandidate(msgId: String): ReplayCounterCandidate? {
        val msgParts = msgId.split("-")
        if (msgParts.size < 3) return null
        val peer = msgParts[0]
        val timestamp = msgParts[1].toLongOrNull() ?: return null
        val sequence = msgParts[2].toIntOrNull() ?: return null
        return ReplayCounterCandidate("replay_max_$peer", timestamp, sequence)
    }

    @android.annotation.SuppressLint("ApplySharedPref")
    private fun markIncomingTextCommitted(msgId: String): Boolean {
        // Keep snapshot, disk commit, and in-memory replacement under the same
        // monitor so concurrent cloud seen updates cannot be lost. No UI,
        // DataChannel, or external callback runs while this lock is held.
        return commitIncomingTextMarkerSynchronized(
            monitor = receivedMessageIds,
            messageId = msgId,
            currentSeen = { receivedMessageIds.toSet() },
            commit = { updatedSeen ->
                val editor = prefs.edit().putStringSet(KEY_SEEN_MESSAGE_IDS, updatedSeen)
                replayCounterCandidate(msgId)?.let { candidate ->
                    val stored = prefs.getString(candidate.key, null)
                    val parts = stored?.split(":").orEmpty()
                    val storedTs = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                    val storedSeq = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    val replayMax = if (candidate.timestamp > storedTs ||
                        (candidate.timestamp == storedTs && candidate.sequence > storedSeq)
                    ) {
                        candidate.encoded
                    } else "$storedTs:$storedSeq"
                    editor.putString(candidate.key, replayMax)
                }
                editor.commit()
            },
            replaceSeen = { updatedSeen ->
                receivedMessageIds.clear()
                receivedMessageIds.addAll(updatedSeen)
            }
        )
    }

    private fun processIncomingTextPacket(
        packet: String,
        messageId: String,
        chatId: String,
        author: String,
        lease: IdentityNetworkLease
    ) {
        if (!identityLeaseIsValid(lease)) return
        when (incomingTextMessageProcessor(lease).process(packet, chatId, author)) {
            IncomingTextProcessingResult.REPLAY_REJECTED ->
                Log.d(TAG, "TXT replay rejected: $messageId")
            IncomingTextProcessingResult.PERSISTENCE_FAILED ->
                Log.w(TAG, "TXT persistence failed: $messageId")
            IncomingTextProcessingResult.POST_COMMIT_FAILED ->
                Log.w(TAG, "TXT post-commit marker failed: $messageId")
            IncomingTextProcessingResult.LOOKUP_FAILED ->
                Log.w(TAG, "TXT persisted lookup failed: $messageId")
            else -> Unit
        }
    }

    private fun onIncomingTextPersisted(
        request: IncomingMessagePersistenceRequest,
        lease: IdentityNetworkLease
    ) {
        if (!identityLeaseIsValid(lease)) return
        incomingMsgIds.getOrPut(request.chatId) { mutableListOf() }.add(request.messageId)
        notifyIncomingMessage(request.chatId, request.text)
        if (isChatVisibleToUser(request.chatId)) {
            sendRead(request.messageId)
            incomingMsgIds[request.chatId]?.remove(request.messageId)
        }
    }

    private fun sendRead(id: String) {
        if (!identityNetworkLifecycle.allowsReceiptWrite()) return
        sendMessagePacket(MessagePacketCodec.formatRead(id))
    }

    /** Rebuild chat bubbles — debounced 150ms to batch rapid status-tick updates. */
    private fun refreshChatDisplay(chatId: String) {
        // If chat is not open we still want to refresh the contacts list so the
        // ✓/✓✓ indicator next to the last message preview updates live.
        if (binding.chatScreen.visibility != View.VISIBLE || chatId != remoteId) {
            if (binding.contactListScreen.visibility == View.VISIBLE) {
                runOnUiThread { renderContacts() }
            }
            return
        }
        pendingRefreshJob?.cancel()
        pendingRefreshJob = ioScope.launch {
            delay(150)
            withContext(Dispatchers.Main) {
                if (binding.chatScreen.visibility != View.VISIBLE || chatId != remoteId) return@withContext
                val allLines = splitLogLines(messageLogFor(chatId).toString())
                val query = chatSearchQuery
                val lines = if (query.isBlank()) allLines
                            else allLines.filter { line ->
                                val (_, text) = parseLineAuthorText(line)
                                text.contains(query, ignoreCase = true)
                            }
                renderChatMessages(chatId, lines, if (query.isBlank()) chatDividerLineIndex else -1)
            }
        }
    }

    private fun sendMessagePacket(packet: String): Boolean {
        val channel = messageChannel ?: return false
        if (channel.state() != DataChannel.State.OPEN) return false

        val bytes = packet.toByteArray(Charsets.UTF_8)
        if (bytes.size > 16 * 1024) {
            Log.e(TAG, "sendMessagePacket: packet too large (${bytes.size} bytes), dropping")
            return false
        }
        return channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
    }

    private fun nextMessageId(): String {
        val seq = messageSeqCounter.incrementAndGet()
        return "$localId-${System.currentTimeMillis()}-$seq"
    }

    private fun hasPersistedChatMessage(chatId: String, messageId: String): Boolean =
        synchronized(deliveryCommitLock) {
            splitLogLines(prefs.getString(chatLogKey(chatId), "").orEmpty())
                .any { lineMsgId(it) == messageId }
        }

    /** SharedPreferences can update its memory snapshot even when disk commit fails. */
    private fun commitDeliveryStrings(changes: Map<String, String>): Boolean =
        synchronized(deliveryCommitLock) {
            val original = changes.keys.associateWith { prefs.getString(it, null) }
            val editor = prefs.edit()
            changes.forEach { (key, value) -> editor.putString(key, value) }
            if (editor.commit()) return@synchronized true
            val rollback = prefs.edit()
            original.forEach { (key, value) -> rollback.putString(key, value) }
            rollback.apply()
            false
        }

    private fun appendMessage(chatId: String, author: String, text: String, msgId: String? = null,
                                replyToMsgId: String? = null, requireCommit: Boolean = false,
                                pendingFanout: String? = null): Boolean {
        // Last-line defence: blank/whitespace text must never reach the chat log.
        // Photo bubbles arrive as "[PHOTO:path]" which is not blank, so this is safe.
        if (text.isBlank()) return false
        val update: () -> Boolean = update@{
            val log = messageLogFor(chatId)
            val originalLength = log.length
            val authorField = if (msgId != null) StructuredChatEntry.authorField(author, msgId) else author
            // Escape real newlines in text so multi-line messages occupy exactly one log entry.
            //   (Unicode Line Separator) is visually invisible in normal text but safe here.
            val safeText = text.replace('\n', ' ')
            log.append(authorField).append(": ").append(safeText).append('\t').append(System.currentTimeMillis()).append('\n')
            val changes = mutableMapOf(chatLogKey(chatId) to log.toString())
            if (msgId != null && replyToMsgId != null) changes["$KEY_REPLY_PREFIX$msgId"] = replyToMsgId
            if (pendingFanout != null) changes[KEY_GROUP_FANOUT_QUEUE] = pendingFanout
            val persisted = if (requireCommit) commitDeliveryStrings(changes) else {
                val editor = prefs.edit()
                changes.forEach { (key, value) -> editor.putString(key, value) }
                editor.apply()
                true
            }
            if (!persisted) {
                log.setLength(originalLength)
                return@update false
            }
            if (binding.chatScreen.visibility == View.VISIBLE && chatId == remoteId) {
                val lines = splitLogLines(log.toString())
                if (isChatVisibleToUser(chatId)) {
                    prefs.edit().putInt("$KEY_CHAT_READ_PREFIX$chatId", lines.size).apply()
                }
                renderChatMessages(chatId, lines, chatDividerLineIndex)
                binding.messagesScroll.post { binding.messagesScroll.fullScroll(View.FOCUS_DOWN) }
            }
            updateUnreadBadge()
            // If user is on the contacts list, refresh it live so blue dots update immediately
            if (binding.contactListScreen.visibility == View.VISIBLE) {
                renderContacts()
            }
            true
        }
        return if (Thread.currentThread() == mainLooper.thread) {
            update()
        } else {
            runOnUiThread { update() }
            true
        }
    }

    // ─── Chat bubble rendering ────────────────────────────────────────────────

    private var chatDividerView: View? = null
    private var pendingRefreshJob: Job? = null

    /**
     * Persist msgId→status to SharedPreferences AND update in-memory map.
     * Use this instead of direct messageStatuses[id] = ... assignment.
     */
    private fun saveMessageStatus(msgId: String, status: MsgStatus, requireCommit: Boolean = false): Boolean =
        synchronized(messageStatuses) {
            val current = getMessageStatus(msgId)
            val updated = maxOf(current ?: status, status)
            if (current == updated && !requireCommit) return@synchronized true
            val key = "mst_$msgId"
            if (requireCommit) {
                if (!commitDeliveryStrings(mapOf(key to updated.name))) return@synchronized false
            } else {
                prefs.edit().putString(key, updated.name).apply()
            }
            messageStatuses[msgId] = updated
            true
        }

    /**
     * Look up status for msgId: in-memory first, then SharedPreferences (lazy load).
     * Returns null only if msgId has no status recorded anywhere.
     */
    private fun getMessageStatus(msgId: String): MsgStatus? {
        messageStatuses[msgId]?.let { return it }
        val stored = prefs.getString("mst_$msgId", null) ?: return null
        val status = runCatching { MsgStatus.valueOf(stored) }.getOrNull() ?: return null
        messageStatuses[msgId] = status  // cache for this session
        return status
    }

    /**
     * Fan-out group send: encrypt the same plaintext under each member's pubkey
     * (sender excluded), write a /messages doc per recipient with a shared
     * `groupId` field. Receivers route the message into the group chat instead
     * of the 1:1 chat by looking at `groupId`.
     *
     * Same outgoing msgId is reused across the fan-out so the sender sees only
     * one bubble in their own chat log.
     */
    private fun sendGroupMessage(groupId: String, text: String) {
        if (!identityReadyForSend()) return
        firestoreOrWarn() ?: return
        val members = groupMembers(groupId).filterTo(linkedSetOf()) { it != localId }
        if (members.isEmpty()) {
            Toast.makeText(this, "Group has no other members", Toast.LENGTH_SHORT).show()
            return
        }
        val msgId = nextMessageId()
        val replyTo = replyingToMsgId
        val queue = readGroupFanout() ?: run {
            composerFeedback = R.string.message_send_failed
            return
        }
        val pending = PendingGroupFanout(localId, groupId, msgId, text, replyTo, members)
        if (!appendMessage(groupId, "Me", text, msgId, replyToMsgId = replyTo, requireCommit = true,
                pendingFanout = GroupFanoutQueue.encode(queue + pending))) {
            traceCloudDelivery("group-queue-commit-failed", msgId)
            composerFeedback = R.string.message_send_failed
            return
        }
        cancelReply()
        binding.messageInput.text?.clear()
        traceCloudDelivery("group-queue-committed", msgId)
        composerFeedback = R.string.group_message_queued
    }

    private fun readGroupFanout(): List<PendingGroupFanout>? =
        runCatching { GroupFanoutQueue.decode(prefs.getString(KEY_GROUP_FANOUT_QUEUE, null)) }
            .onFailure { Log.w(TAG, "could not read group delivery queue") }
            .getOrNull()

    private fun confirmGroupFanout(groupId: String?, messageId: String, documentId: String, recipient: String): Boolean {
        val rows = readGroupFanout() ?: return false
        val updated = GroupFanoutQueue.confirm(rows, localId, groupId, messageId, documentId, recipient)
        if (updated == rows) return true
        val changes = mutableMapOf(KEY_GROUP_FANOUT_QUEUE to GroupFanoutQueue.encode(updated))
        if (!commitDeliveryStrings(changes)) return false
        groupRetryAfter.remove(documentId)
        return true
    }

    private suspend fun retryGroupFanout(lease: IdentityNetworkLease?, scope: CoroutineScope) =
        withContext(Dispatchers.Main) {
            if (!identityLeaseIsValid(lease)) return@withContext
            val firestore = db ?: return@withContext
            val rows = readGroupFanout() ?: return@withContext
            val now = android.os.SystemClock.elapsedRealtime()
            for (row in rows) {
                if (row.sender != localId) continue
                for (recipient in row.recipients) {
                    if (groupWritesInFlight.size >= 8) return@withContext
                    val id = row.documentId(recipient)
                    if ((groupRetryAfter[id] ?: 0L) > now || !groupWritesInFlight.add(id)) continue
                    scope.launch(Dispatchers.Main, start = CoroutineStart.UNDISPATCHED) {
                        try {
                            if (!identityLeaseIsValid(lease)) return@launch
                            traceCloudDelivery("group-attempt", id)
                            val user = firestore.collection("users").document(recipient).get(Source.SERVER).await()
                            val key = user.getString("messagePublicKey")?.takeIf(String::isNotBlank)
                                ?: error("recipient key unavailable")
                            val encrypted = withContext(Dispatchers.IO) { encryptMessageFor(row.text, key) }
                            if (!identityLeaseIsValid(lease)) return@launch
                            if (readGroupFanout()?.none { it.messageId == row.messageId && recipient in it.recipients } != false) {
                                return@launch
                            }
                            val message = mutableMapOf<String, Any>(
                                "from" to row.sender, "to" to recipient, "canonicalMessageId" to row.messageId,
                                "groupId" to row.group, "groupDocId" to row.group.removePrefix(GROUP_ID_PREFIX),
                                "encryptedKey" to encrypted.encryptedKey, "iv" to encrypted.iv,
                                "cipherText" to encrypted.cipherText, "messageAlgorithm" to AES_MESSAGE_ALGORITHM,
                                "keyAlgorithm" to encrypted.keyAlgorithm,
                                "createdAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
                            )
                            row.replyTo?.let { message["replyTo"] = it }
                            firestore.collection("messages").document(id).set(message).await()
                            if (!identityLeaseIsValid(lease)) return@launch
                            if (confirmGroupFanout(row.group, row.messageId, id, recipient)) {
                                saveMessageStatus(row.messageId, MsgStatus.SENT)
                                traceCloudDelivery("group-confirmed", id)
                                if (remoteId == row.group) {
                                    val remaining = readGroupFanout()?.firstOrNull { it.messageId == row.messageId }
                                    binding.chatStatus.text = if (remaining == null) "Group delivery sent"
                                        else "Group delivery pending for ${remaining.recipients.size} members"
                                }
                            } else {
                                deferGroupRetry(id)
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            if (identityLeaseIsValid(lease)) deferGroupRetry(id)
                        } finally {
                            groupWritesInFlight.remove(id)
                        }
                    }
                }
            }
        }

    private fun deferGroupRetry(documentId: String) {
        traceCloudDelivery("group-retry-pending", documentId)
        groupRetryAfter[documentId] = android.os.SystemClock.elapsedRealtime() + 60_000L
    }

    /** Look up the msgId this message is a reply to, or null. */
    private fun getReplyTarget(msgId: String?): String? {
        if (msgId.isNullOrBlank()) return null
        return prefs.getString("$KEY_REPLY_PREFIX$msgId", null)
    }

    /**
     * Find the rendered body of a previously sent/received message by its msgId
     * inside the given chat's log. Used to build the small preview shown above
     * a reply bubble.
     */
    private fun lookupMessagePreview(chatId: String, targetMsgId: String): String? {
        val lines = splitLogLines(messageLogFor(chatId).toString())
        for (line in lines) {
            if (lineMsgId(line) == targetMsgId) {
                val (_, body) = parseLineAuthorText(line)
                return when {
                    body.startsWith("[PHOTO:") -> "📷 Photo"
                    body.startsWith("[PHOTO_PENDING:") -> "📷 Photo"
                    body.startsWith("[PHOTO_FAILED:") -> "📷 Photo"
                    else -> body.take(60)
                }
            }
        }
        return null
    }

    // ─── Group chats ──────────────────────────────────────────────────────────

    private fun savedGroupIds(): Set<String> =
        prefs.getStringSet(KEY_GROUP_IDS, emptySet()).orEmpty()

    private fun isGroup(id: String): Boolean = id.startsWith(GROUP_ID_PREFIX)

    private fun groupName(id: String): String =
        prefs.getString("$KEY_GROUP_NAME_PREFIX$id", null)?.takeIf { it.isNotBlank() } ?: id

    private fun groupMembers(id: String): List<String> {
        val csv = prefs.getString("$KEY_GROUP_MEMBERS_PREFIX$id", null) ?: return emptyList()
        return csv.split(",").filter { it.isNotBlank() }
    }

    private fun groupAdmin(id: String): String? =
        prefs.getString("$KEY_GROUP_ADMIN_PREFIX$id", null)

    /**
     * Show a dialog: group name + checkbox list of saved contacts.
     * Creator becomes the admin and is auto-added to members.
     */
    private fun showNewGroupDialog() {
        if (!identityReadyForSend()) return
        val contacts = savedContactIds().sortedBy { contactName(it).lowercase(Locale.US) }
        if (contacts.isEmpty()) {
            Toast.makeText(this, "Add some contacts first", Toast.LENGTH_SHORT).show()
            return
        }
        val dp = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0)
        }
        val nameInput = EditText(this).apply {
            hint = "Group name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            maxLines = 1
        }
        container.addView(nameInput)
        container.addView(android.widget.TextView(this).apply {
            text = "Members"
            setPadding(0, (12 * dp).toInt(), 0, (4 * dp).toInt())
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
        })
        val checkboxes = contacts.map { id ->
            android.widget.CheckBox(this).apply {
                text = contactName(id)
                tag = id
            }
        }
        checkboxes.forEach { container.addView(it) }

        val dialog = AlertDialog.Builder(this)
            .setTitle("New group")
            .setView(android.widget.ScrollView(this).apply { addView(container) })
            .setPositiveButton("Create", null)
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = nameInput.text.toString().trim().ifBlank { "Untitled" }
            val selected = checkboxes.filter { it.isChecked }.map { it.tag as String }
            val members = (selected + localId).distinct()
            if (selected.isEmpty()) {
                Toast.makeText(this, "Pick at least one member", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!InteractionValidation.isGroupInputValid(name, members, localId)) {
                nameInput.error = getString(R.string.group_input_invalid)
                return@setOnClickListener
            }
            if (!identityReadyForSend()) return@setOnClickListener
            val rawId = java.util.UUID.randomUUID().toString().take(12).uppercase(Locale.US)
            val groupId = "$GROUP_ID_PREFIX$rawId"
            dialog.dismiss()
            saveGroup(groupId, name, members, localId) {
                renderContacts()
                if (binding.contactListScreen.visibility == View.VISIBLE) openChat(groupId)
            }
        }
    }

    /**
     * Pull group metadata from /groups/{rawId} and persist locally, then start
     * a snapshot listener so future admin edits (rename, member add/remove)
     * propagate to this device.
     */
    private fun discoverGroup(groupId: String) {
        val lease = captureIdentityLease() ?: return
        val rawId = groupId.removePrefix(GROUP_ID_PREFIX)
        db?.collection("groups")?.document(rawId)?.get()
            ?.addOnSuccessListener { snap ->
                if (!identityLeaseIsValid(lease)) return@addOnSuccessListener
                val name = snap.getString("name") ?: return@addOnSuccessListener
                @Suppress("UNCHECKED_CAST")
                val members = (snap.get("members") as? List<String>) ?: return@addOnSuccessListener
                val adminId = snap.getString("adminId") ?: return@addOnSuccessListener
                if (!identityLeaseIsValid(lease)) return@addOnSuccessListener
                // Persist locally without re-writing to /groups (the doc already exists).
                prefs.edit()
                    .putStringSet(KEY_GROUP_IDS, savedGroupIds() + groupId)
                    .putString("$KEY_GROUP_NAME_PREFIX$groupId", name)
                    .putString("$KEY_GROUP_MEMBERS_PREFIX$groupId", members.joinToString(","))
                    .putString("$KEY_GROUP_ADMIN_PREFIX$groupId", adminId)
                    .apply()
                listenToGroup(groupId)
                runOnUiThread {
                    if (!identityLeaseIsValid(lease)) return@runOnUiThread
                    if (binding.contactListScreen.visibility == View.VISIBLE) renderContacts()
                }
            }
            ?.addOnFailureListener { e -> Log.w(TAG, "discoverGroup($groupId) failed: ${e.message}") }
    }

    private val groupListeners = mutableMapOf<String, ListenerRegistration>()

    /** Subscribe to admin-driven edits on /groups/{rawId}. Idempotent. */
    private fun listenToGroup(groupId: String) {
        val lease = captureIdentityLease() ?: return
        if (groupListeners.containsKey(groupId)) return
        val rawId = groupId.removePrefix(GROUP_ID_PREFIX)
        val reg = db?.collection("groups")?.document(rawId)
            ?.addSnapshotListener { snap, error ->
                if (!identityLeaseIsValid(lease)) return@addSnapshotListener
                if (error != null) {
                    if (error.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                        // Rules hide both removed groups and transiently unauthorized reads.
                        // Preserve local history until the trusted callable confirms removal.
                        confirmGroupMembershipAfterDenied(groupId, lease)
                    } else {
                        Log.w(TAG, "group listener failed groupId=$groupId: ${error.message}")
                    }
                    return@addSnapshotListener
                }
                snap ?: return@addSnapshotListener
                if (!snap.exists()) {
                    // Offline/cache misses are not authoritative. Confirm via Admin callable.
                    confirmGroupMembershipAfterDenied(groupId, lease)
                    return@addSnapshotListener
                }
                val name = snap.getString("name") ?: return@addSnapshotListener
                @Suppress("UNCHECKED_CAST")
                val members = (snap.get("members") as? List<String>) ?: return@addSnapshotListener
                val adminId = snap.getString("adminId") ?: return@addSnapshotListener
                if (!identityLeaseIsValid(lease)) return@addSnapshotListener
                // If we were removed by admin, treat as forced leave.
                if (localId !in members) {
                    leaveGroupLocally(groupId)
                    return@addSnapshotListener
                }
                prefs.edit()
                    .putString("$KEY_GROUP_NAME_PREFIX$groupId", name)
                    .putString("$KEY_GROUP_MEMBERS_PREFIX$groupId", members.joinToString(","))
                    .putString("$KEY_GROUP_ADMIN_PREFIX$groupId", adminId)
                    .apply()
                runOnUiThread {
                    if (!identityLeaseIsValid(lease)) return@runOnUiThread
                    if (remoteId == groupId) {
                        binding.chatTitle.text = "👥 $name"
                        binding.chatPeerId.text = "${members.size} members"
                    }
                    if (binding.contactListScreen.visibility == View.VISIBLE) renderContacts()
                }
            } ?: return
        groupListeners[groupId] = reg
    }

    private fun confirmGroupMembershipAfterDenied(groupId: String, lease: IdentityNetworkLease) {
        groupListeners.remove(groupId)?.remove()
        val rawId = groupId.removePrefix(GROUP_ID_PREFIX)
        com.google.firebase.functions.FirebaseFunctions.getInstance()
            .getHttpsCallable("confirmGroupMembership").call(mapOf("groupId" to rawId))
            .addOnSuccessListener { response ->
                if (!identityLeaseIsValid(lease)) return@addOnSuccessListener
                val data = response.data as? Map<*, *>
                val exists = data?.get("exists") as? Boolean
                val member = data?.get("member") as? Boolean
                if (GroupMembershipConfirmationPolicy.shouldRemove(true, exists, member)) {
                    leaveGroupLocally(groupId)
                } else {
                    scheduleGroupListenerRetry(groupId, lease)
                }
            }
            .addOnFailureListener { error ->
                if (!identityLeaseIsValid(lease)) return@addOnFailureListener
                Log.w(TAG, "membership confirmation unavailable groupId=$groupId: ${error.message}")
                scheduleGroupListenerRetry(groupId, lease)
            }
    }

    private fun scheduleGroupListenerRetry(groupId: String, lease: IdentityNetworkLease) {
        android.os.Handler(mainLooper).postDelayed({
            if (identityLeaseIsValid(lease) && groupId in savedGroupIds() &&
                !groupListeners.containsKey(groupId)) {
                listenToGroup(groupId)
            }
        }, GROUP_MEMBERSHIP_RETRY_MS)
    }

    /** Drop a group from local storage (member kicked, admin deleted, or self-leave). */
    private fun leaveGroupLocally(groupId: String) {
        val ids = splitLogLines(messageLogFor(groupId).toString()).mapNotNull(::lineMsgId)
        deleteAfterCloudTombstones(ids) {
            groupListeners.remove(groupId)?.remove()
            prefs.edit()
                .putStringSet(KEY_GROUP_IDS, savedGroupIds() - groupId)
                .remove("$KEY_GROUP_NAME_PREFIX$groupId")
                .remove("$KEY_GROUP_MEMBERS_PREFIX$groupId")
                .remove("$KEY_GROUP_ADMIN_PREFIX$groupId")
                .remove(chatLogKey(groupId))
                .remove("$KEY_CHAT_READ_PREFIX$groupId")
                .apply()
            messageLogs.remove(groupId)
            runOnUiThread {
                if (remoteId == groupId) {
                    remoteId = ""
                    showContactList()
                } else {
                    renderContacts()
                }
            }
        }
    }

    /** Admin-only: validate and update the group through the trusted callable. */
    private fun updateGroupMembers(groupId: String, newMembers: List<String>, newName: String? = null) {
        if (!identityReadyForSend()) return
        val lease = captureIdentityLease() ?: return
        val rawId = groupId.removePrefix(GROUP_ID_PREFIX)
        val data = mapOf(
            "groupId" to rawId,
            "members" to newMembers,
            "name" to (newName ?: groupName(groupId))
        )
        com.google.firebase.functions.FirebaseFunctions.getInstance()
            .getHttpsCallable("upsertGroup").call(data)
            .addOnFailureListener { e ->
                runOnUiThread {
                    if (!identityLeaseIsValid(lease)) return@runOnUiThread
                    Toast.makeText(this, "Update failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
    }

    /** Self-leave: remove self from group's member list, then drop locally. */
    private fun leaveGroup(groupId: String) {
        if (!identityReadyForSend()) return
        val lease = captureIdentityLease() ?: return
        val rawId = groupId.removePrefix(GROUP_ID_PREFIX)
        val adminId = groupAdmin(groupId)
        val callable = if (adminId == localId) "deleteGroup" else "leaveGroup"
        com.google.firebase.functions.FirebaseFunctions.getInstance()
            .getHttpsCallable(callable).call(mapOf("groupId" to rawId))
            .addOnSuccessListener {
                if (identityLeaseIsValid(lease)) leaveGroupLocally(groupId)
            }
            .addOnFailureListener { error ->
                Log.w(TAG, "$callable failed groupId=$groupId: ${error.message}")
                runOnUiThread {
                    if (!identityLeaseIsValid(lease)) return@runOnUiThread
                    Toast.makeText(this, "Could not leave group: ${error.message}", Toast.LENGTH_SHORT).show()
                }
            }
    }

    private fun showGroupInfo(groupId: String) {
        val name = groupName(groupId)
        val members = groupMembers(groupId)
        val adminId = groupAdmin(groupId)
        val isAdmin = adminId == localId

        val dp = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0)
        }
        container.addView(android.widget.TextView(this).apply {
            text = "Members (${members.size})"
            setPadding(0, 0, 0, (8 * dp).toInt())
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
        })
        members.forEach { mid ->
            val label = when {
                mid == localId -> "${contactName(mid)} (you)"
                mid == adminId -> "${contactName(mid)} (admin)"
                else -> contactName(mid)
            }
            container.addView(android.widget.TextView(this).apply {
                text = "• $label"
                setPadding(0, (3 * dp).toInt(), 0, (3 * dp).toInt())
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            })
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("👥 $name")
            .setView(android.widget.ScrollView(this).apply { addView(container) })
        if (isAdmin) {
            builder.setPositiveButton("Manage") { _, _ -> showGroupManageDialog(groupId) }
        }
        builder.setNeutralButton(if (isAdmin) "Delete group" else "Leave group") { _, _ ->
            AlertDialog.Builder(this)
                .setMessage(if (isAdmin) "Delete \"$name\" for everyone?" else "Leave \"$name\"?")
                .setPositiveButton(if (isAdmin) "Delete" else "Leave") { _, _ -> leaveGroup(groupId) }
                .setNegativeButton("Cancel", null)
                .show()
        }
        builder.setNegativeButton("Close", null)
        builder.show()
    }

    /** Admin-only: rename + manage member roster. */
    private fun showGroupManageDialog(groupId: String) {
        val currentMembers = groupMembers(groupId)
        val candidates = InteractionValidation.groupCandidates(currentMembers, savedContactIds(), localId)
            .sortedBy { contactName(it).lowercase(Locale.US) }
        val dp = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0)
        }
        val nameInput = EditText(this).apply {
            setText(groupName(groupId))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            maxLines = 1
        }
        container.addView(nameInput)
        container.addView(android.widget.TextView(this).apply {
            text = "Members"
            setPadding(0, (12 * dp).toInt(), 0, (4 * dp).toInt())
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
        })
        val checkboxes = candidates.map { id ->
            android.widget.CheckBox(this).apply {
                text = contactName(id)
                tag = id
                isChecked = id in currentMembers
            }
        }
        checkboxes.forEach { container.addView(it) }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Manage group")
            .setView(android.widget.ScrollView(this).apply { addView(container) })
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = nameInput.text.toString().trim().ifBlank { groupName(groupId) }
            val selected = checkboxes.filter { it.isChecked }.map { it.tag as String }
            val members = (selected + localId).distinct()
            if (!InteractionValidation.isGroupInputValid(name, members, localId)) {
                nameInput.error = getString(R.string.group_input_invalid)
                return@setOnClickListener
            }
            if (!identityReadyForSend()) return@setOnClickListener
            dialog.dismiss()
            updateGroupMembers(groupId, members, newName = name)
        }
    }

    /** Create remotely first; only confirmed groups may enter local storage/UI. */
    private fun saveGroup(
        id: String,
        name: String,
        members: List<String>,
        adminId: String,
        onSaved: () -> Unit
    ) {
        if (!identityReadyForSend()) return
        val lease = captureIdentityLease() ?: return
        val rawId = id.removePrefix(GROUP_ID_PREFIX)
        com.google.firebase.functions.FirebaseFunctions.getInstance()
            .getHttpsCallable("upsertGroup").call(
            mapOf(
                "groupId" to rawId,
                "name" to name,
                "members" to members
            )
        ).addOnSuccessListener {
            if (!identityLeaseIsValid(lease) ||
                !GroupCreationPersistencePolicy.shouldPersist(serverConfirmed = true)) {
                return@addOnSuccessListener
            }
            val persisted = prefs.edit()
                .putStringSet(KEY_GROUP_IDS, savedGroupIds() + id)
                .putString("$KEY_GROUP_NAME_PREFIX$id", name)
                .putString("$KEY_GROUP_MEMBERS_PREFIX$id", members.joinToString(","))
                .putString("$KEY_GROUP_ADMIN_PREFIX$id", adminId)
                .commit()
            if (!persisted) {
                Log.w(TAG, "group local persistence failed after server create id=$id")
                return@addOnSuccessListener
            }
            listenToGroup(id)
            onSaved()
        }.addOnFailureListener { e ->
            Log.w(TAG, "group write failed: ${e.message}")
            if (identityLeaseIsValid(lease) &&
                !GroupCreationPersistencePolicy.shouldPersist(serverConfirmed = false)) {
                Toast.makeText(this, "Could not create group: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Bring up all snapshot listeners for groups we already know about. */
    private fun resumeAllGroupListeners() {
        savedGroupIds().forEach { gid -> listenToGroup(gid) }
    }

    private fun formatMessageTime(epochMs: Long): String {
        if (epochMs == 0L) return ""
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = epochMs
        return "%02d:%02d".format(
            cal.get(java.util.Calendar.HOUR_OF_DAY),
            cal.get(java.util.Calendar.MINUTE)
        )
    }

    private fun renderChatMessages(chatId: String, lines: List<String>, dividerAt: Int) {
        binding.messagesContainer.removeAllViews()
        chatDividerView = null
        if (lines.isEmpty()) return

        val timestamps = lines.map { lineTimestamp(it) }
        // Determine which lines show timestamp: last in each consecutive same-minute group
        val showTime = Array<String?>(lines.size) { null }
        for (i in lines.indices) {
            val ts = timestamps[i]
            if (ts == 0L) continue
            val nextTs = timestamps.getOrElse(i + 1) { 0L }
            val thisMin = ts / 60_000
            val nextMin = if (nextTs != 0L) nextTs / 60_000 else -1L
            if (thisMin != nextMin) showTime[i] = formatMessageTime(ts)
        }

        lines.forEachIndexed { i, line ->
            if (i == dividerAt && dividerAt >= 0) {
                val dv = createMsgDividerView()
                chatDividerView = dv
                binding.messagesContainer.addView(dv)
            }
            val (author, text) = parseLineAuthorText(line)
            val isOutgoing = author == "Me"
            val ts = showTime[i]
            val status: MsgStatus? = if (isOutgoing) {
                // Prefer msgId embedded in log line (new format: "Me|{msgId}: ...")
                val embeddedId = lineMsgId(line)
                if (embeddedId != null) {
                    getMessageStatus(embeddedId) ?: MsgStatus.SENT  // at minimum show ✓
                } else {
                    // Legacy log line without embedded msgId — no status tracking possible
                    MsgStatus.SENT
                }
            } else null

            val lineTs = lineTimestamp(line)
            val lineMsgId = lineMsgId(line)
            val onLongClick: () -> Unit = { showMessageContextMenu(chatId, lineTs, text, isOutgoing, lineMsgId) }
            val replyPreview = lineMsgId?.let { getReplyTarget(it) }?.let { lookupMessagePreview(chatId, it) }
            // Group chats: show sender name above incoming bubbles so readers
            // can tell members apart.
            val senderLabel = if (!isOutgoing && isGroup(chatId)) author.takeIf { it.isNotBlank() } else null
            binding.messagesContainer.addView(
                when {
                    text.startsWith("[PHOTO:") && text.endsWith("]") -> {
                        createPhotoBubble(text.removePrefix("[PHOTO:").removeSuffix("]"), isOutgoing, ts, onLongClick)
                    }
                    text.startsWith("[PHOTO_PENDING:") && text.endsWith("]") -> {
                        // path|tid format — drop the |tid suffix for rendering
                        val body = text.removePrefix("[PHOTO_PENDING:").removeSuffix("]")
                        val path = body.substringBefore('|')
                        createPhotoBubble(path, isOutgoing, ts, onLongClick, photoState = PhotoState.PENDING)
                    }
                    text.startsWith("[PHOTO_FAILED:") && text.endsWith("]") -> {
                        val path = text.removePrefix("[PHOTO_FAILED:").removeSuffix("]")
                        createPhotoBubble(path, isOutgoing, ts, onLongClick, photoState = PhotoState.FAILED)
                    }
                    else -> {
                        createTextBubble(text, isOutgoing, ts, status, onLongClick,
                            replyPreview = replyPreview, senderLabel = senderLabel)
                    }
                }
            )
        }
    }

    private fun createTextBubble(text: String, isOutgoing: Boolean, time: String?, status: MsgStatus?,
                                  onLongClick: (() -> Unit)? = null,
                                  replyPreview: String? = null,
                                  senderLabel: String? = null): android.view.View {
        val dp = resources.displayMetrics.density

        val bubbleLayout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(
                this@MainActivity,
                if (isOutgoing) R.drawable.bg_bubble_out else R.drawable.bg_bubble_in
            )
            val pad = (14 * dp).toInt()
            val padV = (10 * dp).toInt()
            setPadding(pad, padV, pad, padV)

            // Group chats: show sender's name above the message for incoming bubbles.
            if (senderLabel != null) {
                addView(android.widget.TextView(this@MainActivity).apply {
                    this.text = senderLabel
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent))
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(0, 0, 0, (2 * dp).toInt())
                })
            }

            // Reply preview: tiny quoted block above message body.
            if (replyPreview != null) {
                addView(android.widget.LinearLayout(this@MainActivity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_reply_quote)
                    setPadding((8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt())
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (4 * dp).toInt() }

                    addView(android.view.View(this@MainActivity).apply {
                        layoutParams = android.widget.LinearLayout.LayoutParams((3 * dp).toInt(), android.widget.LinearLayout.LayoutParams.MATCH_PARENT)
                            .apply { rightMargin = (6 * dp).toInt() }
                        setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.accent))
                    })
                    addView(android.widget.TextView(this@MainActivity).apply {
                        this.text = replyPreview
                        textSize = 12f
                        setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                        maxLines = 2
                    })
                })
            }

            addView(android.widget.TextView(this@MainActivity).apply {
                this.text = text
                textSize = 16f
                setLineSpacing(2 * dp, 1f)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            })

            // Time + status on a compact bottom-right row (Telegram-style).
            if (time != null || status != null) {
                addView(android.widget.LinearLayout(this@MainActivity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (2 * dp).toInt() }

                    if (time != null) {
                        addView(android.widget.TextView(this@MainActivity).apply {
                            this.text = time
                            textSize = 11f
                            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_metadata))
                            includeFontPadding = false
                        })
                    }
                    if (status != null) {
                        val gray = ContextCompat.getColor(this@MainActivity, R.color.text_metadata)
                        val blue = ContextCompat.getColor(this@MainActivity, R.color.accent)
                        val (mark, color) = when (status) {
                            MsgStatus.SENT      -> "✓"  to gray
                            MsgStatus.DELIVERED -> "✓✓" to gray
                            MsgStatus.READ      -> "✓✓" to blue
                        }
                        addView(android.widget.TextView(this@MainActivity).apply {
                            this.text = mark
                            textSize = 11f
                            setTextColor(color)
                            includeFontPadding = false
                            // Compact double-tick via negative letter-spacing (overlap effect).
                            letterSpacing = -0.18f
                            setPadding((4 * dp).toInt(), 0, 0, 0)
                            setTypeface(typeface, android.graphics.Typeface.BOLD)
                        })
                    }
                })
            }
            if (onLongClick != null) {
                isLongClickable = true
                setOnLongClickListener { onLongClick(); true }
            }
        }

        return android.widget.FrameLayout(this).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (5 * dp).toInt()
                bottomMargin = (5 * dp).toInt()
            }
            addView(bubbleLayout, android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (isOutgoing) android.view.Gravity.END else android.view.Gravity.START
                marginStart = if (isOutgoing) (36 * dp).toInt() else 0
                marginEnd = if (isOutgoing) 0 else (36 * dp).toInt()
            })
        }
    }

    private fun createPhotoBubble(path: String, isOutgoing: Boolean, time: String?,
                                   onLongClick: (() -> Unit)? = null,
                                   photoState: PhotoState = PhotoState.OK): android.view.View {
        val dp = resources.displayMetrics.density
        val maxPx = (220 * dp).toInt()
        val file = java.io.File(path)

        // File missing — show placeholder text bubble instead of empty photo bubble
        if (!file.exists()) {
            val placeholder = when (photoState) {
                PhotoState.PENDING -> "⏳ Sending photo..."
                PhotoState.FAILED  -> "⚠️ Photo not delivered"
                PhotoState.OK      -> "📷 Photo unavailable"
            }
            return createTextBubble(placeholder, isOutgoing, time, null, onLongClick)
        }

        val imgView = android.widget.ImageView(this).apply {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(path, opts)
            val sample = maxOf(1, opts.outWidth / maxPx)
            val bmp = android.graphics.BitmapFactory.decodeFile(
                path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            )
            setImageBitmap(bmp)
            scaleType = android.widget.ImageView.ScaleType.FIT_START
            adjustViewBounds = true
            maxWidth = maxPx
            setOnClickListener { showFullScreenPhoto(path) }
            // Dim image while transfer is in-flight or after failure.
            when (photoState) {
                PhotoState.PENDING -> alpha = 0.5f
                PhotoState.FAILED  -> alpha = 0.4f
                PhotoState.OK      -> { /* default */ }
            }
        }

        val bubbleLayout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(
                this@MainActivity,
                if (isOutgoing) R.drawable.bg_bubble_out else R.drawable.bg_bubble_in
            )
            val pad = (6 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            addView(imgView)
            // Status overlay below the image for non-OK states.
            if (photoState != PhotoState.OK) {
                addView(android.widget.TextView(this@MainActivity).apply {
                    this.text = when (photoState) {
                        PhotoState.PENDING -> "⏳ Sending..."
                        PhotoState.FAILED  -> "⚠️ Not delivered"
                        PhotoState.OK      -> ""
                    }
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(this@MainActivity,
                        if (photoState == PhotoState.FAILED) R.color.danger else R.color.text_metadata))
                    gravity = android.view.Gravity.END
                    setPadding(0, (2 * dp).toInt(), 0, 0)
                })
            }
            if (time != null) {
                addView(android.widget.TextView(this@MainActivity).apply {
                    this.text = time
                    textSize = 11f
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_metadata))
                    gravity = android.view.Gravity.END
                    setPadding(0, (2 * dp).toInt(), 0, 0)
                })
            }
            if (onLongClick != null) {
                isLongClickable = true
                setOnLongClickListener { onLongClick(); true }
            }
        }

        return android.widget.FrameLayout(this).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (5 * dp).toInt()
                bottomMargin = (5 * dp).toInt()
            }
            addView(bubbleLayout, android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (isOutgoing) android.view.Gravity.END else android.view.Gravity.START
                marginStart = if (isOutgoing) (36 * dp).toInt() else 0
                marginEnd = if (isOutgoing) 0 else (36 * dp).toInt()
            })
        }
    }

    private fun createMsgDividerView(): android.view.View {
        val dp = resources.displayMetrics.density
        return android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (10 * dp).toInt()
                bottomMargin = (10 * dp).toInt()
            }
            addView(android.view.View(this@MainActivity).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(0, (1 * dp).toInt(), 1f).apply {
                    rightMargin = (8 * dp).toInt()
                }
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.line))
            })
            addView(android.widget.TextView(this@MainActivity).apply {
                text = "New messages"
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            })
            addView(android.view.View(this@MainActivity).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(0, (1 * dp).toInt(), 1f).apply {
                    leftMargin = (8 * dp).toInt()
                }
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.line))
            })
        }
    }

    // ─── End Chat bubble rendering ────────────────────────────────────────────

    // ─── Contact context menu (long-press) ───────────────────────────────────

    private fun showContactContextMenu(id: String) {
        if (isGroup(id)) {
            showGroupInfo(id)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(contactName(id))
            .setItems(arrayOf("Edit name", "Delete contact")) { _, which ->
                when (which) {
                    0 -> showRenameContactDialog(id)
                    1 -> showDeleteContactDialog(id)
                }
            }
            .show()
    }

    private fun showRenameContactDialog(id: String) {
        val input = EditText(this).apply {
            setText(contactName(id))
            selectAll()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setPadding(
                (24 * resources.displayMetrics.density).toInt(), 0,
                (24 * resources.displayMetrics.density).toInt(), 0
            )
        }
        AlertDialog.Builder(this)
            .setTitle("Rename contact")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotBlank()) {
                    prefs.edit().putString("$KEY_CONTACT_PREFIX$id", newName).apply()
                    renderContacts()
                    if (remoteId == id) binding.chatTitle.text = newName
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
        input.post {
            input.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun showDeleteContactDialog(id: String) {
        AlertDialog.Builder(this)
            .setTitle("Delete contact")
            .setMessage("Remove \"${contactName(id)}\" and all messages?")
            .setPositiveButton("Delete") { _, _ -> deleteContact(id) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun deleteContact(id: String) {
        val ids = splitLogLines(messageLogFor(id).toString()).mapNotNull(::lineMsgId)
        deleteAfterCloudTombstones(ids) {
            val newSet = savedContactIds().toMutableSet().apply { remove(id) }
            prefs.edit()
                .putStringSet(KEY_CONTACT_IDS, newSet)
                .remove("$KEY_CONTACT_PREFIX$id")
                .remove("$KEY_CHAT_LOG_PREFIX$id")
                .remove("$KEY_CHAT_READ_PREFIX$id")
                .apply()
            messageLogs.remove(id)
            if (remoteId == id) {
                remoteId = ""
                showContactList()
            } else {
                renderContacts()
            }
        }
    }

    // ─── Message context menu (long-press) ───────────────────────────────────

    private fun showMessageContextMenu(chatId: String, lineTs: Long, text: String, @Suppress("UNUSED_PARAMETER") isOutgoing: Boolean, msgId: String? = null) {
        // When search is active, show only Copy + Reply (delete index is ambiguous with filtered view)
        val canReply = msgId != null
        val items = mutableListOf("Copy text")
        if (canReply) items.add("Reply")
        if (chatSearchQuery.isBlank()) items.add("Delete message")
        AlertDialog.Builder(this)
            .setItems(items.toTypedArray()) { _, which ->
                val label = items[which]
                when (label) {
                    "Copy text" -> {
                        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("message", text))
                        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
                    }
                    "Reply" -> {
                        msgId?.let { startReplyingTo(it) }
                    }
                    "Delete message" -> AlertDialog.Builder(this)
                        .setMessage("Delete this message?")
                        .setPositiveButton("Delete") { _, _ -> deleteMessageAt(chatId, lineTs) }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            .show()
    }

    /** Enters reply-mode: shows the preview bar above the input + focuses input. */
    private fun startReplyingTo(msgId: String) {
        showReplyPreview(msgId)
        binding.messageInput.requestFocus()
    }

    private fun showReplyPreview(msgId: String) {
        replyingToMsgId = msgId
        val preview = lookupMessagePreview(remoteId, msgId) ?: "(unknown message)"
        binding.replyPreviewText.text = preview
        binding.replyPreviewBar.visibility = View.VISIBLE
    }

    private fun cancelReply() {
        replyingToMsgId = null
        binding.replyPreviewBar.visibility = View.GONE
    }

    private fun deleteMessageAt(chatId: String, lineTs: Long) {
        val allLines = splitLogLines(messageLogFor(chatId).toString()).toMutableList()
        val idx = allLines.indexOfFirst { lineTimestamp(it) == lineTs }
        if (idx < 0) return
        deleteAfterCloudTombstones(listOfNotNull(lineMsgId(allLines[idx]))) {
            allLines.removeAt(idx)
            val newLog = allLines.joinToString("") { "$it\n" }
            messageLogs[chatId] = StringBuilder(newLog)
            prefs.edit()
                .putString(chatLogKey(chatId), newLog)
                .putInt("$KEY_CHAT_READ_PREFIX$chatId", allLines.size)
                .apply()
            refreshChatDisplay(chatId)
        }
    }

    // ─── App lock (PIN / biometric) ──────────────────────────────────────────

    private fun checkAndShowLockScreen() {
        val lockEnabled = prefs.getBoolean(KEY_APP_LOCK_ENABLED, false)
        val pinSet = prefs.getString(KEY_APP_PIN_HASH, null) != null
        val loggedIn = localId.isNotBlank()
        // Lock applies during active calls too — previously this carveout
        // let an attacker who triggered a fake incoming call bypass the lock.
        // The call screen survives the lock overlay (FGS notification still
        // works) so user can still End call from the lock screen via Back.
        if (coreStarted && lockEnabled && pinSet && loggedIn && !appUnlocked &&
            binding.lockScreen.visibility != View.VISIBLE) {
            showLockScreen()
        }
    }

    private fun showLockScreen() {
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        binding.lockScreen.visibility = View.VISIBLE
        binding.lockStatus.text = "Enter PIN to unlock"
        binding.pinInput.text?.clear()
        binding.pinInput.requestFocus()
        // Show biometric button only if hardware available
        val bm = BiometricManager.from(this)
        val canUseBiometric = bm.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK
        ) == BiometricManager.BIOMETRIC_SUCCESS
        binding.btnUseBiometric.visibility = if (canUseBiometric) View.VISIBLE else View.GONE
        // Auto-trigger biometric prompt if available
        if (canUseBiometric) showBiometricPrompt()
    }

    private fun hideLockScreen() {
        appUnlocked = true
        binding.lockScreen.visibility = View.GONE
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED)
        drainNotificationNavigation()
        markVisibleChatRead(remoteId)
    }

    private fun showRecoveryShell() {
        localId = ""
        coreStarted = false
        appUnlocked = false
        binding.photoAuthScreen.visibility = View.GONE
        binding.contactListScreen.visibility = View.GONE
        binding.addContactScreen.visibility = View.GONE
        binding.chatScreen.visibility = View.GONE
        binding.lockScreen.visibility = View.VISIBLE
        binding.lockStatus.text = "Данные защищены. Введите PIN, чтобы открыть пустое приложение."
        binding.pinInput.visibility = View.VISIBLE
        binding.btnUnlock.visibility = View.VISIBLE
        binding.btnUseBiometric.visibility = View.GONE
        binding.btnRecoverData.visibility = View.GONE
        binding.pinInput.text?.clear()
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
    }

    private fun openRecoveryShell() {
        appUnlocked = true
        binding.lockStatus.text = "Пустое защищённое приложение. Для возврата данных нужны исходные фото и пароль."
        binding.pinInput.visibility = View.GONE
        binding.btnUnlock.visibility = View.GONE
        binding.btnUseBiometric.visibility = View.GONE
        binding.btnRecoverData.visibility = View.VISIBLE
    }

    private fun startRecoveryRestore() {
        if (!prefs.getBoolean(KEY_RECOVERY_PENDING, false)) return
        Toast.makeText(this, "Выберите исходную фотографию", Toast.LENGTH_SHORT).show()
        backupRestorePhotoLauncher.launch("image/*")
    }

    private fun promptRecoveryPassword(photoUri: Uri) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "Пароль аккаунта"
        }
        AlertDialog.Builder(this)
            .setTitle("Восстановление данных")
            .setMessage("Введите пароль, который использовался вместе с этой фотографией.")
            .setView(input)
            .setPositiveButton("Восстановить") { _, _ ->
                val password = input.text?.toString().orEmpty()
                if (password.isEmpty()) {
                    Toast.makeText(this, "Пароль обязателен", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                restoreInternalEmergencyBackup(photoUri, password)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    @android.annotation.SuppressLint("ApplySharedPref")
    private fun restoreInternalEmergencyBackup(photoUri: Uri, password: String) {
        binding.lockStatus.text = "Проверяем фото и пароль…"
        binding.btnRecoverData.isEnabled = false
        ioScope.launch(Dispatchers.Main) {
            try {
                val result = withContext(Dispatchers.IO) {
                    val photoBytes = contentResolver.openInputStream(photoUri)?.use { it.readBytes() }
                        ?: error("photo unavailable")
                    val master = identityKeyDeriver.pbkdf2(
                        password.toByteArray(Charsets.UTF_8), photoBytes, V2_PBKDF2_ITERS, 32
                    )
                    val crypto = sha256("crypto-v2:".toByteArray(Charsets.UTF_8) + master)
                    val candidateIds = listOf(deriveLegacyLocalId(crypto))
                    try {
                        val file = emergencyBackupFile()
                        var restored: Pair<String, BackupSnapshot>? = null
                        for (candidateId in candidateIds.distinct()) {
                            val backupSecret = deriveV2BackupSecret(crypto, candidateId)
                            try {
                                val snapshot = backupRepository.decode(file.readBytes(), backupSecret)
                                if (snapshot.localId == candidateId) {
                                    restored = candidateId to snapshot
                                    break
                                }
                            } catch (_: AEADBadTagException) {
                                // Try the legacy v2 localId derivation for existing installs.
                            } finally {
                                backupSecret.fill(0)
                            }
                        }
                        val (id, snapshot) = restored ?: error("credential mismatch")
                        Triple(id, crypto, snapshot)
                    } finally {
                        master.fill(0)
                        photoBytes.fill(0)
                    }
                }
                val (id, crypto, snapshot) = result
                prefs.edit()
                    .putString(KEY_LOCAL_ID, id)
                    .putString(KEY_V2_CRYPTO_SECRET, b64(crypto))
                    .putInt(KEY_AUTH_VERSION, 2)
                    .putInt(KEY_PIN_FAILURES, 0)
                    .commit().also { check(it) }
                crypto.fill(0)
                restoreBackupSnapshot(snapshot)
                check(prefs.edit()
                    .putBoolean(KEY_RECOVERY_PENDING, false)
                    .putBoolean(KEY_RECOVERY_UNLOCKED, false)
                    .commit())
                binding.btnRecoverData.isEnabled = true
                initFirebase()
                binding.lockScreen.visibility = View.GONE
                continueWithLocalIdentity(id)
                Toast.makeText(this@MainActivity, "Данные восстановлены", Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                binding.btnRecoverData.isEnabled = true
                binding.lockStatus.text = "Не удалось восстановить данные. Проверьте исходные фото и пароль."
            }
        }
    }

    private var pinCheckInProgress = false
    private var pinSaveInProgress = false
    private var panicWipeInProgress = false

    private fun attemptPinUnlock(pin: String) {
        if (pinCheckInProgress) return
        if (pin.isBlank()) {
            binding.lockStatus.text = "Enter your PIN"
            return
        }
        // Rate-limit: backoff after repeated failures so brute-force is impractical.
        val failures = prefs.getInt(KEY_PIN_FAILURES, 0)
        val lockoutUntil = prefs.getLong(KEY_PIN_LOCKOUT_UNTIL, 0L)
        val nowMs = System.currentTimeMillis()
        if (nowMs < lockoutUntil) {
            val secsLeft = ((lockoutUntil - nowMs) / 1000).coerceAtLeast(1)
            binding.lockStatus.text = "Too many attempts — wait ${secsLeft}s"
            return
        }

        val storedHash = prefs.getString(KEY_APP_PIN_HASH, null)
        val storedSalt = prefs.getString(KEY_APP_PIN_SALT, null)
        if (storedHash == null || storedSalt == null) { hideLockScreen(); return }

        val accountId = localId
        val generation = foregroundGeneration
        pinCheckInProgress = true
        binding.btnUnlock.isEnabled = false
        binding.lockStatus.setText(R.string.pin_checking)
        ioScope.launch(Dispatchers.Main) {
            try {
                val enteredHash = withContext(Dispatchers.Default) { hashPin(pin, b64decode(storedSalt)) }
                if (localId == accountId && generation == foregroundGeneration && activityStarted &&
                    binding.lockScreen.visibility == View.VISIBLE && !isFinishing && !isDestroyed) {
                    applyPinCheck(enteredHash, storedHash, storedSalt, failures, nowMs)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                binding.lockStatus.setText(R.string.pin_unavailable)
            } finally {
                if (!panicWipeInProgress) {
                    pinCheckInProgress = false
                    binding.btnUnlock.isEnabled = true
                }
            }
        }
    }

    private fun applyPinCheck(
        enteredHash: String,
        storedHash: String,
        storedSalt: String,
        failures: Int,
        nowMs: Long
    ) {
        // Constant-time compare: String == leaks timing on per-character mismatch
        // position, letting an attacker grind toward the right prefix.
        if (java.security.MessageDigest.isEqual(
                enteredHash.toByteArray(Charsets.UTF_8),
                storedHash.toByteArray(Charsets.UTF_8))) {
            prefs.edit()
                .putInt(KEY_PIN_FAILURES, 0)
                .putLong(KEY_PIN_LOCKOUT_UNTIL, 0L)
                .apply()
            if (prefs.getBoolean(KEY_RECOVERY_PENDING, false)) openRecoveryShell()
            else hideLockScreen()
        } else {
            val newFailures = failures + 1
            val edit = prefs.edit().putInt(KEY_PIN_FAILURES, newFailures)
            // Exponential backoff after 3 failures: 30s, 60s, 120s, 240s, ...
            // After 10 failures total: WIPE all crypto material + chat logs + contacts.
            // Previously only PIN was cleared, leaving the attacker with full account
            // access by simply reinstalling. Wipe is the only sane response to N PIN
            // failures on a device the attacker physically holds.
            if (newFailures >= 10) {
                beginEmergencyWipe(storedHash, storedSalt)
                return
            }
            if (newFailures >= 3) {
                val backoffMs = 30_000L * (1L shl (newFailures - 3).coerceAtMost(6))
                edit.putLong(KEY_PIN_LOCKOUT_UNTIL, nowMs + backoffMs)
            }
            edit.apply()
            binding.lockStatus.text = "Wrong PIN ($newFailures/10)"
            binding.pinInput.text?.clear()
        }
    }

    private fun emergencyBackupFile(): java.io.File =
        java.io.File(java.io.File(filesDir, "auto-backup"), "xlink_backup_auto.xlinkbak")

    @android.annotation.SuppressLint("ApplySharedPref")
    private fun beginEmergencyWipe(pinHash: String, pinSalt: String) {
        panicWipeInProgress = true
        pinCheckInProgress = true
        binding.btnUnlock.isEnabled = false
        binding.lockStatus.text = "Создаём защищённую резервную копию…"
        stopAccountRuntime()
        ioScope.launch(Dispatchers.Main) {
            try {
                withContext(Dispatchers.IO) {
                    val selection = selectCurrentAccountBackupSecret(
                        prefs.getString(KEY_LOCAL_ID, null),
                        prefs.getString(KEY_V2_CRYPTO_SECRET, null),
                        prefs.getString(KEY_PHOTO_ACCOUNT_SECRET, null)
                    )
                    val available = selection as? BackupSecretSelection.Available
                    check(available?.source == BackupSecretSource.V2_ACCOUNT) {
                        "photo+password recovery is unavailable for this account"
                    }
                    val secret = requireNotNull(available).secret
                    try {
                        val snapshot = BackupSnapshotCodec.collect(prefs, System.currentTimeMillis())
                        val file = BackupRepository().publishAutoBackup(
                            java.io.File(filesDir, "auto-backup"), prefs, snapshot, secret
                        )
                        val verified = BackupRepository().decode(file.readBytes(), secret)
                        check(verified.localId == snapshot.localId)
                    } finally {
                        secret.fill(0)
                    }
                }
                val backupPath = emergencyBackupFile().absolutePath
                prefs.edit().clear()
                    .putBoolean(KEY_APP_LOCK_ENABLED, true)
                    .putString(KEY_APP_PIN_HASH, pinHash)
                    .putString(KEY_APP_PIN_SALT, pinSalt)
                    .putInt(KEY_PIN_FAILURES, 0)
                    .putLong(KEY_PIN_LOCKOUT_UNTIL, 0L)
                    .putBoolean(KEY_RECOVERY_PENDING, true)
                    .putBoolean(KEY_RECOVERY_UNLOCKED, false)
                    .putString(KEY_RECOVERY_BACKUP_PATH, backupPath)
                    .commit().also { check(it) }
                messageLogs.clear()
                receivedMessageIds.clear()
                notificationManager().cancelAll()
                binding.btnUnlock.isEnabled = true
                pinCheckInProgress = false
                panicWipeInProgress = false
                Toast.makeText(this@MainActivity,
                    "Данные защищены. Введите PIN для открытия пустого приложения.",
                    Toast.LENGTH_LONG).show()
                recreate()
            } catch (error: Exception) {
                pinCheckInProgress = false
                panicWipeInProgress = false
                binding.btnUnlock.isEnabled = true
                binding.lockStatus.text = "Резервную копию создать не удалось. Данные не удалены."
                Log.e(TAG, "Emergency backup failed; local data kept", error)
            }
        }
    }

    private fun stopAccountRuntime() {
        identityMigrationJob?.cancel()
        identityMigrationJob = null
        identityMigrationRuntime = null
        deactivateIdentityNetwork()
        messagePollJob?.cancel()
        messagePollJob = null
        cancelCallTimeout()
        removeListeners()
        incomingListener?.remove(); incomingListener = null
        messageInboxListener?.remove(); messageInboxListener = null
        incomingTransferListener?.remove(); incomingTransferListener = null
        cleanupPhotoTransfer()
    }

    private fun showBiometricPrompt() {
        val executor = ContextCompat.getMainExecutor(this)
        val generation = foregroundGeneration
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (activityStarted && generation == foregroundGeneration &&
                    binding.lockScreen.visibility == View.VISIBLE) hideLockScreen()
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                runOnUiThread { binding.lockStatus.text = "Biometric error — use PIN" }
            }
            override fun onAuthenticationFailed() {
                runOnUiThread { binding.lockStatus.text = "Not recognized — try again" }
            }
        }
        val prompt = BiometricPrompt(this, executor, callback)
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("X-link")
            .setSubtitle("Unlock app")
            .setNegativeButtonText("Use PIN")
            .build()
        prompt.authenticate(info)
    }

    private fun showAppLockSettings() {
        if (pinSaveInProgress) return
        val lockEnabled = prefs.getBoolean(KEY_APP_LOCK_ENABLED, false)
        if (!lockEnabled) {
            // Enable lock: prompt to set PIN first
            showSetPinDialog { hash, encodedSalt ->
                prefs.edit()
                    .putString(KEY_APP_PIN_HASH, hash)
                    .putString(KEY_APP_PIN_SALT, encodedSalt)
                    .putBoolean(KEY_APP_LOCK_ENABLED, true)
                    .putInt(KEY_PIN_FAILURES, 0)
                    .putLong(KEY_PIN_LOCKOUT_UNTIL, 0L)
                    .apply()
                appUnlocked = true
                updateAppLockButton()
                Toast.makeText(this, "App lock enabled", Toast.LENGTH_SHORT).show()
            }
        } else {
            // Already enabled — offer to disable or change PIN
            val items = arrayOf("Change PIN", "Disable app lock")
            AlertDialog.Builder(this)
                .setTitle("App lock")
                .setItems(items) { _, which ->
                    when (which) {
                        0 -> showSetPinDialog { hash, encodedSalt ->
                            prefs.edit()
                                .putString(KEY_APP_PIN_HASH, hash)
                                .putString(KEY_APP_PIN_SALT, encodedSalt)
                                .putInt(KEY_PIN_FAILURES, 0)
                                .putLong(KEY_PIN_LOCKOUT_UNTIL, 0L)
                                .apply()
                            Toast.makeText(this, "PIN updated", Toast.LENGTH_SHORT).show()
                        }
                        1 -> {
                            prefs.edit()
                                .putBoolean(KEY_APP_LOCK_ENABLED, false)
                                .remove(KEY_APP_PIN_HASH)
                                .remove(KEY_APP_PIN_SALT)
                                .remove(KEY_PIN_FAILURES)
                                .remove(KEY_PIN_LOCKOUT_UNTIL)
                                .apply()
                            appUnlocked = false
                            updateAppLockButton()
                            Toast.makeText(this, "App lock disabled", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .show()
        }
    }

    private fun showSetPinDialog(onPinConfirmed: (String, String) -> Unit) {
        val dp = resources.displayMetrics.density
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (8 * dp).toInt(), (24 * dp).toInt(), 0)
        }
        val pin1 = EditText(this).apply {
            hint = "Enter new PIN (4–8 digits)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            maxLines = 1
        }
        val pin2 = EditText(this).apply {
            hint = "Confirm PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            maxLines = 1
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * dp).toInt() }
        }
        container.addView(pin1)
        container.addView(pin2)
        AlertDialog.Builder(this)
            .setTitle("Set PIN")
            .setView(container)
            .setPositiveButton("Set") { _, _ ->
                val p1 = pin1.text.toString()
                val p2 = pin2.text.toString()
                when {
                    !InteractionValidation.isNewPinValid(p1) ->
                        Toast.makeText(this, R.string.pin_format, Toast.LENGTH_SHORT).show()
                    p1 != p2 -> Toast.makeText(this, "PINs don't match", Toast.LENGTH_SHORT).show()
                    !pinSaveInProgress -> {
                        pinSaveInProgress = true
                        val accountId = localId
                        val generation = foregroundGeneration
                        ioScope.launch(Dispatchers.Main) {
                            try {
                                val (hash, encodedSalt) = withContext(Dispatchers.Default) {
                                    val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
                                    hashPin(p1, salt) to Base64.encodeToString(salt, Base64.NO_WRAP)
                                }
                                if (localId == accountId && generation == foregroundGeneration &&
                                    activityStarted && !isFinishing && !isDestroyed) {
                                    onPinConfirmed(hash, encodedSalt)
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                Toast.makeText(this@MainActivity, R.string.pin_unavailable, Toast.LENGTH_SHORT).show()
                            } finally {
                                pinSaveInProgress = false
                            }
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateAppLockButton() {
        val lockEnabled = prefs.getBoolean(KEY_APP_LOCK_ENABLED, false)
        binding.btnAppLockText.text = if (lockEnabled) "App lock: ON" else "App lock: OFF"
    }

    /**
     * PBKDF2-SHA256 with 600,000 iterations and a per-user random 16-byte salt.
     * OWASP 2023 recommendation. Replaces the previous single-SHA256 hash with
     * a hardcoded "salt" constant — that was crackable in <1 second on a GPU.
     */
    private fun hashPin(pin: String, salt: ByteArray): String {
        val chars = pin.toCharArray()
        return try {
            val bytes = Pbkdf2Compat.derive(chars, salt, 600_000, 32)
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        } finally {
            chars.fill('\u0000')
        }
    }

    // ─── Backup / Restore ────────────────────────────────────────────────────

    private fun exportBackupWithCurrentAccountKey() {
        when (val selection = currentAccountBackupSecret()) {
            is BackupSecretSelection.Available -> {
                pendingBackupSecret = selection.secret
                backupFileLauncher.launch("xlink_backup_${System.currentTimeMillis()}.xlinkbak")
            }
            is BackupSecretSelection.Unavailable -> Toast.makeText(
                this,
                "Account backup key unavailable: ${selection.reason}",
                Toast.LENGTH_LONG
            ).show()
            BackupSecretSelection.NoAccount -> promptBackupPasswordAndExport()
        }
    }

    private fun promptRestoreCredential() {
        AlertDialog.Builder(this)
            .setTitle("Restore backup")
            .setItems(arrayOf("Current account", "Backup password", "Legacy login photo")) { _, which ->
                when (which) {
                    0 -> restoreWithCurrentAccount()
                    1 -> promptRestorePasswordAndImport()
                    2 -> {
                        Toast.makeText(this, "Now select your login photo", Toast.LENGTH_LONG).show()
                        backupRestorePhotoLauncher.launch("image/*")
                    }
                }
            }
            .setNegativeButton("Cancel") { _, _ -> pendingRestoreUri = null }
            .setCancelable(false)
            .show()
    }

    private fun currentAccountBackupSecret(): BackupSecretSelection =
        selectCurrentAccountBackupSecret(
            localId = prefs.getString(KEY_LOCAL_ID, null),
            v2SecretB64 = prefs.getString(KEY_V2_CRYPTO_SECRET, null),
            legacyV1SecretB64 = prefs.getString(KEY_PHOTO_ACCOUNT_SECRET, null)
        )

    private fun restoreWithCurrentAccount() {
        val restoreUri = pendingRestoreUri ?: return
        when (val selection = currentAccountBackupSecret()) {
            is BackupSecretSelection.Available -> {
                pendingRestoreUri = null
                doImportBackup(restoreUri, selection.secret)
            }
            BackupSecretSelection.NoAccount -> {
                pendingRestoreUri = null
                Toast.makeText(this, "No current account is available", Toast.LENGTH_LONG).show()
            }
            is BackupSecretSelection.Unavailable -> {
                pendingRestoreUri = null
                Toast.makeText(
                    this, "Account backup key unavailable: ${selection.reason}", Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun promptRestorePasswordAndImport() {
        val restoreUri = pendingRestoreUri ?: return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "Backup password"
        }
        AlertDialog.Builder(this)
            .setTitle("Backup password")
            .setView(input)
            .setPositiveButton("Restore") { _, _ ->
                val pwd = input.text.toString()
                if (pwd.isEmpty()) {
                    Toast.makeText(this, "Password required", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                pendingRestoreUri = null
                ioScope.launch {
                    val secret = derivePasswordBackupSecret(pwd)
                    doImportBackup(restoreUri, secret)
                }
            }
            .setNegativeButton("Cancel") { _, _ -> pendingRestoreUri = null }
            .show()
    }

    private fun promptBackupPasswordAndExport() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "Backup password (remember it!)"
        }
        AlertDialog.Builder(this)
            .setTitle("Backup password")
            .setMessage("This password protects the backup file. You will need to enter it on restore. Photo login is not required.")
            .setView(input)
            .setPositiveButton("Export") { _, _ ->
                val pwd = input.text.toString()
                if (pwd.length < 6) {
                    Toast.makeText(this, "Password must be at least 6 characters", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                ioScope.launch {
                    val secret = derivePasswordBackupSecret(pwd)
                    runOnUiThread {
                        pendingBackupSecret = secret
                        backupFileLauncher.launch("xlink_backup_${System.currentTimeMillis()}.xlinkbak")
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * PBKDF2-derive a 32-byte backup key from a user-typed password salted by
     * the device's localId. Same KDF profile as the photo-account secret so a
     * password-derived backup is interchangeable with a photo-derived one on
     * the import path (which already accepts any 32-byte secret).
     */
    private fun derivePasswordBackupSecret(password: String): ByteArray {
        val salt = "$PHOTO_ACCOUNT_KEY_SALT:$localId".toByteArray(Charsets.UTF_8)
        val chars = password.toCharArray()
        return try {
            Pbkdf2Compat.derive(chars, salt, V2_PBKDF2_ITERS, 32)
        } finally {
            chars.fill('\u0000')
        }
    }

    private fun restoreBackupSnapshot(snapshot: BackupSnapshot) {
        val newIds = mutableSetOf<String>()
        val newGroupIds = mutableSetOf<String>()
        val edit = prefs.edit()
        snapshot.contacts.forEach { contact ->
            newIds.add(contact.id)
            edit.putString("$KEY_CONTACT_PREFIX${contact.id}", contact.name)
        }
        edit.putStringSet(KEY_CONTACT_IDS, savedContactIds() + newIds)
        snapshot.chats.forEach { chat ->
            edit.putString("$KEY_CHAT_LOG_PREFIX${chat.id}", chat.log)
            messageLogs[chat.id] = StringBuilder(chat.log)
        }
        snapshot.groups.forEach { group ->
            newGroupIds.add(group.id)
            edit.putString("$KEY_GROUP_NAME_PREFIX${group.id}", group.name)
            edit.putString("$KEY_GROUP_MEMBERS_PREFIX${group.id}", group.members.joinToString(","))
            edit.putString("$KEY_GROUP_ADMIN_PREFIX${group.id}", group.adminId)
            group.log?.let { log ->
                edit.putString("$KEY_CHAT_LOG_PREFIX${group.id}", log)
                messageLogs[group.id] = StringBuilder(log)
            }
        }
        edit.putStringSet(KEY_GROUP_IDS, savedGroupIds() + newGroupIds)
        edit.apply()
        if (identityNetworkLifecycle.isActive) resumeAllGroupListeners()
    }

    private fun doExportBackup(uri: android.net.Uri, photoSecret: ByteArray) {
        ioScope.launch {
            try {
                val snapshot = BackupSnapshotCodec.collect(prefs, System.currentTimeMillis())
                val envelope = backupRepository.encode(snapshot, photoSecret)

                // File format v3: [magic:8][version:1=3][salt:16][iv:12][ciphertext]
                backupRepository.writeExport(contentResolver.openOutputStream(uri), envelope)
                runOnUiThread { Toast.makeText(this@MainActivity, "Backup saved", Toast.LENGTH_SHORT).show() }
            } catch (e: Exception) {
                Log.e(TAG, "Export backup failed: ${e.message}", e)
                runOnUiThread { Toast.makeText(this@MainActivity, "Backup failed: ${e.message}", Toast.LENGTH_LONG).show() }
            } finally {
                photoSecret.fill(0)
            }
        }
    }

    private fun doImportBackup(uri: android.net.Uri, photoSecret: ByteArray) {
        ioScope.launch {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw Exception("Cannot open file")

                val snapshot = backupRepository.decode(bytes, photoSecret)

                runOnUiThread {
                    restoreBackupSnapshot(snapshot)
                    renderContacts()
                    Toast.makeText(this@MainActivity, "Chats restored successfully", Toast.LENGTH_SHORT).show()
                }
            } catch (e: AEADBadTagException) {
                runOnUiThread { Toast.makeText(this@MainActivity, "Wrong photo — backup not decrypted", Toast.LENGTH_LONG).show() }
            } catch (e: Exception) {
                Log.e(TAG, "Import backup failed: ${e.message}", e)
                runOnUiThread { Toast.makeText(this@MainActivity, "Restore failed: ${e.message}", Toast.LENGTH_LONG).show() }
            } finally {
                photoSecret.fill(0)
            }
        }
    }

    // ─── End Backup / Restore ────────────────────────────────────────────────

    // ─── In-app update ───────────────────────────────────────────────────────

    private fun verifiedRelease(discovery: ReleaseDiscovery, allowedChannels: Set<String>): ReleaseInfo {
        val manifestBytes = UpdateDownloader.fetchBytes(
            discovery.manifest.url,
            UpdateDownloader.MAX_MANIFEST_BYTES,
            setOf("application/json", "application/octet-stream", "text/plain")
        )
        require(manifestBytes.size.toLong() == discovery.manifest.size) {
            "Manifest size differs from GitHub metadata"
        }
        val signatureBytes = UpdateDownloader.fetchBytes(
            discovery.manifestSignature.url,
            UpdateDownloader.MAX_SIGNATURE_BYTES,
            setOf("application/octet-stream", "text/plain")
        )
        require(signatureBytes.size.toLong() == discovery.manifestSignature.size) {
            "Manifest signature size differs from GitHub metadata"
        }
        val manifest = UpdateManifestVerifier.verifyAndParse(
            manifestBytes,
            signatureBytes.toString(Charsets.US_ASCII),
            BuildConfig.UPDATE_MANIFEST_PUBLIC_KEY_B64,
            "$GITHUB_OWNER/$GITHUB_REPO",
            discovery.tagName
        )
        val apk = discovery.assets[manifest.apkAsset]
            ?: error("Signed APK asset is missing from release")
        require(manifest.channel in allowedChannels) { "Unexpected update channel" }
        require(manifest.tag.removePrefix("v") == manifest.versionName) { "Manifest tag/version mismatch" }
        require(discovery.assets.keys == setOf(
            UPDATE_MANIFEST_ASSET,
            UPDATE_MANIFEST_SIGNATURE_ASSET,
            manifest.apkAsset
        )) { "Release must contain only manifest, signature, and signed APK" }
        require(apk.size == manifest.apkSize) { "APK size differs from GitHub metadata" }
        return ReleaseInfo(discovery.tagName, apk.url, discovery.releaseNotes, manifest)
    }

    /** Fetch latest stable release. Returns null if repo not configured. */
    private fun fetchLatestRelease(): ReleaseInfo? {
        if (GITHUB_OWNER.isBlank() || GITHUB_REPO.isBlank()) return null
        val body = UpdateDownloader.fetchGitHubReleaseJson(GITHUB_API, GITHUB_OWNER, GITHUB_REPO)
        return verifiedRelease(
            parseRelease(org.json.JSONObject(body.toString(Charsets.UTF_8)), GITHUB_OWNER, GITHUB_REPO),
            allowedUpdateChannels(UpdateCheckKind.STABLE)
        )
    }

    /** Fetch only the beta update line from the releases list. */
    private fun fetchLatestPrerelease(): ReleaseInfo? {
        if (GITHUB_OWNER.isBlank() || GITHUB_REPO.isBlank()) return null
        val listUrl = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases?per_page=20"
        return run {
            val body = UpdateDownloader.fetchGitHubReleaseJson(listUrl, GITHUB_OWNER, GITHUB_REPO)
            val arr = org.json.JSONArray(body.toString(Charsets.UTF_8))
            var best: ReleaseInfo? = null
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                if (obj.optBoolean("draft", false)) continue
                val candidate = runCatching {
                    parseRelease(obj, GITHUB_OWNER, GITHUB_REPO)
                }.getOrNull() ?: continue
                val beta = runCatching {
                    verifiedRelease(candidate, allowedUpdateChannels(UpdateCheckKind.BETA))
                }.getOrNull() ?: continue
                if (best == null || isNewerVersion(beta.tagName, best.tagName)) {
                    best = beta
                }
            }
            best
        }
    }

    private enum class UpdatePromptChoice { DOWNLOAD, CANCEL }

    private fun checkForUpdates(fromUser: Boolean = true) =
        startUpdateOperation(UpdateCheckKind.STABLE, fromUser)

    private fun checkForBeta() = startUpdateOperation(UpdateCheckKind.BETA, fromUser = true)

    private fun startUpdateOperation(
        kind: UpdateCheckKind,
        fromUser: Boolean,
        delayMs: Long = 0L
    ) {
        // Fail before acquiring an owner or performing any network operation.
        if (!UpdatePreflight.isEnabled(BuildConfig.UPDATE_MANIFEST_PUBLIC_KEY_B64)) {
            if (fromUser && activityStarted && !isFinishing && !isDestroyed) {
                Toast.makeText(this, "Signed updates are not configured", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (GITHUB_OWNER.isBlank() || GITHUB_REPO.isBlank()) return

        val owner = Any()
        if (!updateJobGate.tryAcquire(owner, kind)) {
            if (fromUser && activityStarted && !isFinishing && !isDestroyed) {
                Toast.makeText(this, "An update check is already running", Toast.LENGTH_SHORT).show()
            }
            return
        }

        val job = ioScope.launch(start = CoroutineStart.LAZY) {
            try {
                if (delayMs > 0) delay(delayMs)
                ensureActive()
                val info = when (kind) {
                    UpdateCheckKind.STABLE, UpdateCheckKind.AUTO -> fetchLatestRelease()
                    UpdateCheckKind.BETA -> fetchLatestPrerelease()
                }
                ensureActive()
                val current = BuildConfig.VERSION_NAME
                if (info == null || !isNewerVersion(info.tagName, current)) {
                    if (fromUser) showUpdaterToast(
                        owner,
                        if (kind == UpdateCheckKind.BETA) "Already on latest beta or newer (v$current)"
                        else "Up to date (v$current)"
                    )
                    return@launch
                }
                check(updateJobGate.transition(owner, UpdateOperationPhase.OFFERED))
                val choice = withContext(Dispatchers.Main) {
                    awaitUpdatePrompt(owner, info, current, kind == UpdateCheckKind.BETA)
                }
                ensureActive()
                if (choice != UpdatePromptChoice.DOWNLOAD) return@launch
                if (!withContext(Dispatchers.Main) { awaitInstallPermission(owner) }) return@launch
                ensureActive()
                check(updateJobGate.transition(owner, UpdateOperationPhase.DOWNLOADING))

                val operationJob = currentCoroutineContext()[Job] ?: error("Missing updater job")
                val progress = withContext(Dispatchers.Main) {
                    showUpdateProgress(owner, info, operationJob)
                } ?: return@launch
                val dir = File(filesDir, "updates").also { it.mkdirs() }
                val dest = File(dir, "update_${info.manifest.versionCode}.apk")
                UpdateDownloader.downloadVerified(
                    apkUrl = info.apkUrl,
                    dest = dest,
                    expectedSize = info.manifest.apkSize,
                    expectedSha256 = info.manifest.apkSha256,
                    isCancelled = { !operationJob.isActive || !updateJobGate.isOwner(owner) }
                ) progress@{ percent ->
                    runOnUiThread {
                        if (!operationJob.isActive || !updaterUiAllowed(owner)) return@runOnUiThread
                        progress.isIndeterminate = false
                        progress.max = 100
                        progress.progress = percent
                        updateProgressDialog?.setTitle("Downloading ${info.tagName}… $percent%")
                    }
                }
                ensureActive()
                UpdateApkVerifier(this@MainActivity).verify(dest, info.manifest)
                ensureActive()
                check(updateJobGate.transition(owner, UpdateOperationPhase.HANDOFF))
                withContext(Dispatchers.Main) {
                    if (!updaterUiAllowed(owner) || !operationJob.isActive) return@withContext
                    updateProgressDialog?.dismiss()
                    updateProgressDialog = null
                    triggerInstall(dest)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Update operation failed: ${error.message}", error)
                if (fromUser) showUpdaterToast(owner, "Update failed: ${error.message}")
            } finally {
                withContext(NonCancellable + Dispatchers.Main) { dismissUpdaterDialogs(owner) }
                if (updateJobGate.release(owner) && updateJob === currentCoroutineContext()[Job]) {
                    updateJob = null
                    if (restoredUpdateKind == kind) restoredUpdateKind = null
                }
            }
        }
        updateJob = job
        job.start()
    }

    private suspend fun awaitUpdatePrompt(
        owner: Any,
        info: ReleaseInfo,
        current: String,
        beta: Boolean
    ): UpdatePromptChoice = suspendCancellableCoroutine { continuation ->
        if (!updaterUiAllowed(owner)) {
            continuation.resume(UpdatePromptChoice.CANCEL)
            return@suspendCancellableCoroutine
        }
        val decided = java.util.concurrent.atomic.AtomicBoolean(false)
        val finish: (UpdatePromptChoice) -> Unit = { choice ->
            val safeChoice = if (updaterUiAllowed(owner)) choice else UpdatePromptChoice.CANCEL
            if (decided.compareAndSet(false, true) && continuation.isActive) continuation.resume(safeChoice)
        }
        val message = "${if (beta) "Beta" else "New"}: ${info.tagName}  /  Current: v$current" +
            if (info.releaseNotes.isNotBlank()) "\n\n${info.releaseNotes}" else ""
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (beta) "Beta update available" else "Update available")
            .setMessage(message)
            .setPositiveButton("Download & Install") { _, _ -> finish(UpdatePromptChoice.DOWNLOAD) }
            .setNegativeButton("Later") { _, _ -> finish(UpdatePromptChoice.CANCEL) }
            .setOnCancelListener { finish(UpdatePromptChoice.CANCEL) }
            .create()
        dialog.setOnDismissListener { finish(UpdatePromptChoice.CANCEL) }
        updateUiOwner = owner
        updatePromptDialog = dialog
        continuation.invokeOnCancellation { runOnUiThread { if (updateUiOwner === owner) dialog.dismiss() } }
        dialog.show()
    }

    private suspend fun awaitInstallPermission(owner: Any): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) return true
        return suspendCancellableCoroutine { continuation ->
            if (!updaterUiAllowed(owner)) {
                continuation.resume(false)
                return@suspendCancellableCoroutine
            }
            val decided = java.util.concurrent.atomic.AtomicBoolean(false)
            installPermissionOwner = owner
            installPermissionContinuation = continuation
            fun clearPermissionWait() {
                if (installPermissionContinuation !== continuation) return
                installPermissionSettingsOpen = false
                installPermissionContinuation = null
                installPermissionOwner = null
            }
            val finish: (Boolean) -> Unit = { result ->
                if (decided.compareAndSet(false, true)) {
                    if (!result || !installPermissionSettingsOpen) clearPermissionWait()
                    if (continuation.isActive) continuation.resume(result)
                }
            }
            val dialog = AlertDialog.Builder(this)
                .setTitle("Permission required")
                .setMessage("Allow installing apps from unknown sources, then return to X-Link to continue the update.")
                .setPositiveButton("Open settings") { _, _ ->
                    if (updaterUiAllowed(owner)) {
                        installPermissionSettingsOpen = true
                        try {
                            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                        } catch (error: Exception) {
                            Log.w(TAG, "Unable to open install permission settings", error)
                            Toast.makeText(this@MainActivity, "Could not open install permission settings", Toast.LENGTH_LONG).show()
                            finish(false)
                        }
                    } else {
                        finish(false)
                    }
                }
                .setNegativeButton("Cancel") { _, _ -> finish(false) }
                .setOnCancelListener { finish(false) }
                .create()
            dialog.setOnDismissListener {
                if (!installPermissionSettingsOpen) finish(false)
            }
            updateUiOwner = owner
            updatePromptDialog = dialog
            continuation.invokeOnCancellation {
                if (installPermissionContinuation === continuation) {
                    installPermissionSettingsOpen = false
                    installPermissionContinuation = null
                    installPermissionOwner = null
                }
                runOnUiThread { if (updateUiOwner === owner) dialog.dismiss() }
            }
            dialog.show()
        }
    }

    private fun showUpdateProgress(owner: Any, info: ReleaseInfo, job: Job): ProgressBar? {
        if (!updaterUiAllowed(owner) || !job.isActive) return null
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            setPadding(60, 20, 60, 0)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Downloading ${info.tagName}…")
            .setView(progress)
            .setCancelable(false)
            .setNegativeButton("Cancel", null)
            .create()
        updateUiOwner = owner
        updateProgressDialog = dialog
        dialog.show()
        dialog.setButton(AlertDialog.BUTTON_NEGATIVE, "Cancel") { _, _ ->
            if (updaterUiAllowed(owner)) job.cancel()
        }
        return progress
    }

    private suspend fun showUpdaterToast(owner: Any, message: String) = withContext(Dispatchers.Main) {
        if (updaterUiAllowed(owner) && currentCoroutineContext().isActive) {
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updaterUiAllowed(owner: Any): Boolean =
        updateJobGate.isOwner(owner) && activityStarted && !isFinishing && !isDestroyed

    private fun cancelUpdateOperation() {
        updateJob?.cancel()
        dismissUpdaterDialogs(updateUiOwner)
    }

    private fun dismissUpdaterDialogs(owner: Any?) {
        if (owner == null || updateUiOwner !== owner) return
        updatePromptDialog?.dismiss()
        updateProgressDialog?.dismiss()
        updatePromptDialog = null
        updateProgressDialog = null
        updateUiOwner = null
    }

    private suspend fun triggerInstall(apkFile: File) {
        if (UpdateInstallPolicy.usePackageInstallerSession(Build.VERSION.SDK_INT)) {
            withContext(Dispatchers.IO) { triggerInstallWithPackageInstallerSession(apkFile) }
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private suspend fun triggerInstallWithPackageInstallerSession(apkFile: File) {
        var session: PackageInstaller.Session? = null
        var sessionId: Int? = null
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(packageName)
            }
            val createdSessionId = packageManager.packageInstaller.createSession(params)
            sessionId = createdSessionId
            val openedSession = packageManager.packageInstaller.openSession(createdSessionId)
            session = openedSession
            openedSession.openWrite("base.apk", 0, apkFile.length()).use { output ->
                FileInputStream(apkFile).use { input -> input.copyTo(output) }
                openedSession.fsync(output)
            }
            currentCoroutineContext().ensureActive()
            val callback = Intent(this, UpdateInstallResultReceiver::class.java)
            currentCoroutineContext().ensureActive()
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val callbackIntent = PendingIntent.getBroadcast(this, createdSessionId, callback, pendingFlags)
            currentCoroutineContext().ensureActive()
            openedSession.commit(callbackIntent.intentSender)
        } catch (error: CancellationException) {
            runCatching { session?.abandon() }
            throw error
        } catch (error: Exception) {
            Log.e(TAG, "Package installer session failed", error)
            runOnUiThread {
                Toast.makeText(this, "Could not start the installer", Toast.LENGTH_LONG).show()
            }
            runCatching { session?.abandon() }
            if (session == null) sessionId?.let { id ->
                runCatching { packageManager.packageInstaller.abandonSession(id) }
            }
        } finally {
            session?.close()
        }
    }

    // ─── End In-app update ───────────────────────────────────────────────────

    // ─── Photo Transfer ───────────────────────────────────────────────────────

    private fun canUsePhotoSelection(selection: PhotoSelection): Boolean =
        identityLeaseIsValid(selection.lease) && composerChatId == selection.chatId &&
            currentCallId == null && pendingIncomingCall == null &&
            binding.chatScreen.visibility == View.VISIBLE && !isAccountLocked()

    private suspend fun prepareAndSendPhoto(uri: android.net.Uri, selection: PhotoSelection) {
        val lease = selection.lease
        val chatId = selection.chatId
        runOnUiThread { Toast.makeText(this, "Preparing photo…", Toast.LENGTH_SHORT).show() }

        val original = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        if (original == null) {
            Log.w(TAG, "XLINK_PHOTO abort: BitmapFactory returned null for uri=$uri")
            runOnUiThread { Toast.makeText(this, "Cannot read or decode photo", Toast.LENGTH_SHORT).show() }
            return
        }
        Log.d(TAG, "XLINK_PHOTO decoded original=${original.width}x${original.height}")
        val maxSide = 1200
        val scaled = if (original.width > maxSide || original.height > maxSide) {
            val ratio = minOf(maxSide.toFloat() / original.width, maxSide.toFloat() / original.height)
            Bitmap.createScaledBitmap(original, (original.width * ratio).toInt(), (original.height * ratio).toInt(), true)
        } else original
        val baos = java.io.ByteArrayOutputStream()
        scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, baos)
        val photoBytes = baos.toByteArray()
        // Recycle bitmaps now that raw bytes are captured
        if (scaled !== original) scaled.recycle()
        original.recycle()

        val recipientKeyB64 = runCatching {
            db?.collection("users")?.document(chatId)?.get()?.await()
                ?.getString("messagePublicKey")
        }.getOrNull()
        if (!identityLeaseIsValid(lease)) return

        if (recipientKeyB64.isNullOrBlank()) {
            Log.w(TAG, "XLINK_PHOTO abort: no messagePublicKey for chatId=$chatId")
            runOnUiThread { Toast.makeText(this, "Cannot get contact's encryption key", Toast.LENGTH_SHORT).show() }
            return
        }
        Log.d(TAG, "XLINK_PHOTO recipient key fetched (${recipientKeyB64.length} chars)")

        val aesKey = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, aesKey, javax.crypto.spec.GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(photoBytes)

        val wrappedKey = runCatching {
            val kf = java.security.KeyFactory.getInstance("EC")
            val recipientPub = kf.generatePublic(java.security.spec.X509EncodedKeySpec(b64decode(recipientKeyB64)))
            val ephemKpg = java.security.KeyPairGenerator.getInstance("EC")
            ephemKpg.initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
            val ephemKp = ephemKpg.generateKeyPair()
            val ka = javax.crypto.KeyAgreement.getInstance("ECDH")
            ka.init(ephemKp.private)
            ka.doPhase(recipientPub, true)
            val wrapAes = javax.crypto.spec.SecretKeySpec(sha256(ka.generateSecret()), "AES")
            val wrapIv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
            val wrapCipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            wrapCipher.init(javax.crypto.Cipher.ENCRYPT_MODE, wrapAes, javax.crypto.spec.GCMParameterSpec(128, wrapIv))
            val wrappedKeyBytes = wrapCipher.doFinal(aesKey.encoded)
            "${b64(ephemKp.public.encoded)}:${b64(wrapIv)}:${b64(wrappedKeyBytes)}"
        }.getOrElse { e ->
            runOnUiThread { Toast.makeText(this, "Encryption failed: ${e.message}", Toast.LENGTH_SHORT).show() }
            return
        }

        val encKeyB64 = wrappedKey
        val ivB64 = b64(iv)

        val chunkSize = 12_000
        val chunks = (0 until encrypted.size step chunkSize).map { i ->
            encrypted.copyOfRange(i, minOf(i + chunkSize, encrypted.size))
        }

        val transferId = "$localId-photo-${System.currentTimeMillis()}"
        val transferOwner = IdentityOperationOwner(lease, transferId)
        val ownsTransfer = withContext(Dispatchers.Main) {
            if (!canUsePhotoSelection(selection)) {
                Toast.makeText(this@MainActivity, R.string.photo_selection_expired, Toast.LENGTH_SHORT).show()
                return@withContext false
            }
            if (photoTransferPc != null || photoTransferDc != null) {
                Log.w(TAG, "XLINK_PHOTO clearing stale photo peer before starting a new transfer")
                cleanupPhotoTransfer()
            }
            outgoingPhotoTransferId = transferId
            outgoingPhotoChatId = chatId
            outgoingPhotoCompletionHandled = false
            true
        }
        if (!ownsTransfer) return

        // Save photo locally for sender's chat view. Render as PENDING — the
        // bubble is rewritten to [PHOTO:..] on success or [PHOTO_FAILED:..] on abort.
        if (!identityLeaseIsValid(lease)) return
        val senderPhotoDir = File(filesDir, "photos/$chatId").also { it.mkdirs() }
        val senderPhotoFile = File(senderPhotoDir, "$transferId.jpg")
        try {
            senderPhotoFile.writeBytes(photoBytes)
        } catch (error: Exception) {
            cleanupPhotoTransfer(transferOwner)
            throw error
        }
        val pendingCommitted = withContext(Dispatchers.Main) {
            if (!ownerIsValid(transferOwner, outgoingPhotoTransferId)) return@withContext false
            appendMessage(chatId, "Me", "[PHOTO_PENDING:${senderPhotoFile.absolutePath}|$transferId]")
        }
        if (!pendingCommitted) {
            senderPhotoFile.delete()
            failOutgoingPhoto(chatId, transferOwner)
            return
        }

        runOnUiThread { Toast.makeText(this, "Connecting to send photo…", Toast.LENGTH_SHORT).show() }

        val firestore = db ?: run {
            failOutgoingPhoto(chatId, transferOwner)
            return
        }

        val setupOk = try {
            setupPhotoTransferPc(transferOwner)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Photo transfer setup failed: ${error.javaClass.simpleName}")
            false
        }
        if (!setupOk) {
            failOutgoingPhoto(chatId, transferOwner)
            return
        }
        android.os.Handler(mainLooper).postDelayed({
            if (!ownerIsValid(transferOwner, outgoingPhotoTransferId)) return@postDelayed
            photoTransferPc?.createOffer(object : SdpObserverAdapter() {
                override fun onCreateSuccess(desc: SessionDescription?) {
                    if (!ownerIsValid(transferOwner, outgoingPhotoTransferId)) return
                    if (desc == null) {
                        failOutgoingPhoto(chatId, transferOwner)
                        return
                    }
                    photoTransferPc?.setLocalDescription(object : SdpObserverAdapter() {
                        override fun onSetSuccess() {
                            if (!ownerIsValid(transferOwner, outgoingPhotoTransferId)) return
                            Log.d(TAG, "XLINK_PHOTO writing transfer doc tid=$transferId offerLen=${desc.description.length}")
                            firestore.collection("transfers").document(transferId).set(
                                SignalingDocuments.photoTransferOffer(
                                    transferId = transferId,
                                    senderId = localId,
                                    receiverId = chatId,
                                    offer = desc.description,
                                    createdAt = com.google.firebase.firestore.FieldValue.serverTimestamp()
                                )
                            )
                                .addOnSuccessListener {
                                    if (!ownerIsValid(transferOwner, outgoingPhotoTransferId)) return@addOnSuccessListener
                                    Log.d(TAG, "XLINK_PHOTO transfer doc write OK tid=$transferId")
                                    listenPhotoTransferAnswer(transferId, chatId, chunks, encKeyB64, ivB64, transferOwner)
                                }
                                .addOnFailureListener { e ->
                                    if (!ownerIsValid(transferOwner, outgoingPhotoTransferId)) return@addOnFailureListener
                                    Log.w(TAG, "XLINK_PHOTO transfer offer write failed: ${e.message}")
                                    failOutgoingPhoto(chatId, transferOwner)
                                }
                        }
                        override fun onSetFailure(error: String?) {
                            if (!ownerIsValid(transferOwner, outgoingPhotoTransferId)) return
                            failOutgoingPhoto(chatId, transferOwner)
                        }
                    }, desc)
                }
                override fun onCreateFailure(error: String?) {
                    if (!ownerIsValid(transferOwner, outgoingPhotoTransferId)) return
                    failOutgoingPhoto(chatId, transferOwner)
                }
            }, MediaConstraints())
        }, 200)
    }

    private fun failOutgoingPhoto(chatId: String, owner: IdentityOperationOwner) {
        runOnUiThread {
            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@runOnUiThread
            rewriteChatLogPhotoEntry(chatId, owner.operationId, success = false)
            Toast.makeText(this, R.string.photo_prepare_failed, Toast.LENGTH_SHORT).show()
            cleanupPhotoTransfer(owner)
        }
    }

    private suspend fun setupPhotoTransferPc(owner: IdentityOperationOwner): Boolean {
        val turnResult = turnCredentialProvider.acquire(owner.lease.generation)
        if (!ownerIsValid(owner, outgoingPhotoTransferId)) return false
        return withContext(Dispatchers.Main) {
            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@withContext false
            showRelayOutcomeIfUnavailable(turnResult)
            setupPhotoTransferPcWithIce(owner, turnResult)
        }
    }

    private fun setupPhotoTransferPcWithIce(
        owner: IdentityOperationOwner,
        turnResult: TurnCredentialResult
    ): Boolean {
        val transferId = outgoingPhotoTransferId ?: return false
        val pc = installPhotoTransferPeer(transferId, owner, turnResult, offerer = true) ?: return false
        val dcInit = DataChannel.Init().apply { ordered = true }
        photoTransferDc = pc.createDataChannel("photo", dcInit) ?: run {
            Log.e(TAG, "createDataChannel(photo) returned null")
            runOnUiThread { Toast.makeText(this, "Photo channel setup failed", Toast.LENGTH_SHORT).show() }
            cleanupPhotoTransfer()
            return false
        }
        return true
    }

    private fun installPhotoTransferPeer(
        transferId: String,
        owner: IdentityOperationOwner,
        turnResult: TurnCredentialResult,
        offerer: Boolean
    ): PeerConnection? {
        val document = db?.collection("transfers")?.document(transferId) ?: return null
        var attachedPeer: PeerConnection? = null
        val observer = object : PeerConnection.Observer {
            override fun onDataChannel(dc: DataChannel) {
                if (!ownerIsValid(owner, outgoingPhotoTransferId)) {
                    dc.close()
                    return
                }
                photoTransferDc = dc
                setupPhotoReceiveChannel(dc, owner)
            }
            override fun onIceCandidate(cand: IceCandidate) {
                if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
                if (photoIceRenewal?.usesCompleteSdp == true) return
                document.collection("candidates")
                    .add(SignalingDocuments.photoCandidate(
                        sender = localId,
                        sdpMid = cand.sdpMid,
                        sdpMLineIndex = cand.sdpMLineIndex,
                        candidate = cand.sdp
                    ))
                    .addOnFailureListener { e -> Log.w(TAG, "photo candidate write failed: ${e.message}") }
            }
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState?) {
                runOnUiThread {
                    val peer = attachedPeer ?: return@runOnUiThread
                    if (photoTransferPc !== peer || !ownerIsValid(owner, outgoingPhotoTransferId)) return@runOnUiThread
                    when (state) {
                        PeerConnection.PeerConnectionState.CONNECTED -> {
                            photoRecoveryJob?.cancel()
                            photoRecoveryJob = null
                            if (photoIceRenewal == null) {
                                photoIceRenewal = PeerIceRenewal(
                                    ioScope, peer, document, "accepted", offerer, turnCredentialProvider,
                                    owner.lease.generation, turnResult,
                                    isCurrent = { photoTransferPc === peer && ownerIsValid(owner, outgoingPhotoTransferId) },
                                    configuration = { result -> peerIceConfig(result) }
                                )
                            }
                        }
                        PeerConnection.PeerConnectionState.FAILED,
                        PeerConnection.PeerConnectionState.CLOSED -> {
                            if (state == PeerConnection.PeerConnectionState.FAILED &&
                                photoIceRenewal?.usesCompleteSdp == true
                            ) {
                                if (photoRecoveryJob?.isActive == true) return@runOnUiThread
                                photoRecoveryJob = ioScope.launch(Dispatchers.Main) {
                                    delay(25_000L)
                                    if (photoTransferPc === peer && ownerIsValid(owner, outgoingPhotoTransferId) &&
                                        peer.connectionState() != PeerConnection.PeerConnectionState.CONNECTED
                                    ) finishFailedPhotoConnection(owner)
                                }
                            } else finishFailedPhotoConnection(owner)
                        }
                        else -> Unit
                    }
                }
            }
            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(p0: PeerConnection.IceConnectionState?) {}
            override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onAddStream(p0: MediaStream?) {}
            override fun onRemoveStream(p0: MediaStream?) {}
            override fun onAddTrack(p0: RtpReceiver?, p1: Array<out MediaStream>?) {}
            override fun onRenegotiationNeeded() {}
        }
        val pc = createPhotoPeerConnection("installPhotoTransferPeer", observer, turnResult) ?: run {
            runOnUiThread { Toast.makeText(this, "Photo connection setup failed", Toast.LENGTH_SHORT).show() }
            return null
        }
        attachedPeer = pc
        photoTransferPc = pc
        return pc
    }

    private fun finishFailedPhotoConnection(owner: IdentityOperationOwner) {
        Toast.makeText(this, "Photo transfer connection lost", Toast.LENGTH_SHORT).show()
        cleanupPhotoTransfer(owner)
    }

    private fun closePhotoIceRenewal() {
        photoRecoveryJob?.cancel()
        photoRecoveryJob = null
        photoIceRenewal?.close()
        photoIceRenewal = null
    }

    private fun listenPhotoTransferAnswer(
        transferId: String,
        chatId: String,
        chunks: List<ByteArray>,
        encKeyB64: String,
        ivB64: String,
        owner: IdentityOperationOwner
    ) {
        val firestore = db ?: return
        // Sender-side answer timeout: if the receiver never moves the doc out
        // of 'pending' within PHOTO_ANSWER_TIMEOUT_MS (peer offline / app
        // closed / busy on stale transfer), bail and mark the doc 'expired'
        // so the local PC is torn down. Without this, photoTransferPc stays
        // alive indefinitely and every subsequent incoming offer from the
        // same peer is rejected as busy.
        val timeoutHandler = android.os.Handler(mainLooper)
        val timeoutTask = Runnable {
            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@Runnable
            if (outgoingPhotoTransferId != transferId) return@Runnable
            Log.w(TAG, "XLINK_PHOTO answer timeout tid=$transferId — no reply within ${PHOTO_ANSWER_TIMEOUT_MS}ms")
            firestore.collection("transfers").document(transferId)
                .update("state", "expired")
                .addOnFailureListener { e -> Log.w(TAG, "XLINK_PHOTO expired write failed: ${e.message}") }
            runOnUiThread {
                if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@runOnUiThread
                Toast.makeText(this, "Photo not delivered (recipient offline)", Toast.LENGTH_SHORT).show()
                rewriteChatLogPhotoEntry(chatId, transferId, success = false)
            }
            cleanupPhotoTransfer(owner)
        }
        timeoutHandler.postDelayed(timeoutTask, PHOTO_ANSWER_TIMEOUT_MS)
        var initialAnswerSetOrPending = false
        val listener = firestore.collection("transfers").document(transferId)
            .addSnapshotListener { snap, error ->
                if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@addSnapshotListener
                if (error != null) {
                    Log.w(TAG, "photo transfer answer listener failed: ${error.message}")
                    return@addSnapshotListener
                }
                val state = snap?.getString("state") ?: return@addSnapshotListener
                when (state) {
                    "rejected" -> {
                        timeoutHandler.removeCallbacks(timeoutTask)
                        runOnUiThread {
                            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@runOnUiThread
                            Toast.makeText(this, "Recipient declined the photo", Toast.LENGTH_SHORT).show()
                            rewriteChatLogPhotoEntry(chatId, transferId, success = false)
                        }
                        cleanupPhotoTransfer(owner)
                        return@addSnapshotListener
                    }
                    "rejected_busy" -> {
                        timeoutHandler.removeCallbacks(timeoutTask)
                        runOnUiThread {
                            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@runOnUiThread
                            Toast.makeText(this, "Recipient is busy with another transfer", Toast.LENGTH_SHORT).show()
                            rewriteChatLogPhotoEntry(chatId, transferId, success = false)
                        }
                        cleanupPhotoTransfer(owner)
                        return@addSnapshotListener
                    }
                    "expired", "failed" -> {
                        timeoutHandler.removeCallbacks(timeoutTask)
                        runOnUiThread {
                            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@runOnUiThread
                            Toast.makeText(this, "Photo transfer was aborted", Toast.LENGTH_SHORT).show()
                            rewriteChatLogPhotoEntry(chatId, transferId, success = false)
                        }
                        cleanupPhotoTransfer(owner)
                        return@addSnapshotListener
                    }
                    "accepted" -> { timeoutHandler.removeCallbacks(timeoutTask) }
                    else -> return@addSnapshotListener
                }
                val answer = snap.getString("answer") ?: return@addSnapshotListener
                val peer = photoTransferPc ?: return@addSnapshotListener
                if (initialAnswerSetOrPending) return@addSnapshotListener
                initialAnswerSetOrPending = true

                peer.setRemoteDescription(object : SdpObserverAdapter() {
                    override fun onSetSuccess() {
                        if (photoTransferPc !== peer || !ownerIsValid(owner, outgoingPhotoTransferId)) return
                        listenPhotoTransferCandidates(transferId, owner)
                        waitForPhotoChannelAndSend(transferId, chatId, chunks, encKeyB64, ivB64, owner)
                    }
                    override fun onSetFailure(error: String?) {
                        runOnUiThread {
                            if (photoTransferPc !== peer || !ownerIsValid(owner, outgoingPhotoTransferId)) return@runOnUiThread
                            initialAnswerSetOrPending = false
                            Toast.makeText(this@MainActivity, "Photo answer rejected: $error", Toast.LENGTH_SHORT).show()
                        }
                    }
                }, SessionDescription(SessionDescription.Type.ANSWER, answer))
            }
        // Use separate list — not shared with call listeners (removeListeners() would kill this)
        photoTransferListeners.add(listener)
    }

    private fun listenPhotoTransferCandidates(transferId: String, owner: IdentityOperationOwner) {
        val firestore = db ?: return
        // Both sides exclude their OWN candidates and add only the REMOTE peer's.
        val excludeSender = localId
        val listener = firestore.collection("transfers").document(transferId)
            .collection("candidates")
            .addSnapshotListener { snap, error ->
                if (!ownerIsValid(owner, outgoingPhotoTransferId) ||
                    photoIceRenewal?.usesCompleteSdp == true
                ) return@addSnapshotListener
                if (error != null) {
                    Log.w(TAG, "photo candidates listener failed: ${error.message}")
                    return@addSnapshotListener
                }
                snap?.documentChanges?.forEach { change ->
                    if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@forEach
                    if (change.type == com.google.firebase.firestore.DocumentChange.Type.ADDED) {
                        val doc = change.document
                        if (doc.getString("sender") == excludeSender) return@forEach
                        val cand = IceCandidate(
                            doc.getString("sdpMid") ?: return@forEach,
                            doc.getLong("sdpMLineIndex")?.toInt() ?: return@forEach,
                            doc.getString("candidate") ?: return@forEach
                        )
                        if (ownerIsValid(owner, outgoingPhotoTransferId)) {
                            photoTransferPc?.addIceCandidate(cand)
                        }
                    }
                }
            }
        photoTransferListeners.add(listener)
    }

    private fun waitForPhotoChannelAndSend(
        transferId: String,
        chatId: String,
        chunks: List<ByteArray>,
        encKeyB64: String,
        ivB64: String,
        owner: IdentityOperationOwner
    ) {
        val dc = photoTransferDc ?: return
        val startTime = System.currentTimeMillis()

        fun tryOpen() {
            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
            if (dc.state() == DataChannel.State.OPEN) {
                if (!photoSendInProgress) {
                    photoSendInProgress = true
                    sendPhotoOverChannel(dc, transferId, chatId, chunks, encKeyB64, ivB64, owner)
                }
                return
            }
            if (System.currentTimeMillis() - startTime > 30_000) {
                runOnUiThread { Toast.makeText(this, "Photo transfer timed out — contact may be offline", Toast.LENGTH_LONG).show() }
                cleanupPhotoTransfer()
                return
            }
            android.os.Handler(mainLooper).postDelayed({ tryOpen() }, 500)
        }

        dc.registerObserver(object : DataChannel.Observer {
            override fun onStateChange() {
                if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
                if (dc.state() == DataChannel.State.OPEN) {
                    runOnUiThread {
                        if (!photoSendInProgress) {
                            photoSendInProgress = true
                            sendPhotoOverChannel(dc, transferId, chatId, chunks, encKeyB64, ivB64, owner)
                        }
                    }
                }
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
                if (buffer.data.remaining() > PhotoPacketCodec.MAX_PACKET_BYTES) {
                    Log.w(TAG, "Oversized photo packet rejected: ${buffer.data.remaining()} bytes")
                    return
                }
                val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
                val packet = bytes.toString(Charsets.UTF_8)
                runOnUiThread {
                    if (ownerIsValid(owner, outgoingPhotoTransferId)) {
                        handleOutgoingPhotoControlPacket(packet, transferId, chatId, owner)
                    }
                }
            }
            override fun onBufferedAmountChange(p0: Long) {}
        })
        android.os.Handler(mainLooper).postDelayed({ tryOpen() }, 1000)
    }

    private fun handleOutgoingPhotoControlPacket(
        packet: String,
        transferId: String,
        chatId: String,
        owner: IdentityOperationOwner
    ) {
        if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
        when {
            PhotoPacketCodec.isAckFor(packet, transferId) -> {
                completeOutgoingPhotoTransfer(
                    chatId = chatId,
                    transferId = transferId,
                    success = true,
                    toast = "Photo received",
                    owner = owner
                )
            }
            PhotoPacketCodec.isNackFor(packet, transferId) -> {
                completeOutgoingPhotoTransfer(
                    chatId = chatId,
                    transferId = transferId,
                    success = false,
                    toast = "Photo was not received",
                    owner = owner
                )
            }
        }
    }

    private fun completeOutgoingPhotoTransfer(
        chatId: String,
        transferId: String,
        success: Boolean,
        toast: String,
        owner: IdentityOperationOwner
    ) {
        if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
        val shouldComplete = synchronized(photoTransferLock) {
            if (outgoingPhotoTransferId != transferId || outgoingPhotoCompletionHandled) {
                false
            } else {
                outgoingPhotoCompletionHandled = true
                true
            }
        }
        if (!shouldComplete) return

        runOnUiThread {
            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@runOnUiThread
            Toast.makeText(this@MainActivity, toast, Toast.LENGTH_SHORT).show()
            rewriteChatLogPhotoEntry(chatId, transferId, success)
            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@runOnUiThread
            db?.collection("transfers")?.document(transferId)?.update(
                "state",
                if (success) "done" else "failed"
            )?.addOnFailureListener { e ->
                if (ownerIsValid(owner, outgoingPhotoTransferId)) {
                    Log.w(TAG, "photo transfer final state update failed: ${e.message}")
                }
            }
            cleanupPhotoTransfer(owner)
        }
    }

    private fun sendPhotoOverChannel(
        dc: DataChannel,
        transferId: String,
        chatId: String,
        chunks: List<ByteArray>,
        encKeyB64: String,
        ivB64: String,
        owner: IdentityOperationOwner
    ) {
        ioScope.launch {
            try {
                if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@launch
                // Protocol-clean PHO_START: 5 fields, no chatId (receiver knows senderId
                // from Firestore doc + sets outgoingPhotoChatId in proceedWithPhotoOffer).
                // Old receivers still accept the 6-field variant; new receivers handle both.
                val startPacket = PhotoPacketCodec.formatStart(transferId, chunks.size, encKeyB64, ivB64)
                sendPhotoPacket(dc, startPacket)
                chunks.forEachIndexed { index, chunk ->
                    if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@launch
                    val chunkPacket = PhotoPacketCodec.formatChunk(transferId, index, b64(chunk))
                    sendPhotoPacket(dc, chunkPacket)
                    delay(10)
                }
                sendPhotoPacket(dc, PhotoPacketCodec.formatEnd(transferId))

                runOnUiThread {
                    if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@runOnUiThread
                    Toast.makeText(this@MainActivity, "Photo sent, waiting for receipt", Toast.LENGTH_SHORT).show()
                }

                android.os.Handler(mainLooper).postDelayed({
                    if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@postDelayed
                    completeOutgoingPhotoTransfer(
                        chatId = chatId,
                        transferId = transferId,
                        success = false,
                        toast = "Photo was not confirmed",
                        owner = owner
                    )
                }, PHOTO_DELIVERY_ACK_TIMEOUT_MS)

            } catch (e: Exception) {
                if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@launch
                // Send an explicit abort packet so receiver tears down immediately
                // instead of relying on the watchdog timeout.
                runCatching { dc.send(DataChannel.Buffer(
                    java.nio.ByteBuffer.wrap(PhotoPacketCodec.formatAbort(transferId).toByteArray(Charsets.UTF_8)),
                    false
                )) }
                completeOutgoingPhotoTransfer(
                    chatId = chatId,
                    transferId = transferId,
                    success = false,
                    toast = "Photo send error: ${e.message}",
                    owner = owner
                )
            }
        }
    }

    private suspend fun sendPhotoPacket(dc: DataChannel, packet: String) {
        var waitedMs = 0L
        while (dc.bufferedAmount() > PHOTO_CHANNEL_MAX_BUFFERED_AMOUNT_BYTES) {
            if (dc.state() != DataChannel.State.OPEN) {
                error("photo channel closed")
            }
            if (waitedMs >= PHOTO_CHANNEL_BUFFER_TIMEOUT_MS) {
                error("photo channel buffer timeout")
            }
            delay(PHOTO_CHANNEL_BUFFER_POLL_MS)
            waitedMs += PHOTO_CHANNEL_BUFFER_POLL_MS
        }
        if (dc.state() != DataChannel.State.OPEN) {
            error("photo channel closed")
        }
        val bytes = packet.toByteArray(Charsets.UTF_8)
        if (!dc.send(DataChannel.Buffer(java.nio.ByteBuffer.wrap(bytes), false))) {
            error("photo channel send failed")
        }
    }

    private fun listenIncomingPhotoTransfers() {
        val lease = captureIdentityLease() ?: return
        val firestore = db ?: return
        incomingTransferListener?.remove()
        incomingTransferListener = firestore.collection("transfers")
            .whereEqualTo("receiverId", localId)
            .whereEqualTo("state", "pending")
            .addSnapshotListener { snap, error ->
                if (!identityLeaseIsValid(lease)) return@addSnapshotListener
                if (error != null) {
                    Log.w(TAG, "incoming photo transfer listener failed: ${error.message}")
                    return@addSnapshotListener
                }
                snap?.documentChanges?.forEach { change ->
                    if (!identityLeaseIsValid(lease)) return@forEach
                    if (change.type == com.google.firebase.firestore.DocumentChange.Type.ADDED) {
                        val doc = change.document
                        val offer = doc.getString("offer") ?: return@forEach
                        val transferId = doc.getString("transferId") ?: doc.id
                        val senderId = doc.getString("senderId") ?: return@forEach
                        // Skip stale offers by absolute age. A valid offer can be created
                        // before the receiver opens the app, so app start time is not safe here.
                        val createdAt = doc.getTimestamp("createdAt")?.toDate()?.time
                            ?: doc.getLong("createdAt")
                            ?: 0L
                        val ageMs = System.currentTimeMillis() - createdAt
                        if (createdAt <= 0L || ageMs > PHOTO_OFFER_TTL_MS) {
                            Log.d(TAG, "Skipping stale photo offer tid=$transferId createdAt=$createdAt")
                            // Best-effort cleanup so it doesn't keep replaying on every start.
                            firestore.collection("transfers").document(doc.id)
                                .update("state", "expired")
                                .addOnFailureListener { _ -> /* may have no perms; ignore */ }
                            return@forEach
                        }
                        acceptIncomingPhotoTransfer(doc.id, transferId, senderId, offer, lease)
                    }
                }
            }
    }

    private fun acceptIncomingPhotoTransfer(
        docId: String,
        transferId: String,
        senderId: String,
        offer: String,
        lease: IdentityNetworkLease
    ) {
        if (!identityLeaseIsValid(lease)) return
        val firestore = db ?: return
        val chatId = senderId

        // Reject-busy: don't silently drop the offer when we're already in another
        // transfer. Mark the doc rejected so the sender gets immediate feedback.
        if (photoTransferPc != null) {
            firestore.collection("transfers").document(docId)
                .update("state", "rejected_busy")
                .addOnFailureListener { e -> Log.w(TAG, "rejected_busy write failed: ${e.message}") }
            Log.d(TAG, "Photo transfer $transferId from $senderId rejected: busy with another transfer")
            return
        }

        // Whitelist: saved contacts and existing chats auto-accept; unknown senders prompt for consent.
        if (!shouldAutoAcceptPhotoFrom(senderId)) {
            runOnUiThread {
                if (!identityLeaseIsValid(lease)) return@runOnUiThread
                AlertDialog.Builder(this)
                    .setTitle("Photo from unknown sender")
                    .setMessage("Receive a photo from $senderId?")
                    .setPositiveButton("Accept") { _, _ ->
                        if (identityLeaseIsValid(lease)) {
                            proceedWithPhotoOffer(firestore, docId, transferId, senderId, offer, lease)
                        }
                    }
                    .setNegativeButton("Reject") { _, _ ->
                        if (!identityLeaseIsValid(lease)) return@setNegativeButton
                        firestore.collection("transfers").document(docId)
                            .update("state", "rejected")
                            .addOnFailureListener { e -> Log.w(TAG, "rejected write failed: ${e.message}") }
                    }
                    .setCancelable(false)
                    .show()
            }
            return
        }

        proceedWithPhotoOffer(firestore, docId, transferId, senderId, offer, lease)
    }

    private fun proceedWithPhotoOffer(
        firestore: FirebaseFirestore,
        docId: String,
        transferId: String,
        senderId: String,
        offer: String,
        lease: IdentityNetworkLease
    ) {
        if (!identityLeaseIsValid(lease)) return
        val owner = IdentityOperationOwner(lease, transferId)
        val chatId = senderId
        outgoingPhotoTransferId = transferId
        outgoingPhotoChatId = chatId
        // Arm the inactivity watchdog right after we commit to receive — covers
        // every path: peer drops before sending data, mid-transfer freeze, etc.
        armReceiveWatchdog(IdentityOperationOwner(lease, transferId))

        ioScope.launch {
            val turnResult = turnCredentialProvider.acquire(owner.lease.generation)
            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@launch
            withContext(Dispatchers.Main) {
                if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@withContext
                showRelayOutcomeIfUnavailable(turnResult)
                if (installPhotoTransferPeer(docId, owner, turnResult, offerer = false) == null) {
                    firestore.collection("transfers").document(docId)
                        .update("state", "failed")
                        .addOnFailureListener { e -> Log.w(TAG, "photo receiver setup failed state write failed: ${e.message}") }
                    cleanupPhotoTransfer()
                    return@withContext
                }
                photoTransferPc?.setRemoteDescription(object : SdpObserverAdapter() {
                override fun onSetSuccess() {
                    if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
                    photoTransferPc?.createAnswer(object : SdpObserverAdapter() {
                        override fun onCreateSuccess(desc: SessionDescription?) {
                            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
                            if (desc == null) return
                            photoTransferPc?.setLocalDescription(object : SdpObserverAdapter() {
                                override fun onSetSuccess() {
                                    if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
                                    firestore.collection("transfers").document(docId).update(
                                        SignalingDocuments.photoTransferAnswer(desc.description)
                                    )
                                        .addOnSuccessListener {
                                            if (ownerIsValid(owner, outgoingPhotoTransferId)) {
                                                listenPhotoTransferCandidates(docId, owner)
                                            }
                                        }
                                        .addOnFailureListener { e ->
                                            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return@addOnFailureListener
                                            Log.w(TAG, "photo transfer answer write failed: ${e.message}")
                                            cleanupPhotoTransfer(owner)
                                        }
                                }
                                override fun onSetFailure(error: String?) {
                                    if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
                                    Log.w(TAG, "photo answer local description failed: $error")
                                    cleanupPhotoTransfer(owner)
                                }
                            }, desc)
                        }
                        override fun onCreateFailure(error: String?) {
                            if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
                            Log.w(TAG, "photo answer create failed: $error")
                            cleanupPhotoTransfer(owner)
                        }
                    }, MediaConstraints())
                }
                override fun onSetFailure(error: String?) {
                    if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
                    Log.w(TAG, "photo offer remote description failed: $error")
                    cleanupPhotoTransfer(owner)
                }
                }, SessionDescription(SessionDescription.Type.OFFER, offer))
            }
        }
    }

    private fun setupPhotoReceiveChannel(dc: DataChannel, owner: IdentityOperationOwner) {
        dc.registerObserver(object : DataChannel.Observer {
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (!ownerIsValid(owner, outgoingPhotoTransferId)) return
                if (buffer.data.remaining() > PhotoPacketCodec.MAX_PACKET_BYTES) {
                    Log.w(TAG, "Oversized inbound photo packet rejected: ${buffer.data.remaining()} bytes")
                    return
                }
                // Copy data here (ByteBuffer becomes invalid after callback returns)
                val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
                val packet = bytes.toString(Charsets.UTF_8)
                // Dispatch to main: keeps all assembly state and cleanupPhotoTransfer on main thread
                // (dispose() from WebRTC callback thread = deadlock risk)
                runOnUiThread {
                    if (ownerIsValid(owner, outgoingPhotoTransferId)) {
                        handlePhotoPacket(packet, owner.lease)
                    }
                }
            }
            override fun onStateChange() {}
            override fun onBufferedAmountChange(p0: Long) {}
        })
    }

    private fun sendPhotoControlPacket(packet: String) {
        val dc = photoTransferDc ?: return
        if (dc.state() != DataChannel.State.OPEN) return
        runCatching {
            dc.send(
                DataChannel.Buffer(
                    java.nio.ByteBuffer.wrap(packet.toByteArray(Charsets.UTF_8)),
                    false
                )
            )
        }.onFailure { e ->
            Log.w(TAG, "photo control packet send failed: ${e.message}")
        }
    }

    private fun handlePhotoPacket(packet: String, lease: IdentityNetworkLease) {
        if (!identityLeaseIsValid(lease)) return
        when (val parsed = PhotoPacketCodec.parseIncoming(packet)) {
            is PhotoPacket.Start -> {
                // Accept both v1 (6 fields with chatId) and v2 (5 fields, no chatId).
                // chatId is unused — we trust outgoingPhotoChatId set by acceptIncoming.
                val transferId = parsed.transferId
                val totalChunks = parsed.totalChunks
                val encKeyB64 = parsed.encryptedKey
                val ivB64 = parsed.iv
                val trustedChatId = outgoingPhotoChatId ?: return

                if (transferId != outgoingPhotoTransferId) {
                    Log.w(TAG, "PHO_START rejected — unexpected transferId=$transferId")
                    return
                }

                // Bound array metadata here; per-chunk and cumulative encrypted bytes
                // are separately capped before any decoded chunk is retained.
                if (!PhotoPacketCodec.isSupportedChunkCount(totalChunks)) {
                    Log.w(TAG, "PHO_START rejected — invalid totalChunks=$totalChunks")
                    return
                }
                // Guard against PHO_START clobbering an in-flight assembly. Receiver-side
                // photoTransferPc setup usually prevents this,
                // but defend in depth.
                if (assemblingTransferId != null && assemblingTransferId != transferId) {
                    Log.w(TAG, "PHO_START while assembling ${assemblingTransferId} — ignoring new transfer $transferId")
                    return
                }

                val startCrypto = PhotoPacketCodec.decodeStartCrypto(
                    encKeyB64, ivB64, ::b64decode
                ) ?: run {
                    Log.w(TAG, "PHO_START rejected — malformed crypto fields")
                    return
                }
                val aesKeyBytes = runCatching {
                    val kf = java.security.KeyFactory.getInstance("EC")
                    val ephemPub = kf.generatePublic(
                        java.security.spec.X509EncodedKeySpec(startCrypto.ephemeralPublicKey)
                    )
                    var decrypted: ByteArray? = null
                    val keys = identityDecryptionKeyPairs
                    for (kp in keys) {
                        decrypted = runCatching {
                            val ka = javax.crypto.KeyAgreement.getInstance("ECDH")
                            ka.init(kp.private)
                            ka.doPhase(ephemPub, true)
                            val wrapAes = javax.crypto.spec.SecretKeySpec(sha256(ka.generateSecret()), "AES")
                            val wrapCipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                            wrapCipher.init(javax.crypto.Cipher.DECRYPT_MODE, wrapAes,
                                javax.crypto.spec.GCMParameterSpec(128, startCrypto.wrappingIv))
                            wrapCipher.doFinal(startCrypto.wrappedAesKey)
                        }.getOrNull()
                        if (decrypted != null) break
                    }
                    decrypted ?: error("No identity key decrypted photo key")
                }.getOrNull()?.takeIf { it.size == 32 } ?: run {
                    Log.w(TAG, "PHO_START rejected — photo key decrypt failed")
                    return
                }

                // Publish assembly state only after every attacker-controlled crypto
                // field has been decoded, bounded, and the wrapped key authenticated.
                assemblingTransferId = transferId
                assemblingChatId = trustedChatId
                assemblingExpected = totalChunks
                assemblingChunks = arrayOfNulls(totalChunks)
                assemblingReceived = 0
                assemblingEncryptedBytes = 0
                assemblingKey = aesKeyBytes
                assemblingIv = startCrypto.photoIv
                // Reset watchdog from "arm" state (set in proceedWithPhotoOffer)
                // to "active": next 90s of silence aborts.
                armReceiveWatchdog(IdentityOperationOwner(lease, transferId))
            }

            is PhotoPacket.Chunk -> {
                val transferId = parsed.transferId
                if (transferId != assemblingTransferId) return
                val index = parsed.index
                if (!PhotoPacketCodec.isSupportedEncodedChunk(parsed.encodedData)) {
                    Log.w(TAG, "PHO_CHUNK rejected — encoded chunk too large")
                    sendPhotoControlPacket(PhotoPacketCodec.formatNack(transferId, "chunk_too_large"))
                    cleanupPhotoTransfer()
                    return
                }
                val data = runCatching { b64decode(parsed.encodedData) }.getOrNull() ?: return
                val arr = assemblingChunks ?: return
                // Bounds check + dedup: duplicate index would double-count assemblingReceived
                // and falsely satisfy assemblingReceived == assemblingExpected with a hole.
                if (index in 0 until arr.size && arr[index] == null) {
                    if (!PhotoPacketCodec.canRetainChunk(assemblingEncryptedBytes, data.size)) {
                        Log.w(TAG, "PHO_CHUNK rejected — encrypted photo byte cap exceeded")
                        sendPhotoControlPacket(PhotoPacketCodec.formatNack(transferId, "photo_too_large"))
                        cleanupPhotoTransfer()
                        return
                    }
                    arr[index] = data
                    assemblingReceived++
                    assemblingEncryptedBytes += data.size
                }
                // Reset the watchdog — peer is alive.
                armReceiveWatchdog(IdentityOperationOwner(lease, transferId))
            }

            is PhotoPacket.Abort -> {
                val transferId = parsed.transferId
                if (transferId != assemblingTransferId) return
                Log.d(TAG, "PHO_ABORT received tid=$transferId")
                runOnUiThread {
                    Toast.makeText(this, "Sender aborted the transfer", Toast.LENGTH_SHORT).show()
                }
                cleanupPhotoTransfer()
            }

            is PhotoPacket.End -> {
                val transferId = parsed.transferId
                if (transferId != assemblingTransferId) return

                val chunks = assemblingChunks ?: return
                val key = assemblingKey ?: return
                val iv = assemblingIv ?: return
                // Captured from trusted outgoingPhotoChatId only after START validation;
                // the legacy packet chatId never participates in local file routing.
                val chatId = assemblingChatId ?: return

                // C5: verify all chunks arrived before attempting decryption
                if (assemblingReceived != assemblingExpected) {
                    runOnUiThread {
                        Toast.makeText(this,
                            "Photo transfer incomplete ($assemblingReceived/${assemblingExpected} chunks)",
                            Toast.LENGTH_SHORT).show()
                    }
                    sendPhotoControlPacket(PhotoPacketCodec.formatNack(transferId, "incomplete"))
                    cleanupPhotoTransfer()
                    resetAssembly()
                    return
                }

                // Concatenate chunks via ByteArrayOutputStream. The previous
                // `fold(ByteArray(0)) { acc, b -> acc + b }` was O(N²) — for a
                // 1 MB photo it allocated ~50 MB of intermediate arrays and OOM'd
                // on low-memory devices.
                val totalSize = chunks.sumOf { it?.size ?: 0 }
                val baos = java.io.ByteArrayOutputStream(totalSize)
                chunks.forEach { it?.let(baos::write) }
                val encryptedBytes = baos.toByteArray()

                val photoBytes = runCatching {
                    val aesKey = javax.crypto.spec.SecretKeySpec(key, "AES")
                    val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(javax.crypto.Cipher.DECRYPT_MODE, aesKey, javax.crypto.spec.GCMParameterSpec(128, iv))
                    cipher.doFinal(encryptedBytes)
                }.getOrElse { e ->
                    runOnUiThread { Toast.makeText(this, "Photo decrypt failed: ${e.message}", Toast.LENGTH_SHORT).show() }
                    sendPhotoControlPacket(PhotoPacketCodec.formatNack(transferId, "decrypt_failed"))
                    cleanupPhotoTransfer()
                    resetAssembly()
                    return
                }

                ioScope.launch {
                    try {
                        if (!identityLeaseIsValid(lease)) return@launch
                        val destination = try {
                            incomingPhotoFileStore.store(chatId, transferId, photoBytes)
                        } catch (e: Exception) {
                            Log.w(TAG, "photo save failed: ${e.message}")
                            withContext(Dispatchers.Main) {
                                if (!identityLeaseIsValid(lease)) return@withContext
                                incomingPhotoCompletionProcessor(lease).fileStoreFailed(transferId)
                                Toast.makeText(
                                    this@MainActivity,
                                    "Photo save failed",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            return@launch
                        }

                        if (!identityLeaseIsValid(lease)) {
                            runCatching { destination.delete() }
                            return@launch
                        }

                        withContext(Dispatchers.Main) {
                            if (!identityLeaseIsValid(lease)) return@withContext
                            val result = incomingPhotoCompletionProcessor(lease).process(
                                IncomingPhotoCompletionRequest(
                                    transferId = transferId,
                                    chatId = chatId,
                                    finalPath = destination.absolutePath
                                )
                            )
                            when (result) {
                                IncomingPhotoCompletionResult.LOOKUP_FAILED,
                                IncomingPhotoCompletionResult.HISTORY_PERSISTENCE_FAILED ->
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Photo save failed",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                IncomingPhotoCompletionResult.ACK_SEND_FAILED ->
                                    Log.w(TAG, "photo ACK send failed: $transferId")
                                else -> Unit
                            }
                        }
                    } finally {
                        withContext(Dispatchers.Main) {
                            if (identityLeaseIsValid(lease) && assemblingTransferId == transferId) {
                                cleanupPhotoTransfer()
                                resetAssembly()
                            }
                        }
                    }
                }

                return
            }
            null -> Unit
        }
    }

    private fun onIncomingPhotoPersisted(
        request: IncomingPhotoCompletionRequest,
        lease: IdentityNetworkLease
    ) {
        if (!identityLeaseIsValid(lease)) return
        notifyIncomingMessage(request.chatId, "📷 Photo")
        Toast.makeText(this, "Photo received", Toast.LENGTH_SHORT).show()
    }

    private fun resetAssembly() {
        assemblingTransferId = null
        assemblingChatId = null
        assemblingChunks = null
        assemblingExpected = 0
        assemblingEncryptedBytes = 0
        assemblingKey = null
        assemblingIv = null
        assemblingReceived = 0
        cancelReceiveWatchdog()
    }

    private val receiveWatchdogHandler by lazy { android.os.Handler(mainLooper) }

    private fun armReceiveWatchdog(owner: IdentityOperationOwner) {
        cancelReceiveWatchdog()
        val task = Runnable {
            val tid = assemblingTransferId
            val currentTransferId = outgoingPhotoTransferId ?: tid
            if (tid != null && ownerIsValid(owner, currentTransferId) && owner.operationId == tid) {
                Log.w(TAG, "Photo receive watchdog fired: tid=$tid, dropping stale assembly")
                runOnUiThread {
                    if (!ownerIsValid(owner, outgoingPhotoTransferId ?: assemblingTransferId)) {
                        return@runOnUiThread
                    }
                    Toast.makeText(this@MainActivity,
                        "Photo receive timed out — sender unreachable",
                        Toast.LENGTH_SHORT).show()
                }
                cleanupPhotoTransfer()
            }
        }
        assemblingWatchdog = task
        receiveWatchdogHandler.postDelayed(task, PHOTO_RECEIVE_TIMEOUT_MS)
    }

    private fun cancelReceiveWatchdog() {
        assemblingWatchdog?.let { receiveWatchdogHandler.removeCallbacks(it) }
        assemblingWatchdog = null
    }

    /**
     * Rewrites a `[PHOTO_PENDING:path|tid]` chat log entry to either `[PHOTO:path]`
     * (success) or `[PHOTO_FAILED:path]` (failure). Triggered when the outgoing
     * transfer completes or aborts. Called on main thread.
     */
    private fun rewriteChatLogPhotoEntry(chatId: String, transferId: String, success: Boolean) {
        val log = messageLogFor(chatId).toString()
        val pendingMarker = "[PHOTO_PENDING:"
        val tidTag = "|$transferId]"
        val rewritten = buildString(log.length) {
            var i = 0
            while (i < log.length) {
                val start = log.indexOf(pendingMarker, i)
                if (start < 0) {
                    append(log, i, log.length)
                    break
                }
                append(log, i, start)
                val end = log.indexOf("]", start)
                if (end < 0) {
                    append(log, start, log.length)
                    break
                }
                val full = log.substring(start, end + 1)
                if (full.endsWith(tidTag)) {
                    val path = full.removePrefix(pendingMarker).removeSuffix(tidTag)
                    append(if (success) "[PHOTO:$path]" else "[PHOTO_FAILED:$path]")
                } else {
                    append(full)
                }
                i = end + 1
            }
        }
        if (rewritten != log) {
            messageLogs[chatId] = StringBuilder(rewritten)
            prefs.edit().putString(chatLogKey(chatId), rewritten).apply()
            if (binding.chatScreen.visibility == View.VISIBLE && chatId == remoteId) {
                refreshChatDisplay(chatId)
            }
        }
    }

    private fun cleanupPhotoTransfer(owner: IdentityOperationOwner? = null) {
        val peer = photoTransferPc
        val transfer = outgoingPhotoTransferId
        // Dispose on the same dispatcher that applies ICE changes, outside the shared bookkeeping lock.
        runOnUiThread {
            if (photoTransferPc !== peer || outgoingPhotoTransferId != transfer ||
                (owner != null && !ownerIsValid(owner, transfer))
            ) return@runOnUiThread
            val channel = photoTransferDc
            synchronized(photoTransferLock) {
                photoTransferDc = null
                photoTransferPc = null
                outgoingPhotoTransferId = null
                outgoingPhotoChatId = null
                photoSendInProgress = false
                outgoingPhotoCompletionHandled = false
            }
            closePhotoIceRenewal()
            photoTransferListeners.forEach { runCatching { it.remove() } }
            photoTransferListeners.clear()
            runCatching { channel?.close() }
            runCatching { peer?.dispose() }
            resetAssembly()
        }
    }

    /**
     * Full-screen photo viewer. Matches the drawer dark theme: black background,
     * pill-shaped action buttons (Save · Share · Close) in a row at the bottom.
     * The image supports pinch-to-zoom, double-tap zoom, and one-finger pan
     * via matrix transforms on a custom ZoomableImageView. Uses a plain Dialog
     * (not AlertDialog) so the system insets don't push the image up.
     */
    private fun showFullScreenPhoto(path: String) {
        val file = File(path)
        if (!file.exists()) {
            Toast.makeText(this, "Photo file not found", Toast.LENGTH_SHORT).show()
            return
        }
        val bmp = BitmapFactory.decodeFile(path) ?: return
        val dp = resources.displayMetrics.density

        val root = android.widget.FrameLayout(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val image = ZoomableImageView(this).apply {
            setImageBitmap(bmp)
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(image)

        val actionBar = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            val pad = (12 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM
            )
            setBackgroundColor(0xCC000000.toInt())
        }

        val dialog = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)

        fun pillButton(label: String, primary: Boolean, onClick: () -> Unit): android.widget.TextView {
            return android.widget.TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@MainActivity,
                    if (primary) R.color.text_on_accent else R.color.text_primary))
                gravity = android.view.Gravity.CENTER
                background = ContextCompat.getDrawable(
                    this@MainActivity,
                    if (primary) R.drawable.bg_action_primary else R.drawable.bg_action_neutral
                )
                val padH = (18 * dp).toInt()
                val padV = (10 * dp).toInt()
                setPadding(padH, padV, padH, padV)
                minHeight = (48 * dp).toInt()
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }
        }

        val saveBtn = pillButton("💾 Save", primary = true) {
            savePhotoToGallery(file)
        }
        val shareBtn = pillButton("↗ Share", primary = false) {
            sharePhotoFile(file)
        }
        val closeBtn = pillButton("✕ Close", primary = false) {
            dialog.dismiss()
        }
        val gap = (8 * dp).toInt()
        actionBar.addView(saveBtn, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        actionBar.addView(shareBtn, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        actionBar.addView(closeBtn, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(actionBar)

        // Single tap (without zoom gesture) -> toggle action bar. The
        // ZoomableImageView forwards single-tap-confirmed up through GestureDetector.
        image.onSingleTapUp = {
            actionBar.visibility =
                if (actionBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        image.onLongPress = {
            AlertDialog.Builder(this)
                .setItems(arrayOf("Save to gallery", "Share", "Close")) { _, i ->
                    when (i) {
                        0 -> savePhotoToGallery(file)
                        1 -> sharePhotoFile(file)
                        2 -> dialog.dismiss()
                    }
                }
                .show()
        }

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0xFF000000.toInt()))
            setLayout(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        dialog.show()
    }

    /**
     * ImageView subclass that supports pinch-to-zoom, double-tap zoom toggle
     * and one-finger pan via Matrix transforms. Initial fit is FIT_CENTER
     * (handled by computeBaseMatrix on the first layout pass), so the image
     * appears centered in the viewport — unlike AlertDialog's default which
     * pushes content to the top of the dialog frame.
     */
    private inner class ZoomableImageView(ctx: Context) : ImageView(ctx) {
        private val MODE_NONE = 0
        private val MODE_DRAG = 1
        private val MODE_ZOOM = 2

        private val matrixCurr = android.graphics.Matrix()
        private val matrixSaved = android.graphics.Matrix()
        private var scaleFactor = 1f
        private val minScale = 1f
        private val maxScale = 6f
        private var lastTouchX = 0f
        private var lastTouchY = 0f
        private var mode = MODE_NONE
        private var baseConfigured = false

        var onSingleTapUp: (() -> Unit)? = null
        var onLongPress: (() -> Unit)? = null

        private val scaleDetector = android.view.ScaleGestureDetector(ctx,
            object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                    val newScale = (scaleFactor * detector.scaleFactor)
                        .coerceIn(minScale, maxScale)
                    val factor = newScale / scaleFactor
                    scaleFactor = newScale
                    matrixCurr.postScale(factor, factor, detector.focusX, detector.focusY)
                    clampMatrix()
                    imageMatrix = matrixCurr
                    return true
                }
            })

        private val gestureDetector = android.view.GestureDetector(ctx,
            object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                    onSingleTapUp?.invoke()
                    return true
                }
                override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                    val targetScale = if (scaleFactor > 1.05f) minScale else 2.5f
                    val factor = targetScale / scaleFactor
                    scaleFactor = targetScale
                    matrixCurr.postScale(factor, factor, e.x, e.y)
                    clampMatrix()
                    imageMatrix = matrixCurr
                    return true
                }
                override fun onLongPress(e: android.view.MotionEvent) {
                    onLongPress?.invoke()
                }
            })

        init {
            scaleType = ScaleType.MATRIX
            isClickable = true
            isFocusable = true
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            baseConfigured = false
            configureBaseMatrix()
        }

        override fun setImageBitmap(bm: android.graphics.Bitmap?) {
            super.setImageBitmap(bm)
            baseConfigured = false
            if (width > 0 && height > 0) configureBaseMatrix()
        }

        private fun configureBaseMatrix() {
            val drawable = drawable ?: return
            val dW = drawable.intrinsicWidth.toFloat()
            val dH = drawable.intrinsicHeight.toFloat()
            if (dW <= 0f || dH <= 0f || width <= 0 || height <= 0) return
            val scale = minOf(width / dW, height / dH)
            val tx = (width - dW * scale) / 2f
            val ty = (height - dH * scale) / 2f
            matrixCurr.reset()
            matrixCurr.postScale(scale, scale)
            matrixCurr.postTranslate(tx, ty)
            scaleFactor = 1f
            imageMatrix = matrixCurr
            baseConfigured = true
        }

        private fun clampMatrix() {
            // Re-center single axis if image is smaller than viewport on that axis.
            val vals = FloatArray(9)
            matrixCurr.getValues(vals)
            val curScale = vals[android.graphics.Matrix.MSCALE_X]
            val drawable = drawable ?: return
            val w = drawable.intrinsicWidth * curScale
            val h = drawable.intrinsicHeight * curScale
            var dx = 0f
            var dy = 0f
            val tx = vals[android.graphics.Matrix.MTRANS_X]
            val ty = vals[android.graphics.Matrix.MTRANS_Y]
            if (w < width) {
                dx = (width - w) / 2f - tx
            } else {
                if (tx > 0f) dx = -tx
                else if (tx + w < width) dx = width - (tx + w)
            }
            if (h < height) {
                dy = (height - h) / 2f - ty
            } else {
                if (ty > 0f) dy = -ty
                else if (ty + h < height) dy = height - (ty + h)
            }
            if (dx != 0f || dy != 0f) matrixCurr.postTranslate(dx, dy)
        }

        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    matrixSaved.set(matrixCurr)
                    lastTouchX = event.x
                    lastTouchY = event.y
                    mode = MODE_DRAG
                }
                android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                    mode = MODE_ZOOM
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (mode == MODE_DRAG && !scaleDetector.isInProgress) {
                        val dx = event.x - lastTouchX
                        val dy = event.y - lastTouchY
                        matrixCurr.postTranslate(dx, dy)
                        clampMatrix()
                        imageMatrix = matrixCurr
                        lastTouchX = event.x
                        lastTouchY = event.y
                    }
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_POINTER_UP -> {
                    mode = MODE_NONE
                }
            }
            return true
        }
    }

    /**
     * Drop the photo into the device's Pictures/X-link bucket so it shows up
     * in the gallery. Uses MediaStore on API 29+ (no permission needed under
     * scoped storage); falls back to public ExternalStorage on pre-Q which is
     * gated by the maxSdkVersion=28 WRITE_EXTERNAL_STORAGE permission in the
     * manifest.
     */
    private fun savePhotoToGallery(src: File) {
        val name = "xlink_${System.currentTimeMillis()}.jpg"
        ioScope.launch {
            val ok = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                            "${android.os.Environment.DIRECTORY_PICTURES}/X-link")
                        put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val resolver = contentResolver
                    val uri = resolver.insert(
                        android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                    ) ?: error("MediaStore insert returned null")
                    resolver.openOutputStream(uri)?.use { out ->
                        src.inputStream().use { it.copyTo(out) }
                    } ?: error("Cannot open output stream")
                    values.clear()
                    values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        android.os.Environment.getExternalStoragePublicDirectory(
                            android.os.Environment.DIRECTORY_PICTURES
                        ),
                        "X-link"
                    )
                    if (!dir.exists()) dir.mkdirs()
                    val dst = File(dir, name)
                    src.copyTo(dst, overwrite = false)
                    // Notify gallery
                    sendBroadcast(android.content.Intent(
                        android.content.Intent.ACTION_MEDIA_SCANNER_SCAN_FILE,
                        android.net.Uri.fromFile(dst)
                    ))
                }
            }.isSuccess
            runOnUiThread {
                Toast.makeText(
                    this@MainActivity,
                    if (ok) "Saved to gallery" else "Save failed",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun sharePhotoFile(src: File) {
        val uri = runCatching {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", src)
        }.getOrNull() ?: run {
            Toast.makeText(this, "Cannot share this file", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(android.content.Intent.createChooser(intent, "Share photo"))
    }

    // ─── End Photo Transfer ───────────────────────────────────────────────────

    private fun startCallSetupTimeout(callId: String, sessionId: String) {
        val lease = captureIdentityLease() ?: return
        val owner = IdentityOperationOwner(lease, callOwnerId(callId, sessionId) ?: return)
        cancelCallTimeout()
        callTimeoutJob = ioScope.launch {
            for (secondsLeft in CALL_SETUP_TIMEOUT_SECONDS downTo 1) {
                val stillWaiting = ownerIsValid(owner, callOwnerId()) && currentCallId == callId &&
                    currentSessionId == sessionId &&
                    !recording &&
                    (!::peerConnection.isInitialized ||
                        peerConnection.connectionState() != PeerConnection.PeerConnectionState.CONNECTED)
                if (!stillWaiting) return@launch
                updateOutgoingCallCountdown(secondsLeft)
                delay(1_000L)
            }

            val timedOut = ownerIsValid(owner, callOwnerId()) && currentCallId == callId &&
                currentSessionId == sessionId &&
                !recording &&
                (!::peerConnection.isInitialized ||
                    peerConnection.connectionState() != PeerConnection.PeerConnectionState.CONNECTED)
            if (!timedOut) return@launch

            db?.collection("calls")?.document(callId)?.update(
                mapOf(
                    "state" to "ended",
                    "endedBy" to localId,
                    "endedSessionId" to sessionId,
                    "endedReason" to "timeout",
                    "endedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
                )
            )

            runOnUiThread {
                if (!ownerIsValid(owner, callOwnerId()) || recording ||
                    (::peerConnection.isInitialized && peerConnection.connectionState() == PeerConnection.PeerConnectionState.CONNECTED)
                ) return@runOnUiThread
                cancelIncomingCallNotification()
                resetPeerConnection(createLocalChannels = false)
                returnToPostCallScreen()
                showCallControls(false)
                binding.status.text = "Call timed out"
                if (binding.chatScreen.visibility == View.VISIBLE) {
                    binding.chatStatus.text = "Call timed out"
                }
                updateDebugStatus("call timeout")
            }
        }
    }

    private fun cancelCallTimeout() {
        callTimeoutJob?.cancel()
        callTimeoutJob = null
    }

    private fun startCallTimer() {
        val lease = captureIdentityLease() ?: return
        val owner = IdentityOperationOwner(lease, callOwnerId() ?: return)
        if (callStartedAtMs == 0L) callStartedAtMs = System.currentTimeMillis()
        if (callTimerJob?.isActive == true) return
        callTimerJob = ioScope.launch {
            while (isActive) {
                val elapsedSeconds = ((System.currentTimeMillis() - callStartedAtMs) / 1000L)
                    .coerceAtLeast(0L)
                runOnUiThread {
                    if (!ownerIsValid(owner, callOwnerId()) || !recording) return@runOnUiThread
                    binding.callTimer.text = formatCallDuration(elapsedSeconds)
                    binding.activeCallStatus.text = "Connected"
                }
                delay(1_000L)
            }
        }
    }

    private fun stopCallTimer() {
        callTimerJob?.cancel()
        callTimerJob = null
        callStartedAtMs = 0L
        if (::binding.isInitialized) {
            runOnUiThread { binding.callTimer.text = "00:00" }
        }
    }

    private fun formatCallDuration(totalSeconds: Long): String {
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    private fun attachLocalWebRtcAudio() {
        if (localWebRtcAudioTrack != null) return
        val constraints = MediaConstraints().apply {
            optional.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            optional.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            optional.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            optional.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
            optional.add(MediaConstraints.KeyValuePair("googTypingNoiseDetection", "true"))
        }
        CallAudioResources.open(hasRecordAudioPermission()) { resources ->
            val source = peerFactory.createAudioSource(constraints)
            resources.onInputRelease(source::dispose)
            val track = peerFactory.createAudioTrack("audio-$localId", source)
            resources.onOutputRelease(track::dispose)
            check(track.setEnabled(!micMuted)) { "Could not enable WebRTC audio" }
            checkNotNull(peerConnection.addTrack(track, listOf("stream-$localId"))) {
                "Could not attach WebRTC audio"
            }
            localWebRtcAudioSource = source
            localWebRtcAudioTrack = track
            Log.d(LOG_TAG, "local WebRTC audio attached mode=${currentVoiceMode.label}")
        }
    }

    private fun startWebRtcAudio() {
        if (recording) return
        try {
            val track = checkNotNull(localWebRtcAudioTrack) { "WebRTC audio track is unavailable" }
            configureAudioForCall()
            check(track.setEnabled(!micMuted)) { "Could not enable WebRTC audio" }
            recording = true
            cancelCallTimeout()
            updateDebugStatus("webrtc audio ${currentVoiceMode.label}")
            showActiveCallScreen()
            startCallTimer()
        } catch (error: Exception) {
            audioFailed(error)
        }
    }

    private fun audioFailed(error: Throwable) {
        Log.e(LOG_TAG, "Call audio failed", error)
        stopAudio()
        Toast.makeText(this, R.string.call_audio_unavailable, Toast.LENGTH_LONG).show()
        disconnectCall()
    }

    private fun startAudio() {
        val lease = captureIdentityLease() ?: return
        val owner = IdentityOperationOwner(lease, callOwnerId() ?: return)
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            runOnUiThread { if (ownerIsValid(owner, callOwnerId())) startAudio() }
            return
        }
        if (!ownerIsValid(owner, callOwnerId()) || recording) return
        if (!hasRecordAudioPermission()) {
            audioFailed(SecurityException("Microphone permission is required"))
            return
        }
        if (!currentVoiceMode.webRtcAudio && voiceChannel?.state() != DataChannel.State.OPEN) {
            updateDebugStatus("voice not open")
            return
        }
        if (!ensureCallForeground(owner)) return
        if (currentVoiceMode.webRtcAudio) {
            startWebRtcAudio()
            return
        }
        val mode = currentVoiceMode
        val packets = voiceSession
        val channel = voiceChannel ?: return
        val session = try {
            configureAudioForCall()
            val preferredType = if (speakerEnabled) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            } else {
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            }
            Codec2AudioSession.open(this, mode.codec2Mode, RAW_PCM_SAMPLES_PER_FRAME, findOutputDevice(preferredType))
        } catch (error: Exception) {
            audioFailed(error)
            return
        }
        codec2AudioSession = session
        recording = true
        cancelCallTimeout()
        val record = session.record
        val track = session.track
        val encoder = session.encoder
        val decoder = session.decoder
        val frameSize = session.frameSize
        val frameMs = session.frameMs
        updateDebugStatus("audio ${frameSize}sp ${frameMs}ms ${mode.label}")
        recordJob = ioScope.launch {
            try {
                val buf = ShortArray(frameSize)
                val mutedFrame = ShortArray(frameSize)
                Log.d(LOG_TAG, "record loop start muted=$micMuted")
                while (recording && codec2AudioSession === session) {
                    val read = record.read(buf, 0, frameSize)
                    if (read > 0) {
                        val source = if (micMuted) {
                            mutedFrame
                        } else if (read == frameSize) {
                            buf
                        } else {
                            buf.copyOf(frameSize)
                        }
                        val prepared = if (mode.rawPcm) source else preparePcmForCodec2(source, mode)
                        val encoded = if (mode.rawPcm) {
                            pcmToBytes(prepared)
                        } else {
                            encoder?.encode(prepared) ?: continue
                        }
                        if (packets.send(encoded) { packet ->
                            channel.state() == DataChannel.State.OPEN &&
                                channel.send(DataChannel.Buffer(ByteBuffer.wrap(packet), false))
                        } && packets.sent % 25 == 0) updateDebugStatus("voice sent")
                    } else if (read < 0) {
                        Log.w(LOG_TAG, "record read error=$read")
                        delay(frameMs)
                    } else {
                        // read == 0: transient mic stall — yield instead of busy-looping CPU.
                        delay(frameMs)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.e(LOG_TAG, "record loop failed", error)
                runOnUiThread { if (codec2AudioSession === session) audioFailed(error) }
            } finally {
                Log.d(LOG_TAG, "record loop stop recording=$recording")
                runCatching { session.closeInput() }.onFailure { Log.w(LOG_TAG, "Audio input cleanup failed", it) }
            }
        }.also { job ->
            job.invokeOnCompletion {
                runCatching { session.closeInput() }.onFailure { Log.w(LOG_TAG, "Audio input cleanup failed", it) }
            }
        }

        playJob = ioScope.launch {
            try {
                Log.d(LOG_TAG, "play loop start")
                while (recording && codec2AudioSession === session) {
                    val encoded = packets.nextFrame()
                    val pcm = if (encoded != null) {
                        if (mode.rawPcm) {
                            bytesToPcm(encoded, frameSize)
                        } else {
                            decoder?.decode(encoded) ?: ShortArray(frameSize)
                        }
                    } else {
                        ShortArray(frameSize)
                    }
                    val byteBuf = ByteArray(pcm.size * 2)
                    ByteBuffer.wrap(byteBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm)
                    val written = track.write(byteBuf, 0, byteBuf.size)
                    if (written < 0) {
                        updateDebugStatus("play write=$written")
                        delay(frameMs)
                    }
                    packets.didPlay()
                    if (packets.played % 25 == 0) updateDebugStatus("voice play")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.e(LOG_TAG, "play loop failed", error)
                runOnUiThread { if (codec2AudioSession === session) audioFailed(error) }
            } finally {
                Log.d(LOG_TAG, "play loop stop recording=$recording")
                runCatching { session.closeOutput() }.onFailure { Log.w(LOG_TAG, "Audio output cleanup failed", it) }
            }
        }.also { job ->
            job.invokeOnCompletion {
                runCatching { session.closeOutput() }.onFailure { Log.w(LOG_TAG, "Audio output cleanup failed", it) }
            }
        }
        if (recordJob?.isActive != true || playJob?.isActive != true) {
            audioFailed(IllegalStateException("Audio workers did not start"))
            return
        }
        showActiveCallScreen()
        startCallTimer()
    }

    private fun preparePcmForCodec2(source: ShortArray, mode: VoiceMode): ShortArray {
        var sumSquares = 0.0
        for (sample in source) {
            sumSquares += (sample.toDouble() * sample.toDouble())
        }
        val rms = kotlin.math.sqrt(sumSquares / source.size.toDouble())
        val targetRms = when (mode) {
            VoiceMode.BASE -> CODEC2_BASE_TARGET_RMS
            else -> CODEC2_TARGET_RMS
        }
        val maxGain = when (mode) {
            VoiceMode.BASE -> CODEC2_BASE_MAX_GAIN
            else -> CODEC2_MAX_GAIN
        }
        val gain = when {
            rms < 1.0 -> 1.0
            else -> (targetRms / rms).coerceIn(0.65, maxGain)
        }

        val output = ShortArray(source.size)
        for (i in source.indices) {
            val amplified = source[i].toDouble() * gain
            output[i] = amplified
                .coerceIn(-CODEC2_LIMIT.toDouble(), CODEC2_LIMIT.toDouble())
                .toInt()
                .toShort()
        }
        return output
    }

    private fun pcmToBytes(pcm: ShortArray): ByteArray {
        val bytes = ByteArray(pcm.size * 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm)
        return bytes
    }

    private fun bytesToPcm(bytes: ByteArray, frameSize: Int): ShortArray {
        val samples = ShortArray(frameSize)
        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        shorts.get(samples, 0, minOf(samples.size, shorts.remaining()))
        return samples
    }

    private fun listenCandidates() {
        val lease = captureIdentityLease() ?: return
        val firestore = db ?: return
        val callId = currentCallId ?: return
        val listener = firestore.collection("calls").document(callId)
            .collection("candidates")
            .addSnapshotListener { snap, _ ->
                if (!identityLeaseIsValid(lease) || callIceRenewal?.usesCompleteSdp == true) return@addSnapshotListener
                snap?.documentChanges?.forEach {
                    if (!identityLeaseIsValid(lease)) return@forEach
                    val document = it.document
                    val map = document.data
                    val sessionId = map["sessionId"] as? String
                    if (sessionId != currentSessionId) return@forEach
                    if (!processedCandidateIds.add(document.id)) return@forEach
                    if (map["sender"] == localId) return@forEach
                    val sdpMid = map["sdpMid"] as String?
                    val sdpMLineIndex = (map["sdpMLineIndex"] as? Long)?.toInt() ?: return@forEach
                    val candidate = map["candidate"] as String? ?: return@forEach
                    Log.d(LOG_TAG, "remote candidate ${candidateType(candidate)} mid=$sdpMid")
                    val cand = IceCandidate(sdpMid, sdpMLineIndex, candidate)
                    if (!callPeerDisposed) peerConnection.addIceCandidate(cand)
                }
        }
        addListener(listener)
    }

    private fun candidateType(candidate: String): String =
        candidate.substringAfter(" typ ", "unknown").substringBefore(' ')

    private fun firestoreOrWarn(): FirebaseFirestore? {
        val firestore = db
        if (firestore == null) {
            runOnUiThread { binding.status.setText(R.string.missing_firebase_config) }
        }
        return firestore
    }

    private fun identityReadyForSend(): Boolean {
        val lease = captureIdentityLease()
        if (identityMigrationReady && identityPublicKeyPair != null && identityLeaseIsValid(lease)) {
            return true
        }
        showIdentityUnavailable()
        return false
    }

    private fun showIdentityUnavailable() {
        runOnUiThread {
            binding.status.setText(R.string.identity_verification_unavailable_retrying)
            renderIdentityStatus()
            Toast.makeText(this, identityStatusMessage, Toast.LENGTH_SHORT).show()
        }
    }

    private fun disposeCallPeer() {
        if (callPeerDisposed) return
        callPeerDisposed = true
        closeVideoResources()
        val voice = voiceChannel
        val messages = messageChannel
        voiceChannel = null
        messageChannel = null
        runCatching { voice?.close() }.onFailure { Log.w(TAG, "Voice channel close failed", it) }
        runCatching { messages?.close() }.onFailure { Log.w(TAG, "Message channel close failed", it) }
        disposeLocalWebRtcAudio()
        runCatching { peerConnection.close() }.onFailure { Log.w(TAG, "call peer close failed", it) }
        runCatching { peerConnection.dispose() }.onFailure { Log.w(TAG, "call peer disposal failed", it) }
    }

    private fun resetPeerConnection(
        createLocalChannels: Boolean,
        owner: IdentityOperationOwner? = null,
        turnResult: TurnCredentialResult? = null,
        operationCallId: String? = null,
        operationSessionId: String? = null
    ): Boolean {
        videoPeerGeneration++
        videoPausedByLifecycle = false
        closeVideoResources()
        callIceRenewal?.close()
        callIceRenewal = null
        cancelCallTimeout()
        stopAudio()
        removeListeners()
        disposeCallPeer()
        clearCallState()
        currentCallId = operationCallId
        currentSessionId = operationSessionId
        val initialized = initPeerConnection(
            createLocalChannels,
            owner?.lease ?: captureIdentityLease(),
            owner,
            turnResult
        )
        if (!initialized) clearCallState()
        if (owner != null && pendingCallSetupOwnerId == owner.operationId) {
            pendingCallSetupOwnerId = null
        }
        if (!createLocalChannels) {
            runOnUiThread {
                showCallControls(false)
                binding.addContactScreen.visibility = View.GONE
                binding.outgoingCallScreen.visibility = View.GONE
                binding.activeCallScreen.visibility = View.GONE
            }
        }
        return initialized
    }

    private fun disconnectCall() {
        val firestore = db
        val callId = currentCallId
        val sessionId = currentSessionId
        val lease = captureIdentityLease()
        if (firestore != null && callId != null && sessionId != null) {
            val callRef = firestore.collection("calls").document(callId)
            callRef.update(
                mapOf(
                    "state" to "ended",
                    "endedBy" to localId,
                    "endedSessionId" to sessionId,
                    "endedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
                )
            ).addOnCompleteListener { result ->
                if (!result.isSuccessful) Log.w(TAG, "Could not signal call end", result.exception)
                if (identityLeaseIsValid(lease) && (currentCallId != callId || currentSessionId == sessionId)) {
                    callRef.delete().addOnFailureListener { Log.w(TAG, "clearCallDocument failed", it) }
                }
            }
        }
        // Local teardown is immediate; an old server completion never resets a new call.
        cancelIncomingCallNotification()
        resetPeerConnection(createLocalChannels = false)
        returnToPostCallScreen()
        showCallControls(false)
        updateDebugStatus("disconnected")
    }

    private fun disposeLocalWebRtcAudio() {
        val track = localWebRtcAudioTrack
        val source = localWebRtcAudioSource
        localWebRtcAudioTrack = null
        localWebRtcAudioSource = null
        runCatching { track?.dispose() }.onFailure { Log.w(LOG_TAG, "WebRTC track cleanup failed", it) }
        runCatching { source?.dispose() }.onFailure { Log.w(LOG_TAG, "WebRTC source cleanup failed", it) }
    }

    private fun stopAudio() {
        voiceSession.close()
        recording = false
        foregroundCallOwner = null
        runCatching { CallForegroundService.stop(this) }.onFailure { Log.w(LOG_TAG, "Call service stop failed", it) }
        stopCallTimer()
        val session = codec2AudioSession
        codec2AudioSession = null
        session?.stop()
        if (recordJob == null) runCatching { session?.closeInput() }.onFailure { Log.w(LOG_TAG, "Audio startup input cleanup failed", it) }
        if (playJob == null) runCatching { session?.closeOutput() }.onFailure { Log.w(LOG_TAG, "Audio startup output cleanup failed", it) }
        recordJob?.cancel()
        playJob?.cancel()
        recordJob = null
        playJob = null
        runCatching { localWebRtcAudioTrack?.setEnabled(false) }
            .onFailure { Log.w(LOG_TAG, "WebRTC audio stop failed", it) }
        runCatching { restoreAudioAfterCall() }.onFailure { Log.w(LOG_TAG, "Audio route restore failed", it) }
    }

    private fun releaseSharedCodec() {
        if (::codec2.isInitialized) {
            codec2.release()
        }
    }

    private fun clearCallState() {
        voiceSession.close()
        voiceSession = VoiceSession()
        processedCandidateIds.clear()
        answerProcessed = false
        offerProcessed = false
        micMuted = false
        speakerEnabled = true
        currentSessionId = null
        currentCallId = null
        runOnUiThread { updateActiveCallButtons() }
    }

    private fun updateDebugStatus(event: String) {
        val pcState = if (!callPeerDisposed) peerConnection.connectionState().toString() else "none"
        val peer = remoteId.takeIf { it.isNotBlank() }?.let { contactName(it) } ?: "no contact"
        val status = "$localId -> $peer | $event | v ${voiceSession.sent}/${voiceSession.received}/${voiceSession.played}"
        Log.d(
            LOG_TAG,
            "$status pc=$pcState voice=${voiceChannel?.state()} msg=${messageChannel?.state()}"
        )
        runOnUiThread {
            binding.status.text = status
        }
    }

    private fun addListener(listener: ListenerRegistration) {
        synchronized(listeners) {
            listeners += listener
        }
    }

    private fun removeListeners() {
        synchronized(listeners) {
            listeners.forEach { it.remove() }
            listeners.clear()
        }
    }

    override fun onDestroy() {
        authAttempt.reset()
        onboardingDialog?.dismiss()
        onboardingDialog = null
        NotificationForegroundState.onStopped(this)
        // Revoke callback capabilities before any listener/native cleanup.
        deactivateIdentityNetwork()
        runCatching { unregisterReceiver(audioServiceFailureReceiver) }
            .onFailure { Log.w(LOG_TAG, "Audio service receiver cleanup failed", it) }
        unregisterReceiver(tokenRefreshReceiver)
        cancelUpdateOperation()
        pendingBackupSecret?.fill(0)
        pendingBackupSecret = null
        pendingRestoreUri = null
        super.onDestroy()
        identityMigrationJob?.cancel()
        identityMigrationJob = null
        securePrefsUnavailableDialog?.dismiss()
        securePrefsUnavailableDialog = null
        // Cancel coroutines first — stops any in-flight IO that touches native objects.
        ioScope.cancel()
        messagePollJob = null
        cancelCallTimeout()
        stopIncomingRing()
        stopAudio()
        disposeLocalWebRtcAudio()
        removeListeners()
        incomingListener?.remove()
        incomingListener = null
        messageInboxListener?.remove()
        messageInboxListener = null
        incomingTransferListener?.remove()
        incomingTransferListener = null
        photoTransferListeners.forEach { it.remove() }
        photoTransferListeners.clear()
        cleanupPhotoTransfer()
        releaseSharedCodec()
        // Wrap WebRTC dispose in try-catch: callbacks on other threads may still fire briefly.
        disposeCallPeer()
        runCatching {
            if (::peerFactory.isInitialized) peerFactory.dispose()
        }.onFailure { Log.w(TAG, "peerFactory dispose error: ${it.message}") }
        runCatching { videoRendererController?.close() }
            .onFailure { Log.w(TAG, "video renderer dispose error: ${it.message}") }
        videoRendererController = null
        runCatching { eglBase?.release() }
            .onFailure { Log.w(TAG, "WebRTC EGL dispose error: ${it.message}") }
        eglBase = null
    }

    companion object {
        private const val STATE_PENDING_CHAT = "pending_notification_chat"
        private const val STATE_PENDING_MESSAGE = "pending_notification_message"
        private const val STATE_PENDING_UPDATE_KIND = "pending_update_kind"
        private val PROCESS_UPDATE_JOB_GATE = UpdateJobGate()
        private const val REQ_RECORD_AUDIO = 1001
        private const val REQ_POST_NOTIFICATIONS = 1002
        private const val REQ_CALL_MEDIA = 1003
        private const val MESSAGE_POLL_MS = 5_000L
        private const val CLOUD_MESSAGE_SYNC_PAGE_SIZE = 50
        private const val CALL_SETUP_TIMEOUT_SECONDS = 30
        private const val RAW_PCM_SAMPLES_PER_FRAME = 160
        private const val CODEC2_TARGET_RMS = 6500.0
        private const val CODEC2_MAX_GAIN = 3.0
        private const val CODEC2_BASE_TARGET_RMS = 8500.0
        private const val CODEC2_BASE_MAX_GAIN = 4.0
        private const val CODEC2_LIMIT = 30000
        private const val AES_GCM_IV_BYTES = 12
        private const val AES_GCM_TAG_BITS = 128
        private const val EC_KEY_ALGORITHM = "ECDH/P-256"
        private const val AES_MESSAGE_ALGORITHM = "AES/GCM/NoPadding"
        private const val LOG_TAG = "XxxLinkCall"
        private const val TAG = LOG_TAG
        private const val PREFS_NAME = "xxxlink_prefs"
        private const val KEY_LOCAL_ID = "local_id"
        private const val KEY_PHOTO_ACCOUNT_SECRET = "photo_account_secret"
        private const val KEY_CONTACT_IDS = "contact_ids"
        private const val KEY_CONTACT_PREFIX = "contact_name_"
        private const val KEY_CHAT_LOG_PREFIX = "chat_log_"
        private const val KEY_CHAT_READ_PREFIX = "chat_read_count_"
        private const val KEY_APP_LOCK_ENABLED = "app_lock_enabled"
        private const val KEY_APP_PIN_HASH = "app_pin_hash"
        // ── v2 auth (photo + password) ─────────────────────────────────
        private const val KEY_AUTH_VERSION = "auth_version"
        private const val KEY_V2_CRYPTO_SECRET = "v2_crypto_secret"
        private const val V2_PBKDF2_ITERS = 600_000
        private const val IDENTITY_MIGRATION_RETRY_MS = 5_000L
        // ── Photo transfer hardening (v1.14.16) ──────────────────────────
        /** Stale-offer cutoff: ignore pending transfers older than this when listening. */
        private const val PHOTO_OFFER_TTL_MS = 10 * 60_000L
        // Sender's wait for the receiver to move /transfers/{tid}.state out of
        // 'pending'. After this, the sender gives up so its photoTransferPc
        // doesn't deadlock subsequent incoming offers as busy.
        private const val PHOTO_ANSWER_TIMEOUT_MS = 60_000L
        private const val PHOTO_DELIVERY_ACK_TIMEOUT_MS = 60_000L
        /** Receive-side inactivity timeout. Resets on every PHO_CHUNK. */
        private const val PHOTO_RECEIVE_TIMEOUT_MS = 90_000L
        private const val KEY_APP_PIN_SALT = "app_pin_salt"
        private const val KEY_PIN_FAILURES = "app_pin_failures"
        private const val KEY_PIN_LOCKOUT_UNTIL = "app_pin_lockout_until"
        private const val KEY_RECOVERY_PENDING = "pin_recovery_pending"
        private const val KEY_RECOVERY_UNLOCKED = "pin_recovery_unlocked"
        private const val KEY_RECOVERY_BACKUP_PATH = "pin_recovery_backup_path"
        private const val KEY_ENROLLMENT_IDEMPOTENCY = "identity_enrollment_idempotency"
        // v3 = PBKDF2 + random 16-byte salt (defeats GPU brute force).
        // v2 = legacy SHA-256 derivation; still supported on import.
        private const val BACKUP_VERSION = 3
        // ── Reply-to / Groups (v1.14.20) ─────────────────────────────────
        private const val KEY_REPLY_PREFIX = "reply_"          // reply_{msgId} → original msgId
        private const val KEY_GROUP_IDS = "group_ids"          // Set<groupId>
        private const val KEY_GROUP_NAME_PREFIX = "group_name_"
        private const val KEY_GROUP_MEMBERS_PREFIX = "group_members_"
        private const val KEY_GROUP_ADMIN_PREFIX = "group_admin_"
        private const val GROUP_ID_PREFIX = "g:"
        private const val GROUP_MEMBERSHIP_RETRY_MS = 30_000L

        /** 64-emoji alphabet (power of 2 so byte → index is a simple AND mask). */
        private val FINGERPRINT_ALPHABET = arrayOf(
            "🍎","🍊","🍋","🍉","🍇","🍓","🍒","🍑",
            "🥑","🥕","🌽","🍔","🍕","🍩","🍪","🍫",
            "🐱","🐶","🐭","🐹","🐰","🦊","🐻","🐼",
            "🦁","🐯","🐮","🐷","🐸","🐵","🐔","🦉",
            "🌸","🌺","🌻","🌷","🌹","🍀","🌳","🌵",
            "🚀","✈️","🚂","🚗","⛵","🏎️","🛸","🚲",
            "⚽","🏀","🏈","🎾","🎸","🎺","🎷","🎹",
            "🌙","⭐","☀️","🌈","❄️","🔥","💧","🌊"
        )
        private const val KEY_BACKUP_LAST_PATH = "backup_last_path"
        private const val KEY_SEEN_MESSAGE_IDS = "seen_message_ids"
        private const val KEY_DELETED_CLOUD_MESSAGE_IDS = "deleted_cloud_message_ids"
        private const val KEY_DELETED_CLOUD_MESSAGE_TOMBSTONES = "deleted_cloud_message_tombstones_v1"
        private const val KEY_CLOUD_DELIVERY_RECEIPT_OUTBOX = "cloud_delivery_receipt_outbox_v1"
        private const val KEY_GROUP_FANOUT_QUEUE = "group_fanout_queue_v1"
        private const val KEY_UNREAD_NOTIFICATION_COUNT = "unread_notification_count"
        private const val PHOTO_ACCOUNT_KEY_SALT = "x-link-photo-key-v1"
        // ── GitHub update ──────────────────────────────────────────────────────
        // Set these after creating your GitHub repository.
        // Releases must have an .apk file as a release asset.
        private const val GITHUB_OWNER = "nykleforse"
        private const val GITHUB_REPO  = "xlink-android"
        private const val GITHUB_API   =
            "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
        // v4: bumped from v3 because sound URIs changed when the raw resources
        // were renamed (incomming_* → incoming_*). Android caches the sound at
        // channel-creation time on API 26+; the only way to apply the new URI
        // is to register a fresh channel ID.
        private const val NOTIFICATION_CALLS_CHANNEL_ID = "xxxlink_calls_v4"
        private const val NOTIFICATION_MESSAGES_CHANNEL_ID = "xxxlink_messages_v4"
        private const val LEGACY_CALLS_CHANNEL_ID = "xxxlink_calls_v3"
        private const val LEGACY_MESSAGES_CHANNEL_ID = "xxxlink_messages_v3"
        private const val NOTIFICATION_CALL_ID = 5001
        private const val NOTIFICATION_MESSAGE_ID_BASE = 6000
        private const val PHOTO_CHANNEL_MAX_BUFFERED_AMOUNT_BYTES = 256L * 1024L
        private const val PHOTO_CHANNEL_BUFFER_POLL_MS = 25L
        private const val PHOTO_CHANNEL_BUFFER_TIMEOUT_MS = 30_000L
        private fun sharedCodecBytesPerFrame(codec2Mode: Int?): Int =
            when (codec2Mode) {
                0 -> 8
                1 -> 6
                2 -> 8
                3 -> 7
                4 -> 7
                5 -> 6
                8 -> 4
                else -> RAW_PCM_SAMPLES_PER_FRAME * 2
            }
    }

    private enum class VoiceMode(
        val label: String,
        val codec2Mode: Int?,
        val rawPcm: Boolean = false,
        val webRtcAudio: Boolean = false,
        private val rawSamplesPerFrame: Int = RAW_PCM_SAMPLES_PER_FRAME
    ) {
        COMFY("comfy", null, webRtcAudio = true),
        BASE("base", 0),
        XTREAM("Xtream", 1);

        companion object {
            fun fromLabel(label: String?): VoiceMode =
                entries.firstOrNull { it.label == label } ?: COMFY
        }

        fun frameSamples(codec: Codec2Bridge?): Int =
            if (rawPcm) rawSamplesPerFrame else codec?.samplesPerFrame() ?: RAW_PCM_SAMPLES_PER_FRAME

        fun expectedPayloadBytes(): Int =
            if (rawPcm) rawSamplesPerFrame * 2 else sharedCodecBytesPerFrame(codec2Mode)
    }

    private data class IncomingCall(
        val callId: String,
        val sessionId: String,
        val callerId: String,
        val offer: String,
        val mode: VoiceMode,
        val mediaMode: VideoCallMediaMode = VideoCallMediaMode.AUDIO
    )

    private data class EncryptedMessage(
        val encryptedKey: String,
        val iv: String,
        val cipherText: String,
        val keyAlgorithm: String
    )

    private data class PhotoAuthMaterial(val secret: ByteArray)

}

open class SdpObserverAdapter : SdpObserver {
    override fun onSetFailure(p0: String?) {}
    override fun onSetSuccess() {}
    override fun onCreateSuccess(p0: SessionDescription?) {}
    override fun onCreateFailure(p0: String?) {}
}
