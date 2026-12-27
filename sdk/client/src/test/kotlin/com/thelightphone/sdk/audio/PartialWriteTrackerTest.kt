package com.thelightphone.sdk.audio

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PartialWriteTrackerTest {
    @Test
    fun `a buffer written in part is pending until it is fully handled`() {
        val tracker = PartialWriteTracker()
        tracker.onHandleBuffer(handled = false, remainingBefore = 33_436, remainingAfter = 668)
        assertTrue(tracker.pending)
        tracker.onHandleBuffer(handled = false, remainingBefore = 668, remainingAfter = 668)
        assertTrue(tracker.pending)
        tracker.onHandleBuffer(handled = true, remainingBefore = 668, remainingAfter = 0)
        assertFalse(tracker.pending)
    }

    @Test
    fun `a buffer that was not accepted at all is not pending`() {
        val tracker = PartialWriteTracker()
        tracker.onHandleBuffer(handled = false, remainingBefore = 1_044, remainingAfter = 1_044)
        assertFalse(tracker.pending)
    }

    @Test
    fun `clear forgets a partial write`() {
        val tracker = PartialWriteTracker()
        tracker.onHandleBuffer(handled = false, remainingBefore = 100, remainingAfter = 40)
        tracker.clear()
        assertFalse(tracker.pending)
    }

    @Test
    fun `a buffer refused outright on a playing output is pending until it is handled`() {
        val tracker = PartialWriteTracker()
        tracker.onHandleBuffer(handled = true, remainingBefore = 1_044, remainingAfter = 0)
        tracker.onHandleBuffer(handled = false, remainingBefore = 1_044, remainingAfter = 1_044)
        assertTrue(tracker.pending)
        tracker.onHandleBuffer(handled = true, remainingBefore = 1_044, remainingAfter = 0)
        assertFalse(tracker.pending)
    }

    @Test
    fun `clear forgets that the output had accepted anything`() {
        val tracker = PartialWriteTracker()
        tracker.onHandleBuffer(handled = true, remainingBefore = 100, remainingAfter = 0)
        tracker.clear()
        tracker.onHandleBuffer(handled = false, remainingBefore = 100, remainingAfter = 100)
        assertFalse(tracker.pending)
    }
}
