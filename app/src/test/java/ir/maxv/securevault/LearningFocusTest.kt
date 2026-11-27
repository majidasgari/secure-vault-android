package ir.maxv.securevault

import ir.maxv.securevault.ui.focusIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where the reminder's card sits in the learning list: one off-by-one here scrolls to the wrong card. */
class LearningFocusTest {

    @Test
    fun aDueCardCountsTheIntroAndTheSectionTitle() {
        // intro (0), «امروز و عقب‌افتاده» (1), first due card (2)
        assertEquals(2, focusIndex(total = 3, due = listOf("a", "b"), ahead = listOf("c"), path = "a"))
        assertEquals(3, focusIndex(total = 3, due = listOf("a", "b"), ahead = listOf("c"), path = "b"))
    }

    @Test
    fun anAheadCardComesAfterTheWholeDueSection() {
        // intro (0), due title (1), two due cards (2,3), ahead title (4), first ahead card (5)
        assertEquals(5, focusIndex(total = 3, due = listOf("a", "b"), ahead = listOf("c"), path = "c"))
    }

    @Test
    fun noDueSectionMovesTheAheadCardUp() {
        // intro (0), ahead title (1), card (2)
        assertEquals(2, focusIndex(total = 2, due = emptyList(), ahead = listOf("a", "b"), path = "a"))
    }

    @Test
    fun anEmptyCycleHasNothingToLandOn() {
        assertNull(focusIndex(total = 0, due = emptyList(), ahead = emptyList(), path = "a"))
    }

    @Test
    fun nothingNamedAndAReviewedCardBothLandNowhere() {
        assertNull(focusIndex(total = 1, due = listOf("a"), ahead = emptyList(), path = null))
        // reviewed on the desktop since the reminder was posted
        assertNull(focusIndex(total = 1, due = listOf("a"), ahead = emptyList(), path = "gone"))
    }
}
