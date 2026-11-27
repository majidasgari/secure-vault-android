package ir.maxv.securevault

import ir.maxv.securevault.core.SnapshotCursors
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A snapshot's `journal_out` must seed one cursor per peer, from the client stored *inside* the op
 * JSON — the table has no `client` column.
 *
 * Regression: the seed used to be a `GROUP BY client` over `journal_out`, which SQLite rejects with
 * "no such column: client", so every sync of a freshly adopted snapshot failed.
 */
class SnapshotCursorsTest {

    private fun op(client: String, seq: Int): JSONObject = JSONObject()
        .put("op_id", "$client-%06d".format(seq))
        .put("client", client)
        .put("seq", seq)
        .put("kind", "put")
        .put("path", "/notes/$seq.md")
        .put("base_rev", 0)
        .put("rev", seq)
        .put("payload", JSONObject())

    @Test
    fun `the cursor of each client is its highest sequence number`() {
        val cursors = SnapshotCursors.cursors(
            listOf(
                op("desktop0", 1).toString(),
                op("phone01", 2).toString(),
                op("desktop0", 3).toString(),
                op("desktop0", 2).toString(),
                op("phone01", 7).toString(),
            )
        )
        assertEquals(mapOf("desktop0" to 3, "phone01" to 7), cursors)
    }

    @Test
    fun `a row that names no client is not attributed to one`() {
        val anonymous = op("x", 4).apply { remove("client") }.toString()
        val withEmpty = op("x", 5).put("client", "").toString()
        val cursors = SnapshotCursors.cursors(
            listOf(anonymous, withEmpty, "not json at all", op("peer42", 9).toString())
        )
        assertEquals(mapOf("peer42" to 9), cursors)
    }

    @Test
    fun `an empty snapshot has no cursors`() {
        assertTrue(SnapshotCursors.cursors(emptyList()).isEmpty())
    }
}
