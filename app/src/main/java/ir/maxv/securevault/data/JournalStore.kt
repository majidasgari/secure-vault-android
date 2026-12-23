package ir.maxv.securevault.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import ir.maxv.securevault.core.Journal
import org.json.JSONObject
import java.security.SecureRandom

/**
 * The journal tables the phone writes into, with the desktop's own DDL.
 *
 * The phone's `meta.sqlite` starts life as whatever the desktop pushed, so these tables may not exist
 * yet; [ensureSchema] creates exactly what `src/vault/core/index.py` creates (same names, same columns)
 * so a mirror that travels in either direction stays readable by both.
 */
object JournalStore {

    private const val PREFS = "securevault.journal"

    /** Create the v5 tables and columns if the mirror predates them. Idempotent. */
    fun ensureSchema(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS journal_out(
              seq INTEGER PRIMARY KEY AUTOINCREMENT,
              op_id TEXT NOT NULL UNIQUE,
              created INTEGER NOT NULL,
              json TEXT NOT NULL,
              published INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_journal_out_unpublished ON journal_out(published, seq)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS journal_in(
              op_id TEXT PRIMARY KEY,
              client TEXT NOT NULL,
              seq INTEGER NOT NULL,
              ts INTEGER NOT NULL,
              applied INTEGER NOT NULL,
              at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_journal_in_client ON journal_in(client, seq)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS conflicts(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              path TEXT NOT NULL,
              kind TEXT NOT NULL,
              mine TEXT,
              theirs TEXT NOT NULL,
              their_client TEXT NOT NULL,
              my_rev INTEGER NOT NULL,
              their_rev INTEGER NOT NULL,
              created INTEGER NOT NULL,
              resolved INTEGER NOT NULL DEFAULT 0,
              their_json TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_conflicts_open ON conflicts(resolved, id)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS tombstones(
              path TEXT PRIMARY KEY COLLATE NOCASE,
              rev INTEGER NOT NULL,
              writer TEXT,
              at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        addColumn(db, "files", "rev", "INTEGER NOT NULL DEFAULT 0")
        addColumn(db, "files", "last_writer", "TEXT")
        addColumn(db, "files", "icon", "TEXT")
        // The desktop's relations DDL (src/vault/core/index.py): a snapshot pushed before the
        // knowledge graph existed has no such table, and a `rel` op still has to land somewhere.
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS relations(
              id INTEGER PRIMARY KEY,
              src_id INTEGER NOT NULL REFERENCES files(id) ON DELETE CASCADE,
              label TEXT NOT NULL,
              target TEXT NOT NULL COLLATE NOCASE DEFAULT '',
              value TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_relations_edge ON relations(src_id, label, target, value)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_relations_target ON relations(target)")
    }

    private fun addColumn(db: SQLiteDatabase, table: String, column: String, type: String) {
        val present = try {
            db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
                var found = false
                while (cursor.moveToNext()) if (cursor.getString(1) == column) found = true
                found
            }
        } catch (e: Exception) {
            true // cannot tell: leave the table alone rather than risk a destructive migration
        }
        if (!present) db.execSQL("ALTER TABLE $table ADD COLUMN $column $type")
    }

    /**
     * This install's id for this vault — stable across restarts (it is the `client` field of every op,
     * and a changing id would read as a second device).
     */
    fun clientId(context: Context, vaultId: String): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "client.$vaultId"
        prefs.getString(key, null)?.let { return it }
        val random = SecureRandom()
        val bytes = ByteArray(6)
        random.nextBytes(bytes)
        val id = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(key, id).apply()
        return id
    }

    /**
     * The next sequence number *of one client's own stream*.
     *
     * Sequence numbers are per client (`docs/SYNC.md` §11), and a phone that adopted a reader
     * snapshot holds the desktop's rows in this same table. Numbering from `MAX(seq)` over all of
     * them would start this device's stream at 7217 with a hole the peer refuses to cross, so the
     * rows are filtered by the op id's client prefix.
     */
    fun nextSeq(db: SQLiteDatabase, client: String): Int =
        db.rawQuery(
            "SELECT COALESCE(MAX(seq),0)+1 AS n FROM journal_out WHERE op_id LIKE ?",
            arrayOf("$client-%"),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 1
        }

    /** The current revision of a path (0 when the mirror predates revisions). */
    fun currentRev(db: SQLiteDatabase, path: String): Int =
        db.rawQuery("SELECT rev FROM files WHERE logical_path=? COLLATE NOCASE", arrayOf(path)).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    /**
     * Queue one operation for upload and return it.
     *
     * The JSON is the desktop's op shape verbatim (`op_id`, `client`, `seq`, `ts`, `kind`, `path`,
     * `base_rev`, `rev`, `payload`); the peer parses it with `journal.apply`.
     */
    fun record(
        db: SQLiteDatabase,
        client: String,
        kind: String,
        path: String,
        baseRev: Int,
        rev: Int,
        payload: Map<String, Any?>,
    ): JSONObject {
        val seq = nextSeq(db, client)
        val op = JSONObject()
        op.put("op_id", "$client-%06d".format(seq))
        op.put("client", client)
        op.put("seq", seq)
        op.put("ts", System.currentTimeMillis())
        op.put("kind", kind)
        op.put("path", path)
        op.put("base_rev", baseRev)
        op.put("rev", rev)
        op.put("payload", JSONObject(payload))
        db.execSQL(
            "INSERT INTO journal_out(op_id, created, json, published) VALUES(?,?,?,0)",
            arrayOf(op.getString("op_id"), op.getLong("ts"), op.toString()),
        )
        return op
    }

    /** Unpublished operations, oldest first — what a push sends. */
    fun pending(db: SQLiteDatabase, limit: Int = 200): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        db.rawQuery(
            "SELECT json FROM journal_out WHERE published=0 ORDER BY seq LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) out.add(JSONObject(cursor.getString(0)))
        }
        return out
    }

    /** Mark operations as accepted by the bucket (called only after the PUT succeeded). */
    fun markPublished(db: SQLiteDatabase, opIds: Collection<String>) {
        if (opIds.isEmpty()) return
        val placeholders = opIds.joinToString(",") { "?" }
        db.execSQL(
            "UPDATE journal_out SET published=1 WHERE op_id IN ($placeholders)",
            opIds.toTypedArray(),
        )
    }

    /** Operations that arrived from a peer and have been applied (the cursor source). */
    fun appliedThrough(db: SQLiteDatabase, client: String): Int =
        db.rawQuery(
            "SELECT COALESCE(MAX(seq),0) AS n FROM journal_in WHERE client=?",
            arrayOf(client),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    /** How many conflicts still need an answer. */
    fun openConflicts(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT COUNT(*) FROM conflicts WHERE resolved=0", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    /** Ledger entry for an applied peer operation, so it is never applied twice. */
    fun ledger(db: SQLiteDatabase, op: Journal.Op) {
        db.execSQL(
            "INSERT OR IGNORE INTO journal_in(op_id, client, seq, ts, applied, at) VALUES(?,?,?,?,?,?)",
            arrayOf(op.opId, op.client, op.seq, 0L, 1, System.currentTimeMillis()),
        )
    }
}
