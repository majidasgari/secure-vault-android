package ir.maxv.securevault.core

/**
 * The learning cycle: the intervals, and where a card sits in them.
 *
 * The desktop is the writer — it stores the stage and the due moment in `meta.sqlite` — so this
 * app only has to decide what is due today. The arithmetic therefore mirrors
 * `vault/core/learning.py` exactly: 1, 2, 4, 8, 16, 32 days, and lateness counted in whole days.
 */
object Learning {
    const val DAY_MS = 24L * 60L * 60L * 1000L

    /** Days until the next review, one per stage. */
    val INTERVALS_DAYS: List<Int> = listOf(1, 2, 4, 8, 16, 32)

    val TOTAL: Int get() = INTERVALS_DAYS.size

    /** True while a card still has a next review and its moment has come. */
    fun isDue(due: Long, now: Long): Boolean = due > 0L && due <= now

    /** Whole days a due card is late (0 on the day itself). */
    fun daysOverdue(due: Long, now: Long): Int =
        if (!isDue(due, now)) 0 else ((now - due) / DAY_MS).toInt()

    /** Whole days until a card falls due (0 once it is due). */
    fun daysLeft(due: Long, now: Long): Int =
        if (due <= now) 0 else (((due - now) + DAY_MS - 1) / DAY_MS).toInt()

    /** «۲ از ۶» — the stage as a reader counts it, starting at one. */
    fun stageLabel(stage: Int): String = "${stage + 1} از $TOTAL"
}

/** One row of `meta.sqlite.learning` (plaintext metadata; absent on an older mirror). */
data class LearningState(val stage: Int, val due: Long)
