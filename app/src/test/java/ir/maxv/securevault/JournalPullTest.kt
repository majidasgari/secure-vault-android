package ir.maxv.securevault

import ir.maxv.securevault.core.JournalPull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gap rule the journal's pull depends on. */
class JournalPullTest {

    @Test
    fun `applies only the operations past the cursor`() {
        val plan = JournalPull.plan(listOf(1, 2, 3, 4), cursor = 2)
        assertEquals(listOf(3, 4), plan.seqs)
        assertNull(plan.gap)
    }

    @Test
    fun `a peer we have never applied starts at its first available op`() {
        // A device restored from another device's index keeps numbering from the inherited counter,
        // so its first op is the stream's base, not a gap.
        val plan = JournalPull.plan(listOf(7030, 7031), cursor = 0)
        assertEquals(listOf(7030, 7031), plan.seqs)
        assertNull(plan.gap)
    }

    @Test
    fun `a hole stops the run before it`() {
        val plan = JournalPull.plan(listOf(4, 5), cursor = 2)
        assertEquals(emptyList<Int>(), plan.seqs)
        assertEquals(3, plan.gap)
    }

    @Test
    fun `a hole in the middle keeps what came before`() {
        val plan = JournalPull.plan(listOf(1, 2, 5, 6), cursor = 0)
        assertEquals(listOf(1, 2), plan.seqs)
        assertEquals(3, plan.gap)
    }

    @Test
    fun `duplicates from a paginated listing do not look like a gap`() {
        val plan = JournalPull.plan(listOf(1, 1, 2, 2, 3), cursor = 0)
        assertEquals(listOf(1, 2, 3), plan.seqs)
        assertNull(plan.gap)
    }

    @Test
    fun `the limit reports more instead of a gap`() {
        val plan = JournalPull.plan(listOf(1, 2, 3, 4), cursor = 0, limit = 2)
        assertEquals(listOf(1, 2), plan.seqs)
        assertNull(plan.gap)
        assertTrue(plan.more)
    }

    @Test
    fun `a peer we already follow adds nothing`() {
        val plan = JournalPull.plan(listOf(1, 2, 3), cursor = 3)
        assertEquals(emptyList<Int>(), plan.seqs)
        assertNull(plan.gap)
    }
}
