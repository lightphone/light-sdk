package com.thelightphone.sdk.audio

import kotlin.test.Test
import kotlin.test.assertEquals

private const val MILLI = 1_000_000L

/** A thousand frames a second, so frames and milliseconds read the same. */
class SparseCounterPositionTest {
    private var count = 0L
    private var reads = 0
    private val position = SparseCounterPosition(sampleRate = 1_000) { reads++; count }

    private fun at(millis: Long, counter: Long = count, playing: Boolean = true): Long {
        count = counter
        return position.framesAt(millis * MILLI, playing)
    }

    private fun start() {
        at(0, 0)
        at(1_000, 1_000)
    }

    /** A track of [millis], written as two access units. */
    private fun write(millis: Long, delay: Int = 0, padding: Int = 0) {
        position.trim(delay, padding)
        position.wrote(0, 1)
        position.wrote(millis * 500, 1)
        position.trackWritten()
    }

    @Test
    fun `reads the counter once a second and uses the clock in between`() {
        start()
        val before = reads
        for (millis in 1_010L..1_990L step 10) at(millis)
        assertEquals(before, reads)
        assertEquals(1_990, at(1_990))
        assertEquals(2_000, at(2_000, 2_000))
        assertEquals(before + 1, reads)
    }

    @Test
    fun `earlier tracks are added back by their written length`() {
        write(1_500)
        start()
        assertEquals(2_000, at(2_000, 500))
        assertEquals(3_000, at(3_000, 1_500))
    }

    @Test
    fun `a clock that runs fast or slow does not carry into the next track`() {
        write(1_500)
        start()
        // By the clock this is 2000; by the chip it is 400 into the track after one of 1500.
        assertEquals(1_900, at(2_000, 400))
    }

    @Test
    fun `the next track starts when the count of this one runs out`() {
        write(2_000, delay = 10, padding = 40)
        start()
        // The chip runs out 40 frames before the player would, so the padding is counted in from there.
        assertEquals(2_050, at(2_000, 1_970))
    }

    @Test
    fun `a counter that stops short of the end does not hold the position`() {
        write(2_100)
        start()
        at(2_000, 2_000)
        assertEquals(3_000, at(3_000, 2_000))
        assertEquals(3_500, at(3_500, 0))
    }

    @Test
    fun `a count stuck through a whole track comes back in the right one`() {
        write(2_100)
        write(2_000)
        start()
        // Stuck at 2000, short of the first track's end, while the clock runs through both tracks.
        for (second in 2..5) at(second * 1_000L, 2_000)
        assertEquals(5_900, at(5_900, 2_000))
        assertEquals(4_100 + 1_900, at(6_900, 1_900))
    }

    @Test
    fun `a counter that stops elsewhere stops the position`() {
        start()
        at(2_000, 2_000)
        at(3_000, 2_000)
        assertEquals(at(4_000), at(9_000))
    }

    @Test
    fun `a count left over from a replaced output is ignored`() {
        assertEquals(0, at(0, 90_000))
        assertEquals(0, at(100, 90_000))
        at(200, 100)
        assertEquals(1_100, at(1_200, 1_100))
    }

    @Test
    fun `a pause nothing asked about is not counted once the clock restarts`() {
        start()
        at(1_200, playing = false)
        at(4_200, playing = false)
        assertEquals(1_100, at(4_300))
    }

    @Test
    fun `holds still while paused and reads again only after an interval`() {
        start()
        assertEquals(1_000, at(60_000, playing = false))
        val before = reads
        at(60_500)
        assertEquals(before, reads)
    }
}
