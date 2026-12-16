package com.thelightphone.sdk.server

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/** The stream a tool's forwarded volume keys should adjust. */
enum class LightVolumeTarget {
    Media,
    Alarm,

    /** The voice-call stream, which plays `VoiceCall` audio even outside a call. */
    Call,
}

/**
 * Tracks the audio each tool uid has open. A uid's target holds while its process reports audio
 * playing and for [IDLE_GRACE_MS] after it reports idle. Otherwise a uid that declares low-level
 * audio gets media.
 */
internal class AudioVolumeRouting(
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private class Entry(val pid: Int, val target: LightVolumeTarget, val idleSince: Long?)

    private val lowLevelAudio = ConcurrentHashMap.newKeySet<Int>()

    private val entries = ConcurrentHashMap<Int, Entry>()

    /**
     * Records that [pid] of [uid] plays [usage], or that nothing plays when [usage] is null.
     * Returns false, recording nothing, for a usage it doesn't know.
     */
    fun report(uid: Int, pid: Int, usage: String?): Boolean {
        if (usage == null) {
            entries.computeIfPresent(uid) { _, entry ->
                if (entry.pid == pid && entry.idleSince == null) {
                    Entry(entry.pid, entry.target, clock())
                } else {
                    entry
                }
            }
            return true
        }
        val target = volumeTargetForUsage(usage) ?: return false
        entries[uid] = Entry(pid, target, idleSince = null)
        return true
    }

    /** Updated before each forwarded key, so an updated tool's capabilities apply at once. */
    fun setLowLevelAudio(uid: Int, declared: Boolean) {
        if (declared) lowLevelAudio += uid else lowLevelAudio -= uid
    }

    /**
     * Forgets [uid]'s entry unless [pid] reported it, so a restarted tool never inherits the state
     * of a process that died while playing.
     */
    fun keyFrom(uid: Int, pid: Int) {
        entries.computeIfPresent(uid) { _, entry -> entry.takeIf { it.pid == pid } }
    }

    fun targetFor(uid: Int): LightVolumeTarget? =
        reportedTarget(uid) ?: LightVolumeTarget.Media.takeIf { uid in lowLevelAudio }

    private fun reportedTarget(uid: Int): LightVolumeTarget? {
        val entry = entries[uid] ?: return null
        val idleSince = entry.idleSince ?: return entry.target
        return entry.target.takeIf { clock() - idleSince < IDLE_GRACE_MS }
    }

    companion object {
        /** Matches LightOS's grace for platform media sessions that stop playing. */
        const val IDLE_GRACE_MS = 5_000L
    }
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
