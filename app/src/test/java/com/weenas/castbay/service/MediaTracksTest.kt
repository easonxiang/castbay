package com.weenas.castbay.service

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class MediaTracksTest {
    private fun label(language: String?, name: String?, position: Int = 0) =
        MediaTracks.label(language, name, position, Locale.ENGLISH) { "Track $it" }

    @Test
    fun namesTracksByLanguageAndLabel() {
        assertEquals("English", label("en", null))
        assertEquals("Chinese", label("zh", "Chinese"))
        assertEquals("Chinese · Commentary", label("zh", "Commentary"))
        assertEquals("Director's cut", label(null, "Director's cut"))
        assertEquals("Track 3", label("und", null, position = 2))
        assertEquals("音轨 3", MediaTracks.label("und", null, 2, Locale.ENGLISH) { "音轨 $it" })
    }

    @Test
    fun hidesUndeclaredClosedCaptions() {
        assertEquals(true, MediaTracks.isPlaceholderCaption("application/cea-608", null))
        assertEquals(true, MediaTracks.isPlaceholderCaption("application/cea-708", "und"))
        assertEquals(false, MediaTracks.isPlaceholderCaption("application/cea-608", "en"))
        assertEquals(false, MediaTracks.isPlaceholderCaption("text/vtt", null))
    }

    @Test
    fun nextWrapsAround() {
        val off = TrackChoice("Off", null, 0, selected = false)
        val first = TrackChoice("English", null, 0, selected = false)
        val second = TrackChoice("Chinese", null, 1, selected = true)
        assertEquals(off, MediaTracks.next(listOf(off, first, second)))
        assertEquals(first, MediaTracks.next(listOf(off.copy(selected = true), first, second.copy(selected = false))))
        assertEquals(null, MediaTracks.next(emptyList()))
    }

    private data class Track(val group: String, val language: String?, val name: String?, val selected: Boolean = false, val role: Int = 0)

    private fun withoutTwins(vararg tracks: Track) =
        MediaTracks.withoutTwins(tracks.toList(), { it.group }, { it.language }, { it.name }, { it.selected }, { it.role })

    @Test
    fun listsEachLanguageOnce() {
        // Media3 puts the "English" renditions of two HLS GROUP-IDs (AAC and AC-3) in one group.
        val enAac = Track("A", "en", "English")
        val enAc3 = Track("A", "en", "English", selected = true)
        val fr = Track("B", "fr", "Français")
        val frAc3 = Track("B", "FR", "Français")
        assertEquals(listOf(enAc3, fr), withoutTwins(enAac, enAc3, fr, frAc3))
        // The first twin stays when none is selected.
        assertEquals(listOf(enAac, fr), withoutTwins(enAac, enAac.copy(), fr))
        // Same language, other name, or another group: different tracks.
        val commentary = Track("A", "en", "Commentary")
        assertEquals(listOf(enAac, commentary), withoutTwins(enAac, commentary))
        assertEquals(listOf(enAac, Track("C", "en", "English")), withoutTwins(enAac, Track("C", "en", "English")))
        // Tracks with neither language nor name stay apart.
        val untitled = Track("A", null, null)
        val undetermined = Track("A", "und", "")
        assertEquals(listOf(untitled, untitled.copy(), undetermined), withoutTwins(untitled, untitled.copy(), undetermined))
        // Same language and name but another role (e.g. an audio description): different tracks.
        val described = Track("A", "en", "English", role = androidx.media3.common.C.ROLE_FLAG_DESCRIBES_VIDEO)
        assertEquals(listOf(enAac, described), withoutTwins(enAac, described))
    }
}
