package com.thelightphone.sdk.audio

import android.util.Log
import com.thelightphone.sdk.callRemoteServiceMethod
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.error
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Tells the server the audio usage for this process, so that the volume keys can adjust the
 * correct stream (media/ringer/alarm/call).
 * Also allows reporting when no audio is used, so the server can fallback to the host rules.
 *
 * Each SDK audio object holds an [AudioUsageLifetime]. The process reports the usage of the
 * lifetime activated most recently that is still active, or null when none is. Sends only when
 * that changes, latest first; failures, including hosts too old to know the method, are logged
 * and dropped.
 */
internal class AudioUsageReporter private constructor(
    private val send: suspend (LightAudioUsage?) -> Unit,
    private val logFailure: (String, Throwable) -> Unit,
) {
    data class Running(val reporter: AudioUsageReporter, val job: Job)

    companion object {
        /** Creates a reporter and starts its collector in [scope]. */
        fun launch(
            scope: CoroutineScope,
            send: suspend (LightAudioUsage?) -> Unit,
            logFailure: (String, Throwable) -> Unit = { message, error -> Log.d(TAG, message, error) },
        ): Running {
            val reporter = AudioUsageReporter(send, logFailure)
            return Running(reporter, reporter.start(scope))
        }
    }

    private data class Report(val usage: LightAudioUsage?)

    /** Active lifetimes in activation order, oldest first. */
    private val active = LinkedHashMap<Lifetime, LightAudioUsage>()
    private val report = MutableStateFlow<Report?>(null)

    private fun start(scope: CoroutineScope): Job = scope.launch {
        report.filterNotNull().collect { latest ->
            try {
                send(latest.usage)
            } catch (error: Exception) {
                logFailure("Reporting audio usage ${latest.usage} failed", error)
            }
        }
    }

    /** Starts an inactive lifetime for one audio object. */
    fun open(): AudioUsageLifetime = Lifetime()

    private fun update(change: MutableMap<Lifetime, LightAudioUsage>.() -> Unit) = synchronized(active) {
        active.change()
        val current = active.values.lastOrNull()
        // Nothing to retract before the first report.
        if (current != null || report.value != null) {
            report.value = Report(current)
        }
    }

    private inner class Lifetime : AudioUsageLifetime {
        private var closed = false

        override fun activate(usage: LightAudioUsage) = update {
            if (closed) return@update
            remove(this@Lifetime)
            put(this@Lifetime, usage)
        }

        override fun deactivate() = update { remove(this@Lifetime) }

        override fun close() = update {
            closed = true
            remove(this@Lifetime)
        }
    }
}

/** One claim on the volume keys. Safe to call from any thread. */
internal interface AudioUsageLifetime {
    /** Marks the audio as playing [usage], making it the newest active lifetime. */
    fun activate(usage: LightAudioUsage)

    /** Marks the audio as no longer playing. */
    fun deactivate()

    /** Deactivates for good; later [activate] calls are ignored. Idempotent. */
    fun close()
}

internal val audioUsageReporter by lazy {
    AudioUsageReporter.launch(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        send = { usage ->
            callRemoteServiceMethod(
                LightServiceMethod.ReportAudioUsage,
                LightServiceMethod.ReportAudioUsage.Request(usage),
            ).error?.let { Log.d(TAG, "Server did not take audio usage $usage: $it") }
        },
    ).reporter
}

private const val TAG = "AudioUsageReporter"
