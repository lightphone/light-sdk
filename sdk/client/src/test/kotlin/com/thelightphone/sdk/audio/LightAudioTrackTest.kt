package com.thelightphone.sdk.audio

import android.media.AudioAttributes
import android.media.AudioTrack
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LightAudioTrackTest {
    @Test
    fun anInitializedTrackWithTheRequestedUsageIsUsable() {
        assertNull(
            builtTrackProblem(
                AudioTrack.STATE_INITIALIZED,
                AudioAttributes.USAGE_MEDIA,
                AudioAttributes.USAGE_MEDIA,
            )
        )
    }

    @Test
    fun aStaticTrackAwaitingDataIsUsable() {
        assertNull(
            builtTrackProblem(
                AudioTrack.STATE_NO_STATIC_DATA,
                AudioAttributes.USAGE_ALARM,
                AudioAttributes.USAGE_ALARM,
            )
        )
    }

    @Test
    fun anUninitializedTrackIsRejected() {
        assertNotNull(
            builtTrackProblem(
                AudioTrack.STATE_UNINITIALIZED,
                AudioAttributes.USAGE_MEDIA,
                AudioAttributes.USAGE_MEDIA,
            )
        )
    }

    @Test
    fun aTrackWhoseUsageChangedIsRejected() {
        assertNotNull(
            builtTrackProblem(
                AudioTrack.STATE_INITIALIZED,
                AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
                AudioAttributes.USAGE_MEDIA,
            )
        )
    }
}
