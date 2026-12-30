package com.thelightphone.sdk.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class OffloadStartSinkTest {
    private var hasOutput = true
    private var accepts = true

    private val sink = OffloadStartSink(
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, method, _ ->
            when (method.name) {
                "handleBuffer" -> accepts
                "hasPendingData" -> false
                "getAudioTrackBufferSizeUs" -> if (hasOutput) 1_000_000L else C.TIME_UNSET
                else -> null
            }
        } as AudioSink,
    )

    private fun write() = sink.handleBuffer(ByteBuffer.allocate(1_044), 0, 1)

    @Test
    fun `an output the sink released by itself has nothing pending`() {
        write()
        accepts = false
        write()
        assertTrue(sink.hasPendingData())
        hasOutput = false
        assertFalse(sink.hasPendingData())
    }

    @Test
    fun `what the old output accepted does not carry over to a new one`() {
        write()
        hasOutput = false
        accepts = false
        write()
        hasOutput = true
        write()
        assertFalse(sink.hasPendingData())
    }
}
