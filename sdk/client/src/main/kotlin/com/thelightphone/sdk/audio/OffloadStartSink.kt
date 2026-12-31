package com.thelightphone.sdk.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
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
 * A gapless track change can hit the same thing: the next track is refused while the sink already looks empty.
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
            // A refusal before anything is accepted can just mean there is no output yet.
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

    private var unfinished: ByteBuffer? = null
    private var unfinishedStart = 0

    // DefaultAudioSink also flushes itself, for example when the audio attributes change, without calling flush() here.
    private val hasOutput get() = getAudioTrackBufferSizeUs() != C.TIME_UNSET

    // A new output, which handleBuffer can swap in by itself, has accepted nothing yet.
    override fun setListener(listener: AudioSink.Listener) = super.setListener(NewOutputListener(listener, partialWrite::clear))

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        // When the sink flushes itself it also forgets a buffer it had partly written, then reads the rest as a new
        // one and expects a frame to start there. Offer the whole buffer again.
        if (buffer !== unfinished) {
            unfinished = buffer
            unfinishedStart = buffer.position()
        } else if (!hasOutput) {
            buffer.position(unfinishedStart)
        }
        val remainingBefore = buffer.remaining()
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        partialWrite.onHandleBuffer(handled, remainingBefore, buffer.remaining())
        if (handled) unfinished = null
        return handled
    }

    override fun hasPendingData(): Boolean = (partialWrite.pending && hasOutput) || super.hasPendingData()

    override fun flush() {
        unfinished = null
        partialWrite.clear()
        super.flush()
    }

    override fun reset() {
        unfinished = null
        partialWrite.clear()
        super.reset()
    }
}

// Every method is forwarded by hand: Kotlin's `by` delegation skips Java default methods.
@OptIn(UnstableApi::class)
private class NewOutputListener(private val next: AudioSink.Listener, private val onNewOutput: () -> Unit) : AudioSink.Listener {
    override fun onAudioTrackInitialized(audioTrackConfig: AudioSink.AudioTrackConfig) {
        onNewOutput()
        next.onAudioTrackInitialized(audioTrackConfig)
    }

    override fun onPositionDiscontinuity() = next.onPositionDiscontinuity()
    override fun onPositionAdvancing(playoutStartSystemTimeMs: Long) = next.onPositionAdvancing(playoutStartSystemTimeMs)
    override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
        next.onUnderrun(bufferSize, bufferSizeMs, elapsedSinceLastFeedMs)
    override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = next.onSkipSilenceEnabledChanged(skipSilenceEnabled)
    override fun onOffloadBufferEmptying() = next.onOffloadBufferEmptying()
    override fun onOffloadBufferFull() = next.onOffloadBufferFull()
    override fun onAudioSinkError(audioSinkError: Exception) = next.onAudioSinkError(audioSinkError)
    override fun onAudioCapabilitiesChanged() = next.onAudioCapabilitiesChanged()
    override fun onAudioTrackReleased(audioTrackConfig: AudioSink.AudioTrackConfig) = next.onAudioTrackReleased(audioTrackConfig)
    override fun onSilenceSkipped() = next.onSilenceSkipped()
    override fun onAudioSessionIdChanged(audioSessionId: Int) = next.onAudioSessionIdChanged(audioSessionId)
}
