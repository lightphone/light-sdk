package com.thelightphone.sdk.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class OffloadStartSinkTest {
    private var hasOutput = true
    private var accepts = true
    private var swapsOutput = false
    private var consumes = 0
    private var offeredAt = -1
    private var listener: AudioSink.Listener? = null
    private val heard = mutableSetOf<String>()

    private val sink = OffloadStartSink(
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            when (method.name) {
                "setListener" -> {
                    listener = args[0] as AudioSink.Listener
                    null
                }
                "handleBuffer" -> {
                    // Like DefaultAudioSink, a missing or replaced output is created before the write.
                    if (!hasOutput || swapsOutput) {
                        hasOutput = true
                        swapsOutput = false
                        listener?.onAudioTrackInitialized(config)
                    }
                    val buffer = args[0] as ByteBuffer
                    offeredAt = buffer.position()
                    buffer.position(if (accepts) buffer.limit() else offeredAt + consumes)
                    accepts
                }
                "hasPendingData" -> false
                "getAudioTrackBufferSizeUs" -> if (hasOutput) 1_000_000L else C.TIME_UNSET
                else -> null
            }
        } as AudioSink,
    )

    private val config = AudioSink.AudioTrackConfig(C.ENCODING_MP3, 44_100, 12, false, true, 65_536)

    private val renderer = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink.Listener::class.java)) { _, method, _ ->
        heard += method.name
        null
    } as AudioSink.Listener

    init {
        sink.setListener(renderer)
    }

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
        assertFalse(sink.hasPendingData())
    }

    @Test
    fun `an output swapped during a write has accepted nothing yet`() {
        write()
        swapsOutput = true
        accepts = false
        write()
        assertFalse(sink.hasPendingData())
    }

    @Test
    fun `a partly written buffer is offered whole again once the sink drops it`() {
        val buffer = ByteBuffer.allocate(4_000)
        accepts = false
        consumes = 1_500
        sink.handleBuffer(buffer, 0, 4)
        hasOutput = false
        sink.handleBuffer(buffer, 0, 4)
        assertEquals(0, offeredAt)
    }

    @Test
    fun `a partly written buffer carries on where it was while the output is there`() {
        val buffer = ByteBuffer.allocate(4_000)
        accepts = false
        consumes = 1_500
        sink.handleBuffer(buffer, 0, 4)
        sink.handleBuffer(buffer, 0, 4)
        assertEquals(1_500, offeredAt)
    }

    @Test
    fun `the renderer still hears every callback`() {
        val callbacks = AudioSink.Listener::class.java.declaredMethods.filterNot { it.isSynthetic }
        callbacks.forEach { callback ->
            val args = callback.parameterTypes.map { type ->
                when (type) {
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Boolean::class.javaPrimitiveType -> false
                    AudioSink.AudioTrackConfig::class.java -> config
                    else -> Exception()
                }
            }
            callback.invoke(listener, *args.toTypedArray())
        }
        assertEquals(callbacks.map { it.name }.toSet(), heard)
    }
}
