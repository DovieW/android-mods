package com.doview.androidmods.settings

import android.content.Context
import android.graphics.PointF
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import com.doview.androidmods.core.LegacySettings
import com.doview.androidmods.core.ModsConfig
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ProviderConfig(val endpoint: String, val model: String, val token: String) {
    val ready get() = endpoint.isNotBlank() && model.isNotBlank() &&
        (!endpoint.startsWith("https://api.openai.com/") || token.isNotBlank())
}

class SettingsStore(context: Context) {
    private val legacy = File(context.filesDir.parentFile, "jetpref_datastore/florisboard-app-prefs.jetpref")
    val provider = ProviderStore(context)
    private val controls = context.getSharedPreferences("dictation-controls", Context.MODE_PRIVATE)
    internal fun popupPosition(): PointF? {
        val x = controls.getFloat("popupX", -1f)
        val y = controls.getFloat("popupY", -1f)
        return if (x in 0f..1f && y in 0f..1f) PointF(x, y) else null
    }

    internal fun savePopupPosition(x: Float, y: Float) {
        controls.edit().putFloat("popupX", x).putFloat("popupY", y).apply()
    }

    fun isAutoSendPaused() = controls.getLong("pausedUntil", 0L) > System.currentTimeMillis()
    fun toggleAutoSendPause(minutes: Int) {
        controls.edit().putLong("pausedUntil", if (isAutoSendPaused()) 0L
            else System.currentTimeMillis() + minutes * 60_000L).apply()
    }
    fun extendAutoSendPause(minutes: Int) {
        if (isAutoSendPaused()) {
            controls.edit().putLong("pausedUntil", System.currentTimeMillis() + minutes * 60_000L).apply()
        }
    }
    private val prefsFile = File(context.filesDir, "mods-config.json")
    val config = DataStoreFactory.create(
        serializer = object : Serializer<ModsConfig> {
            override val defaultValue = ModsConfig()
            override suspend fun readFrom(input: InputStream): ModsConfig =
                try {
                    ModsConfig.json.decodeFromString<ModsConfig>(input.reader().readText()).checked()
                } catch (failure: IllegalArgumentException) {
                    throw CorruptionException("Android Mods settings could not be read", failure)
                }
            override suspend fun writeTo(t: ModsConfig, output: OutputStream) {
                output.write(ModsConfig.json.encodeToString(t.checked()).encodeToByteArray())
            }
        },
        migrations = listOf(object : DataMigration<ModsConfig> {
            override suspend fun shouldMigrate(currentData: ModsConfig): Boolean = !prefsFile.exists() && legacy.isFile

            override suspend fun migrate(currentData: ModsConfig): ModsConfig {
                val values = legacy.useLines { LegacySettings.read(it) }
                LegacySettings.provider(values)?.let { old ->
                    if (old.endpoint.isNotBlank() && !provider.configured) {
                        provider.save(ProviderConfig(old.endpoint, old.model, old.token))
                    }
                }
                val migrated = LegacySettings.config(values)
                val oldStart = values["dictate__auto_enter_paused_at"]?.toLongOrNull()
                if (oldStart != null && oldStart > 0L) {
                    controls.edit().putLong(
                        "pausedUntil", oldStart + migrated.dictation.autoSendMinutes * 60_000L,
                    ).commit()
                }
                return migrated
            }

            override suspend fun cleanUp() = Unit
        }),
        produceFile = { prefsFile },
    )

    suspend fun edit(change: (ModsConfig) -> ModsConfig) = config.updateData { change(it).checked() }
}

/** Authenticated encrypted credential storage, separate from portable configuration. */
class ProviderStore(context: Context) {
    private val prefs = context.getSharedPreferences("mods-provider", Context.MODE_PRIVATE)
    private val alias = "android-mods-provider-v1"

    val configured get() = prefs.contains("endpoint")

    @Synchronized
    fun read(): ProviderConfig {
        val endpoint = prefs.getString("endpoint", "https://api.openai.com/v1").orEmpty()
        val model = prefs.getString("model", "gpt-4o-mini-transcribe").orEmpty()
        val encrypted = prefs.getString("credential", null)
        val token = if (encrypted == null) "" else {
            val payload = Base64.decode(encrypted, Base64.NO_WRAP)
            require(payload.size >= 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, payload.copyOfRange(0, 12)))
            cipher.updateAAD(endpoint.encodeToByteArray())
            cipher.doFinal(payload, 12, payload.size - 12).decodeToString()
        }
        return ProviderConfig(endpoint, model, token)
    }

    @Synchronized
    fun save(value: ProviderConfig) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(value.endpoint.encodeToByteArray())
        val encrypted = cipher.iv + cipher.doFinal(value.token.encodeToByteArray())
        check(prefs.edit().putString("endpoint", value.endpoint).putString("model", value.model)
            .putString("credential", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit())
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(alias, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build())
            }.generateKey()
    }
}
