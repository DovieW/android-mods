package com.doview.androidmods.homewifi

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.doview.androidmods.settings.ProviderConfig
import com.doview.androidmods.settings.ProviderStore
import com.doview.androidmods.ui.Toggle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun HomeWifiSettings(
    enabled: Boolean,
    ssid: String,
    setEnabled: (Boolean) -> Unit,
    saveSsid: (String) -> Unit,
) {
    if (Build.VERSION.SDK_INT < 31) {
        Text("Home Wi-Fi Handoff requires Android 12 or later.")
        return
    }
    val context = LocalContext.current
    val endpoint = context.homeWifiEndpoint()
    if (endpoint == null) {
        Text("This build has no laptop configured for Home Wi-Fi Handoff.")
        return
    }
    val scope = rememberCoroutineScope()
    val service = remember { Intent(context, HomeWifiService::class.java) }
    val store = remember { ProviderStore(context.applicationContext, HOME_WIFI_SECRET) }
    var draftSsid by remember(ssid) { mutableStateOf(ssid) }
    var token by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(store.configured) }
    var saving by remember { mutableStateOf(false) }
    var locationReady by remember { mutableStateOf(context.canReadHomeWifi()) }
    var message by remember { mutableStateOf<String?>(null) }
    val running by HomeWifiService.running.collectAsStateWithLifecycle()
    val status by HomeWifiService.status.collectAsStateWithLifecycle()
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        locationReady = context.canReadHomeWifi()
    }
    LifecycleResumeEffect(context) {
        locationReady = context.canReadHomeWifi()
        onPauseOrDispose { }
    }
    val credential = token.trim()
    val validToken = credential.length in 32..256 && credential.all { it.code in 33..126 }

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Toggle("Home Wi-Fi Handoff", enabled) {
            if (!it) context.stopService(service)
            setEnabled(it)
        }
        if (!enabled) return@Column
        OutlinedTextField(
            value = draftSsid,
            onValueChange = { if (it.encodeToByteArray().size <= 32) draftSsid = it },
            label = { Text("Home Wi-Fi name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = token,
            onValueChange = { if (it.length <= 256) token = it },
            label = { Text(if (saved) "Replace laptop token" else "Laptop token") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            enabled = !saving && draftSsid.isNotBlank() && (validToken || saved && credential.isEmpty()),
            onClick = {
                context.stopService(service)
                saving = true
                scope.launch {
                    val ok = if (credential.isEmpty()) true else {
                        withContext(Dispatchers.IO) {
                            runCatching { store.save(ProviderConfig(endpoint, "", credential)) }.isSuccess
                        }
                    }
                    if (ok) {
                        saveSsid(draftSsid)
                        saved = true
                        token = ""
                        message = "Settings saved"
                    } else {
                        message = "Couldn't save the laptop token"
                    }
                    saving = false
                }
            },
        ) { Text("Save setup") }
        if (!locationReady) {
            Text("Android needs Precise Location and Location turned on to read the Wi-Fi name.")
            OutlinedButton(onClick = {
                permissions.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            }) { Text("Allow precise location") }
            OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }) { Text("Open Android permissions") }
        }
        Button(
            enabled = running || !saving && saved && ssid.isNotBlank() && draftSsid == ssid && token.isEmpty() && locationReady,
            onClick = {
                if (running) context.stopService(service)
                else runCatching { ContextCompat.startForegroundService(context, service) }
                    .onFailure { message = "Android couldn't start Wi-Fi monitoring" }
            },
        ) { Text(if (running) "Stop watching" else "Start watching") }
        Text(status)
        message?.let { Text(it) }
    }
}
