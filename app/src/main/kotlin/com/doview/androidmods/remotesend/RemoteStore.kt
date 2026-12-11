package com.doview.androidmods.remotesend

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.doview.androidmods.core.remotesend.CreateTransfer
import com.doview.androidmods.core.remotesend.b64
import com.doview.androidmods.core.remotesend.remoteJson
import com.doview.androidmods.core.remotesend.unb64
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable

@Serializable
internal data class Device(
    val pairId: String,
    val name: String,
    val url: String,
    val token: String,
    val key: String,
    val relay: Boolean,
    val mode: RelayMode = RelayMode.AUTO,
    val defaultAction: RemoteAction = RemoteAction.PASTE,
)
@Serializable
internal enum class RelayMode(val label: String) { AUTO("Auto"), WEBSOCKET("WebSocket"), POLLING("HTTPS polling") }
@Serializable
internal enum class RemoteAction(val id: String, val label: String) {
    COPY("copy", "Copy to clipboard"), PASTE("paste", "Paste at cursor"), SAVE("save", "Save to folder"),
}
@Serializable
internal data class Outgoing(val pairId: String, val request: CreateTransfer, val parts: Int,
    val created: Long = System.currentTimeMillis(), val state: String = "ready")

internal class RemoteStore(context: Context) {
    private val prefs = context.getSharedPreferences("remote-send-private", Context.MODE_PRIVATE)
    val outbox = File(context.noBackupFilesDir, "remote-send")

    fun lastDeviceId(): String? = prefs.getString("last-device", null)

    fun rememberDevice(pairId: String) {
        prefs.edit().putString("last-device", pairId).apply()
    }

    fun diagnosticsTarget(): Pair<Device, String>? {
        val pair = prefs.getString("diagnostics-pair", null) ?: return null
        val folder = prefs.getString("diagnostics-folder", null) ?: return null
        val device = devices().firstOrNull { it.pairId == pair && !it.relay } ?: return null
        return device to folder
    }

    fun setDiagnosticsTarget(device: Device, folder: String) {
        check(!device.relay && folder.isNotBlank())
        check(prefs.edit().putString("diagnostics-pair", device.pairId)
            .putString("diagnostics-folder", folder).commit())
    }

    fun devices(): List<Device> = synchronized(lock) {
        val stored = prefs.getString("devices", null) ?: return emptyList()
        val data = unb64(stored)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        }
        remoteJson.decodeFromString(cipher.doFinal(data, 12, data.size - 12).decodeToString())
    }

    fun update(transform: (List<Device>) -> List<Device>) = synchronized(lock) {
        val data = remoteJson.encodeToString(transform(devices())).encodeToByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        check(prefs.edit().putString("devices", b64(cipher.iv + cipher.doFinal(data))).commit())
    }

    fun remove(pair: String) {
        update { devices -> devices.filterNot { it.pairId == pair } }
        outgoing().filter { it.pairId == pair }.forEach { transfer ->
            if (RemoteTransfers.active.value?.id != transfer.request.id) directory(transfer.request.id).deleteRecursively()
        }
    }

    fun directory(id: String) = File(outbox, com.doview.androidmods.core.remotesend.canonicalId(id).toString())

    fun read(id: String): Outgoing = remoteJson.decodeFromString(File(directory(id), "record").readText())
    fun save(value: Outgoing) {
        val folder = directory(value.request.id)
        val temp = File(folder, "record.tmp")
        temp.writeText(remoteJson.encodeToString(value))
        check(temp.renameTo(File(folder, "record")))
    }

    fun outgoing(): List<Outgoing> = outbox.listFiles().orEmpty().mapNotNull { entry ->
        runCatching { read(entry.name) }.getOrNull()
    }.sortedByDescending(Outgoing::created)

    private fun key(): SecretKey {
        val alias = "remote_send_devices"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private companion object { val lock = Any() }
}
