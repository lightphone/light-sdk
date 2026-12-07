package com.thelightphone.sdk.audio

import android.media.AudioAttributes
import android.media.MediaRecorder
import androidx.media3.common.Player
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class AudioTypesTest {
    @Test
    fun lightAudioUsageMapsToExpectedAudioAttributesSpec() {
        assertEquals(
            AudioAttributeSpec(
                usage = AudioAttributes.USAGE_MEDIA,
                contentType = AudioAttributes.CONTENT_TYPE_MUSIC
            ),
            LightAudioUsage.Music.toAudioAttributeSpec()
        )
        assertEquals(
            AudioAttributeSpec(
                usage = AudioAttributes.USAGE_MEDIA,
                contentType = AudioAttributes.CONTENT_TYPE_SPEECH
            ),
            LightAudioUsage.Speech.toAudioAttributeSpec()
        )
        assertEquals(
            AudioAttributeSpec(
                usage = AudioAttributes.USAGE_ALARM,
                contentType = AudioAttributes.CONTENT_TYPE_SONIFICATION
            ),
            LightAudioUsage.Alarm.toAudioAttributeSpec()
        )
        assertEquals(
            AudioAttributeSpec(
                usage = AudioAttributes.USAGE_VOICE_COMMUNICATION,
                contentType = AudioAttributes.CONTENT_TYPE_SPEECH
            ),
            LightAudioUsage.VoiceCall.toAudioAttributeSpec()
        )
    }

    @Test
    fun lightAudioUsageMappingsAreDistinct() {
        val specs = LightAudioUsage.entries.map { it.toAudioAttributeSpec() }

        assertEquals(specs.size, specs.toSet().size)
        assertNotEquals(LightAudioUsage.Music.toAudioAttributeSpec(), LightAudioUsage.Speech.toAudioAttributeSpec())
    }

    @Test
    fun configsAreConstructibleWithDefaults() {
        assertEquals(RecorderConfig(), RecorderConfig())
        assertEquals(CaptureConfig(), CaptureConfig())
        assertEquals(AudioCapabilities.Default, AudioCapabilities(DEFAULT_SAMPLE_RATE))
        assertEquals(LightMediaMetadata(title = "Title"), LightMediaMetadata(title = "Title"))
    }

    @Test
    fun recorderConfigDefaultsMapToMicRecordingConstants() {
        val config = RecorderConfig()

        assertEquals(MediaRecorder.AudioSource.MIC, config.source.toMediaRecorderSource())
        assertEquals(DEFAULT_SAMPLE_RATE, config.sampleRate)
        assertEquals(1, config.channels)
    }

    @Test
    fun onlyMusicAndSpeechPublishASessionUsage() {
        assertEquals("music", LightAudioUsage.Music.sessionUsageValue())
        assertEquals("speech", LightAudioUsage.Speech.sessionUsageValue())
        assertNull(LightAudioUsage.Alarm.sessionUsageValue())
        assertNull(LightAudioUsage.VoiceCall.sessionUsageValue())
    }

    @Test
    fun seeksInFifteenSecondSteps() {
        assertEquals(15_000L, SEEK_INCREMENT_MS)
    }

    @Test
    fun onlyMusicAndSpeechAreItemUsages() {
        assertEquals(
            setOf(LightAudioUsage.Music, LightAudioUsage.Speech),
            LightAudioUsage.entries.filter { it.isItemUsage() }.toSet()
        )
    }

    @Test
    fun onlyMusicAndSpeechPauseWhenHeadphonesDisconnect() {
        assertEquals(
            listOf(LightAudioUsage.Music, LightAudioUsage.Speech),
            LightAudioUsage.entries.filter { it.pausesWhenHeadphonesDisconnect() },
        )
    }

    @Test
    fun anItemsOwnUsageWinsOverThePlayers() {
        assertEquals(LightAudioUsage.Speech, effectiveUsage(LightAudioUsage.Speech, LightAudioUsage.Music))
        assertEquals(LightAudioUsage.Music, effectiveUsage(null, LightAudioUsage.Music))
    }

    @Test
    fun itemUsageReadsBackFromItsExtraValue() {
        LightAudioUsage.entries.forEach { assertEquals(it, itemUsageFromExtra(it.name)) }
        assertNull(itemUsageFromExtra(null))
        assertNull(itemUsageFromExtra("Podcast"))
    }

    @Test
    fun musicHidesSeekStepsFromExternalControllers() {
        assertEquals(
            setOf(Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD),
            LightAudioUsage.Music.hiddenExternalPlayerCommands().toSet()
        )
    }

    @Test
    fun speechHidesPreviousAndNextFromExternalControllers() {
        assertEquals(
            setOf(
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            ),
            LightAudioUsage.Speech.hiddenExternalPlayerCommands().toSet()
        )
    }

    @Test
    fun playerStatesMapToPlaybackStates() {
        assertEquals(LightPlaybackState.Idle, playbackStateFor(Player.STATE_IDLE))
        assertEquals(LightPlaybackState.Buffering, playbackStateFor(Player.STATE_BUFFERING))
        assertEquals(LightPlaybackState.Ready, playbackStateFor(Player.STATE_READY))
        assertEquals(LightPlaybackState.Ended, playbackStateFor(Player.STATE_ENDED))
    }

    @Test
    fun repeatModesSurviveTheRoundTripToThePlayer() {
        assertEquals(
            listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL),
            listOf(LightRepeatMode.Off, LightRepeatMode.One, LightRepeatMode.All)
                .map { it.toMedia3RepeatMode() },
        )
        LightRepeatMode.entries.forEach {
            assertEquals(it, repeatModeFor(it.toMedia3RepeatMode()))
        }
    }
}
