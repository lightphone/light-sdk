package com.thelightphone.sdk.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val UPDATE_INTERVAL_MS = 500L
private const val MAX_INPUT_LENGTH = 1_024
private const val MAX_TITLE_LENGTH = 256

/**
 * Limits lock screen refreshes when the stream sends titles in bursts.
 * The first new title schedules a refresh in 500 ms, and later titles replace
 * that pending value. [scope] must run on the player looper, the thread that
 * calls this class, since nothing here is synchronized.
 */
internal class IcyTitleDisplay(
    private val scope: CoroutineScope,
    private val onChanged: () -> Unit,
) {
    var title: String? = null
        private set

    private var pending: String? = null
    private var publishJob: Job? = null

    fun onTitle(raw: String?) {
        if (raw == null) return // URL-only or no update.
        val prefix = raw.take(MAX_INPUT_LENGTH)
        val trimmed = prefix.trim()
        if (trimmed.isEmpty()) {
            // Don't treat an oversized, partially examined value as an explicit clear.
            if (raw.length <= MAX_INPUT_LENGTH) clear()
            return
        }

        val candidate = trimmed.take(MAX_TITLE_LENGTH)
        val next = if (candidate.last().isHighSurrogate()) candidate.dropLast(1) else candidate
        if (next.isEmpty()) return
        if (next == title) {
            cancelPending()
            return
        }
        pending = next
        if (publishJob == null) {
            publishJob = scope.launch {
                delay(UPDATE_INTERVAL_MS)
                publishJob = null
                update(pending.also { pending = null })
            }
        }
    }

    fun clear() {
        cancelPending()
        update(null)
    }

    private fun cancelPending() {
        publishJob?.cancel()
        publishJob = null
        pending = null
    }

    private fun update(next: String?) {
        if (title == next) return
        title = next
        onChanged()
    }
}
