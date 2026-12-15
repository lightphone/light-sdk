package com.thelightphone.sdk.audio

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class IcyTitleDisplayTest {
    @Test
    fun wholeTitleIsTrimmedButNeverSplit() = withFixture {
        display.onTitle("  Artist - Track  ")
        flush()

        assertEquals(listOf<String?>("Artist - Track"), changes)
    }

    @Test
    fun onlyTheLatestTitleInABurstIsPublished() = withFixture {
        display.onTitle("First")
        display.onTitle("Second")
        display.onTitle(null) // An update without a title changes nothing.
        display.onTitle("Third")
        flush()
        display.onTitle("Third")
        flush()

        assertEquals(listOf<String?>("Third"), changes)
    }

    @Test
    fun titleIsPublished500MsAfterTheFirstOfABurst() = withFixture {
        display.onTitle("First")
        scope.advanceTimeBy(300)
        display.onTitle("Second") // Doesn't restart the timer.
        scope.advanceTimeBy(199)
        assertEquals(emptyList(), changes)

        scope.advanceTimeBy(2)
        assertEquals(listOf<String?>("Second"), changes)
    }

    @Test
    fun returningToTheDisplayedTitleCancelsAPendingUpdate() = withFixture {
        display.onTitle("Current")
        flush()
        display.onTitle("Pending")
        display.onTitle("Current")
        flush()

        assertEquals(listOf<String?>("Current"), changes)
    }

    @Test
    fun blankRestoresFallbackAndCancelsAPendingUpdate() = withFixture {
        display.onTitle("Current")
        flush()
        display.onTitle("Pending")
        display.onTitle(" \t ")
        assertNull(display.title)
        flush()

        assertEquals(listOf("Current", null), changes)
    }

    @Test
    fun resettingAnItemDropsItsPendingTitle() = withFixture {
        display.onTitle("Old item")
        display.clear()
        display.onTitle("New item")
        flush()

        assertEquals(listOf<String?>("New item"), changes)
    }

    @Test
    fun titleIsBoundedWithoutCuttingASurrogatePair() = withFixture {
        display.onTitle("A".repeat(255) + "🎵" + "X".repeat(1_000))
        flush()

        assertEquals(listOf<String?>("A".repeat(255)), changes)
    }

    @Test
    fun oversizedWhitespacePrefixDoesNotClearAnExistingTitle() = withFixture {
        display.onTitle("Current")
        flush()
        display.onTitle(" ".repeat(1_024) + "Beyond the scan limit")
        flush()

        assertEquals(listOf<String?>("Current"), changes)
    }

    private class Fixture(val scope: TestScope) {
        val changes = mutableListOf<String?>()
        val display: IcyTitleDisplay = IcyTitleDisplay(scope, onChanged = { changes += display.title })

        fun flush() = scope.advanceUntilIdle()
    }

    private fun withFixture(block: Fixture.() -> Unit) = runTest { Fixture(this).block() }
}
