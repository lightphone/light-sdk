package com.thelightphone.sdk.audio

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * Lets the audio DSP decode when it supports the format and the requested speed.
 * Media3 falls back to software decoding otherwise.
 *
 * An offloaded sink that can't change speed resets the player to normal speed, so this follows the requested parameters:
 * a listener would only see the reset. Speed support is not always required because that would disable offload entirely
 * on devices without it.
 */
@OptIn(UnstableApi::class)
internal class SpeedAwareOffloadPlayer(private val player: ExoPlayer) : ForwardingPlayer(player) {
    init {
        updateOffload(player.playbackParameters)
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        // Must come first, so the sink is no longer offloaded when the new speed reaches it.
        updateOffload(playbackParameters)
        super.setPlaybackParameters(playbackParameters)
    }

    override fun setPlaybackSpeed(speed: Float) {
        setPlaybackParameters(playbackParameters.withSpeed(speed))
    }

    private fun updateOffload(requested: PlaybackParameters) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(offloadPreferencesFor(requested))
            .build()
    }
}

@OptIn(UnstableApi::class)
internal fun offloadPreferencesFor(requested: PlaybackParameters): AudioOffloadPreferences =
    AudioOffloadPreferences.Builder()
        .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
        .setIsGaplessSupportRequired(true)
        .setIsSpeedChangeSupportRequired(requested != PlaybackParameters.DEFAULT)
        .build()
