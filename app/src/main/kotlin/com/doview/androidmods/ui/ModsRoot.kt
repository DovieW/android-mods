package com.doview.androidmods.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.doview.androidmods.core.DictationSettings
import com.doview.androidmods.core.ModId
import com.doview.androidmods.core.ModsConfig
import com.doview.androidmods.core.PopupStyle
import com.doview.androidmods.core.VolumeAction
import com.doview.androidmods.dictation.Transcriber
import com.doview.androidmods.mods
import com.doview.androidmods.platform.ModsAccessibilityService
import com.doview.androidmods.settings.ProviderConfig
import dev.patrickgold.florisboard.dictate.overlay.ForegroundMediaAccess
import dev.patrickgold.florisboard.mods.brightness.AdaptiveBrightnessTile
import dev.patrickgold.florisboard.mods.recovery.RecoveryReminders
import dev.patrickgold.florisboard.mods.system.ModSystemSettings
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private typealias ConfigEditor = ((ModsConfig) -> ModsConfig) -> Unit

private class FeatureScreen(
    val id: ModId,
    val content: @Composable (ModsConfig, ConfigEditor, (String?) -> Unit) -> Unit,
)

private val featureScreens = listOf(
    FeatureScreen(ModId.DICTATION) { config, edit, navigate ->
        DictationScreen(config.dictation, { transform -> edit { it.copy(dictation = transform(it.dictation)) } }, navigate)
    },
    FeatureScreen(ModId.ROTATION) { config, edit, _ -> AppRulesScreen(config, edit, rotation = true) },
    FeatureScreen(ModId.BRIGHTNESS) { config, edit, _ -> BrightnessScreen(config, edit) },
    FeatureScreen(ModId.RECOVERY) { config, edit, _ -> RecoveryScreen(config, edit) },
).associateBy { it.id.id }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModsRoot(screen: String?, navigate: (String?) -> Unit) {
    val context = LocalContext.current
    val app = context.mods
    val config by app.config.collectAsStateWithLifecycle()
    val unavailable by app.settingsUnavailable.collectAsStateWithLifecycle()
    val current = config
    val scope = rememberCoroutineScope()
    val edit: ConfigEditor = { transform ->
        scope.launch {
            try { app.settings.edit(transform) }
            catch (_: Exception) { context.notice("Could not save settings") }
        }
    }
    val feature = featureScreens[screen]
    val title = feature?.id?.title ?: when (screen) {
        "history" -> "Dictation history"
        "provider" -> "Transcription provider"
        "rules" -> "Dictation app rules"
        "backup" -> "Portable settings"
        else -> "Dovie’s Android Mods"
    }
    val back: () -> Unit = {
        navigate(if (screen in setOf("history", "provider", "rules")) ModId.DICTATION.id else null)
    }
    BackHandler(screen != null, back)
    MaterialTheme(colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
        Scaffold(topBar = {
            TopAppBar(title = { Text(title) }, navigationIcon = {
                if (screen != null) TextButton(onClick = back) { Text("Back") }
            })
        }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                if (current == null) {
                    if (unavailable) {
                        Text("Settings could not be opened. Your existing data is still on this device.",
                            Modifier.align(Alignment.Center).padding(24.dp))
                    } else CircularProgressIndicator(Modifier.align(Alignment.Center))
                } else if (feature != null) {
                    feature.content(current, edit, navigate)
                } else when (screen) {
                    "history" -> HistoryScreen(current.dictation)
                    "backup" -> BackupScreen(current, edit)
                    "provider" -> ProviderScreen()
                    "rules" -> AppRulesScreen(current, edit, rotation = false)
                    else -> HomeScreen(current, navigate)
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(config: ModsConfig, navigate: (String?) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        item {
            OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text("Search mods") }, singleLine = true)
        }
        items(featureScreens.values.map { it.id }.filter { it.title.contains(search, ignoreCase = true) }, key = { it.id }) { mod ->
            LinkRow(mod.title, if (config.enabled(mod)) "Enabled" else "Off") { navigate(mod.id) }
        }
        item { LinkRow("Dictation history") { navigate("history") } }
        item { LinkRow("Portable settings") { navigate("backup") } }
        if (search.isBlank()) {
            item {
                Text(
                    "Android Mods is the home for your phone automations. Useful Tasker workflows move here as built-in mods.",
                    modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DictationScreen(settings: DictationSettings, edit: ((DictationSettings) -> DictationSettings) -> Unit, navigate: (String?) -> Unit) {
    val context = LocalContext.current
    var choosingPopup by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val imagesPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE
    LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        item { Toggle("Dictation", settings.enabled) { value -> edit { it.copy(enabled = value) } } }
        item { LinkRow("Popup design", settings.popupStyle.title) { choosingPopup = true } }
        if (settings.popupStyle == PopupStyle.DOCK) {
            item { DockSizeSetting(settings.dockSizePercent) { size -> edit { it.copy(dockSizePercent = size) } } }
        }
        item { LinkRow("Transcription provider") { navigate("provider") } }
        item { LinkRow("Dictation history") { navigate("history") } }
        item { LinkRow("Accessibility", if (ModsAccessibilityService.isConnected()) "Connected" else "Allow dictation shortcuts and text insertion") {
            context.open(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        } }
        item { LinkRow("Microphone permission") { request.launch(Manifest.permission.RECORD_AUDIO) } }
        item { LinkRow("Camera permission for photo paste") { request.launch(Manifest.permission.CAMERA) } }
        item { LinkRow("Photo access for recent screenshots") { request.launch(imagesPermission) } }
        item { LinkRow("Media session access", if (ForegroundMediaAccess.isAllowed(context)) "Allowed" else "Detect foreground app playback") {
            context.open(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        } }
        item { Toggle("Volume Down shortcut", settings.volumeEnabled) { value -> edit { it.copy(volumeEnabled = value) } } }
        item { Toggle("Single press", settings.singleTap) { value -> edit { it.copy(singleTap = value) } } }
        item { Toggle("Use Volume Down normally during foreground playback", settings.foregroundMedia) { value -> edit { it.copy(foregroundMedia = value) } } }
        item { Toggle("Only selected apps", settings.selectedOnly) { value -> edit { it.copy(selectedOnly = value) } } }
        item { LinkRow("Per-app volume and Auto Send rules") { navigate("rules") } }
        item { Toggle("Minimize the keyboard when dictation starts", settings.minimizeKeyboard) { value -> edit { it.copy(minimizeKeyboard = value) } } }
        item { Toggle("Start dictation from the launcher icon", settings.launchShortcut) { value -> edit { it.copy(launchShortcut = value) } } }
        item { Toggle("Auto Send", settings.autoSend) { value -> edit { it.copy(autoSend = value) } } }
        item { NumberSetting("Auto Send pause in minutes", settings.autoSendMinutes, 1..1440) { value -> edit { it.copy(autoSendMinutes = value) } } }
        item { Toggle("Always copy the transcript", settings.alwaysCopy) { value -> edit { it.copy(alwaysCopy = value) } } }
        item { NumberSetting("Recent images", settings.imageLimit, 1..30) { value -> edit { it.copy(imageLimit = value) } } }
        item { Toggle("Skip silent recordings", settings.skipSilence) { value -> edit { it.copy(skipSilence = value) } } }
        item { Toggle("Save dictation history", settings.history) { value -> edit { it.copy(history = value) } } }
        item { Toggle("Keep recordings", settings.saveAudio) { value -> edit { it.copy(saveAudio = value) } } }
        item {
            var words by remember(settings.vocabulary) { mutableStateOf(settings.vocabulary) }
            OutlinedTextField(words, { words = it.take(16_000) }, Modifier.fillMaxWidth(), label = { Text("Custom vocabulary") })
            TextButton(onClick = { edit { it.copy(vocabulary = words) } }) { Text("Save vocabulary") }
        }
    }
    if (choosingPopup) {
        AlertDialog(
            onDismissRequest = { choosingPopup = false },
            title = { Text("Popup design") },
            text = {
                Column(Modifier.selectableGroup()) {
                    for (style in PopupStyle.entries) {
                        val selected = settings.popupStyle == style
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                .selectable(selected, role = Role.RadioButton, onClick = {
                                    edit { it.copy(popupStyle = style) }
                                    choosingPopup = false
                                }),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected, onClick = null)
                            Column {
                                Text(style.title)
                                Text(
                                    when (style) {
                                        PopupStyle.CARD -> "Waveform above an action row"
                                        PopupStyle.BAR -> "Waveform and actions on one line"
                                        PopupStyle.DOCK -> "Compact vertical dock"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosingPopup = false }) { Text("Close") } },
        )
    }
}

private val PopupStyle.title get() = when (this) {
    PopupStyle.CARD -> "Card"
    PopupStyle.BAR -> "Bar"
    PopupStyle.DOCK -> "Dock"
}

@Composable
private fun DockSizeSetting(percent: Int, save: (Int) -> Unit) {
    val range = DictationSettings.DOCK_SIZE_RANGE
    var size by remember(percent) { mutableFloatStateOf(percent.toFloat()) }
    Column(Modifier.padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Dock size")
            Text("${size.roundToInt()}%", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = size,
            onValueChange = { size = it },
            onValueChangeFinished = { if (size.roundToInt() != percent) save(size.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first) / 5 - 1,
            modifier = Modifier.semantics { contentDescription = "Dock size" },
        )
    }
}

@Composable
private fun ProviderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val initial by produceState<ProviderConfig?>(null) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.mods.settings.provider.read() }
                .getOrDefault(ProviderConfig("https://api.openai.com/v1", "gpt-4o-mini-transcribe", ""))
        }
    }
    val provider = initial ?: return
    var endpoint by remember(provider) { mutableStateOf(provider.endpoint) }
    var model by remember(provider) { mutableStateOf(provider.model) }
    var key by remember(provider) { mutableStateOf(provider.token) }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), label = { Text("HTTPS endpoint") }, singleLine = true)
        OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), label = { Text("Model") }, singleLine = true)
        OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text("API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        Button(onClick = {
            scope.launch {
                val valid = runCatching {
                    Transcriber.endpoint(endpoint)
                    require(model.isNotBlank())
                    val sameEndpoint = endpoint.trim().trimEnd('/') == provider.endpoint.trimEnd('/')
                    val credential = if (!sameEndpoint && key == provider.token) "" else key.trim()
                    withContext(Dispatchers.IO) {
                        context.mods.settings.provider.save(ProviderConfig(endpoint.trim(), model.trim(), credential))
                    }
                    if (credential.isEmpty()) key = ""
                }.isSuccess
                context.notice(if (valid) "Provider saved" else "Check the endpoint and model")
            }
        }) { Text("Save provider") }
    }
}

@Composable
private fun AppRulesScreen(config: ModsConfig, edit: ((ModsConfig) -> ModsConfig) -> Unit, rotation: Boolean) {
    val context = LocalContext.current
    val apps by produceState(emptyList<Pair<String, String>>()) {
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .distinctBy { it.first }.sortedBy { it.second.lowercase() }
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by remember { mutableStateOf<Pair<String, String>?>(null) }
    LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        if (rotation) {
            item { Toggle("Rotate in selected apps", config.rotationEnabled) { value -> edit { it.copy(rotationEnabled = value) } } }
            item { LinkRow("Allow changes to system settings") { context.startActivity(ModSystemSettings.permissionIntent(context)) } }
            item { LinkRow("Accessibility") { context.open(Settings.ACTION_ACCESSIBILITY_SETTINGS) } }
        }
        item { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Find an app") }, singleLine = true) }
        val selectedPackages = if (rotation) config.rotationApps else config.dictation.volumeRules.keys + config.dictation.sendRules.keys
        val visibleApps = (apps + selectedPackages.sorted().map { it to it }).distinctBy { it.first }
            .filter { (id, label) -> id.contains(query, true) || label.contains(query, true) }
        items(visibleApps, key = { it.first }) { app ->
            val (id, label) = app
            if (rotation) {
                Toggle(label, id in config.rotationApps) { selected ->
                    edit { it.copy(rotationApps = if (selected) it.rotationApps + id else it.rotationApps - id) }
                }
            } else {
                LinkRow(label, config.dictation.volumeRules[id]?.displayName() ?: "Use global settings") { chosen = app }
            }
        }
    }
    chosen?.let { (pkg, label) ->
        AlertDialog(onDismissRequest = { chosen = null }, title = { Text(label) }, text = {
            Column {
                (listOf(null) + VolumeAction.entries).forEach { action ->
                    val description = action?.displayName() ?: "Inherit volume behavior"
                    val selected = config.dictation.volumeRules[pkg] == action
                    TextButton(onClick = {
                        edit {
                            val rules = it.dictation.volumeRules
                            it.copy(dictation = it.dictation.copy(volumeRules = if (action == null) rules - pkg else rules + (pkg to action)))
                        }
                    }) { Text(if (selected) "✓ $description" else description) }
                }
                listOf(null to "Inherit Auto Send", true to "Auto Send on", false to "Auto Send off").forEach { (value, description) ->
                    val selected = config.dictation.sendRules[pkg] == value
                    TextButton(onClick = {
                        edit {
                            val rules = it.dictation.sendRules
                            it.copy(dictation = it.dictation.copy(sendRules = if (value == null) rules - pkg else rules + (pkg to value)))
                        }
                    }) { Text(if (selected) "✓ $description" else description) }
                }
            }
        }, confirmButton = { TextButton(onClick = { chosen = null }) { Text("Done") } })
    }
}

private fun VolumeAction.displayName() = when (this) {
    VolumeAction.DEFAULT -> "Allow with global press mode"
    VolumeAction.TAP -> "Single press"
    VolumeAction.HOLD -> "Long hold"
    VolumeAction.LOWER_VOLUME -> "Control volume"
}

@Composable
private fun BrightnessScreen(config: ModsConfig, edit: ((ModsConfig) -> ModsConfig) -> Unit) {
    val context = LocalContext.current
    Column(Modifier.padding(16.dp)) {
        Toggle("Adaptive brightness tile", config.brightnessEnabled) { value -> edit { it.copy(brightnessEnabled = value) } }
        LinkRow("Allow changes to system settings") { context.startActivity(ModSystemSettings.permissionIntent(context)) }
        if (Build.VERSION.SDK_INT >= 33) {
            LinkRow("Add Quick Settings tile") {
                context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(context, AdaptiveBrightnessTile::class.java), "Adaptive brightness",
                    Icon.createWithResource(context, android.R.drawable.ic_menu_day), context.mainExecutor,
                ) {}
            }
        }
    }
}

@Composable
private fun RecoveryScreen(config: ModsConfig, edit: ((ModsConfig) -> ModsConfig) -> Unit) {
    val context = LocalContext.current
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    Column(Modifier.padding(16.dp)) {
        Toggle("Recovery alerts", config.recoveryEnabled) { value -> edit { it.copy(recoveryEnabled = value) } }
        if (Build.VERSION.SDK_INT >= 33) LinkRow("Allow notifications") { request.launch(Manifest.permission.POST_NOTIFICATIONS) }
        LinkRow("Allow background Termux start") { request.launch(RecoveryReminders.TERMUX_PERMISSION) }
        LinkRow("Start Termux") { context.startActivity(RecoveryReminders.startIntent(context)) }
        if (config.recoveryEnabled) LinkRow("Schedule a check") { RecoveryReminders.recheck(context) }
    }
}

@Composable
private fun BackupScreen(config: ModsConfig, edit: ((ModsConfig) -> ModsConfig) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<ModsConfig?>(null) }
    val write = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = context.contentResolver.openOutputStream(uri, "wt") ?: error("No output stream")
                    stream.use { it.write(ModsConfig.json.encodeToString(config).encodeToByteArray()) }
                }.isSuccess
            }
            context.notice(if (success) "Settings exported" else "Settings export failed")
        }
    }
    val read = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            pending = withContext(Dispatchers.IO) {
                runCatching {
                    val input = context.contentResolver.openInputStream(uri) ?: error("No input stream")
                    val raw = input.use { stream ->
                        val output = ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        while (true) {
                            val count = stream.read(chunk)
                            if (count == -1) break
                            require(output.size() + count <= 1_048_576)
                            output.write(chunk, 0, count)
                        }
                        output.toByteArray().decodeToString()
                    }
                    val envelope = ModsConfig.json.parseToJsonElement(raw).jsonObject
                    require(envelope["format"]?.jsonPrimitive?.content == "dovies-android-mods")
                    require(envelope["schemaVersion"]?.jsonPrimitive?.intOrNull == 1)
                    ModsConfig.json.decodeFromString<ModsConfig>(raw).checked()
                }.getOrNull()
            }
            if (pending == null) context.notice("That settings file could not be imported")
        }
    }
    Column(Modifier.padding(16.dp)) {
        LinkRow("Export settings") { write.launch("android-mods-settings.json") }
        LinkRow("Import settings") { read.launch(arrayOf("application/json", "text/plain")) }
        Text("Provider credentials, recordings, and Android grants stay on this device.")
    }
    pending?.let { incoming ->
        val enabled = ModId.entries.filter(incoming::enabled).joinToString { it.title }.ifEmpty { "None" }
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("Import settings") },
            text = { Text("Enabled mods after import: $enabled. This replaces your current mod preferences.") },
            confirmButton = { TextButton(onClick = { edit { incoming }; pending = null }) { Text("Import") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } })
    }
}

@Composable
internal fun LinkRow(title: String, detail: String? = null, open: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = open),
        headlineContent = { Text(title) },
        supportingContent = detail?.let { { Text(it) } },
    )
}

@Composable
internal fun Toggle(title: String, checked: Boolean, change: (Boolean) -> Unit) {
    ListItem(headlineContent = { Text(title) },
        trailingContent = { Switch(checked, change) })
}

@Composable
private fun NumberSetting(title: String, number: Int, range: IntRange, save: (Int) -> Unit) {
    var text by remember(number) { mutableStateOf(number.toString()) }
    val value = text.toIntOrNull()?.takeIf { it in range }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { text = it.take(4) }, Modifier.weight(1f), label = { Text(title) }, singleLine = true)
        TextButton(onClick = { value?.let(save) }, enabled = value != null && value != number) { Text("Save") }
    }
}

internal fun Context.notice(message: String) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
private fun Context.open(action: String) {
    runCatching { startActivity(Intent(action)) }.onFailure { notice("Settings are unavailable on this device") }
}
