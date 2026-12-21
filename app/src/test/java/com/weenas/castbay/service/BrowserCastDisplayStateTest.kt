package com.weenas.castbay.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserCastDisplayStateTest {
    @Test
    fun firstVideoFrameClearsACompletedFileDisplayOnce() {
        val state = BrowserCastDisplayState()

        state.onFileDisplayCompleted()

        assertTrue(state.clearCompletedFileForVideo())
        assertFalse(state.clearCompletedFileForVideo())
    }

    @Test
    fun videoFrameDoesNotClearWhenNoCompletedFileIsVisible() {
        val state = BrowserCastDisplayState()

        assertFalse(state.clearCompletedFileForVideo())
    }

    @Test
    fun dismissingFileDisplayPreventsAStaleClear() {
        val state = BrowserCastDisplayState()
        state.onFileDisplayCompleted()

        state.clear()

        assertFalse(state.clearCompletedFileForVideo())
    }
}
