package com.thelightphone.sdk.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IcyTitleDisplayTest {
    @Test
    fun wholeTitleIsTrimmedButNeverSplit() {
        val fixture = Fixture()
        fixture.display.onTitle("  Artist - Track  ")
        fixture.flush()

        assertEquals(listOf<String?>("Artist - Track"), fixture.changes)
    }

    @Test
    fun onlyTheLatestTitleInABurstIsPublished() {
        val fixture = Fixture()
        fixture.display.onTitle("First")
        fixture.display.onTitle("Second")
        fixture.display.onTitle(null) // An update without a title changes nothing.
        fixture.display.onTitle("Third")
        fixture.flush()
        fixture.display.onTitle("Third")
        fixture.flush()

        assertEquals(listOf<String?>("Third"), fixture.changes)
        assertEquals(1, fixture.posts)
    }

    @Test
    fun returningToTheDisplayedTitleCancelsAPendingUpdate() {
        val fixture = Fixture()
        fixture.display.onTitle("Current")
        fixture.flush()
        fixture.display.onTitle("Pending")
        fixture.display.onTitle("Current")
        fixture.flush()

        assertEquals(listOf<String?>("Current"), fixture.changes)
    }

    @Test
    fun blankRestoresFallbackAndCancelsAPendingUpdate() {
        val fixture = Fixture()
        fixture.display.onTitle("Current")
        fixture.flush()
        fixture.display.onTitle("Pending")
        fixture.display.onTitle(" \t ")
        assertNull(fixture.display.title)
        fixture.flush()

        assertEquals(listOf("Current", null), fixture.changes)
    }

    @Test
    fun resettingAnItemDropsItsPendingTitle() {
        val fixture = Fixture()
        fixture.display.onTitle("Old item")
        fixture.display.clear()
        fixture.display.onTitle("New item")
        fixture.flush()

        assertEquals(listOf<String?>("New item"), fixture.changes)
    }

    @Test
    fun titleIsBoundedWithoutCuttingASurrogatePair() {
        val fixture = Fixture()
        fixture.display.onTitle("A".repeat(255) + "🎵" + "X".repeat(1_000))
        fixture.flush()

        assertEquals(listOf<String?>("A".repeat(255)), fixture.changes)
    }

    @Test
    fun oversizedWhitespacePrefixDoesNotClearAnExistingTitle() {
        val fixture = Fixture()
        fixture.display.onTitle("Current")
        fixture.flush()
        fixture.display.onTitle(" ".repeat(1_024) + "Beyond the scan limit")
        fixture.flush()

        assertEquals(listOf<String?>("Current"), fixture.changes)
    }

    private class Fixture {
        var posts = 0
        val changes = mutableListOf<String?>()
        private val pending = mutableSetOf<Runnable>()
        val display = IcyTitleDisplay(
            postDelayed = { action, delay ->
                assertEquals(500L, delay)
                check(pending.add(action)) { "Only one update can be queued" }
                posts++
            },
            removeCallbacks = { pending.remove(it) },
            onChanged = ::recordTitle,
        )

        private fun recordTitle() {
            changes += display.title
        }

        fun flush() {
            val batch = pending.toList()
            pending.clear()
            batch.forEach(Runnable::run)
        }
    }
}
