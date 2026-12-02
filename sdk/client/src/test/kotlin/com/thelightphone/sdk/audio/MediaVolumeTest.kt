package com.thelightphone.sdk.audio

import kotlin.test.Test
import kotlin.test.assertEquals

class MediaVolumeTest {
    @Test
    fun everyStepSurvivesTheRoundTripThroughItsLevel() {
        for (step in 1..15) {
            assertEquals(step, volumeStep(volumeLevel(step, min = 1, max = 15), min = 1, max = 15))
        }
    }

    @Test
    fun levelsOutsideTheRangeClampToItsEnds() {
        assertEquals(0, volumeStep(-1f, min = 0, max = 15))
        assertEquals(15, volumeStep(2f, min = 0, max = 15))
    }

    @Test
    fun anEmptyRangeReadsAsZero() {
        assertEquals(0f, volumeLevel(step = 5, min = 5, max = 5))
    }
}
