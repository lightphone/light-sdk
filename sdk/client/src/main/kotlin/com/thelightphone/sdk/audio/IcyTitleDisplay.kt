package com.thelightphone.sdk.audio

private const val UPDATE_INTERVAL_MS = 500L
private const val MAX_INPUT_LENGTH = 1_024
private const val MAX_TITLE_LENGTH = 256

/**
 * Limits lock-screen refreshes when the stream sends titles in bursts. On the
 * player looper, the first new title schedules a refresh in 500 ms; later titles
 * replace that pending value. Clearing the title cancels the refresh and restores
 * the item's fallback immediately. This does not delay the raw metadata flow.
 */
internal class IcyTitleDisplay(
    private val postDelayed: (Runnable, Long) -> Unit,
    private val removeCallbacks: (Runnable) -> Unit,
    private val onChanged: () -> Unit,
) {
    var title: String? = null
        private set

    private var pending: String? = null
    private val publish = Runnable {
        val next = pending
        pending = null
        update(next)
    }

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
        if (pending == null) postDelayed(publish, UPDATE_INTERVAL_MS)
        pending = next
    }

    fun clear() {
        cancelPending()
        update(null)
    }

    private fun cancelPending() {
        if (pending == null) return
        pending = null
        removeCallbacks(publish)
    }

    private fun update(next: String?) {
        if (title == next) return
        title = next
        onChanged()
    }
}
