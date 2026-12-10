package com.doview.androidmods.remotesend

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import okhttp3.RequestBody.Companion.toRequestBody
import com.doview.androidmods.core.remotesend.*
import com.doview.androidmods.mods
import com.doview.androidmods.platform.ModsAccessibilityService
import com.doview.androidmods.ui.ModsTheme
import kotlinx.coroutines.*
import java.io.IOException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class RemoteSendActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        val shared = runCatching { readShare(intent) }.getOrDefault(emptyList())
        val pairingLink = if (intent.action == Intent.ACTION_VIEW) {
            runCatching { readPairingLink(intent.dataString.orEmpty()) }
        } else null
        setContent {
            val config by mods.config.collectAsStateWithLifecycle()
            ModsTheme {
                Scaffold(topBar = { TopAppBar(title = { Text("Remote Send") },
                    navigationIcon = { TextButton(onClick = ::finish) { Text("Back") } }) }) { padding ->
                    Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (config?.remoteSendEnabled == true) RemoteSendContent(this@RemoteSendActivity, shared,
                            intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE,
                            pairingLink)
                        else Text("Enable Remote Send in Android Mods to send to your computer.")
                    }
                }
            }
        }
    }

    companion object {
        fun open(context: Context) {
            context.startActivity(Intent(context, RemoteSendActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        internal fun fromClipboard(context: Context, clip: ClipData) {
            context.startActivity(Intent(context, RemoteSendActivity::class.java).setAction(Intent.ACTION_SEND)
                .setType(clip.description.getMimeType(0)).apply { clipData = clip }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }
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
@OptIn(ExperimentalLayoutApi::class)
private fun RemoteSendContent(context: Context, shared: List<Source>, fromShare: Boolean, pairingLink: Result<Device>?) {
    val store = remember { RemoteStore(context) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var devices by remember { mutableStateOf<List<Device>>(emptyList()) }
    var outgoing by remember { mutableStateOf<List<Outgoing>>(emptyList()) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var action by rememberSaveable { mutableStateOf(RemoteAction.PASTE) }
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    var caps by remember { mutableStateOf<Capabilities?>(null) }
    var pairing by rememberSaveable { mutableStateOf(pairingLink?.isFailure == true) }
    var linkedDevice by remember { mutableStateOf(pairingLink?.getOrNull()) }
    var sources by remember { mutableStateOf(shared) }
    var message by remember { mutableStateOf(pairingLink?.exceptionOrNull()?.message
        ?: if (fromShare && shared.isEmpty()) "This share contains no supported items." else null) }
    var busy by remember { mutableStateOf<Job?>(null) }
    var cancelVoice by remember { mutableStateOf<(() -> Unit)?>(null) }
    val active by RemoteTransfers.active.collectAsStateWithLifecycle()
    val device = devices.find { it.pairId == selected }
    var pickDevice by remember { mutableStateOf(false) }
    var pickAction by remember { mutableStateOf(false) }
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
        val data = withContext(Dispatchers.IO) { store.devices() to store.outgoing() }
        devices = data.first
        outgoing = data.second
        if (selected == null && devices.isNotEmpty()) {
            selected = devices.first().pairId
            action = devices.first().defaultAction
        }
    }

    LaunchedEffect(active?.status, active?.fraction == null) {
        if (active?.fraction == null) {
            try { reload() } catch (_: Exception) { message = "Saved destinations could not be opened." }
        }
    }
    LaunchedEffect(device?.pairId) {
        caps = null
        val current = device ?: return@LaunchedEffect
        val result = runCatching { RemoteApi(current).json<Capabilities>("/v1/capabilities") }.getOrNull()
        caps = result
        if (folder !in result?.folders.orEmpty()) folder = result?.folders?.firstOrNull()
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

    fun launchTransfer(items: List<Source>) {
        val target = device ?: return
        val chosenAction = action
        val chosenFolder = folder
        perform {
            val staged = RemoteTransfers.stage(context, target, chosenAction, chosenFolder, items) { description ->
                scope.launch { message = description }
            }
            message = if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && RemoteTransfers.start(context, staged.request.id))
                "Sending to ${target.name}" else "Ready. Resume this send when Remote Send is open."
            reload()
        }
    }

    Text("Destination", style = MaterialTheme.typography.titleSmall)
    Box {
        OutlinedButton(enabled = devices.isNotEmpty() && busy == null, onClick = { pickDevice = true }) {
            Text(device?.name ?: "Choose a device")
        }
        DropdownMenu(expanded = pickDevice, onDismissRequest = { pickDevice = false }) {
            devices.forEach {
                DropdownMenuItem(text = { Text(it.name) }, onClick = {
                    selected = it.pairId
                    action = it.defaultAction
                    pickDevice = false
                })
            }
        }
    }
    if (!fromShare) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { pairing = true }) { Text("Pair a device") }
            if (device != null) TextButton(onClick = { configure = true }) { Text("Device settings") }
        }
    }
    if (device != null) {
        Text(caps?.let { if (it.online) "Connected" else "Offline" } ?: "Connection unverified",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(enabled = busy == null, onClick = { pickAction = true }) { Text(action.label) }
            DropdownMenu(expanded = pickAction, onDismissRequest = { pickAction = false }) {
                RemoteAction.entries.forEach {
                    DropdownMenuItem(text = { Text(it.label) }, onClick = { action = it; pickAction = false })
                }
            }
        }
        if (action == RemoteAction.SAVE) Box {
            OutlinedButton(enabled = caps?.folders?.isNotEmpty() == true, onClick = { pickFolder = true }) {
                Text(folder ?: "Choose a desktop folder")
            }
            DropdownMenu(expanded = pickFolder, onDismissRequest = { pickFolder = false }) {
                caps?.folders.orEmpty().forEach {
                    DropdownMenuItem(text = { Text(it) }, onClick = { folder = it; pickFolder = false })
                }
            }
        }
        val available = busy == null && active?.fraction == null && cancelVoice == null
        val ready = available && (action != RemoteAction.SAVE || folder != null)
        if (!fromShare) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(enabled = ready, onClick = {
                    cancelVoice = ModsAccessibilityService.captureRemoteText { text ->
                        cancelVoice = null
                        if (!text.isNullOrEmpty()) launchTransfer(listOf(Source.Text(text)))
                    }
                    if (cancelVoice == null) message = "Enable Dictation, accessibility, and microphone access."
                }) { Text("Dictate") }
                OutlinedButton(enabled = available, onClick = {
                    val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                    sources = clip?.let(::readClip).orEmpty()
                    if (sources.isEmpty()) message = "No shareable clipboard items"
                }) { Text("Clipboard") }
                OutlinedButton(enabled = available, onClick = { files.launch(arrayOf("*/*")) }) { Text("Choose files") }
            }
        }
        if (sources.isNotEmpty()) {
            preview.forEach { Text(it, maxLines = 2) }
            if (sources.size > preview.size) Text("${sources.size} selected items")
            Button(enabled = ready, onClick = { launchTransfer(sources) }) { Text("Send") }
        }
    } else if (devices.isEmpty()) {
        Text("Pair a computer in Remote Send to choose a destination.")
    }

    message?.let { Text(it) }
    if (cancelVoice != null) TextButton(onClick = { cancelVoice?.invoke(); cancelVoice = null }) { Text("Cancel recording") }
    if (busy != null) TextButton(onClick = { busy?.cancel() }) { Text("Cancel preparation") }
    active?.let { value ->
        Text(value.status)
        value.fraction?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
        if (value.fraction != null) TextButton(onClick = { perform {
            message = RemoteTransfers.cancel(context, withContext(Dispatchers.IO) { store.read(value.id) })
            reload()
        } }) { Text("Cancel send") }
    }

    if (!fromShare && outgoing.isNotEmpty()) {
        HorizontalDivider()
        Text("Recent sends", style = MaterialTheme.typography.titleMedium)
        for (record in outgoing.take(10)) {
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
