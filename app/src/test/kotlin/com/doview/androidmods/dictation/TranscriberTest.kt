package com.doview.androidmods.dictation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class TranscriberTest {
    @Test
    fun appendsTranscriptionPathOnceAndPreservesCompatiblePrefixes() {
        assertEquals("https://example.test/custom/v1/audio/transcriptions",
            Transcriber.endpoint("https://example.test/custom/v1/").toString())
        assertEquals("https://example.test/custom/v1/audio/transcriptions",
            Transcriber.endpoint("https://example.test/custom/v1/audio/transcriptions").toString())
    }

    @Test
    fun rejectsCleartextAndEmbeddedCredentials() {
        assertFails { Transcriber.endpoint("http://example.test/v1") }
        assertFails { Transcriber.endpoint("https://account:password@example.test/v1") }
    }
}
