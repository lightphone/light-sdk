package com.thelightphone.sdk.audio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * Tracks whether the audio sink has accepted part of a buffer without finishing it.
 *
 * With audio offload, the first buffer of a high bitrate track can be larger than the audio DSP's offload buffer. The sink
 * accepts part of it, but only counts a buffer once it is fully written, so [AudioSink.hasPendingData] stays false. The
 * renderer then never reports ready, playback is never started, and the offload buffer is never drained.
 */
internal class PartialWriteTracker {
    var partiallyWritten = false
        private set

    fun onHandleBuffer(handled: Boolean, remainingBefore: Int, remainingAfter: Int) {
        if (handled) {
            partiallyWritten = false
        } else if (remainingAfter < remainingBefore) {
            partiallyWritten = true
        }
    }

    fun clear() {
        partiallyWritten = false
    }
}

/** Reports a partly written buffer as pending data, so playback starts and the offload buffer drains. */
@OptIn(UnstableApi::class)
internal class OffloadStartSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    private val partialWrite = PartialWriteTracker()

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val remainingBefore = buffer.remaining()
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        partialWrite.onHandleBuffer(handled, remainingBefore, buffer.remaining())
        return handled
    }

    override fun hasPendingData(): Boolean = partialWrite.partiallyWritten || super.hasPendingData()

    override fun flush() {
        partialWrite.clear()
        super.flush()
    }

    override fun reset() {
        partialWrite.clear()
        super.reset()
    }
}
