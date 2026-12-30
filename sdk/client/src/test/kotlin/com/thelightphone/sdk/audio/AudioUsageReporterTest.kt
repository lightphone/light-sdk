package com.thelightphone.sdk.audio

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals

class AudioUsageReporterTest {
    private fun reporterTest(
        send: (LightAudioUsage?) -> Unit = {},
        logFailure: (String, Throwable) -> Unit = { _, _ -> },
        body: suspend (AudioUsageReporter, MutableList<LightAudioUsage?>) -> Unit,
    ) = runBlocking {
        val sent = mutableListOf<LightAudioUsage?>()
        val reporter = AudioUsageReporter(send = { send(it); sent += it }, logFailure = logFailure)
        val job = reporter.start(this)
        try {
            yield()
            body(reporter, sent)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun reportsOnlyWhileTheStartedJobIsRunning() = runBlocking {
        val sent = mutableListOf<LightAudioUsage?>()
        val reporter = AudioUsageReporter(send = { sent += it })
        val lifetime = reporter.open()
        lifetime.activate(LightAudioUsage.Music)
        yield()
        assertEquals(emptyList(), sent)

        val job = reporter.start(this)
        try {
            yield()
            assertEquals(listOf<LightAudioUsage?>(LightAudioUsage.Music), sent)
        } finally {
            job.cancelAndJoin()
        }

        lifetime.deactivate()
        yield()
        assertEquals(listOf<LightAudioUsage?>(LightAudioUsage.Music), sent)
    }

    @Test
    fun sendsOnlyWhenTheReportedUsageChanges() = reporterTest { reporter, sent ->
        val lifetime = reporter.open()
        lifetime.activate(LightAudioUsage.Music)
        yield()
        lifetime.activate(LightAudioUsage.Music)
        yield()
        lifetime.activate(LightAudioUsage.Alarm)
        yield()

        assertEquals(listOf<LightAudioUsage?>(LightAudioUsage.Music, LightAudioUsage.Alarm), sent)
    }

    @Test
    fun reportsIdleWhenTheLastActiveLifetimeEnds() = reporterTest { reporter, sent ->
        val voice = reporter.open()
        val player = reporter.open()
        voice.activate(LightAudioUsage.Music)
        yield()
        player.activate(LightAudioUsage.Music)
        player.deactivate()
        yield()
        voice.close()
        yield()

        assertEquals(listOf<LightAudioUsage?>(LightAudioUsage.Music, null), sent)
    }

    @Test
    fun theNewestActiveLifetimeWinsAndTheNextTakesOverWhenItEnds() = reporterTest { reporter, sent ->
        val alarm = reporter.open()
        val music = reporter.open()
        alarm.activate(LightAudioUsage.Alarm)
        yield()
        music.activate(LightAudioUsage.Music)
        yield()
        music.deactivate()
        yield()
        music.activate(LightAudioUsage.Music)
        yield()
        alarm.activate(LightAudioUsage.Alarm)
        yield()

        assertEquals(
            listOf<LightAudioUsage?>(
                LightAudioUsage.Alarm,
                LightAudioUsage.Music,
                LightAudioUsage.Alarm,
                LightAudioUsage.Music,
                LightAudioUsage.Alarm,
            ),
            sent,
        )
    }

    @Test
    fun nothingIsSentBeforeAnyAudioIsActive() = reporterTest { reporter, sent ->
        val lifetime = reporter.open()
        lifetime.deactivate()
        lifetime.close()
        yield()

        assertEquals(emptyList(), sent)
    }

    @Test
    fun aClosedLifetimeIgnoresActivation() = reporterTest { reporter, sent ->
        val lifetime = reporter.open()
        lifetime.activate(LightAudioUsage.Speech)
        yield()
        lifetime.close()
        yield()
        lifetime.activate(LightAudioUsage.Speech)
        yield()

        assertEquals(listOf<LightAudioUsage?>(LightAudioUsage.Speech, null), sent)
    }

    @Test
    fun aFailedSendIsDroppedAndLaterReportsStillGoOut() {
        val failures = mutableListOf<String>()
        reporterTest(
            send = { if (it == LightAudioUsage.Speech) error("unknown method") },
            logFailure = { message, _ -> failures += message },
        ) { reporter, sent ->
            val lifetime = reporter.open()
            lifetime.activate(LightAudioUsage.Speech)
            yield()
            lifetime.activate(LightAudioUsage.Alarm)
            yield()

            assertEquals(listOf<LightAudioUsage?>(LightAudioUsage.Alarm), sent)
            assertEquals(1, failures.size)
        }
    }
}
