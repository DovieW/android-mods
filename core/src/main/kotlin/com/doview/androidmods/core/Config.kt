package com.doview.androidmods.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class ModId(val id: String, val title: String) {
    DICTATION("dictation", "Dictation"),
    ROTATION("rotation", "App rotation"),
    BRIGHTNESS("brightness", "Adaptive brightness"),
    RECOVERY("recovery", "Service recovery"),
}

@Serializable
enum class VolumeAction { DEFAULT, HOLD, TAP, LOWER_VOLUME }

@Serializable
enum class PopupStyle { CARD, BAR, DOCK }

@Serializable
data class DictationSettings(
    val enabled: Boolean = true,
    val volumeEnabled: Boolean = false,
    val singleTap: Boolean = false,
    val foregroundMedia: Boolean = true,
    val selectedOnly: Boolean = false,
    val volumeRules: Map<String, VolumeAction> = emptyMap(),
    val autoSend: Boolean = true,
    val autoSendMinutes: Int = 5,
    val sendRules: Map<String, Boolean> = emptyMap(),
    val minimizeKeyboard: Boolean = true,
    val alwaysCopy: Boolean = false,
    val launchShortcut: Boolean = false,
    val imageLimit: Int = 5,
    val history: Boolean = true,
    val saveAudio: Boolean = true,
    val skipSilence: Boolean = true,
    val vocabulary: String = "",
    val language: String = "",
    val popupStyle: PopupStyle = PopupStyle.BAR,
    val dockSizePercent: Int = 125,
) {
    fun volumeAction(packageName: String?): VolumeAction {
        if (!enabled || !volumeEnabled) return VolumeAction.LOWER_VOLUME
        val configured = volumeRules[packageName]
        if (configured == null && selectedOnly) return VolumeAction.LOWER_VOLUME
        return when (configured) {
            VolumeAction.TAP, VolumeAction.HOLD, VolumeAction.LOWER_VOLUME -> configured
            else -> if (singleTap) VolumeAction.TAP else VolumeAction.HOLD
        }
    }

    fun sendInto(packageName: String, paused: Boolean) =
        !paused && (sendRules[packageName] ?: autoSend)

    companion object {
        val DOCK_SIZE_RANGE = 90..150
    }
}

@Serializable
data class ModsConfig(
    val format: String = "dovies-android-mods",
    val schemaVersion: Int = 1,
    val dictation: DictationSettings = DictationSettings(),
    val rotationEnabled: Boolean = false,
    val rotationApps: Set<String> = emptySet(),
    val brightnessEnabled: Boolean = true,
    val recoveryEnabled: Boolean = false,
) {
    fun enabled(mod: ModId) = when (mod) {
        ModId.DICTATION -> dictation.enabled
        ModId.ROTATION -> rotationEnabled
        ModId.BRIGHTNESS -> brightnessEnabled
        ModId.RECOVERY -> recoveryEnabled
    }

    fun setEnabled(mod: ModId, enabled: Boolean) = when (mod) {
        ModId.DICTATION -> copy(dictation = dictation.copy(enabled = enabled))
        ModId.ROTATION -> copy(rotationEnabled = enabled)
        ModId.BRIGHTNESS -> copy(brightnessEnabled = enabled)
        ModId.RECOVERY -> copy(recoveryEnabled = enabled)
    }

    fun checked(): ModsConfig {
        require(format == "dovies-android-mods" && schemaVersion == 1) { "Unsupported settings version" }
        require(dictation.imageLimit in 1..30 && dictation.autoSendMinutes in 1..1440)
        require(dictation.vocabulary.length <= 16_000)
        require(dictation.dockSizePercent in DictationSettings.DOCK_SIZE_RANGE)
        return this
    }

    companion object {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    }
}

/** Compile subscriptions when configuration changes. Dispatch consults only matching subscriptions. */
class EventIndex<T : Any, H>(subscriptions: Iterable<Pair<T, H>>) {
    private val byType = subscriptions.groupBy({ it.first }, { it.second })

    fun listeners(event: T): List<H> = byType[event].orEmpty()

    val eventTypes: Set<T> get() = byType.keys
}
