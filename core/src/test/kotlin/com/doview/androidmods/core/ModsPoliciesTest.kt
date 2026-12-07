package com.doview.androidmods.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModsPoliciesTest {
    @Test
    fun existingDockSettingsGetLargerDefaultAndKeepExplicitSizes() {
        val existing = ModsConfig.json.decodeFromString<ModsConfig>("""{"dictation":{"popupStyle":"DOCK"}}""").checked()
        assertEquals(125, existing.dictation.dockSizePercent)
        val customized = existing.copy(dictation = existing.dictation.copy(dockSizePercent = 145))
        assertEquals(customized, ModsConfig.json.decodeFromString<ModsConfig>(ModsConfig.json.encodeToString(customized)).checked())
    }

    @Test
    fun onlySubscribedHandlersReceiveAnEventWithHundredsOfInstalledMods() {
        class Fixture(val id: Int, val active: Boolean)
        val installed = (0 until 500).map { Fixture(it, it < 5) }
        val published = installed.filter { it.active }.map { (it.id % 2) to it.id }
        val routing = EventIndex(published)
        assertEquals(listOf(0, 2, 4), routing.listeners(0))
        assertEquals(listOf(1, 3), routing.listeners(1))
        assertTrue(routing.listeners(2).isEmpty())
    }

    @Test
    fun legacyRulesMigrateAndAudioIsKeptByDefault() {
        val rules = """{"overrides":{"one":"TAP","two":"LOWER_VOLUME"}}"""
        val encoded = ModsConfig.json.encodeToString(rules)
        val config = LegacySettings.config(LegacySettings.read(sequenceOf(
            "b;dictate__volume_down_shortcut_enabled;true",
            "s;dictate__volume_down_shortcut_app_rules;$encoded",
        )))
        assertEquals(VolumeAction.TAP, config.dictation.volumeAction("one"))
        assertEquals(VolumeAction.LOWER_VOLUME, config.dictation.volumeAction("two"))
        assertTrue(config.dictation.saveAudio)
        assertFalse(LegacySettings.config(mapOf("dictate__history_audio_retention" to "false")).dictation.saveAudio)
    }

    @Test
    fun rejectsMigratingAnUnsupportedProviderToOpenAi() {
        assertNull(LegacySettings.provider(mapOf("dictate__transcription_provider_id" to "local")))
    }

    @Test
    fun keyReleaseDoesNotRepeatAnAlreadyHandledHold() {
        val gesture = VolumeDownGesture()
        val time = 45L
        assertEquals(VolumeDownGesture.Down.STARTED, gesture.keyDown(0, time, false,
            VolumeDownGesture.Target("com.example", VolumeAction.HOLD)))
        assertTrue(gesture.takeHold(0, time))
        assertFalse(gesture.takeHold(0, time))
        assertEquals(VolumeDownGesture.Up.CONSUMED, gesture.keyUp(0, time, false))
    }
}
