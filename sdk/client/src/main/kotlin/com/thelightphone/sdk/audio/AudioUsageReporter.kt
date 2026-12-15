package com.thelightphone.sdk.audio

import android.util.Log
import com.thelightphone.sdk.callRemoteServiceMethod
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.error
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Tells the server which usage this process's audio plays with, so the volume keys the tool
 * forwards adjust that stream. Sends only when the usage changes, latest first; failures,
 * including hosts too old to know the method, are logged and dropped.
 */
internal class AudioUsageReporter(
    scope: CoroutineScope,
    private val send: suspend (LightAudioUsage) -> Unit,
    private val logFailure: (String, Throwable) -> Unit = { message, error -> Log.d(TAG, message, error) },
) {
    private val usage = MutableStateFlow<LightAudioUsage?>(null)

    init {
        scope.launch {
            usage.filterNotNull().collect { latest ->
                try {
                    send(latest)
                } catch (error: Exception) {
                    logFailure("Reporting audio usage $latest failed", error)
                }
            }
        }
    }

    fun report(latest: LightAudioUsage) {
        usage.value = latest
    }
}

internal val audioUsageReporter = AudioUsageReporter(
    CoroutineScope(SupervisorJob() + Dispatchers.IO),
    send = { usage ->
        callRemoteServiceMethod(
            LightServiceMethod.ReportAudioUsage,
            LightServiceMethod.ReportAudioUsage.Request(usage.name),
        ).error?.let { Log.d(TAG, "Server did not take audio usage $usage: $it") }
    },
)

private const val TAG = "AudioUsageReporter"
