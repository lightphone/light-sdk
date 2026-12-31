package com.thelightphone.sdk.audio

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import java.nio.ByteBuffer
import kotlin.math.abs

private const val READ_INTERVAL_NANOS = 1_000_000_000L
private const val FIRST_READ_INTERVAL_NANOS = 100_000_000L

/**
 * Position of a gapless offload output, from a frame counter that is read rarely and the clock in between.
 *
 * The count starts again at every track. A track's length is known from what was written for it, so earlier tracks are
 * added back exactly and the difference between the clock and the audio clock never carries from one track to the next.
 */
internal class SparseCounterPosition(private val sampleRate: Int, private val counter: () -> Long) {
    /** A track whose audio has all been written: [length] frames, of which the output skips [delay] and [padding]. */
    private class Track(val length: Long, val delay: Long, val padding: Long)

    private val ended = ArrayDeque<Track>()
    private var earlierTracks = 0L
    private var lastCount = 0L
    private var anchor = 0L
    private var anchorNanos = 0L
    private var readNanos = 0L
    private var startNanos = 0L
    private var started = false
    private var hasRead = false
    private var moving = false
    private var position = 0L

    private var delay = 0L
    private var padding = 0L
    private var firstWriteUs = 0L
    private var lastWriteUs = 0L
    private var lastUnits = 0
    private var unitUs = 0L

    var speed = 1f

    /** The track written from now on starts with [delayFrames] and ends with [paddingFrames] of silence. */
    fun trim(delayFrames: Int, paddingFrames: Int) {
        delay = delayFrames.toLong()
        padding = paddingFrames.toLong()
    }

    /** [units] encoded access units, the first of them presented at [presentationTimeUs], were handed to the output. */
    fun wrote(presentationTimeUs: Long, units: Int) {
        if (lastUnits == 0) {
            firstWriteUs = presentationTimeUs
        } else if (presentationTimeUs > lastWriteUs) {
            unitUs = (presentationTimeUs - lastWriteUs) / lastUnits
        }
        lastWriteUs = presentationTimeUs
        lastUnits = units
    }

    /** Everything written so far belongs to a track that is now complete. */
    fun trackWritten() {
        if (unitUs > 0) {
            val micros = lastWriteUs - firstWriteUs + lastUnits * unitUs
            ended.addLast(Track((micros * sampleRate + 500_000) / 1_000_000, delay, padding))
        }
        lastUnits = 0
    }

    fun framesAt(nanos: Long, playing: Boolean): Long {
        if (!playing) {
            anchor = position
            anchorNanos = nanos
            // The counter has not moved while paused, so give it a full interval before reading it again.
            readNanos = nanos
            return withPadding(position)
        }
        if (!started) {
            started = true
            startNanos = nanos
        }
        val byClock = if (moving) anchor + framesIn((nanos - anchorNanos).coerceAtMost(2 * READ_INTERVAL_NANOS)) else anchor
        val interval = if (lastCount == 0L && earlierTracks == 0L) FIRST_READ_INTERVAL_NANOS else READ_INTERVAL_NANOS
        if (!hasRead || nanos - readNanos >= interval) {
            hasRead = true
            readNanos = nanos
            read(counter(), nanos, byClock)
        }
        val elapsed = (nanos - anchorNanos).coerceAtMost(2 * READ_INTERVAL_NANOS)
        position = maxOf(position, if (moving) anchor + framesIn(elapsed) else anchor)
        return withPadding(position)
    }

    /**
     * [frames] is where the chip is. The player also counts the padding the chip skips at the end of a track, so it is
     * added where the chip reaches it, which starts the next track just as the chip does.
     */
    private fun withPadding(frames: Long): Long {
        val track = ended.firstOrNull() ?: return frames
        val audioEnd = earlierTracks + track.length - track.padding
        return if (frames >= audioEnd) frames + track.padding else frames
    }

    private fun read(count: Long, nanos: Long, byClock: Long) {
        // A new output can still read the count of the one it replaces, which was flushed but not yet reset. It cannot
        // have played more than the time it has been running.
        if (lastCount == 0L && earlierTracks == 0L && count > framesIn(nanos - startNanos + END_NANOS)) return
        // Zero after a track has played is a new track that is not heard yet.
        if (count == 0L && lastCount != 0L) return
        if (count < lastCount) startTrack(byClock - count)
        val track = ended.firstOrNull()
        val nearEnd = track != null && count >= track.length - track.delay - track.padding - framesIn(END_NANOS)
        val byCount = earlierTracks + count + (track?.delay ?: delay)
        // The counter stops shortly before a track ends; the clock carries the position over that. It can also stay there:
        // Android reads it when pausing, and a pause right then spends the reset. The clock carries on until it returns.
        moving = count != lastCount || nearEnd
        anchor = if (count == 0L) 0L else if (nearEnd) maxOf(byClock, byCount) else byCount
        anchorNanos = nanos
        lastCount = count
    }

    /** The count started again, in a track that by the clock began at [byClock]. */
    private fun startTrack(byClock: Long) {
        val first = ended.removeFirstOrNull()
        if (first == null) {
            earlierTracks = byClock
            return
        }
        earlierTracks += first.length
        // More than one track may have gone by, if the count was stuck.
        while (ended.isNotEmpty() && abs(earlierTracks + ended.first().length - byClock) < abs(earlierTracks - byClock)) {
            earlierTracks += ended.removeFirst().length
        }
    }

    private fun framesIn(nanos: Long) = (nanos * speed.toDouble() * sampleRate / 1_000_000_000).toLong()

    private companion object {
        const val END_NANOS = 300_000_000L
    }
}

/**
 * Reads the frame counter at most once a second.
 *
 * Android 14 lets that counter go backwards once after a gapless handover, and spends the permission on any read that
 * finds it unchanged, including one made before it has restarted. The counter then stays at the old track's end: the
 * position freezes or jumps, so the next track is late, skipped to, or never reached. Reads a second apart always find
 * it moved. Timestamps have a clamp of their own, so they are not used either.
 */
@OptIn(UnstableApi::class)
internal class SparseCounterOutput(output: AudioTrackAudioOutput) : ForwardingAudioOutput(output) {
    private val sampleRateHz = output.sampleRate
    private val position = SparseCounterPosition(sampleRateHz) {
        0xFFFFFFFFL and output.audioTrack.playbackHeadPosition.toLong()
    }
    private var playing = false

    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) {
        super.setOffloadDelayPadding(delayInFrames, paddingInFrames)
        position.trim(delayInFrames, paddingInFrames)
    }

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        val handled = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        if (handled) position.wrote(presentationTimeUs, encodedAccessUnitCount)
        return handled
    }

    // Both are called before anything of a following track is set or written.
    override fun setOffloadEndOfStream() {
        position.trackWritten()
        super.setOffloadEndOfStream()
    }

    override fun stop() {
        position.trackWritten()
        super.stop()
    }

    override fun play() {
        // Nothing asks for the position while paused, so restart the clock here or the pause would count as playing.
        if (!playing) positionFrames()
        super.play()
        playing = true
    }

    override fun pause() {
        positionFrames()
        playing = false
        super.pause()
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        super.setPlaybackParameters(playbackParameters)
        position.speed = super.getPlaybackParameters().speed
    }

    override fun getPositionUs(): Long = positionFrames() * 1_000_000 / sampleRateHz

    private fun positionFrames() = position.framesAt(System.nanoTime(), playing)
}

/** Gives gapless offload outputs a position that does not disturb their frame counter. */
@OptIn(UnstableApi::class)
internal class SparseCounterProvider(provider: AudioOutputProvider) : ForwardingAudioOutputProvider(provider) {
    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val output = super.getAudioOutput(config)
        return if (config.isOffload && config.useOffloadGapless && output is AudioTrackAudioOutput) {
            SparseCounterOutput(output)
        } else {
            output
        }
    }
}
