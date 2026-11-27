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
    fun stageLabel(stage: Int): String = tr("%s از %s").format(stage + 1, TOTAL)

    /** When a card at [stage] (reviews done so far) falls due; 0 when the cycle is over. */
    fun nextDue(stage: Int, now: Long): Long =
        if (stage < 0 || stage >= TOTAL) 0L else now + INTERVALS_DAYS[stage] * DAY_MS

    /** The schedule after one review: the next stage, and 0 due once the sixth review is done. */
    fun reviewed(stage: Int, now: Long): LearningState =
        minOf(stage + 1, TOTAL).let { LearningState(it, nextDue(it, now)) }

    /** A card entering (or restarting) the cycle: first review tomorrow. */
    fun started(now: Long): LearningState = LearningState(0, nextDue(0, now))

    /**
     * The reminder line for the notification bar: the count is enough, but one card is named.
     * Empty means "nothing to remind".
     */
    fun reminderText(count: Int, title: String?): String = when {
        count <= 0 -> ""
        count == 1 && !title.isNullOrBlank() -> tr("«%s» برای مرور امروز").format(title)
        else -> tr("%s یادداشت برای مرور امروز").format(count)
    }
}

/** The three review actions of the desktop's learning panel. */
enum class LearningAction { SEEN, RESET, STOP }

/** What one action did to a card, for the screen's own status line. */
data class LearningChange(val path: String, val stage: Int, val due: Long, val removed: Boolean)

/** One row of `meta.sqlite.learning` (plaintext metadata; absent on an older mirror). */
data class LearningState(val stage: Int, val due: Long)
