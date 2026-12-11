package com.doview.androidmods.device

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.doview.androidmods.mods
import com.doview.androidmods.ui.LinkRow
import com.doview.androidmods.ui.Toggle
import dev.patrickgold.florisboard.mods.system.ModSystemSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class SmartDnd(private val context: Context) {
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val state = MutableStateFlow("Off")
    val status = state.asStateFlow()
    private val saved = context.getSharedPreferences("smart-dnd-owned-vibration", Context.MODE_PRIVATE)
    private var watching = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = reconcile()
    }

    fun update(enabled: Boolean) {
        if (enabled && !watching) {
            ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                addAction(NotificationManager.ACTION_NOTIFICATION_POLICY_ACCESS_GRANTED_CHANGED)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            watching = true
        } else if (!enabled && watching) {
            context.unregisterReceiver(receiver)
            watching = false
        }
        reconcile()
    }

    fun reconcile() {
        val previous = saved.getString(PREVIOUS, null)
        if (!watching && previous == null) {
            state.value = "Off"
            return
        }
        state.value = try {
            updateVibration(previous)
        } catch (_: SecurityException) {
            "Android denied access to the vibration setting"
        }
    }

    private fun updateVibration(previous: String?): String {
        val allowed = notifications.isNotificationPolicyAccessGranted
        val dnd = watching && allowed && notifications.currentInterruptionFilter in DND_FILTERS
        val canWrite = Settings.System.canWrite(context)
        val resolver = context.contentResolver
        val current = Settings.System.getString(resolver, Settings.System.VIBRATE_ON)
        if (!dnd && previous != null) {
            if (current == OFF) {
                if (!canWrite) return "Allow changes to system settings to restore vibration"
                if (!Settings.System.putString(resolver, Settings.System.VIBRATE_ON, previous)) {
                    return "Couldn’t restore the previous vibration setting"
                }
            }
            saved.edit().remove(PREVIOUS).commit()
        }
        if (!watching) return "Off"
        if (!allowed) return "Allow Do Not Disturb access"
        if (!canWrite) return "Allow changes to system settings"
        if (!dnd) return "Waiting for Do Not Disturb"
        if (current == OFF) return "Vibration off during Do Not Disturb"
        if (!saved.edit().putString(PREVIOUS, current ?: DEFAULT).commit()) return "Couldn’t save the previous vibration setting"
        return if (Settings.System.putString(resolver, Settings.System.VIBRATE_ON, OFF)) {
            "Vibration off during Do Not Disturb"
        } else "Couldn’t switch vibration off"
    }

    private companion object {
        const val PREVIOUS = "previous-vibrate-on"
        const val DEFAULT = "1"
        const val OFF = "0"
        val DND_FILTERS = setOf(NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            NotificationManager.INTERRUPTION_FILTER_NONE, NotificationManager.INTERRUPTION_FILTER_ALARMS)
    }
}

@Composable
internal fun SmartDndScreen(enabled: Boolean, setEnabled: (Boolean) -> Unit) {
    val context = LocalContext.current
    val runtime = context.mods.smartDnd
    val status by runtime.status.collectAsStateWithLifecycle()
    LifecycleResumeEffect(runtime) {
        runtime.reconcile()
        onPauseOrDispose { }
    }
    Column(Modifier.padding(16.dp)) {
        Toggle("Turn off vibration during Do Not Disturb", enabled, setEnabled)
        Text(status)
        Text("Smart DND restores your vibration setting when Do Not Disturb ends.", Modifier.padding(top = 8.dp))
        LinkRow("Do Not Disturb access") { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
        LinkRow("Allow changes to system settings") { context.startActivity(ModSystemSettings.permissionIntent(context)) }
    }
}
