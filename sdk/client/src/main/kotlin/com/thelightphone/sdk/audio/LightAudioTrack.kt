package com.thelightphone.sdk.audio

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import com.thelightphone.sdk.SealedLightContext
import com.thelightphone.sdk.shared.LightConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Builds an [AudioTrack] for audio the tool renders itself, such as a synthesizer or sequencer.
 *
 * [configure] sets the format, buffer, transfer and performance modes on the platform builder.
 * The SDK then sets the audio attributes from [usage], replacing any the lambda set, so the
 * track and the volume keys agree on its stream.
 *
 * Requires `capabilities = ["low-level-audio"]` in lighttool.toml. Call [LightAudioTrack.release]
 * when done; until then the volume keys the tool forwards adjust [usage]'s stream.
 *
 * @throws LightAudioTrackException when the capability is missing or the platform rejects the
 *   configuration
 */
fun SealedLightContext.buildAudioTrack(
    usage: LightAudioUsage = LightAudioUsage.Music,
    configure: AudioTrack.Builder.() -> Unit,
): LightAudioTrack {
    val context = androidContext.applicationContext
    context.requireLowLevelAudioCapability()
    val builder = AudioTrack.Builder()
    builder.configure()
    val attributes = usage.toAudioAttributes()
    val track = try {
        builder.setAudioAttributes(attributes).setContext(context).build()
    } catch (error: Exception) {
        throw LightAudioTrackException("The platform rejected this AudioTrack configuration", error)
    }
    builtTrackProblem(track.state, track.audioAttributes.usage, attributes.usage)?.let { problem ->
        track.release()
        throw LightAudioTrackException(problem)
    }
    return LightAudioTrack(track, context, usage)
}

/**
 * An [AudioTrack] the SDK built for [buildAudioTrack]. [play] holds audio focus while playing;
 * losing focus to a call, alarm or other app stops the track and turns [playing] false.
 *
 * Lifecycle calls are safe from any thread. Call [write] from one writer thread; [stop] and
 * [release] return a blocked [write].
 */
class LightAudioTrack internal constructor(
    private val track: AudioTrack,
    context: Context,
    private val usage: LightAudioUsage,
) {
    private val _playing = MutableStateFlow(false)
    private var released = false
    private val usageLifetime = audioUsageReporter.open().apply { activate(usage) }
    private val focus = AudioFocusHelper(
        context = context,
        usage = usage,
        gainType = AudioManager.AUDIOFOCUS_GAIN,
        onFocusChange = { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
            ) {
                stop()
            }
        },
    )

    /** Whether the track is playing; false after [pause], [stop], [release] or losing focus. */
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    val sampleRate: Int get() = track.sampleRate
    val state: Int get() = track.state
    val playState: Int get() = track.playState
    val playbackHeadPosition: Int get() = track.playbackHeadPosition
    val underrunCount: Int get() = track.underrunCount
    val bufferCapacityInFrames: Int get() = track.bufferCapacityInFrames
    val bufferSizeInFrames: Int get() = track.bufferSizeInFrames

    /** See [AudioTrack.setBufferSizeInFrames]. */
    fun setBufferSizeInFrames(frames: Int): Int = track.setBufferSizeInFrames(frames)

    /** See [AudioTrack.getTimestamp]. */
    fun getTimestamp(timestamp: AudioTimestamp): Boolean = track.getTimestamp(timestamp)

    /** See [AudioTrack.write]. */
    fun write(data: FloatArray, offset: Int, size: Int, mode: Int): Int =
        track.write(data, offset, size, mode)

    /** See [AudioTrack.write]. */
    fun write(data: ShortArray, offset: Int, size: Int): Int =
        track.write(data, offset, size)

    /** See [AudioTrack.write]. */
    fun write(data: ShortArray, offset: Int, size: Int, mode: Int): Int =
        track.write(data, offset, size, mode)

    /** Starts or resumes playback; false, leaving the track as it was, if focus is denied. */
    @Synchronized
    fun play(): Boolean {
        check(!released) { "LightAudioTrack was released" }
        if (!focus.request()) return false
        usageLifetime.activate(usage)
        track.play()
        _playing.value = true
        return true
    }

    @Synchronized
    fun pause() {
        if (released) return
        track.pause()
        settle()
    }

    @Synchronized
    fun stop() {
        if (released) return
        track.stop()
        settle()
    }

    /** See [AudioTrack.flush]. */
    @Synchronized
    fun flush() {
        if (!released) track.flush()
    }

    /** Stops and frees the track. Idempotent. */
    @Synchronized
    fun release() {
        if (released) return
        track.stop()
        settle()
        released = true
        usageLifetime.close()
        track.release()
    }

    private fun settle() {
        focus.abandon()
        _playing.value = false
    }
}

/** What is wrong with a freshly built track, or null when it can be used. */
internal fun builtTrackProblem(state: Int, usage: Int, expectedUsage: Int): String? = when {
    state != AudioTrack.STATE_INITIALIZED && state != AudioTrack.STATE_NO_STATIC_DATA ->
        "The platform could not initialize this AudioTrack (state $state)"
    usage != expectedUsage ->
        "AudioTrack usage $usage does not match the requested usage $expectedUsage"
    else -> null
}

@Suppress("DEPRECATION")
private fun Context.requireLowLevelAudioCapability() {
    val appInfo = packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
    if (appInfo.metaData?.getBoolean(LightConstants.CAPABILITY_LOW_LEVEL_AUDIO_MARKER) != true) {
        throw LightAudioTrackException(
            """
            buildAudioTrack requires this lighttool.toml capability:
            capabilities = ["low-level-audio"]
            """.trimIndent()
        )
    }
}
