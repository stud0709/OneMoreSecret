package com.onemoresecret

import android.Manifest
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.text.method.LinkMovementMethod
import android.util.Log
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CurrencyBitcoin
import androidx.compose.material.icons.filled.DeviceUnknown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Password
import androidx.compose.material.icons.filled.Timelapse
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.onemoresecret.composable.JetBrainsMono
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.onemoresecret.remote.RemoteActionRepository
import com.onemoresecret.remote.RemoteTriggerDispatcher
import com.onemoresecret.remote.RemotePinResolver
import com.onemoresecret.remote.RemotePanic
import com.onemoresecret.remote.BindingKind
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.navigation.NavController
import com.onemoresecret.composable.PinEntry
import com.onemoresecret.crypto.CryptographyManager
import com.onemoresecret.crypto.MessageComposer
import com.onemoresecret.navigation.CryptoCurrencyAddressRoute
import com.onemoresecret.navigation.EncryptTextRoute
import com.onemoresecret.navigation.FileEncryptionRoute
import com.onemoresecret.navigation.KeyManagementRoute
import com.onemoresecret.navigation.MessageRoute
import com.onemoresecret.navigation.PasswordGeneratorRoute
import com.onemoresecret.navigation.PermissionsRoute
import com.onemoresecret.navigation.PinSetupRoute
import com.onemoresecret.navigation.TotpManualEntryRoute
import com.onemoresecret.qr.MessageParser
import com.onemoresecret.qr.QRCodeAnalyzer
import java.util.BitSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.stream.Collectors
import java.util.stream.IntStream

object QRScreen {
    const val PROP_RECENT_ENTRIES = "recent_entries"
    const val PROP_PRESETS = "presets"

    const val ARG_URI = "URI"
    const val ARG_MESSAGE = "MESSAGE"
    const val ARG_UPGRADE_PUBLIC_KEY = "UPGRADE_PUBLIC_KEY"
    const val ARG_APPLICATION_ID = "AI"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QRScreen(navController: NavController) {
    val context = LocalContext.current
    val errorStartingCameraMsg = stringResource(id = R.string.error_starting_camera)
    val contactEmailMsg = stringResource(id = R.string.contact_email)
    val feedbackPromptMsg = stringResource(id = R.string.feedback_prompt)
    val nostrSessionCleared = stringResource(R.string.nostr_session_cleared)


    val activity = context as MainActivity
    val preferences = OmsPreferences.get(context)
    val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    var nostrTopic by remember { mutableStateOf("") }
    var remainingCodes by remember { mutableStateOf("") }
    var recentEntries by remember { mutableStateOf<List<RecentEntry>>(emptyList()) }
    val remoteActionRepository = remember(context) { RemoteActionRepository(context) }
    var hasEnabledRemoteActions by remember {
        mutableStateOf(runCatching { remoteActionRepository.bindings().any { it.enabled } }.getOrDefault(false))
    }
    var showPinEntry by remember { mutableStateOf(false) }
    var pinProcessing by remember { mutableStateOf(false) }
    var pinAttemptGeneration by remember { mutableStateOf(0L) }

    var pinProtectedAction by remember { mutableStateOf<Runnable?>(null) }
    var pinProtectedCancel by remember { mutableStateOf<Runnable?>(null) }
    var pinProtectedEvaluateNext by remember { mutableStateOf(false) }
    var nextPinRequestTimestampOuter by androidx.compose.runtime.saveable.rememberSaveable { mutableLongStateOf(0L) }

    val messageReceived = remember { AtomicBoolean(false) }
    var lastReceivedChunks by remember { mutableStateOf<BitSet?>(null) }

    val cryptographyManager = remember { CryptographyManager() }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    fun openPinEntry(action: Runnable? = null, cancel: Runnable? = null, evaluateNextPinRequestTimestamp: Boolean = true) {
        // Opening the keypad directly must never reuse a previous protected operation.
        pinProtectedAction = action
        pinProtectedCancel = cancel
        pinProtectedEvaluateNext = evaluateNextPinRequestTimestamp
        pinAttemptGeneration++
        pinProcessing = false
        showPinEntry = true
    }

    fun dismissPinEntry() {
        val cancel = pinProtectedCancel
        pinProtectedAction = null
        pinProtectedCancel = null
        pinProtectedEvaluateNext = false
        pinAttemptGeneration++
        pinProcessing = false
        showPinEntry = false
        activity.mainExecutor.execute { cancel?.run() }
    }

    LaunchedEffect(Unit) {
        if (!preferences.getBoolean(PermissionsScreen.PROP_PERMISSIONS_REQUESTED, false)) {
            navController.navigate(PermissionsRoute)
        }
    }

    val callbacks = remember {
        object : QrMessageHandlerCallbacks {
            override val context: Context get() = activity
            override val activity: MainActivity get() = activity
            override val navController: NavController get() = navController
            override val preferences: SharedPreferences get() = preferences
            override val messageReceived: AtomicBoolean get() = messageReceived

            override var nextPinRequestTimestamp: Long
                get() = nextPinRequestTimestampOuter
                set(value) { nextPinRequestTimestampOuter = value }

            override fun runPinProtected(
                onSuccess: Runnable,
                onCancel: Runnable?,
                evaluateNextPinRequestTimestamp: Boolean
            ) {
                if (preferences.getBoolean(PinSetupViewModel.PIN_ENABLED, false) &&
                    (System.currentTimeMillis() > this.nextPinRequestTimestamp || !evaluateNextPinRequestTimestamp)
                ) {
                    openPinEntry(onSuccess, onCancel, evaluateNextPinRequestTimestamp)
                } else {
                    activity.mainExecutor.execute(onSuccess)
                }
            }
        }
    }

    val messageHandler = remember(callbacks, cryptographyManager) { QrMessageHandler(callbacks, cryptographyManager) }

    val parser = remember(messageHandler, messageReceived) {
        object : MessageParser() {
            override fun onMessage(message: String?) {
                message?.let { messageHandler.onMessage(it, true) }
            }

            override fun onChunkReceived(receivedChunks: BitSet?, cntReceived: Int, totalChunks: Int) {
                if (messageReceived.get()) return
                if (receivedChunks == lastReceivedChunks) return
                lastReceivedChunks = receivedChunks

                if (receivedChunks == null) return

                val s = IntStream.range(0, totalChunks)
                    .filter { i -> !receivedChunks.get(i) }
                    .mapToObj { i -> (i + 1).toString() }
                    .collect(Collectors.joining(", "))

                activity.mainExecutor.execute {
                    remainingCodes = s
                }
            }
        }
    }

    fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            try {
                cameraProvider = cameraProviderFuture.get()
                val provider = cameraProvider!!
                val preview = Preview.Builder().build()
                if (previewView != null) {
                    preview.surfaceProvider = previewView!!.surfaceProvider
                }

                val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
                provider.unbindAll()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                imageAnalysis.setAnalyzer(
                    ContextCompat.getMainExecutor(context),
                    object : QRCodeAnalyzer() {
                        override fun onQRCodeFound(barcodeValue: String?) {
                            try {
                                barcodeValue?.let { parser.consume(it) }
                            } catch (e: Exception) {
                                Util.printStackTrace(e)
                            }
                        }
                    }
                )

                provider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, imageAnalysis)
            } catch (e: Exception) {
                Util.printStackTrace(e)
                Toast.makeText(context, String.format(errorStartingCameraMsg, e.message), Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startCamera()
        } else {
            Toast.makeText(context, R.string.insufficient_permissions, Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(previewView) {
        if (previewView != null) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    fun checkBiometrics(): Boolean {
        val biometricManager = BiometricManager.from(context)
        when (biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> {
                AlertDialog.Builder(context)
                    .setTitle(R.string.biometrics_unavailable)
                    .setMessage(R.string.biometrics_unavailable_long_text)
                    .setIcon(android.R.drawable.ic_dialog_alert)
                    .setNegativeButton(R.string.exit) { _, _ -> activity.finish() }
                    .show()
                return false
            }
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> {
                AlertDialog.Builder(context)
                    .setTitle(R.string.biometrics_not_detected)
                    .setMessage(R.string.biometrics_not_detected_long_text)
                    .setIcon(android.R.drawable.ic_dialog_alert)
                    .setNegativeButton(R.string.exit) { _, _ -> activity.finish() }
                    .show()
                return false
            }
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                AlertDialog.Builder(context)
                    .setTitle(R.string.biometrics_not_enabled)
                    .setMessage(R.string.biometrics_not_enabled_long_text)
                    .setIcon(android.R.drawable.ic_dialog_alert)
                    .setPositiveButton(R.string.open_settings) { _, _ ->
                        context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                    }
                    .setNegativeButton(R.string.exit) { _, _ -> activity.finish() }
                    .show()
                return false
            }
            else -> return true
        }
    }

    fun onUri(uri: Uri, popBackStack: Boolean = false) {
        val fileInfo = Util.getFileInfo(context, uri)
        val encrypted = context.contentResolver.openInputStream(uri)?.use { input ->
            val prefix = ByteArray(5); var count = 0
            while (count < prefix.size) { val n = input.read(prefix, count, prefix.size - count); if (n <= 0) break; count += n }
            org.onemoresecret.protocol.OmsProtocol.hasMagic(prefix)
        } ?: false
        if (encrypted || fileInfo.filename.endsWith(".oms") || fileInfo.filename.endsWith(".oms00")) {
            navController.navigate(MessageRoute(uriString = uri.toString(), popBackStack = popBackStack))
        } else {
            navController.navigate(FileEncryptionRoute(uriString = uri.toString(), popBackStack = popBackStack))
        }
    }

    fun processIntent(intent: Intent): Boolean {
        try {
            val action = intent.action
            val type = intent.type
            Log.d("QRScreen", "Intent action: $action, type: $type")

            when (action) {
                Intent.ACTION_VIEW -> {
                    val m = intent.getStringExtra("m")
                    if (m != null) {
                        messageHandler.onMessage(m, true, popBackStack = true)
                        return true
                    }
                    val uri = intent.data
                    if (uri == null) {
                        Toast.makeText(context, R.string.malformed_intent, Toast.LENGTH_LONG).show()
                    } else {
                        onUri(uri, true)
                        return true
                    }
                }
                Intent.ACTION_SEND -> {
                    val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                    if (text.isNullOrEmpty()) {
                        val uri = androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                        if (uri != null) {
                            Log.d("QRScreen", "URI: $uri")
                            onUri(uri, true)
                            return true
                        }
                    } else {
                        if (MessageComposer.decode(text) == null) {
                            navController.navigate(EncryptTextRoute(text = text, popBackStack = true))
                        } else {
                            messageHandler.onMessage(text, true, popBackStack = true)
                        }
                        return true
                    }
                }
            }
        } catch (ex: Exception) {
            Util.printStackTrace(ex)
            Toast.makeText(context, ex.message ?: ex.javaClass.name, Toast.LENGTH_LONG).show()
        }
        return false
    }

    fun processClipboard() {
        val clipData = clipboardManager.primaryClip
        if (clipData != null && clipData.itemCount > 0) {
            val item = clipData.getItemAt(0)
            val text = item.text?.toString()
            if (text != null) {
                messageHandler.onMessage(text, true)
            }
        }
    }

    fun panic() {
        RemotePanic.run(
            prepare = {
                val repository = RemoteActionRepository(context)
                repository.binding(BindingKind.PANIC)?.let {
                    RemoteTriggerDispatcher.prepare(repository.activeCredentials(repository.openWithoutFingerprint(it)))
                } ?: emptyList()
            },
            wipe = {
                runCatching { com.onemoresecret.remote.RemoteManagementClient.clear(context) }
                RemoteTriggerDispatcher.clearResults()
                // Temporary-file cleanup must not prevent destruction of the stored keys.
                runCatching { OmsFileProvider.purgeTmp(context) }
                try {
                    cryptographyManager.deleteAndroidKeystoreEntries()
                } finally {
                    activity.destroyNostrListener()
                    preferences.edit {
                        PinSetupViewModel.clearPinSetup(this)
                        remove(QRScreen.PROP_RECENT_ENTRIES)
                        remove(QRScreen.PROP_PRESETS)
                        remove(CryptographyManager.PROP_KEYSTORE)
                        remove(CryptographyManager.MASTER_KEY_ALIAS)
                        remove(RemoteActionRepository.PROP_BINDINGS)
                        remove(com.onemoresecret.remote.RemoteManagementClient.PREF)
                        com.onemoresecret.nostr.NostrConnectionManager.clearSession(context)
                    }
                    activity.mainExecutor.execute {
                        recentEntries = emptyList()
                        nostrTopic = ""
                    }
                    showPinEntry = false
                }
            },
            send = { RemoteTriggerDispatcher.send(it, silent = true) }
        )
    }

    fun lockWorkspace() {
        if (preferences.getBoolean(PinSetupViewModel.PIN_ENABLED, false)) {
            nextPinRequestTimestampOuter = 0
            Thread {
                OmsFileProvider.purgeTmp(context)
                preferences.edit(commit = true) { remove(QRScreen.PROP_RECENT_ENTRIES) }
                activity.mainExecutor.execute { recentEntries = emptyList() }
            }.start()
            activity.mainExecutor.execute {
                Toast.makeText(context, R.string.locked, Toast.LENGTH_LONG).show()
            }
        } else {
            activity.mainExecutor.execute {
                Toast.makeText(context, R.string.enable_pin_first, Toast.LENGTH_LONG).show()
            }
            navController.navigate(PinSetupRoute)
        }
    }

    fun updateNostrTopic() {
        val topic = if (com.onemoresecret.nostr.NostrConnectionManager.hasValidSession(context)) {
            preferences.getString("nostr_session_topic", "") ?: ""
        } else {
            ""
        }
        nostrTopic = topic
    }

    fun updateRemoteActions() {
        hasEnabledRemoteActions = runCatching { remoteActionRepository.bindings().any { it.enabled } }.getOrDefault(false)
    }

    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            activity.mainExecutor.execute {
                updateNostrTopic()
                updateRemoteActions() // Secure preference listeners receive hashed keys.
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                if (checkBiometrics()) {
                    if (!cryptographyManager.isMasterKeySetUp()) {
                        cryptographyManager.createMasterRsaKey(context)
                        Log.d("QRScreen", "RSA master key created")
                    }
                }
            } else if (event == Lifecycle.Event.ON_RESUME) {
                Log.d("QRScreen", "resuming...")
                activity.isQrScreenVisible = true
                messageReceived.set(false)
                updateNostrTopic()
                updateRemoteActions()

                activity.startNostrListener(
                    { msg -> messageHandler.onMessage(msg, true, popBackStack = false, isFromNostr = true) },
                    { activity.mainExecutor.execute { updateNostrTopic() } }
                )

                val queued = activity.consumePendingNostrMessage()
                if (queued != null) {
                    Log.d("QRScreen", "Processing queued Nostr message on resume")
                    messageHandler.onMessage(queued, true, popBackStack = false, isFromNostr = true)
                }

                recentEntries = QrRecentManager.getRecentEntries(preferences)
            } else if (event == Lifecycle.Event.ON_PAUSE) {
                Log.d("QRScreen", "pausing...")
                activity.isQrScreenVisible = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        
        // Ensure listener and pairing status are active upon composition
        activity.startNostrListener(
            { msg -> messageHandler.onMessage(msg, true, popBackStack = false, isFromNostr = true) },
            { activity.mainExecutor.execute { updateNostrTopic() } }
        )

        onDispose {
            activity.isQrScreenVisible = false
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(activity.intent) {
        val intent = activity.intent
        if (intent != null) {
            activity.intent = null
            processIntent(intent)
        }
    }

    if (showPinEntry) {
        Dialog(
            onDismissRequest = ::dismissPinEntry,
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            PinEntry(
                enabled = !pinProcessing,
                onDismissRequest = ::dismissPinEntry,
                onUnlock = { enteredPin ->
                    if (!pinProcessing) {
                        val attempt = pinAttemptGeneration
                        pinProcessing = true
                        activity.lifecycleScope.launch {
                            try {
                                val resolution = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    val pinEnabled = preferences.getBoolean(PinSetupViewModel.PIN_ENABLED, false)
                                    RemotePinResolver.resolve(
                                        enteredPin,
                                        if (pinEnabled) preferences.getString(PinSetupViewModel.PIN_VALUE, null) else null,
                                        if (pinEnabled) preferences.getString(PinSetupViewModel.PIN_PANIC, null) else null,
                                        try { RemoteActionRepository(context).bindings() }
                                        catch (_: Exception) { emptyList() }
                                    )
                                }
                                if (!showPinEntry || attempt != pinAttemptGeneration) return@launch
                                when (resolution.outcome) {
                                    RemotePinResolver.Outcome.PANIC -> panic()
                                    RemotePinResolver.Outcome.ACTION -> resolution.binding?.let {
                                        dismissPinEntry()
                                        RemoteTriggerDispatcher.trigger(activity, it, onError = { error ->
                                            Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                                        })
                                    }
                                    RemotePinResolver.Outcome.UNLOCK -> {
                                        resolution.binding?.let {
                                            RemoteTriggerDispatcher.trigger(activity, it, onError = { error ->
                                                Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                                            })
                                        }
                                        Toast.makeText(context, R.string.pin_accepted, Toast.LENGTH_SHORT).show()
                                        if (pinProtectedEvaluateNext) {
                                            val intervalMs = TimeUnit.MINUTES.toMillis(
                                                preferences.getLong(PinSetupViewModel.PIN_REQUEST_INTERVAL_MINUTES, 0)
                                            )
                                            nextPinRequestTimestampOuter = if (intervalMs == 0L) 0L else System.currentTimeMillis() + intervalMs
                                        }
                                        val action = pinProtectedAction
                                        pinProtectedAction = null
                                        activity.mainExecutor.execute { action?.run() }
                                        pinProtectedCancel = null
                                        showPinEntry = false
                                    }
                                    RemotePinResolver.Outcome.INCORRECT -> {
                                        if (preferences.contains(PinSetupViewModel.PIN_REMAINING_ATTEMPTS)) {
                                            val remainingAttempts = preferences.getInt(
                                                PinSetupViewModel.PIN_REMAINING_ATTEMPTS, Int.MAX_VALUE
                                            ) - 1
                                            preferences.edit { putInt(PinSetupViewModel.PIN_REMAINING_ATTEMPTS, remainingAttempts) }
                                            if (remainingAttempts <= 0) panic()
                                        }
                                        Toast.makeText(context, R.string.wrong_pin, Toast.LENGTH_LONG).show()
                                    }
                                }
                            } catch (ex: kotlinx.coroutines.CancellationException) {
                                throw ex
                            } catch (_: Exception) {
                                Toast.makeText(context, "Could not process PIN", Toast.LENGTH_SHORT).show()
                            } finally {
                                if (attempt == pinAttemptGeneration) pinProcessing = false
                            }
                        }
                    }
                    false
                }
            )
        }
    }


    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(id = R.string.app_name), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                actions = {
                    IconButton(onClick = { processClipboard() }) {
                        Icon(imageVector = Icons.Default.ContentPaste, contentDescription = "Paste")
                    }
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .combinedClickable(
                                role = Role.Button,
                                onClick = ::lockWorkspace,
                                onLongClick = if (hasEnabledRemoteActions) ({ openPinEntry() }) else null,
                                onLongClickLabel = stringResource(R.string.remote_execution_keypad)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(imageVector = Icons.Default.Lock, contentDescription = "Lock Workspace")
                    }
                    var expanded by remember { mutableStateOf(false) }
                    var currentMenuLevel by remember { mutableStateOf("MAIN") }
                    IconButton(onClick = { expanded = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More")
                    }
                    DropdownMenu(
                        expanded = expanded,
                        onDismissRequest = {
                            expanded = false
                            currentMenuLevel = "MAIN"
                        }
                    ) {
                        if (currentMenuLevel == "MAIN") {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.password_generator)) },
                                onClick = { expanded = false; currentMenuLevel = "MAIN"; navController.navigate(PasswordGeneratorRoute) }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.crypto_address_generator)) },
                                onClick = { expanded = false; currentMenuLevel = "MAIN"; navController.navigate(CryptoCurrencyAddressRoute) }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.time_based_otp)) },
                                onClick = { expanded = false; currentMenuLevel = "MAIN"; navController.navigate(TotpManualEntryRoute) }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.encrypt_text)) },
                                onClick = { expanded = false; currentMenuLevel = "MAIN"; navController.navigate(EncryptTextRoute()) }
                            )
                            DropdownMenuItem(
                                text = { Text("Settings ▸") },
                                onClick = { currentMenuLevel = "SETTINGS" }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.support_amp_feedback) + " ▸") },
                                onClick = { currentMenuLevel = "SUPPORT" }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.project_home_page)) },
                                onClick = { expanded = false; currentMenuLevel = "MAIN"; Util.openUrl(R.string.readme_url, context) }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.help)) },
                                onClick = { expanded = false; currentMenuLevel = "MAIN"; Util.openUrl(R.string.qr_scanner_md_url, context) }
                            )
                            DropdownMenuItem(
                                text = { Text("${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR})") },
                                onClick = { expanded = false; currentMenuLevel = "MAIN" },
                                enabled = false
                            )
                        } else if (currentMenuLevel == "SETTINGS") {
                            DropdownMenuItem(
                                text = { Text("◂ Back") },
                                onClick = { currentMenuLevel = "MAIN" }
                            )
                            androidx.compose.material3.HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.pin_setup)) },
                                onClick = {
                                    expanded = false
                                    currentMenuLevel = "MAIN"
                                    callbacks.runPinProtected({ navController.navigate(PinSetupRoute) }, null, false)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Remote execution") },
                                onClick = {
                                    expanded = false
                                    currentMenuLevel = "MAIN"
                                    callbacks.runPinProtected({ navController.navigate(com.onemoresecret.navigation.RemoteActionsRoute) }, null, false)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_private_keys)) },
                                onClick = {
                                    expanded = false
                                    currentMenuLevel = "MAIN"
                                    callbacks.runPinProtected({ navController.navigate(KeyManagementRoute) }, null, false)
                                }
                            )
                        } else if (currentMenuLevel == "SUPPORT") {
                            DropdownMenuItem(
                                text = { Text("◂ Back") },
                                onClick = { currentMenuLevel = "MAIN" }
                            )
                            androidx.compose.material3.HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.privacy_policy)) },
                                onClick = {
                                    expanded = false
                                    currentMenuLevel = "MAIN"
                                    Util.openUrl(R.string.privacy_policy_url, context)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.feedback_by_email)) },
                                onClick = {
                                    expanded = false
                                    currentMenuLevel = "MAIN"
                                    val crashReportData = CrashReportData(null)
                                    val sendEmail: (Boolean) -> Unit = { includeLogcat ->
                                        try {
                                            val intentSend = Intent(Intent.ACTION_SEND).apply {
                                                type = "message/rfc822"
                                                putExtra(Intent.EXTRA_SUBJECT, "OneMoreSecret feedback")
                                                putExtra(Intent.EXTRA_EMAIL, arrayOf(contactEmailMsg))
                                                putExtra(Intent.EXTRA_TEXT, feedbackPromptMsg + "\n\n" + (if (includeLogcat) "" else crashReportData.toString(false)))
                                                if (includeLogcat) {
                                                    val fileRecord = OmsFileProvider.create(context, "logcat.txt", false)
                                                    java.nio.file.Files.write(fileRecord.path, (crashReportData.toString(true) ?: "").toByteArray())
                                                    putExtra(Intent.EXTRA_STREAM, fileRecord.uri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                            }
                                            context.startActivity(Intent.createChooser(intentSend, null))
                                        } catch (_: Exception) {
                                            activity.mainExecutor.execute {
                                                Toast.makeText(context, "Could not send email", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    }

                                    AlertDialog.Builder(context)
                                        .setTitle("Include logcat into feedback?")
                                        .setPositiveButton("Yes") { _, _ -> sendEmail(true) }
                                        .setNegativeButton("No") { dialog, _ ->
                                            sendEmail(false)
                                            dialog.dismiss()
                                        }
                                        .show()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.feedback_on_discord)) },
                                onClick = {
                                    expanded = false
                                    currentMenuLevel = "MAIN"
                                    Util.openUrl(R.string.discord_url, context)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.logcat)) },
                                onClick = {
                                    expanded = false
                                    currentMenuLevel = "MAIN"
                                    try {
                                        val fileRecord = OmsFileProvider.create(context, "logcat.txt", false)
                                        val logData = CrashReportData(null).toString(true)
                                        if (logData != null) {
                                            java.nio.file.Files.write(fileRecord.path, logData.toByteArray())
                                        }
                                        val sendIntent = Intent().apply {
                                            action = Intent.ACTION_SEND
                                            putExtra(Intent.EXTRA_STREAM, fileRecord.uri)
                                            putExtra(Intent.EXTRA_TITLE, "Diagnose Data")
                                            type = "text/plain"
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(sendIntent, null))
                                    } catch (_: Exception) {
                                        activity.mainExecutor.execute {
                                            Toast.makeText(context, "Error creating log file", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            )
                            val isSecure = (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.allow_screenshots)) },
                                trailingIcon = {
                                    if (!isSecure) {
                                        Icon(Icons.Default.Check, contentDescription = null)
                                    }
                                },
                                onClick = {
                                    expanded = false
                                    currentMenuLevel = "MAIN"
                                    if (isSecure) {
                                        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                                    } else {
                                        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                                    }
                                    activity.mainExecutor.execute {
                                        Toast.makeText(
                                            context,
                                            "Screenshots ${if (isSecure) "enabled" else "disabled"}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds()
        ) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        previewView = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            if (nostrTopic.isNotEmpty()) {
                val displayTopic = if (nostrTopic.length > 8) nostrTopic.take(8) + "..." else nostrTopic
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.nostr_pairing_active),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = displayTopic,
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = JetBrainsMono
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                activity.destroyNostrListener()
                                activity.mainExecutor.execute {
                                    Toast.makeText(context,
                                        nostrSessionCleared, Toast.LENGTH_SHORT).show()
                                }
                                nostrTopic = ""
                            }
                        ) {
                            Text(stringResource(R.string.clear))
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(8.dp)
        ) {
            
            Text(
                text = stringResource(id = R.string.remaining_codes),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 8.dp)
            )

            Text(
                text = remainingCodes,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                modifier = Modifier.fillMaxWidth()
            )

            if (recentEntries.isNotEmpty()) {
                Text(
                    text = stringResource(id = R.string.recent),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp)
                )

                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(recentEntries) { entry ->
                        OutlinedButton(
                            onClick = { messageHandler.onMessage(entry.message, false, popBackStack = false, isFromNostr = true) }
                        ) {
                            Icon(
                                imageVector = when (entry.applicationId) {
                                    MessageComposer.APPLICATION_BITCOIN_ADDRESS -> Icons.Default.CurrencyBitcoin
                                    MessageComposer.APPLICATION_ENCRYPTED_MESSAGE,
                                    MessageComposer.APPLICATION_ENCRYPTED_MESSAGE_DEPRECATED -> Icons.Default.Password
                                    MessageComposer.APPLICATION_TOTP_URI,
                                    MessageComposer.APPLICATION_TOTP_URI_DEPRECATED -> Icons.Default.Timelapse
                                    else -> Icons.Default.DeviceUnknown
                                },
                                contentDescription = "Recent Message"
                            )
                        }
                    }
                }
            }

            AndroidView(
                factory = { ctx ->
                    TextView(ctx).apply {
                        text = ctx.getText(R.string.qr_banner1)
                        movementMethod = LinkMovementMethod.getInstance()
                    }
                },
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
            )
        }
    }
    }
}
