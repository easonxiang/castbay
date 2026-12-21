package com.weenas.castbay.service

/** Tracks whether a completed browser file is currently covering the video receiver UI. */
internal class BrowserCastDisplayState {
    private var completedFileVisible = false

    @Synchronized
    fun onFileDisplayCompleted() {
        completedFileVisible = true
    }

    @Synchronized
    fun clearCompletedFileForVideo(): Boolean {
        val wasVisible = completedFileVisible
        completedFileVisible = false
        return wasVisible
    }

    @Synchronized
    fun clear() {
        completedFileVisible = false
    }
}
