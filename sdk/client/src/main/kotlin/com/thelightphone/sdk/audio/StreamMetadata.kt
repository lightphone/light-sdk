@file:OptIn(UnstableApi::class)

package com.thelightphone.sdk.audio

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.icy.IcyInfo

/** Latest ICY entry in [this], or `null` when it carries no title or URL. */
internal fun Metadata.toLightStreamMetadata(): LightStreamMetadata? {
    for (i in length() - 1 downTo 0) {
        val icy = get(i) as? IcyInfo ?: continue
        if (icy.title != null || icy.url != null) {
            return LightStreamMetadata(title = icy.title, url = icy.url)
        }
    }
    return null
}

/** Tracks the current ExoPlayer item, not a controller's view of its queue. */
internal class StreamMetadataListener(
    private val currentMediaItem: () -> MediaItem?,
    private val onChanged: (LightStreamMetadata?) -> Unit,
) : Player.Listener {
    private var item: MediaItem? = null
    var value: LightStreamMetadata? = null
        private set

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        item = mediaItem
        update(null)
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        // Media3 can replace the current item in place without a transition.
        // ExoPlayer retains the MediaItem instance when it only moves the item.
        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) syncCurrentItem()
    }

    override fun onMetadata(metadata: Metadata) {
        syncCurrentItem()
        if (item != null) metadata.toLightStreamMetadata()?.let(::update)
    }

    private fun syncCurrentItem() {
        val current = currentMediaItem()
        if (item === current) return
        item = current
        update(null)
    }

    private fun update(next: LightStreamMetadata?) {
        if (value == next) return
        value = next
        onChanged(next)
    }
}

// MediaController doesn't relay onMetadata. Use the same snapshot for initial
// detached connection and later updates, alongside the platform usage key.
internal fun audioSessionExtras(
    usage: LightAudioUsage,
    metadata: LightStreamMetadata?,
): Bundle = Bundle().apply {
    writeAudioSessionExtras(usage, metadata, ::putString)
}

internal fun writeAudioSessionExtras(
    usage: LightAudioUsage,
    metadata: LightStreamMetadata?,
    put: (String, String) -> Unit,
) {
    usage.sessionUsageValue()?.let { put(SESSION_USAGE_EXTRA, it) }
    metadata?.title?.let { put(EXTRA_STREAM_TITLE, it) }
    metadata?.url?.let { put(EXTRA_STREAM_URL, it) }
}

internal fun Bundle.toLightStreamMetadata(): LightStreamMetadata? {
    val title = getString(EXTRA_STREAM_TITLE)
    val url = getString(EXTRA_STREAM_URL)
    return if (title == null && url == null) null else LightStreamMetadata(title, url)
}

private const val EXTRA_STREAM_TITLE = "com.thelightphone.sdk.audio.STREAM_TITLE"
private const val EXTRA_STREAM_URL = "com.thelightphone.sdk.audio.STREAM_URL"
