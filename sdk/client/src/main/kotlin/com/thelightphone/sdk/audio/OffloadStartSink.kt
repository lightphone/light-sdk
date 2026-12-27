package com.thelightphone.sdk.audio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * Tracks whether the audio sink is still holding up a buffer it was given.
 *
 * With audio offload, the first buffer of a high bitrate track can be larger than the audio DSP's offload buffer. The sink
 * accepts part of it, but only counts a buffer once it is fully written, so [AudioSink.hasPendingData] stays false. The
 * renderer then never reports ready, playback is never started, and the offload buffer is never drained.
 *
 * A gapless track change can stall the same way: the DSP refuses the next track until the last one finishes, and if the sink
 * looks empty first, the player pauses the output and the last one never finishes.
 */
internal class PartialWriteTracker {
    var pending = false
        private set

    private var hasAccepted = false

    fun onHandleBuffer(handled: Boolean, remainingBefore: Int, remainingAfter: Int) {
        if (handled) {
            hasAccepted = true
            pending = false
        } else if (hasAccepted || remainingAfter < remainingBefore) {
            // Before anything is accepted, a refusal can mean the output does not exist yet.
            pending = true
        }
    }

    fun clear() {
        pending = false
        hasAccepted = false
    }
}

/** Reports a held up buffer as pending data, so the output keeps playing and the offload buffer drains. */
@OptIn(UnstableApi::class)
internal class OffloadStartSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    private val partialWrite = PartialWriteTracker()

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val remainingBefore = buffer.remaining()
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        partialWrite.onHandleBuffer(handled, remainingBefore, buffer.remaining())
        return handled
    }

    override fun hasPendingData(): Boolean = partialWrite.pending || super.hasPendingData()

    override fun flush() {
        partialWrite.clear()
        super.flush()
    }

    override fun reset() {
        partialWrite.clear()
        super.reset()
    }
}
