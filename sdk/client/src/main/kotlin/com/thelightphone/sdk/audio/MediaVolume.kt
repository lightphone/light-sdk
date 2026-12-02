package com.thelightphone.sdk.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The phone's media volume as a fraction of its range. */
internal class MediaVolume(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val min = audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC)
    private val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    private val _level = MutableStateFlow(read())
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            _level.value = read()
        }
    }

    val level: StateFlow<Float> = _level.asStateFlow()

    init {
        context.registerReceiver(
            receiver,
            IntentFilter(VOLUME_CHANGED_ACTION),
            Context.RECEIVER_NOT_EXPORTED,
        )
    }

    fun set(level: Float) {
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volumeStep(level, min, max), 0)
        _level.value = read()
    }

    fun release() {
        context.unregisterReceiver(receiver)
    }

    private fun read(): Float =
        volumeLevel(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC), min, max)
}

internal fun volumeLevel(step: Int, min: Int, max: Int): Float =
    if (max <= min) 0f else ((step - min).toFloat() / (max - min)).coerceIn(0f, 1f)

internal fun volumeStep(level: Float, min: Int, max: Int): Int =
    min + (level.coerceIn(0f, 1f) * (max - min)).roundToInt()

/** Hidden in [AudioManager]; media3 listens for it by name too. */
private const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
