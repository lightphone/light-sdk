@file:OptIn(UnstableApi::class)

package com.thelightphone.sdk.audio

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.ListenableFuture

internal const val ITEM_ICY_TITLE_EXTRA = "com.thelightphone.sdk.audio.ITEM_ICY_TITLE"

/**
 * Changes the metadata MediaSession exposes to the lock screen without mutating
 * the underlying MediaItem or its place in the queue.
 */
internal class SessionMetadataOverlayPlayer(player: Player) : ForwardingSimpleBasePlayer(player) {
    private val handler = Handler(player.applicationLooper)
    private var trackedItem: MediaItem? = null
    private val icyTitle = IcyTitleDisplay(
        postDelayed = { action, delay -> handler.postDelayed(action, delay) },
        removeCallbacks = handler::removeCallbacks,
        onChanged = ::invalidateState,
    )

    fun onStreamMetadata(metadata: LightStreamMetadata?) {
        val current = player.currentMediaItem
        // null snapshot means the listener reset for an item change.
        if (current !== trackedItem || metadata == null) {
            trackedItem = current
            icyTitle.clear()
        }
        if (current?.showsIcyTitle() == true) icyTitle.onTitle(metadata?.title)
    }

    override fun getState(): State {
        val state = super.getState()
        val item = player.currentMediaItem ?: return state
        if (!item.showsIcyTitle()) return state

        val liveTitle = icyTitle.title.takeIf { trackedItem === item }
        val title = liveTitle ?: item.mediaMetadata.title
        val artist = item.mediaMetadata.artist
        val base = state.currentMetadata
        if (base.title == title && base.artist == artist) return state

        val projected = base.buildUpon().setTitle(title).setArtist(artist).build()
        return state.buildUpon().setPlaylist(state.timeline, state.currentTracks, projected).build()
    }

    override fun handleRelease(): ListenableFuture<*> {
        handler.removeCallbacksAndMessages(null)
        return super.handleRelease()
    }

    private fun MediaItem.showsIcyTitle(): Boolean =
        mediaMetadata.extras?.getBoolean(ITEM_ICY_TITLE_EXTRA) == true
}
