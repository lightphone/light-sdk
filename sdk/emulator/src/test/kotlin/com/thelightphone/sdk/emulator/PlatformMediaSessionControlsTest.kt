package com.thelightphone.sdk.emulator

import android.media.session.PlaybackState
import kotlin.test.Test
import kotlin.test.assertEquals

class PlatformMediaSessionControlsTest {
    @Test
    fun showsPreviousAndNextForMusic() {
        assertEquals(
            listOf(MediaControl.Previous, MediaControl.Pause, MediaControl.Next),
            controlSlots(session(usage = "music")),
        )
    }

    @Test
    fun showsPreviousAndNextWithoutUsage() {
        assertEquals(
            listOf(MediaControl.Previous, MediaControl.Pause, MediaControl.Next),
            controlSlots(session(usage = null)),
        )
    }

    @Test
    fun showsFifteenSecondSkipsForSpeech() {
        assertEquals(
            listOf(MediaControl.Rewind, MediaControl.Pause, MediaControl.FastForward),
            controlSlots(session(usage = "speech")),
        )
    }

    @Test
    fun showsStopBeforePlayWhilePaused() {
        assertEquals(
            listOf(MediaControl.Previous, MediaControl.Stop, MediaControl.Play, MediaControl.Next),
            controlSlots(session(state = PlaybackState.STATE_PAUSED)),
        )
    }

    @Test
    fun showsStopWhilePausedEvenIfUnsupported() {
        assertEquals(
            listOf(null, MediaControl.Stop, MediaControl.Play, null),
            controlSlots(session(state = PlaybackState.STATE_PAUSED, actions = PlaybackState.ACTION_PLAY)),
        )
    }

    @Test
    fun hidesStopWhilePlayingEvenIfSupported() {
        assertEquals(
            listOf(null, MediaControl.Pause, null),
            controlSlots(session(actions = PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP)),
        )
    }

    @Test
    fun leavesUnsupportedSlotsBlank() {
        assertEquals(listOf(null, null, null), controlSlots(session(actions = 0L)))
    }

    @Test
    fun putsArtistOverTitle() {
        assertEquals("Artist" to "Title", metadataLines(session(artist = "Artist", title = "Title")))
    }

    @Test
    fun movesLoneTitleToFirstLine() {
        assertEquals("Title" to null, metadataLines(session(artist = " ", title = " Title ")))
    }

    @Test
    fun keepsLoneArtistOnFirstLine() {
        assertEquals("Artist" to null, metadataLines(session(artist = "Artist", title = null)))
    }

    @Test
    fun leavesBothLinesBlankWithoutMetadata() {
        assertEquals(null to null, metadataLines(session(artist = null, title = "")))
    }

    private fun session(
        usage: String? = "music",
        state: Int = PlaybackState.STATE_PLAYING,
        actions: Long = MediaControl.entries.fold(0L) { all, control -> all or control.action },
        artist: String? = "Artist",
        title: String? = "Title",
    ) = PlatformMediaSession(
        packageName = "com.example.tool",
        title = title,
        artist = artist,
        playbackState = state,
        actions = actions,
        usage = usage,
    )
}
