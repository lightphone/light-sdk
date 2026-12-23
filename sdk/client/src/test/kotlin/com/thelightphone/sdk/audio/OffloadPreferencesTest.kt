package com.thelightphone.sdk.audio

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OffloadPreferencesTest {
    @Test
    fun `normal speed offloads without speed change support`() {
        val preferences = offloadPreferencesFor(PlaybackParameters.DEFAULT)
        assertEquals(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED, preferences.audioOffloadMode)
        assertTrue(preferences.isGaplessSupportRequired)
        assertFalse(preferences.isSpeedChangeSupportRequired)
    }

    @Test
    fun `any other speed offloads only with speed change support`() {
        for (speed in listOf(0.75f, 1.25f, 2f)) {
            assertTrue(offloadPreferencesFor(PlaybackParameters(speed)).isSpeedChangeSupportRequired)
        }
    }
}
