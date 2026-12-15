package com.thelightphone.sdk.server

import java.util.concurrent.ConcurrentHashMap

/** The stream a tool's forwarded volume keys should adjust. */
enum class LightVolumeTarget {
    Media,
    Alarm,

    /** The voice-call stream, which plays `VoiceCall` audio even outside a call. */
    Call,
}

/**
 * Remembers the audio usage each tool uid last reported. Entries outlive the audio that reported
 * them, so keys forwarded while the tool is idle stay on the same stream. A uid that declares
 * low-level audio but hasn't reported yet gets media.
 */
internal class AudioVolumeRouting {
    private val targets = ConcurrentHashMap<Int, LightVolumeTarget>()
    private val lowLevelAudio = ConcurrentHashMap.newKeySet<Int>()

    /** Records [usage] for [uid]; returns false, recording nothing, for a usage it doesn't know. */
    fun report(uid: Int, usage: String): Boolean {
        val target = volumeTargetForUsage(usage) ?: return false
        targets[uid] = target
        return true
    }

    /** Updated before each forwarded key, so an updated tool's capabilities apply at once. */
    fun setLowLevelAudio(uid: Int, declared: Boolean) {
        if (declared) lowLevelAudio += uid else lowLevelAudio -= uid
    }

    fun targetFor(uid: Int): LightVolumeTarget? =
        targets[uid] ?: LightVolumeTarget.Media.takeIf { uid in lowLevelAudio }
}

/** Maps a `LightAudioUsage` name to its volume target. */
internal fun volumeTargetForUsage(usage: String): LightVolumeTarget? =
    when (usage) {
        "Music",
        "Speech" -> LightVolumeTarget.Media
        "Alarm" -> LightVolumeTarget.Alarm
        "VoiceCall" -> LightVolumeTarget.Call
        else -> null
    }
