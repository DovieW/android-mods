package com.doview.androidmods.dictation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ImageCyclesTest {
    @Test fun switchingSourcesAndCollapsingPreservesBothCursors() {
        val state = ImageCycles<String>()
        val sources = DockImageSource.builtIns
        assertEquals(DockImageSource.RECENT, state.mainSource("continue", sources))
        state.remember("camera", listOf("a", "b", "c"))
        state.remember("clipboard", listOf("x", "y"))
        state.pasted("camera")
        state.pasted("clipboard")
        state.remember("camera", listOf("changed"))
        assertEquals("b", state.items("camera")!![state.position("camera")!!])
        assertEquals(DockImageSource.CLIPBOARD, state.mainSource("continue", sources))
        assertEquals(DockImageSource.CAMERA, state.mainSource("camera", sources))
        state.pasted("clipboard")
        assertEquals(0, state.position("clipboard"))
        assertEquals(1, state.position("camera"))
        assertNull(state.position("recent"))
        assertEquals(DockImageSource.RECENT, state.mainSource("missing-folder", sources))
    }
}
