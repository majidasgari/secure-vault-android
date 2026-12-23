package ir.maxv.securevault.core

/**
 * The index as the journal sees it, without a database — the Kotlin twin of what `meta.sqlite` holds.
 *
 * Keeping the state machine in an in-memory model is what makes it testable on the JVM: the Android
 * adapter (`data/JournalStore.kt`) only loads rows in and writes them back, so the rules that decide
 * what a row looks like after an operation are the ones under test (`JournalStateTest`, replayed
 * against snapshots produced by the desktop engine itself).
 */
class JournalIndex {

    /** One row of `files` plus what the lists show (tags, emoji). */
    data class Row(
        val path: String,
        var blobId: String? = null,
        var isDir: Boolean = false,
        var size: Long = 0,
        var encrypted: Int = 1,
        var sensitivity: String = "normal",
        var mtime: Long = 0,
        var emoji: String? = null,
        var rev: Int = 0,
        val tags: MutableList<String> = mutableListOf(),
    )

    private val rows = LinkedHashMap<String, Row>()
    private val tombstones = HashMap<String, Int>()

    /** Every row, ordered by path (stable snapshots and lists). */
    fun all(): List<Row> = rows.values.sortedBy { it.path }

    fun row(path: String): Row? = rows[path]

    fun tombstone(path: String): Int = tombstones[path] ?: 0

    /** Seed the model from storage (the SQLite adapter calls this once). */
    fun putSeed(row: Row) {
        rows[row.path] = row
    }

    /** Record a deletion seen in storage, so a resurrection can be detected. */
    fun seedTombstone(path: String, rev: Int) {
        tombstones[path] = rev
    }

    /**
     * Apply one operation; returns what happened.
     *
     * The verdict comes from [Journal.decide], so the phone and the desktop cannot disagree about
     * *whether* to touch a row — only this method decides what the row then contains.
     */
    fun apply(op: Journal.Op): Journal.Decision {
        val decision = Journal.decide(op, stateFor(op))
        when (decision) {
            Journal.Decision.CONFLICT, Journal.Decision.NOOP -> return decision
            Journal.Decision.APPLY -> Unit
        }
        when (op.kind) {
            "put" -> putRow(op)
            // A note op carries the sealed note *text*, not the file: its payload has no blob id or
            // size, so it only advances the revision (the desktop's `_apply_metadata` does the same).
            // Treating it as a put blanked the row's blob id and made the file unreadable.
            "note" -> bump(op.path)
            "delete" -> deleteRow(op)
            "rename" -> renameRow(op)
            "level" -> rows[op.path]?.let { it.sensitivity = op.payload["sensitivity"] as? String ?: "normal"; bump(op.path) }
            "emoji" -> rows[op.path]?.let { it.emoji = op.payload["emoji"] as? String; bump(op.path) }
            "tag" -> rows[op.path]?.let { row ->
                row.tags.clear()
                (op.payload["tags"] as? List<*>)?.forEach { tag -> row.tags.add(tag.toString()) }
                bump(op.path)
            }
            // "rel" and "icon" live outside the in-memory row (written by the SQLite adapter);
            // the file row only advances, exactly like the desktop's `_apply_metadata`.
            "rel", "icon" -> bump(op.path)
            // "learning" lives in its own table; nothing to do to the file row.
            else -> Unit
        }
        return decision
    }

    // ------------------------------------------------------------------ internals
    private fun stateFor(op: Journal.Op): Journal.State {
        val current = rows[op.path]
        return Journal.State(
            currentRev = current?.rev ?: 0,
            tombstoneRev = tombstones[op.path] ?: 0,
            targetExists = rows.containsKey(op.path),
            sourceExists = rows.containsKey((op.payload["from"] as? String) ?: ""),
            sourceRev = rows[(op.payload["from"] as? String) ?: ""]?.rev ?: 0,
        )
    }

    private fun putRow(op: Journal.Op) {
        val payload = op.payload
        val existing = rows[op.path]
        val row = existing ?: Row(path = op.path)
        row.blobId = payload["blob_id"] as? String
        row.isDir = payload["is_dir"] as? Boolean ?: false
        row.size = (payload["size"] as? Number)?.toLong() ?: 0
        row.encrypted = (payload["encrypted"] as? Number)?.toInt() ?: 1
        row.sensitivity = payload["sensitivity"] as? String ?: "normal"
        row.mtime = (payload["mtime"] as? Number)?.toLong() ?: row.mtime
        row.rev = (existing?.rev ?: 0) + 1
        rows[op.path] = row
        tombstones.remove(op.path)
    }

    private fun deleteRow(op: Journal.Op) {
        val current = rows.remove(op.path) ?: return
        tombstones[op.path] = current.rev + 1
    }

    private fun renameRow(op: Journal.Op) {
        val from = (op.payload["from"] as? String) ?: return
        val source = rows.remove(from) ?: return
        val moved = source.copy(path = op.path, rev = source.rev + 1, tags = source.tags.toMutableList())
        rows[op.path] = moved
        tombstones[from] = source.rev + 1
    }

    private fun bump(path: String) {
        rows[path]?.let { it.rev = it.rev + 1 }
    }
}
