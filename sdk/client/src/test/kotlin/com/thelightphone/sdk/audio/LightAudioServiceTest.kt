package com.thelightphone.sdk.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LightAudioServiceTest {
    @Test
    fun idleStopsOnlyWhenPausedAndUnheld() {
        assertTrue(shouldStartIdleStop(isPlaying = false, handleOpen = false))
        assertFalse(shouldStartIdleStop(isPlaying = false, handleOpen = true))
        assertFalse(shouldStartIdleStop(isPlaying = true, handleOpen = false))
        assertFalse(shouldStartIdleStop(isPlaying = true, handleOpen = true))
    }

    @Test
    fun sessionTreatsOnlyAMovingWindowAsLive() {
        assertTrue(sessionTreatsAsLive(isLive = true, isDynamic = true))
        assertFalse(sessionTreatsAsLive(isLive = true, isDynamic = false))
        assertFalse(sessionTreatsAsLive(isLive = false, isDynamic = false))
    }
}

class DetachedSessionStateTest {
    @Test
    fun usageCompatibilityAcceptsFreshAndSameUsageOnly() {
        assertTrue(isDetachedSpecCompatible(null, LightPlayerSpec(usage = LightAudioUsage.Alarm)))
        assertTrue(isDetachedSpecCompatible(LightPlayerSpec(), LightPlayerSpec()))
        assertFalse(isDetachedSpecCompatible(LightPlayerSpec(), LightPlayerSpec(usage = LightAudioUsage.Alarm)))
    }

    @Test
    fun reconnectMustKeepTheDetachedSessionsStreamDisplaySetting() {
        val defaults = LightPlayerSpec(playback = LightAudioPlayback.Detached)
        val icy = defaults.copy(streamDisplay = LightStreamDisplay.IcyTitle)
        val state = DetachedSessionState()

        assertEquals(LightStreamDisplay.Off, defaults.streamDisplay)
        assertTrue(isDetachedSpecCompatible(state.activeSpec(), icy))
        state.adoptSpec(icy)
        assertTrue(isDetachedSpecCompatible(state.activeSpec(), icy.copy()))
        assertFalse(isDetachedSpecCompatible(state.activeSpec(), defaults))
    }

    @Test
    fun allowsOneHandleUntilClosed() {
        val state = DetachedSessionState()

        assertTrue(state.openHandle())
        assertFalse(state.openHandle())
        state.closeHandle()
        assertTrue(state.openHandle())
    }

    @Test
    fun reportsWhetherAHandleIsOpen() {
        val state = DetachedSessionState()

        assertFalse(state.isHandleOpen())
        state.openHandle()
        assertTrue(state.isHandleOpen())
        state.closeHandle()
        assertFalse(state.isHandleOpen())
    }

    @Test
    fun handleChangesNotifyTheServiceLivenessObserver() {
        val state = DetachedSessionState()
        var changes = 0
        state.setHandleChangedListener { changes++ }

        state.openHandle()
        state.closeHandle()

        assertEquals(2, changes)
    }

    /**
     * Releasing a handle does not stop detached playback,
     * so the live session's usage has to outlive it.
     */
    @Test
    fun sessionUsageOutlivesTheHandle() {
        val state = DetachedSessionState()

        state.openHandle()
        state.adoptSpec(LightPlayerSpec(usage = LightAudioUsage.Alarm))
        state.closeHandle()

        assertFalse(state.isHandleOpen())
        assertEquals(LightAudioUsage.Alarm, state.activeSpec()?.usage)
    }

    @Test
    fun clearingTheSessionLetsTheNextHandleStartFresh() {
        val state = DetachedSessionState()

        state.adoptSpec(LightPlayerSpec(usage = LightAudioUsage.Alarm))
        state.clearSession()

        assertNull(state.activeSpec())
    }
}
