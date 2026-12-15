package com.thelightphone.sdk.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals

class AudioUsageReporterTest {
    @Test
    fun sendsOnlyWhenTheUsageChanges() = runBlocking {
        val sent = mutableListOf<LightAudioUsage>()
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val reporter = AudioUsageReporter(scope, send = { sent += it })
        yield()

        reporter.report(LightAudioUsage.Music)
        yield()
        reporter.report(LightAudioUsage.Music)
        yield()
        reporter.report(LightAudioUsage.Alarm)
        yield()
        reporter.report(LightAudioUsage.Alarm)
        yield()

        assertEquals(listOf(LightAudioUsage.Music, LightAudioUsage.Alarm), sent)
        scope.cancel()
    }

    @Test
    fun aFailedSendIsDroppedAndLaterReportsStillGoOut() = runBlocking {
        val sent = mutableListOf<LightAudioUsage>()
        val failures = mutableListOf<String>()
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val reporter = AudioUsageReporter(
            scope,
            send = {
                if (it == LightAudioUsage.Speech) error("unknown method")
                sent += it
            },
            logFailure = { message, _ -> failures += message },
        )
        yield()

        reporter.report(LightAudioUsage.Speech)
        yield()
        reporter.report(LightAudioUsage.Alarm)
        yield()

        assertEquals(listOf(LightAudioUsage.Alarm), sent)
        assertEquals(1, failures.size)
        scope.cancel()
    }
}
