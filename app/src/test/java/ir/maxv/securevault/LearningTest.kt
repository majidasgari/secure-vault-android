package ir.maxv.securevault

import ir.maxv.securevault.core.Learning
import ir.maxv.securevault.core.LearningState
import ir.maxv.securevault.data.VaultIndex
import ir.maxv.securevault.data.VaultRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The learning cycle as the phone reads it: same intervals, same split, same lateness. */
class LearningTest {

    private val day = Learning.DAY_MS

    @Test
    fun intervalsAreTheDesktopOnes() {
        assertEquals(listOf(1, 2, 4, 8, 16, 32), Learning.INTERVALS_DAYS)
        assertEquals(6, Learning.TOTAL)
    }

    @Test
    fun dueAndLateAreCountedInWholeDays() {
        val due = 10 * day
        assertFalse(Learning.isDue(due, due - 1))
        assertTrue(Learning.isDue(due, due))
        assertEquals(0, Learning.daysOverdue(due, due))
        assertEquals(2, Learning.daysOverdue(due, due + 2 * day + 5))
        assertEquals(3, Learning.daysLeft(due, due - 3 * day))
        assertEquals(0, Learning.daysLeft(due, due))
        // A finished cycle has no due moment at all.
        assertFalse(Learning.isDue(0, 10_000 * day))
        assertEquals(0, Learning.daysOverdue(0, 10_000 * day))
    }

    @Test
    fun stageLabelCountsFromOne() {
        assertEquals("1 از 6", Learning.stageLabel(0))
        assertEquals("6 از 6", Learning.stageLabel(5))
    }

    @Test
    fun indexSplitsDueFromAheadAndSkipsWhatItCannotShow() {
        val now = 1_000 * day
        val rows = listOf(
            VaultRow(1, "a.md", "blob", false, 10, "normal", now),
            VaultRow(2, "b.md", "blob", false, 10, "normal", now),
            VaultRow(3, "c.md", "blob", false, 10, "secretfile", now),
            VaultRow(4, "dir", null, true, 0, "normal", now),
        )
        val learning = mapOf(
            1L to LearningState(0, now - 3 * day),      // late
            2L to LearningState(2, now + day),          // tomorrow
            3L to LearningState(1, now),                // due exactly now
            4L to LearningState(0, now - day),          // a folder is never a card
            9L to LearningState(0, now - day),          // a row this mirror does not have
        )
        val view = VaultIndex(rows, emptyMap(), emptyMap(), emptyMap(), learning).learningCards(now)
        assertEquals(listOf(1L, 3L), view.due.map { it.row.id })
        assertEquals(listOf(2L), view.ahead.map { it.row.id })
        assertEquals(3, Learning.daysOverdue(view.due.first().due, now))
        assertEquals(2, view.dueCount)
        assertEquals(3, view.total)
    }

    @Test
    fun aMirrorWithoutTheTableHasNoCards() {
        val index = VaultIndex(
            listOf(VaultRow(1, "a.md", "blob", false, 10, "normal", 0)),
            emptyMap(), emptyMap(), emptyMap(),
        )
        assertEquals(0, index.learningCards(1_000 * day).total)
    }
}
