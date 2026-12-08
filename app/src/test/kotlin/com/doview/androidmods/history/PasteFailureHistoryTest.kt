package com.doview.androidmods.history

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PasteFailureHistoryTest {
    @Test
    fun aFailedDockPasteIsStillSearchableAfterSuccessfulDictation() {
        val trace = DictationRunTrace("example.chat") { 0L }
        trace.step("Image paste requested", "Input connection paste; attachment unverified")
        trace.outcome = "Dictated"
        assertFalse(trace.snapshot().pasteFailed)
        trace.step(PASTE_FAILED, "Text history")
        assertTrue(trace.snapshot().pasteFailed)
    }
}
