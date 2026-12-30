package com.thelightphone.audiodemo

import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SealedLightContext
import com.thelightphone.sdk.audio.DefaultLightAudio
import com.thelightphone.sdk.audio.LightAudioTrack
import com.thelightphone.sdk.audio.buildAudioTrack
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.lightClickable
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * A metronome rendered sample by sample into a [LightAudioTrack], the way a synthesizer or
 * sequencer would. The track is built on the first start and released when the screen closes,
 * so from then on its volume keys adjust media volume, even while stopped.
 */
class MetronomeViewModel(
    private val lightContext: SealedLightContext,
    private val sampleRate: Int,
) : LightViewModel<Unit>() {
    val running = MutableStateFlow(false)

    private var track: LightAudioTrack? = null
    private var writer: Thread? = null

    fun toggle() = if (running.value) stop() else start()

    private fun start() {
        val output = track ?: lightContext.buildAudioTrack {
            setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .build()
            )
            setTransferMode(AudioTrack.MODE_STREAM)
            setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }.also { track = it }
        if (!output.play()) return
        running.value = true
        writer = thread(name = "Metronome") { render(output) }
    }

    /** Runs until stopped here or by losing audio focus, which stops the track under it. */
    private fun render(output: LightAudioTrack) {
        val block = FloatArray(BLOCK_FRAMES)
        val beatFrames = sampleRate * 60 / BPM
        val clickFrames = sampleRate * CLICK_MS / 1000
        var frame = 0L
        while (running.value && output.playing.value) {
            for (i in block.indices) {
                val inBeat = ((frame + i) % beatFrames).toInt()
                block[i] = if (inBeat < clickFrames) {
                    val fade = 1f - inBeat.toFloat() / clickFrames
                    (sin(2 * PI * CLICK_HZ * inBeat / sampleRate).toFloat()) * fade * GAIN
                } else {
                    0f
                }
            }
            frame += BLOCK_FRAMES
            if (output.write(block, 0, BLOCK_FRAMES, AudioTrack.WRITE_BLOCKING) < 0) break
        }
        running.value = false
    }

    private fun stop() {
        running.value = false
        track?.stop()
        writer?.join()
        writer = null
    }

    override fun onAppPause() = stop()

    override fun onCleared() {
        stop()
        track?.release()
        super.onCleared()
    }

    private companion object {
        const val BPM = 100
        const val CLICK_MS = 30
        const val CLICK_HZ = 1_000.0
        const val GAIN = 0.5f
        const val BLOCK_FRAMES = 192
    }
}

class MetronomeScreen(private val sealedActivity: SealedLightActivity) :
    LightScreen<Unit, MetronomeViewModel>(sealedActivity) {
    override val viewModelClass = MetronomeViewModel::class.java
    override fun createViewModel() = MetronomeViewModel(
        lightContext,
        DefaultLightAudio(sealedActivity).capabilities.sampleRate,
    )

    @Composable
    override fun Content() {
        val colors by LightThemeController.colors.collectAsState()
        val running by viewModel.running.collectAsState()

        LightTheme(colors = colors) {
            Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text("Metronome"),
                )
                Column(
                    Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LightText(
                        text = if (running) "STOP" else "START",
                        variant = LightTextVariant.Title,
                        modifier = Modifier.lightClickable { viewModel.toggle() },
                    )
                    LightText(
                        text = "100 BPM",
                        variant = LightTextVariant.Fine,
                        align = TextAlign.Center,
                        monospace = true,
                    )
                }
            }
        }
    }
}
