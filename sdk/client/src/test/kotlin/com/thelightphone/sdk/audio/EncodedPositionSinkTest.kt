package com.thelightphone.sdk.audio

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.exoplayer.audio.AudioSink
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals

class EncodedPositionSinkTest {
    private val processors = FakeProcessors()
    private val sink = EncodedPositionSink(
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, _, _ -> null } as AudioSink,
        processors,
    )

    @Test
    fun `encoded audio resets the processor speed`() {
        sink.configure(format(MimeTypes.AUDIO_MPEG), 0, null)
        assertEquals(PlaybackParameters.DEFAULT, processors.applied)
    }

    @Test
    fun `decoded audio keeps the processor speed`() {
        sink.configure(format(MimeTypes.AUDIO_RAW), 0, null)
        assertEquals(PlaybackParameters(2f), processors.applied)
    }

    private fun format(mimeType: String) = Format.Builder().setSampleMimeType(mimeType).build()

    private class FakeProcessors : AudioProcessorChain {
        var applied = PlaybackParameters(2f)

        override fun getAudioProcessors(): Array<AudioProcessor> = emptyArray()
        override fun applyPlaybackParameters(playbackParameters: PlaybackParameters) =
            playbackParameters.also { applied = it }
        override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean) = skipSilenceEnabled
        override fun getMediaDuration(playoutDuration: Long) = playoutDuration
        override fun getSkippedOutputFrameCount() = 0L
    }
}
