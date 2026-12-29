package com.thelightphone.sdk.audio

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/**
 * Resets [processors] to normal speed when [sink] starts taking encoded audio.
 *
 * The sink bypasses its processors for encoded audio but still scales the playback position by their last speed, so after
 * returning from 2x to an offloaded 1x the position would keep advancing at 2x.
 */
@OptIn(UnstableApi::class)
internal class EncodedPositionSink(
    sink: AudioSink,
    private val processors: AudioProcessorChain,
) : ForwardingAudioSink(sink) {
    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        if (inputFormat.sampleMimeType != MimeTypes.AUDIO_RAW) {
            processors.applyPlaybackParameters(PlaybackParameters.DEFAULT)
        }
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }
}
