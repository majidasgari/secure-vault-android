package ir.maxv.securevault.core

import org.json.JSONObject

/**
 * Where the pull of a freshly adopted snapshot has to start for every peer.
 *
 * A snapshot is the desktop's own `meta.sqlite`, and its `journal_out` holds every operation that is
 * already baked into the index. Those rows carry the client *inside the op JSON* — the table itself
 * has no `client` column (see `secure-vault` `core/index.py`, `journal_out`), so this cannot be a
 * `GROUP BY client` over a column that does not exist. Parsing the JSON here also keeps the rule
 * testable on the JVM, away from `android.database`.
 */
object SnapshotCursors {

    /**
     * Highest published sequence number per client.
     *
     * Rows whose JSON is unreadable or carries no `client` are skipped: they cannot be attributed to
     * a stream, and guessing would either replay operations or hide a real gap.
     */
    fun cursors(publishedOps: Iterable<String>): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for (raw in publishedOps) {
            val op = try {
                JSONObject(raw)
            } catch (e: Exception) {
                continue
            }
            val client = op.optString("client", "")
            if (client.isEmpty()) continue
            val seq = op.optInt("seq", 0)
            if (seq <= 0) continue
            val known = out[client] ?: 0
            if (seq > known) out[client] = seq
        }
        return out
    }
}
