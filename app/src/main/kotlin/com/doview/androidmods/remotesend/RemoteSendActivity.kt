package com.doview.androidmods.remotesend

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import okhttp3.RequestBody.Companion.toRequestBody
import com.doview.androidmods.core.RemoteSendButton
import com.doview.androidmods.core.RemoteSendLayout
import com.doview.androidmods.core.RemoteSendPresentation
import com.doview.androidmods.core.remotesend.*
import com.doview.androidmods.mods
import com.doview.androidmods.dictation.RemoteDictationControls
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.doview.androidmods.platform.ModsAccessibilityService
import com.doview.androidmods.platform.closeTransientTask
import dev.patrickgold.florisboard.app.FlorisAppActivity
import com.doview.androidmods.ui.ModsTheme
import com.doview.androidmods.ui.OverlayActionRow
import com.doview.androidmods.ui.OverlayActionStack
import com.doview.androidmods.ui.OverlayDesign
import kotlinx.coroutines.*
import java.io.IOException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import dev.patrickgold.florisboard.R

class RemoteSendActivity : ComponentActivity() {
    private var volumeDictate: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = runCatching { readShare(intent) }.getOrDefault(emptyList())
        val pairingLink = if (intent.action == Intent.ACTION_VIEW) {
            runCatching { readPairingLink(intent.dataString.orEmpty()) }
        } else null
        setContent {
            val config by mods.config.collectAsStateWithLifecycle()
            ModsTheme {
                BackHandler(onBack = ::closeOverlay)
                val presentation = config?.remoteSendPresentation ?: RemoteSendPresentation()
                RemoteSendOverlay(presentation.layout, ::closeOverlay, ::openSettings) {
                    if (config?.remoteSendEnabled == true) {
                        RemoteSendContent(this@RemoteSendActivity, shared,
                            intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE,
                            pairingLink, presentation,
                            registerVolumeDictate = if (intent.action == QUICK_MENU_ACTION) {
                                { volumeDictate = it }
                            } else null)
                    } else {
                        Text("Enable Remote Send in Android Mods to send to your computer.")
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (intent.action == QUICK_MENU_ACTION) foregroundDock = this
    }

    override fun onPause() {
        if (foregroundDock === this) foregroundDock = null
        super.onPause()
    }

    private fun openSettings() {
        startActivity(Intent(this, FlorisAppActivity::class.java).putExtra("screen", "remote-send")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        closeOverlay()
    }

    private fun closeOverlay() = closeTransientTask()

    companion object {
        private const val QUICK_MENU_ACTION = "com.doview.androidmods.remotesend.QUICK_MENU"
        private var foregroundDock: RemoteSendActivity? = null

        internal fun handleVolumeDown(): Boolean {
            val dock = foregroundDock?.takeIf { it.hasWindowFocus() } ?: return false
            val dictate = dock.volumeDictate ?: return false
            dictate()
            return true
        }

        fun open(context: Context, fromQuickMenu: Boolean = false) {
            context.startActivity(Intent(context, RemoteSendActivity::class.java).apply {
                if (fromQuickMenu) action = QUICK_MENU_ACTION
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }

        internal fun fromClipboard(context: Context, clip: ClipData) {
            context.startActivity(Intent(context, RemoteSendActivity::class.java).setAction(Intent.ACTION_SEND)
                .setType(clip.description.getMimeType(0)).apply { clipData = clip }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }
}

@Composable
private fun RemoteSendOverlay(layout: RemoteSendLayout, close: () -> Unit, settings: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val dock = layout == RemoteSendLayout.DOCK
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.matchParentSize()
            .background(Color.Black.copy(alpha = .32f))
            .clickable(interactionSource = null, indication = null, onClick = close))
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = if (dock) Alignment.CenterEnd else Alignment.BottomCenter) {
            Surface(
                modifier = Modifier.widthIn(max = if (dock) 290.dp else 460.dp).fillMaxWidth()
                    .then(if (dock) Modifier.height(710.dp) else Modifier),
                shape = RoundedCornerShape(OverlayDesign.PanelRadius.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 12.dp,
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Remote Send", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        IconButton(onClick = settings) {
                            Icon(painterResource(R.drawable.mods_overlay_settings), contentDescription = "Settings")
                        }
                        IconButton(onClick = close) {
                            Icon(painterResource(R.drawable.mods_overlay_close), contentDescription = "Close")
                        }
                    }
                    Column(Modifier.then(if (dock) Modifier.weight(1f) else Modifier.verticalScroll(rememberScrollState())),
                        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
                }
            }
        }
    }
}

@Composable
internal fun RemoteSendManagement(history: Boolean, presentation: RemoteSendPresentation) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RemoteSendContent(context, emptyList(), false, null, presentation, management = true, showHistory = history)
    }
}

@Composable
private fun RemoteSendButtons(
    buttons: List<RemoteSendButton>, dock: Boolean,
    content: @Composable (RemoteSendButton, Modifier) -> Unit,
) {
    if (dock) {
        OverlayActionStack {
            buttons.forEach { content(it, Modifier.fillMaxWidth()) }
        }
    } else {
        OverlayActionRow(Modifier.fillMaxWidth()) {
            buttons.forEach { content(it, Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun RemoteSendChoice(
    label: String, modifier: Modifier, onClick: () -> Unit,
    enabled: Boolean = true, selected: Boolean? = null,
) {
    val colors = MaterialTheme.colorScheme
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = OverlayDesign.PrimaryHeight.dp)
            .semantics { if (selected != null) this.selected = selected },
        enabled = enabled,
        shape = RoundedCornerShape(OverlayDesign.ControlRadius.dp),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = if (selected == true) colors.primaryContainer else colors.surfaceContainerHigh,
            contentColor = colors.onSurface,
        ),
        border = if (selected == true) BorderStroke(1.dp, colors.primary) else null,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 12.dp),
    ) { Text(label, textAlign = TextAlign.Center) }
}

private fun readShare(intent: Intent): List<Source> {
    if (intent.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return emptyList()
    val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    val many = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
    val clip = intent.clipData
    val typed = if (intent.action == Intent.ACTION_SEND_MULTIPLE) many else listOfNotNull(uri)
    if (typed.isNotEmpty()) return typed.takeIf { it.size <= 32 && it.all { value -> value.scheme == "content" } }
        ?.map(Source::FileUri).orEmpty()
    if (clip != null) return readClip(clip)
    return listOfNotNull(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let(Source::Text))
}

private fun readClip(clip: ClipData): List<Source> {
    if (clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true || clip.itemCount > 32)
        return emptyList()
    return (0 until clip.itemCount).mapNotNull { index ->
        val item = clip.getItemAt(index)
        item.uri?.takeIf { it.scheme == "content" }?.let(Source::FileUri) ?: item.text?.toString()?.let(Source::Text)
    }
}

@Composable
private fun RemoteSendContent(
    context: Context, shared: List<Source>, fromShare: Boolean, pairingLink: Result<Device>?,
    presentation: RemoteSendPresentation, management: Boolean = false, showHistory: Boolean = false,
    registerVolumeDictate: (((() -> Unit)?) -> Unit)? = null,
) {
    val store = remember { RemoteStore(context) }
    val scope = rememberCoroutineScope()
    val transfers = remember { Mutex() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var devices by remember { mutableStateOf<List<Device>>(emptyList()) }
    var outgoing by remember { mutableStateOf<List<Outgoing>>(emptyList()) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var action by rememberSaveable { mutableStateOf(RemoteAction.PASTE) }
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    var caps by remember { mutableStateOf<Capabilities?>(null) }
    var checkingDevice by remember { mutableStateOf(false) }
    var refreshDevice by remember { mutableIntStateOf(0) }
    var pairing by rememberSaveable { mutableStateOf(pairingLink?.isFailure == true) }
    var linkedDevice by remember { mutableStateOf(pairingLink?.getOrNull()) }
    var sources by remember { mutableStateOf(shared) }
    var message by remember { mutableStateOf(pairingLink?.exceptionOrNull()?.message
        ?: if (fromShare && shared.isEmpty()) "This share contains no supported items." else null) }
    var busy by remember { mutableStateOf<Job?>(null) }
    var queuedPastes by remember { mutableIntStateOf(0) }
    var cancelVoice by remember { mutableStateOf<(() -> Unit)?>(null) }
    val active by RemoteTransfers.active.collectAsStateWithLifecycle()
    val device = devices.find { it.pairId == selected }
    var pickDevice by remember { mutableStateOf(false) }
    var pickFolder by remember { mutableStateOf(false) }
    var configure by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf<Outgoing?>(null) }
    var preview by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(sources) {
        preview = withContext(Dispatchers.IO) { sources.take(3).map { source ->
            when (source) {
                is Source.Text -> source.value.take(160)
                is Source.FileUri -> runCatching {
                    context.contentResolver.query(source.uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                        null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull()?.take(120) ?: "Shared file"
            }
        } }
    }

    suspend fun reload() {
        val (paired, history, lastDeviceId) = withContext(Dispatchers.IO) {
            Triple(store.devices(), store.outgoing(), store.lastDeviceId())
        }
        devices = paired
        outgoing = history
        if (paired.none { it.pairId == selected }) {
            val fallback = paired.firstOrNull { it.pairId == lastDeviceId } ?: paired.firstOrNull()
            selected = fallback?.pairId
            action = fallback?.defaultAction ?: RemoteAction.PASTE
        }
    }

    LaunchedEffect(active?.status, active?.fraction == null) {
        if (active?.fraction == null) {
            try { reload() } catch (_: Exception) { message = "Saved destinations could not be opened." }
        }
    }
    LaunchedEffect(device?.pairId, refreshDevice) {
        caps = null
        val current = device ?: return@LaunchedEffect
        checkingDevice = true
        try {
            val result = RemoteApi(current).json<Capabilities>("/v1/capabilities")
            caps = result
            if (folder !in result.folders) folder = result.folders.firstOrNull()
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            folder = null
        } finally {
            checkingDevice = false
        }
    }
    DisposableEffect(Unit) { onDispose { cancelVoice?.invoke() } }

    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.size > 32) message = "Choose up to 32 files"
        else if (uris.isNotEmpty()) sources = uris.map(Source::FileUri)
    }

    fun perform(block: suspend () -> Unit) {
        if (busy != null) return
        busy = scope.launch {
            try {
                block()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                message = (failure as? IOException)?.message ?: (failure as? IllegalArgumentException)?.message
                    ?: "Remote Send couldn’t finish. Check the destination and try again."
            } finally {
                busy = null
            }
        }
    }

    fun launchTransfer(
        items: List<Source>, target: Device, chosenAction: RemoteAction, chosenFolder: String?,
        enter: Boolean = false, selectAll: Boolean = false, fromDictation: Boolean = false,
    ) {
        store.rememberDevice(target.pairId)
        suspend fun transfer() {
            transfers.withLock {
                val staged = RemoteTransfers.stage(context, target, chosenAction, chosenFolder,
                    items, enterAfterPaste = enter, selectAllBeforePaste = selectAll) { description ->
                    scope.launch { message = description }
                }
                val idle = withTimeoutOrNull(75_000) { RemoteTransfers.active.first { it?.fraction == null }; true } == true
                message = if (idle && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    RemoteTransfers.start(context, staged.request.id)) "Sending to ${target.name}"
                    else "Ready in Remote Send history"
                reload()
            }
        }
        if (!fromDictation) {
            perform { transfer() }
            return
        }
        if (queuedPastes >= 8) {
            message = "Wait for the current transfers to finish"
            return
        }
        queuedPastes++
        scope.launch {
            try {
                transfer()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                message = (failure as? IOException)?.message ?: (failure as? IllegalArgumentException)?.message
                    ?: "Remote Send couldn’t prepare the transfer"
            } finally {
                queuedPastes--
            }
        }
    }

    val dock = !management && presentation.layout == RemoteSendLayout.DOCK
    val folders = caps?.folders.orEmpty()
    val available = busy == null && active?.fraction == null && cancelVoice == null && queuedPastes == 0
    val ready = device != null && available && (action != RemoteAction.SAVE || folder in folders)

    fun dictate(target: Device, delivery: RemoteAction, deliveryFolder: String?) {
        sources = emptyList()
        message = "Dictating for ${target.name}"
        val controls = if (delivery == RemoteAction.PASTE) RemoteDictationControls(
            supportsKeys = caps?.paste_controls == true,
            paste = { clip, selectAll ->
                readClip(clip).takeIf(List<Source>::isNotEmpty)?.let { items ->
                    launchTransfer(items, target, RemoteAction.PASTE, null, selectAll = selectAll, fromDictation = true)
                }
            },
        ) else null
        cancelVoice = ModsAccessibilityService.captureRemoteText(controls) { text ->
            cancelVoice = null
            message = null
            if (!text.isNullOrEmpty()) launchTransfer(listOf(Source.Text(text)), target, delivery, deliveryFolder,
                enter = controls?.enter == true, selectAll = controls?.selectAll == true, fromDictation = true)
        }
        if (cancelVoice == null) message = "Dictation is unavailable. Check microphone access and Dictation settings."
    }

    val dictateAtCursor by rememberUpdatedState<() -> Unit>({
        when {
            cancelVoice != null -> ModsAccessibilityService.stopRemoteText()
            device == null -> message = "Choose a device to dictate to."
            available -> {
                action = RemoteAction.PASTE
                dictate(device, RemoteAction.PASTE, null)
            }
        }
    })
    DisposableEffect(registerVolumeDictate != null) {
        registerVolumeDictate?.invoke { dictateAtCursor() }
        onDispose { registerVolumeDictate?.invoke(null) }
    }

    @Composable
    fun SendButton() {
        Button(enabled = ready && sources.isNotEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = OverlayDesign.PrimaryHeight.dp),
            shape = RoundedCornerShape(OverlayDesign.ControlRadius.dp),
            onClick = { device?.let { launchTransfer(sources, it, action, folder) } }) {
            Text(when (action) {
                RemoteAction.COPY -> device?.let { "Copy to ${it.name} clipboard" } ?: "Copy to clipboard"
                RemoteAction.PASTE -> device?.let { "Paste on ${it.name}" } ?: "Paste at cursor"
                RemoteAction.SAVE -> device?.let { "Save on ${it.name}" } ?: "Save to folder"
            })
        }
    }

    Column(Modifier.then(if (dock) Modifier.fillMaxHeight() else Modifier),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.then(if (dock) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!showHistory && device != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        Surface(onClick = { pickDevice = true }, enabled = available, modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(OverlayDesign.ControlRadius.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                            Row(Modifier.heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(device.name, style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(when {
                                        checkingDevice -> "Checking connection…"
                                        caps?.online == true -> "Connected"
                                        caps != null -> "Offline"
                                        else -> "Connection unverified"
                                    },
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                Text("Change", Modifier.padding(start = 8.dp),
                                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        DropdownMenu(expanded = pickDevice, onDismissRequest = { pickDevice = false }) {
                            devices.forEach {
                                DropdownMenuItem(text = { Text(it.name) }, onClick = {
                                    selected = it.pairId
                                    action = it.defaultAction
                                    if (!management) store.rememberDevice(it.pairId)
                                    pickDevice = false
                                })
                            }
                        }
                    }
                }
                if (management) {
                    OutlinedButton(onClick = { configure = true }, enabled = busy == null) { Text("Device settings") }
                } else {
                    if (!fromShare) {
                        Text("From this phone", style = MaterialTheme.typography.titleSmall)
                        RemoteSendButtons(presentation.buttons(input = true), dock) { button, modifier ->
                            RemoteSendChoice(button.label, modifier, enabled = if (button == RemoteSendButton.DICTATE) ready else available,
                                onClick = {
                                    when (button) {
                                        RemoteSendButton.DICTATE -> dictate(device, action, folder)
                                        RemoteSendButton.CLIPBOARD -> {
                                            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                                            sources = clip?.let(::readClip).orEmpty()
                                            message = if (sources.isEmpty()) "No shareable clipboard items" else null
                                        }
                                        RemoteSendButton.FILES -> files.launch(arrayOf("*/*"))
                                        else -> Unit
                                    }
                                })
                        }
                    }
                    if (!fromShare) {
                        HorizontalDivider()
                        Text("On ${device.name}", style = MaterialTheme.typography.titleSmall)
                    }
                    RemoteSendButtons(presentation.buttons(input = false), dock) { button, modifier ->
                        val choice = when (button) {
                            RemoteSendButton.COPY -> RemoteAction.COPY
                            RemoteSendButton.PASTE -> RemoteAction.PASTE
                            RemoteSendButton.SAVE -> RemoteAction.SAVE
                            else -> error("Expected a delivery button")
                        }
                        RemoteSendChoice(button.label, modifier, { action = choice }, available, action == choice)
                    }
                    if (action == RemoteAction.SAVE) {
                        when {
                            checkingDevice -> Text("Checking desktop folders…")
                            caps == null -> OutlinedButton(onClick = { refreshDevice++ }, enabled = busy == null,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Retry desktop connection") }
                            folders.isEmpty() -> Text("No save folders configured on this desktop.")
                            else -> Box {
                                OutlinedButton(enabled = busy == null, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    onClick = { pickFolder = true }) { Text(folder ?: "Choose a desktop folder") }
                                DropdownMenu(expanded = pickFolder, onDismissRequest = { pickFolder = false }) {
                                    folders.forEach {
                                        DropdownMenuItem(text = { Text(it) }, onClick = { folder = it; pickFolder = false })
                                    }
                                }
                            }
                        }
                    }
                    if (sources.isNotEmpty()) {
                        Surface(shape = RoundedCornerShape(OverlayDesign.ControlRadius.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                preview.forEach { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                if (sources.size > preview.size) Text("${sources.size} items selected",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (!dock) SendButton()
                    }
                }
            }
            if (!showHistory && (management || devices.isEmpty())) {
                Button(enabled = busy == null, onClick = { pairing = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = OverlayDesign.PrimaryHeight.dp)) { Text("Pair a device") }
            }

            message?.let { Text(it) }
            if (cancelVoice != null) OutlinedButton(onClick = { cancelVoice?.invoke(); cancelVoice = null }) { Text("Cancel recording") }
            if (busy != null) OutlinedButton(onClick = { busy?.cancel() }) { Text("Cancel preparation") }
            active?.let { value ->
                Text(value.status)
                value.fraction?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
                if (value.fraction != null) OutlinedButton(onClick = { perform {
                    message = RemoteTransfers.cancel(context, withContext(Dispatchers.IO) { store.read(value.id) })
                    reload()
                } }) { Text("Cancel send") }
            }

            if (showHistory) {
                if (outgoing.isEmpty()) Text("No sends yet")
                for (record in outgoing) {
                    val name = devices.find { it.pairId == record.pairId }?.name ?: "Destination"
                    Text("$name · ${RemoteTransfers.label(record.state)}")
                    if (record.state in setOf("ready", "uploading")) TextButton(enabled = busy == null && active?.fraction == null,
                        onClick = { RemoteTransfers.start(context, record.request.id) }) { Text("Resume send") }
                    if (record.state in setOf("expired", "failed", "outcome_unknown") &&
                        record.parts > 0 && java.io.File(store.directory(record.request.id), "1").exists()) {
                        TextButton(enabled = busy == null && active?.fraction == null, onClick = { retry = record }) { Text("Send again") }
                    }
                    if (record.state in setOf("queued", "received", "uploading")) TextButton(onClick = { perform {
                        message = RemoteTransfers.refresh(context, record)
                        reload()
                    } }) { Text("Check delivery") }
                    if (record.state in setOf("queued", "uploading")) TextButton(onClick = { perform {
                        message = RemoteTransfers.cancel(context, record)
                        reload()
                    } }) { Text("Cancel transfer") }
                }
            }

        }
        if (dock) SendButton()
    }

    retry?.let { record ->
        AlertDialog(onDismissRequest = { retry = null }, title = { Text("Send again?") },
            text = { Text(if (record.state == "outcome_unknown") "The previous send may have reached the desktop. This starts a separate send."
                else "This creates a new transfer from the item saved on this phone.") },
            confirmButton = { TextButton(onClick = {
                retry = null
                perform {
                    val staged = RemoteTransfers.newAttempt(context, record)
                    if (!RemoteTransfers.start(context, staged.request.id)) message = "Ready to resume"
                    reload()
                }
            }) { Text("Send again") } },
            dismissButton = { TextButton(onClick = { retry = null }) { Text("Cancel") } })
    }

    fun pair(pending: () -> Device) = perform {
        message = null
        val invitation = pending()
        val previous = withContext(Dispatchers.IO) { store.devices().find { it.pairId == invitation.pairId } }
        val paired = if (previous != null) previous else {
            val api = RemoteApi(invitation)
            api.request("/v1/claim", "POST", "{}".toRequestBody(RemoteApi.JSON))
            val capabilities = api.json<Capabilities>("/v1/capabilities")
            invitation.copy(name = capabilities.name.take(100)).also { added ->
                withContext(Dispatchers.IO) {
                    store.update { items -> if (items.any { it.pairId == added.pairId }) items else items + added }
                }
            }
        }
        selected = paired.pairId
        action = paired.defaultAction
        store.rememberDevice(paired.pairId)
        reload()
        linkedDevice = null
        pairing = false
        message = "Paired with ${paired.name}"
    }

    linkedDevice?.let { pending ->
        AlertDialog(
            onDismissRequest = { if (busy == null) linkedDevice = null },
            title = { Text("Pair Desktop Mods?") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(RemoteApi.endpoint(pending.url).host)
                Text(if (pending.relay) "NAS relay" else "Tailnet")
                message?.let { Text(it) }
            } },
            confirmButton = {
                Button(enabled = busy == null, onClick = { pair { pending } }) { Text("Pair") }
            },
            dismissButton = {
                TextButton(enabled = busy == null, onClick = {
                    linkedDevice = null
                    message = null
                    pairing = true
                }) { Text("Enter code instead") }
                TextButton(enabled = busy == null, onClick = { linkedDevice = null }) { Text("Cancel") }
            },
        )
    }

    if (pairing) PairDialog(
        waiting = busy != null,
        close = { if (busy == null) pairing = false },
        pair = { text, relay -> pair { readInvitation(text, relay) } },
        pasteAndPair = { relay -> pair {
            val clipboard = context.getSystemService(ClipboardManager::class.java).primaryClip
            val code = requireNotNull(clipboard?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.text) {
                "Copy an invitation code before tapping Paste and pair"
            }
            readInvitation(code.toString(), relay)
        } },
        error = message,
    )

    if (configure && device != null) DeviceDialog(device, close = { configure = false }, save = { updated ->
        perform {
            if (updated.relay) {
                val mode = updated.mode.name.lowercase()
                RemoteApi(updated).request("/v1/delivery", "POST",
                    buildJsonObject { put("mode", mode) }.toString().toRequestBody(RemoteApi.JSON))
            }
            withContext(Dispatchers.IO) { store.update { items -> items.map { if (it.pairId == updated.pairId) updated else it } } }
            reload()
            configure = false
        }
    }, remove = {
        perform {
            withContext(Dispatchers.IO) { store.remove(device.pairId) }
            selected = null
            reload()
            configure = false
        }
    }, test = {
        perform {
            caps = RemoteApi(device).json<Capabilities>("/v1/capabilities")
            message = if (caps?.online == true) "Desktop reached" else "Desktop is offline"
            configure = false
        }
    })
}

@Composable
private fun PairDialog(
    waiting: Boolean, close: () -> Unit, pair: (String, Boolean) -> Unit,
    pasteAndPair: (Boolean) -> Unit, error: String?,
) {
    var invite by remember { mutableStateOf("") }
    var relay by rememberSaveable { mutableStateOf(false) }
    AlertDialog(onDismissRequest = close, title = { Text("Pair Desktop Mods") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(invite, { invite = it.take(8192) }, label = { Text("Desktop invitation") },
                visualTransformation = PasswordVisualTransformation(), minLines = 2, maxLines = 3)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !relay, onClick = { relay = false }, label = { Text("Tailnet") })
                FilterChip(selected = relay, onClick = { relay = true }, label = { Text("NAS relay") })
            }
            OutlinedButton(enabled = !waiting, onClick = { pasteAndPair(relay) }) { Text("Paste and pair") }
            error?.let { Text(it) }
        }
    }, confirmButton = {
        TextButton(enabled = invite.isNotBlank() && !waiting, onClick = { pair(invite, relay) }) { Text("Pair") }
    }, dismissButton = { TextButton(onClick = close) { Text("Close") } })
}

@Composable
private fun DeviceDialog(device: Device, close: () -> Unit, save: (Device) -> Unit, remove: () -> Unit, test: () -> Unit) {
    var action by remember(device) { mutableStateOf(device.defaultAction) }
    var mode by remember(device) { mutableStateOf(device.mode) }
    AlertDialog(onDismissRequest = close, title = { Text(device.name) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(if (device.relay) "NAS relay" else "Tailnet")
            if (device.relay) RelayMode.entries.forEach {
                TextButton(onClick = { mode = it }) { Text(if (mode == it) "✓ ${it.label}" else it.label) }
            }
            Text("Default action")
            RemoteAction.entries.forEach {
                TextButton(onClick = { action = it }) { Text(if (action == it) "✓ ${it.label}" else it.label) }
            }
            TextButton(onClick = test) { Text("Test connection") }
            TextButton(onClick = remove) { Text("Forget device on phone") }
        }
    }, confirmButton = { TextButton(onClick = { save(device.copy(defaultAction = action, mode = mode)) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = close) { Text("Close") } })
}
