package com.thelightphone.sdk.audio

import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.extractor.metadata.icy.IcyHeaders
import androidx.media3.extractor.metadata.icy.IcyInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StreamMetadataTest {
    @Test
    fun icyInfoMapsToStreamMetadata() {
        val metadata = Metadata(icy(title = "Artist - Title", url = "https://example.com"))

        assertEquals(
            LightStreamMetadata(title = "Artist - Title", url = "https://example.com"),
            metadata.toLightStreamMetadata(),
        )
    }

    @Test
    fun latestIcyEntryWins() {
        val metadata = Metadata(icy(title = "First"), icy(title = "Second"))

        assertEquals("Second", metadata.toLightStreamMetadata()?.title)
    }

    @Test
    fun metadataWithoutIcyTitleOrUrlIsIgnored() {
        assertNull(Metadata(icy(title = null)).toLightStreamMetadata())
        assertNull(
            Metadata(IcyHeaders(128_000, "Genre", "Name", "https://example.com", true, 16_000))
                .toLightStreamMetadata(),
        )
    }

    @Test
    fun explicitEmptyTitleIsDistinctFromUrlOnlyUpdate() {
        assertEquals(LightStreamMetadata("", null), Metadata(icy("")).toLightStreamMetadata())
        assertEquals(
            LightStreamMetadata(null, "https://example.com"),
            Metadata(icy(null, "https://example.com")).toLightStreamMetadata(),
        )
    }

    @Test
    fun playlistEditKeepsMetadataUnlessCurrentItemWasReplaced() {
        var current = MediaItem.Builder().setMediaId("station").build()
        val changes = mutableListOf<LightStreamMetadata?>()
        val listener = StreamMetadataListener({ current }, { changes.add(it) })
        val playing = Metadata(icy("Now playing"))

        listener.onMetadata(playing)
        listener.onMetadata(playing)
        listener.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        assertEquals(listOf(LightStreamMetadata("Now playing", null)), changes.toList())

        current = current.buildUpon().build()
        listener.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        assertNull(listener.value)
        assertEquals(listOf(LightStreamMetadata("Now playing", null), null), changes.toList())
    }

    @Test
    fun mediaItemTransitionsClearMetadataEvenWhenTheSameItemRepeats() {
        var current: MediaItem? = MediaItem.Builder().setMediaId("station").build()
        val listener = StreamMetadataListener({ current }) {}
        val playing = Metadata(icy("Now playing"))

        listener.onMetadata(playing)
        listener.onMediaItemTransition(current, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
        assertNull(listener.value)

        listener.onMetadata(playing)
        current = null
        listener.onMediaItemTransition(current, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        listener.onMetadata(playing)
        assertNull(listener.value)
    }

    @Test
    fun sessionExtrasRetainUsageAcrossStreamUpdatesAndClears() {
        val stream = LightStreamMetadata("", "https://example.com")
        val initial = extras(LightAudioUsage.Speech, null)
        assertEquals(mapOf(SESSION_USAGE_EXTRA to "speech"), initial)

        val updated = extras(LightAudioUsage.Speech, stream)
        assertEquals(
            initial + mapOf(
                "com.thelightphone.sdk.audio.STREAM_TITLE" to "",
                "com.thelightphone.sdk.audio.STREAM_URL" to "https://example.com",
            ),
            updated,
        )
        assertEquals(updated + (SESSION_USAGE_EXTRA to "music"), extras(LightAudioUsage.Music, stream))
        assertEquals(mapOf(SESSION_USAGE_EXTRA to "music"), extras(LightAudioUsage.Music, null))
    }

    private fun extras(usage: LightAudioUsage, metadata: LightStreamMetadata?) =
        buildMap<String, String> { writeAudioSessionExtras(usage, metadata) { key, value -> put(key, value) } }

    private fun icy(title: String?, url: String? = null) = IcyInfo(ByteArray(0), title, url)
}
