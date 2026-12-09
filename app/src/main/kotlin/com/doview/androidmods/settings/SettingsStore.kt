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
import com.doview.androidmods.actions.ActionResolverConnection
import com.doview.androidmods.core.LegacySettings
import com.doview.androidmods.core.ActionResolverProvider
import com.doview.androidmods.core.ActionResolverSettings
import com.doview.androidmods.core.ActionResolverTier
import com.doview.androidmods.core.DictationSettings
import com.doview.androidmods.core.FileModelProvider
import com.doview.androidmods.core.ModsConfig
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.abs
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class ProviderConfig(val endpoint: String, val model: String, val token: String) {
    val openAi get() = endpoint.toHttpUrlOrNull()?.let { it.isHttps && it.host == "api.openai.com" } == true
    val ready get() = endpoint.isNotBlank() && model.isNotBlank() && when (endpoint.toHttpUrlOrNull()?.host) {
        "api.openai.com", "api.groq.com" -> token.isNotBlank()
        else -> true
    }

    companion object {
        const val OPENAI_ENDPOINT = "https://api.openai.com/v1"
        const val GPT_TRANSCRIBE = "gpt-transcribe"
        const val GROQ_ENDPOINT = "https://api.groq.com/openai/v1"
        const val GROQ_TURBO = "whisper-large-v3-turbo"
    }
}

class SettingsStore(context: Context) {
    private val legacy = File(context.filesDir.parentFile, "jetpref_datastore/florisboard-app-prefs.jetpref")
    val provider = ProviderStore(context)
    private val groq by lazy { ProviderStore(context, "mods-groq") }
    private val openAi by lazy { ProviderStore(context, "mods-openai") }
    val todoist by lazy { ProviderStore(context, "instant-actions-todoist") }
    private val actionResolver by lazy { ProviderStore(context, "instant-actions-resolver") }
    val groqConfigured get() = groq.configured
    internal val legacyActionResolverConfigured get() = actionResolver.configured

    fun readOpenAi(configured: ProviderConfig = provider.read()): ProviderConfig =
        if (configured.openAi) configured else openAi.read().copy(endpoint = ProviderConfig.OPENAI_ENDPOINT)

    fun saveConfiguredProvider(config: ProviderConfig) {
        if (!config.openAi) {
            runCatching { provider.read() }.getOrNull()?.takeIf { it.openAi && it.token.isNotBlank() }
                ?.let { saveOpenAiKey(it.token) }
        }
        provider.save(config)
    }

    fun saveOpenAiKey(token: String) {
        openAi.save(ProviderConfig(ProviderConfig.OPENAI_ENDPOINT, ProviderConfig.GPT_TRANSCRIBE, token.trim()))
    }

    internal fun readActionResolver(settings: ActionResolverSettings): ActionResolverConnection? {
        val source = when (settings.provider) {
            ActionResolverProvider.OPENAI -> readOpenAi().takeIf { it.token.isNotBlank() }
                ?.copy(endpoint = ProviderConfig.OPENAI_ENDPOINT)
            ActionResolverProvider.GROQ -> readGroq().takeIf { it.token.isNotBlank() }
            ActionResolverProvider.CONFIGURED -> provider.read().takeUnless { it.openAi }
                ?.takeIf { validResolverEndpoint(it.endpoint) && it.ready }
            ActionResolverProvider.CUSTOM -> if (!actionResolver.configured) null else actionResolver.read()
                .takeIf { validResolverEndpoint(it.endpoint) }
        } ?: return null
        val chatCompletions = settings.provider in setOf(ActionResolverProvider.GROQ, ActionResolverProvider.CONFIGURED)
        return ActionResolverConnection(source.copy(model = settings.model),
            if (chatCompletions) ActionResolverTier.PROJECT else settings.tier, chatCompletions)
    }

    fun readFileProvider(settings: DictationSettings): ProviderConfig =
        readFileModel(settings, settings.fileModelId) ?: provider.read()

    fun readFileModel(settings: DictationSettings, modelId: String): ProviderConfig? = when (modelId) {
        DictationSettings.CONFIGURED_FILE_MODEL -> provider.read()
        DictationSettings.GROQ_FILE_MODEL -> readGroq()
        DictationSettings.GPT_FILE_MODEL -> readOpenAi().copy(model = ProviderConfig.GPT_TRANSCRIBE)
        else -> settings.savedFileModels.firstOrNull { it.id == modelId }?.let { choice ->
            val source = if (choice.provider == FileModelProvider.GROQ) readGroq() else provider.read()
            source.copy(model = choice.model)
        }
    }

    fun readGroq(): ProviderConfig {
        val saved = groq.read()
        val token = saved.token.takeIf { saved.endpoint == ProviderConfig.GROQ_ENDPOINT }.orEmpty()
        return ProviderConfig(ProviderConfig.GROQ_ENDPOINT, ProviderConfig.GROQ_TURBO, token)
    }

    fun saveGroq(token: String) {
        require(token.isNotBlank())
        groq.save(ProviderConfig(ProviderConfig.GROQ_ENDPOINT, ProviderConfig.GROQ_TURBO, token.trim()))
    }
    private val controls = context.getSharedPreferences("dictation-controls", Context.MODE_PRIVATE)
    internal fun popupPosition() = controlPosition("popup")
    internal fun quickDockPosition() = controlPosition("quickDock")

    internal fun savePopupPosition(x: Float, y: Float) = saveControlPosition("popup", x, y)
    internal fun saveQuickDockPosition(x: Float, y: Float) = saveControlPosition("quickDock", x, y)

    private fun controlPosition(key: String): PointF? {
        val x = controls.getFloat("${key}X", -1f)
        val y = controls.getFloat("${key}Y", -1f)
        return if (x in 0f..1f && y in 0f..1f) PointF(x, y) else null
    }

    private fun saveControlPosition(key: String, x: Float, y: Float) {
        controls.edit().putFloat("${key}X", x).putFloat("${key}Y", y).apply()
    }

    internal fun autoSendOverride(packageName: String): Boolean? {
        val deadline = controls.getLong("sendOverride:$packageName", 0)
        return (deadline > 0).takeIf { abs(deadline) > System.currentTimeMillis() }
    }

    internal fun rememberAutoSendOverride(packageName: String, enabled: Boolean?, seconds: Int) {
        val key = "sendOverride:$packageName"
        if (enabled == null || seconds == 0) {
            if (controls.contains(key)) controls.edit().remove(key).apply()
        } else {
            val deadline = System.currentTimeMillis() + seconds * 1_000L
            controls.edit().putLong(key, if (enabled) deadline else -deadline).apply()
        }
    }
    private val prefsFile = File(context.filesDir, "mods-config.json")
    val config = DataStoreFactory.create(
        serializer = object : Serializer<ModsConfig> {
            override val defaultValue = ModsConfig()
            override suspend fun readFrom(input: InputStream): ModsConfig =
                try {
                    ModsConfig.decode(input.reader().readText())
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
                return LegacySettings.config(values)
            }

            override suspend fun cleanUp() = Unit
        }),
        produceFile = { prefsFile },
    )

    suspend fun edit(change: (ModsConfig) -> ModsConfig) = config.updateData { change(it).checked() }
}

internal fun validResolverEndpoint(endpoint: String): Boolean = endpoint.toHttpUrlOrNull()?.let {
    it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
} == true

/** Authenticated encrypted credential storage, separate from portable configuration. */
class ProviderStore(context: Context, name: String = "mods-provider") {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val alias = if (name == "mods-provider") "android-mods-provider-v1" else "android-mods-$name-v1"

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
