package ir.maxv.securevault.core

/**
 * Which of a peer's operations are safe to apply next.
 *
 * The desktop's transport (``core/sync_ops.py``) applies an operation only when it sits exactly
 * one past the cursor: applying seq 43 while 42 is still missing would be the silent divergence
 * the whole journal design exists to prevent. This is that rule as a pure function, so the ordering
 * and gap behaviour can be tested on the JVM without a bucket or a database.
 */
object JournalPull {

    /** The next operations of one client, plus why the run stopped there. */
    data class Plan(
        /** Sequence numbers to fetch and apply, in ascending order. */
        val seqs: List<Int>,
        /** The first missing sequence number when the peer's stream has a hole (null when none). */
        val gap: Int?,
        /** True when there was more to fetch and [limit] stopped the run. */
        val more: Boolean,
    )

    /**
     * Plan the next page for one client.
     *
     * [available] is every sequence number the bucket holds for that client (unordered is fine),
     * [cursor] is the last sequence number this device already handled. Sequence numbers at or below
     * the cursor are never re-fetched; a hole stops the plan before it.
     */
    fun plan(available: Collection<Int>, cursor: Int, limit: Int = Int.MAX_VALUE): Plan {
        val ahead = available.asSequence().filter { it > cursor }.distinct().sorted().toList()
        val out = ArrayList<Int>()
        // A device restored from another device's index keeps numbering from the inherited counter,
        // so its first published op can be far past 1. For a peer we have never applied anything
        // from, the first available op is the stream's base, not a gap (same as `sync_ops.pull`).
        var expected = if (cursor > 0) cursor + 1 else (ahead.firstOrNull() ?: return Plan(out, null, more = false))
        for (seq in ahead) {
            if (seq != expected) {
                // A hole: everything after it must wait, or this device applies 43 before 42.
                return Plan(out, expected, more = false)
            }
            if (out.size >= limit) return Plan(out, null, more = true)
            out.add(seq)
            expected++
        }
        return Plan(out, null, more = false)
    }
}
