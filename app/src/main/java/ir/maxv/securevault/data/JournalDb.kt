package ir.maxv.securevault.data

import android.database.sqlite.SQLiteDatabase
import ir.maxv.securevault.core.JournalIndex
import ir.maxv.securevault.core.SnapshotCursors
import ir.maxv.securevault.core.VaultPaths
import org.json.JSONObject

/**
 * The SQLite side of applying peer operations.
 *
 * [ir.maxv.securevault.core.JournalIndex] decides *what* a row becomes; this object only loads it
 * from `meta.sqlite` and writes the result back, using the desktop's own DDL (see
 * [JournalStore.ensureSchema]). Keeping the two apart is what lets the rules be tested on the JVM
 * against fixtures produced by the desktop, while these statements are exercised on the phone.
 *
 * The mirror this runs on is a *copy* of the desktop's database, so every write has to tolerate the
 * older schema a snapshot may have: columns are looked up with `PRAGMA table_info` and only the ones
 * that exist are written.
 */
object JournalDb {

    /** Open the local `meta.sqlite` read-write and make sure the journal tables/columns exist. */
    fun open(mirror: LocalMirror): SQLiteDatabase {
        val file = mirror.resolve(VaultPaths.META_DB)
        require(file.isFile) { "meta.sqlite is missing" }
        val db = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        JournalStore.ensureSchema(db)
        return db
    }

    /** Column names of one table (empty when the table does not exist). */
    fun columns(db: SQLiteDatabase, table: String): Set<String> {
        val out = LinkedHashSet<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIndex >= 0) out.add(cursor.getString(nameIndex))
            }
        }
        return out
    }

    private fun hasTable(db: SQLiteDatabase, name: String): Boolean =
        db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
            arrayOf(name),
        ).use { it.moveToFirst() }

    /** Seed the in-memory model with every row, its tags and the tombstones storage knows about. */
    fun load(db: SQLiteDatabase): JournalIndex {
        val index = JournalIndex()
        val files = columns(db, "files")
        val hasRev = files.contains("rev")
        val hasEmoji = files.contains("emoji")
        val sql = buildString {
            append("SELECT logical_path, blob_id, is_dir, size, sensitivity, mtime")
            if (files.contains("encrypted")) append(", encrypted")
            if (hasEmoji) append(", emoji")
            if (hasRev) append(", rev")
            append(" FROM files")
        }
        db.rawQuery(sql, null).use { cursor ->
            fun idx(name: String): Int = cursor.getColumnIndex(name)
            while (cursor.moveToNext()) {
                val path = cursor.getString(idx("logical_path")) ?: continue
                index.putSeed(
                    JournalIndex.Row(
                        path = path,
                        blobId = idx("blob_id").takeIf { it >= 0 && !cursor.isNull(it) }
                            ?.let { cursor.getString(it) },
                        isDir = idx("is_dir").takeIf { it >= 0 }?.let { cursor.getInt(it) != 0 } ?: false,
                        size = idx("size").takeIf { it >= 0 }?.let { cursor.getLong(it) } ?: 0L,
                        sensitivity = idx("sensitivity").takeIf { it >= 0 }
                            ?.let { cursor.getString(it) } ?: "normal",
                        mtime = idx("mtime").takeIf { it >= 0 }?.let { cursor.getLong(it) } ?: 0L,
                        emoji = idx("emoji").takeIf { it >= 0 && !cursor.isNull(it) }
                            ?.let { cursor.getString(it) },
                        rev = idx("rev").takeIf { it >= 0 }?.let { cursor.getInt(it) } ?: 0,
                    )
                )
            }
        }
        if (hasTable(db, "file_tags") && hasTable(db, "tags")) {
            db.rawQuery(
                "SELECT f.logical_path, t.name FROM file_tags ft " +
                    "JOIN tags t ON t.id = ft.tag_id JOIN files f ON f.id = ft.file_id",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val row = index.row(cursor.getString(0) ?: continue) ?: continue
                    row.tags.add(cursor.getString(1) ?: continue)
                }
            }
        }
        if (hasTable(db, "tombstones")) {
            db.rawQuery("SELECT path, rev FROM tombstones", null).use { cursor ->
                while (cursor.moveToNext()) {
                    index.seedTombstone(cursor.getString(0) ?: continue, cursor.getInt(1))
                }
            }
        }
        return index
    }

    private fun fileId(db: SQLiteDatabase, path: String): Long =
        db.rawQuery(
            "SELECT id FROM files WHERE logical_path=? COLLATE NOCASE",
            arrayOf(path),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else -1L }

    /**
     * Write one *applied* operation back into the database.
     *
     * The row values come from the model, not from the op, so the revision the row ends up with is
     * exactly the one the next operation is compared against (the desktop does the same in
     * `journal._bump`).
     */
    fun persist(db: SQLiteDatabase, index: JournalIndex, op: JSONObject) {
        val kind = op.optString("kind")
        val path = op.optString("path")
        val client = op.optString("client")
        when (kind) {
            "delete" -> deletePath(db, path)
            "rename" -> {
                val from = op.optJSONObject("payload")?.optString("from").orEmpty()
                if (from.isNotEmpty()) movePath(db, from, path)
            }
            "learning" -> writeLearning(db, path, op.optJSONObject("payload"))
            "rel" -> writeRelations(db, path, op.optJSONObject("payload"))
            "icon" -> writeIcon(db, path, op.optJSONObject("payload"))
        }
        index.row(path)?.let { row -> writeRow(db, row, client, writeTagsWanted = kind == "tag") }
    }

    private fun writeRow(
        db: SQLiteDatabase,
        row: JournalIndex.Row,
        client: String,
        writeTagsWanted: Boolean = false,
    ) {
        val files = columns(db, "files")
        val values = LinkedHashMap<String, Any?>()
        values["blob_id"] = row.blobId
        if (files.contains("is_dir")) values["is_dir"] = if (row.isDir) 1 else 0
        if (files.contains("size")) values["size"] = row.size
        if (files.contains("encrypted")) values["encrypted"] = row.encrypted
        if (files.contains("sensitivity")) values["sensitivity"] = row.sensitivity
        if (files.contains("mtime")) values["mtime"] = row.mtime
        if (files.contains("emoji")) values["emoji"] = row.emoji
        if (files.contains("rev")) values["rev"] = row.rev
        if (files.contains("last_writer")) values["last_writer"] = client
        values["logical_path"] = row.path

        val existing = fileId(db, row.path)
        if (existing >= 0) {
            val assignments = values.keys.filter { it != "logical_path" }
            if (assignments.isNotEmpty()) {
                db.execSQL(
                    "UPDATE files SET " + assignments.joinToString(", ") { "$it=?" } +
                        " WHERE logical_path=? COLLATE NOCASE",
                    (assignments.map { values[it] } + row.path).toTypedArray(),
                )
            }
        } else {
            // `mtime` and `created` have no default in the desktop's DDL; a row without them is refused.
            if (files.contains("mtime")) values["mtime"] = row.mtime
            if (files.contains("created")) values["created"] = System.currentTimeMillis()
            if (files.contains("source")) values["source"] = "sync"
            val names = values.keys.toList()
            db.execSQL(
                "INSERT INTO files(" + names.joinToString(", ") + ") VALUES(" +
                    names.joinToString(", ") { "?" } + ")",
                names.map { values[it] }.toTypedArray(),
            )
        }
        if (writeTagsWanted) writeTags(db, row)
    }

    private fun writeTags(db: SQLiteDatabase, row: JournalIndex.Row) {
        val id = fileId(db, row.path)
        if (id < 0) return
        db.execSQL("DELETE FROM file_tags WHERE file_id=?", arrayOf(id))
        for (name in row.tags) {
            db.execSQL("INSERT OR IGNORE INTO tags(name) VALUES(?)", arrayOf(name))
            val tagId = db.rawQuery("SELECT id FROM tags WHERE name=?", arrayOf(name))
                .use { if (it.moveToFirst()) it.getLong(0) else -1L }
            if (tagId >= 0) {
                db.execSQL(
                    "INSERT OR IGNORE INTO file_tags(file_id, tag_id) VALUES(?,?)",
                    arrayOf(id, tagId),
                )
            }
        }
    }

    private fun movePath(db: SQLiteDatabase, from: String, to: String) {
        val id = fileId(db, from)
        if (id < 0) return
        db.execSQL(
            "UPDATE files SET logical_path=? WHERE id=?",
            arrayOf(to, id),
        )
        // An edge target is a path, so a move has to travel through the relations too — the same
        // two statements as the desktop's `Index.move` (a dead target is an edge nobody sees).
        if (hasTable(db, "relations")) {
            db.execSQL(
                "UPDATE OR REPLACE relations SET target=? WHERE target=? COLLATE NOCASE",
                arrayOf(to, from),
            )
            db.execSQL(
                "UPDATE OR REPLACE relations SET target=?||substr(target,?) " +
                    "WHERE substr(target,1,?)=? COLLATE NOCASE",
                arrayOf<Any>(to, from.length + 1, from.length + 1, "$from/"),
            )
        }
    }

    /** Remove a row (and a folder's children), keeping the tags/learning/relations rows consistent. */
    private fun deletePath(db: SQLiteDatabase, path: String) {
        if (path.isEmpty()) return
        val ids = ArrayList<Long>()
        db.rawQuery(
            "SELECT id FROM files WHERE logical_path=? COLLATE NOCASE OR logical_path LIKE ? ESCAPE '\\'",
            arrayOf(path, path.replace("\\", "\\\\").replace("%", "\\%") + "/%"),
        ).use { cursor -> while (cursor.moveToNext()) ids.add(cursor.getLong(0)) }
        for (id in ids) {
            if (hasTable(db, "file_tags")) {
                db.execSQL("DELETE FROM file_tags WHERE file_id=?", arrayOf(id))
            }
            if (hasTable(db, "learning")) {
                db.execSQL("DELETE FROM learning WHERE file_id=?", arrayOf(id))
            }
            if (hasTable(db, "relations")) {
                db.execSQL("DELETE FROM relations WHERE src_id=?", arrayOf(id))
            }
        }
        if (hasTable(db, "relations")) {
            // Edges *into* a deleted path dangle forever otherwise (desktop `Index.delete_file`).
            db.execSQL(
                "DELETE FROM relations WHERE target=? COLLATE NOCASE OR target LIKE ? ESCAPE '\\'",
                arrayOf(path, path.replace("\\", "\\\\").replace("%", "\\%") + "/%"),
            )
        }
        db.execSQL(
            "DELETE FROM files WHERE logical_path=? COLLATE NOCASE OR logical_path LIKE ? ESCAPE '\\'",
            arrayOf(path, path.replace("\\", "\\\\").replace("%", "\\%") + "/%"),
        )
    }

    /** Replace a note's outgoing fields from a `rel` op's payload (desktop `Index.set_relations`). */
    private fun writeRelations(db: SQLiteDatabase, path: String, payload: JSONObject?) {
        if (payload == null || !hasTable(db, "relations")) return
        val id = fileId(db, path)
        if (id < 0) return
        db.execSQL("DELETE FROM relations WHERE src_id=?", arrayOf(id))
        val rows = payload.optJSONArray("relations") ?: return
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val label = row.optString("label").trim()
            val target = row.optString("target").trim()
            val value = row.optString("value").trim()
            if (label.isEmpty() || (target.isEmpty() && value.isEmpty())) continue
            db.execSQL(
                "INSERT OR IGNORE INTO relations(src_id, label, target, value) VALUES(?,?,?,?)",
                arrayOf(id, label, target, value),
            )
        }
    }

    /** Store or clear a file's custom icon from an `icon` op's payload (desktop `Index.set_icon`). */
    private fun writeIcon(db: SQLiteDatabase, path: String, payload: JSONObject?) {
        if (payload == null || !columns(db, "files").contains("icon")) return
        val icon = if (payload.isNull("icon")) null else payload.optString("icon").takeIf { it.isNotEmpty() }
        db.execSQL(
            "UPDATE files SET icon=? WHERE logical_path=? COLLATE NOCASE",
            arrayOf<Any?>(icon, path),
        )
    }

    private fun writeLearning(db: SQLiteDatabase, path: String, payload: JSONObject?) {
        if (!hasTable(db, "learning") || payload == null) return
        val id = fileId(db, path)
        if (id < 0) return
        if (payload.optBoolean("removed", false)) {
            db.execSQL("DELETE FROM learning WHERE file_id=?", arrayOf(id))
            return
        }
        db.execSQL(
            "INSERT OR REPLACE INTO learning(file_id, stage, due, started, seen) VALUES(?,?,?,?,?)",
            arrayOf(
                id,
                payload.optInt("stage", 0),
                payload.optLong("due", 0L),
                payload.optLong("started", 0L),
                payload.optInt("seen", 0),
            ),
        )
    }

    /**
     * Put a file's content fields back from the `put` op that created them.
     *
     * Used only to repair a row a metadata op blanked before this build: the op was already applied
     * (its ledger entry stays), so the revision is left exactly where it is and only the columns the
     * `put` payload carries are rewritten. Returns true when the row was touched.
     */
    fun repairRow(db: SQLiteDatabase, path: String, payload: JSONObject): Boolean {
        val blobId = payload.optString("blob_id").takeIf { it.isNotEmpty() } ?: return false
        val files = columns(db, "files")
        val values = LinkedHashMap<String, Any?>()
        values["blob_id"] = blobId
        if (files.contains("size")) values["size"] = payload.optLong("size", 0L)
        if (files.contains("encrypted")) values["encrypted"] = payload.optInt("encrypted", 1)
        if (files.contains("sensitivity")) {
            values["sensitivity"] = payload.optString("sensitivity", "normal")
        }
        val mtime = payload.optLong("mtime", 0L)
        if (mtime > 0 && files.contains("mtime")) values["mtime"] = mtime
        val assignments = values.keys.toList()
        db.execSQL(
            "UPDATE files SET " + assignments.joinToString(", ") { "$it=?" } +
                " WHERE logical_path=? COLLATE NOCASE",
            (assignments.map { values[it] } + path).toTypedArray(),
        )
        return true
    }

    /** Store a conflict row for the user, leaving the index untouched (the desktop's shape). */    fun conflict(db: SQLiteDatabase, op: JSONObject, currentRev: Int) {
        db.execSQL(
            "INSERT INTO conflicts(path, kind, mine, theirs, their_client, my_rev, their_rev, " +
                "created, resolved, their_json) VALUES(?,?,?,?,?,?,?,?,0,?)",
            arrayOf(
                op.optString("path"),
                op.optString("kind"),
                null,
                op.optString("op_id"),
                op.optString("client"),
                currentRev,
                op.optInt("rev", 0),
                System.currentTimeMillis(),
                op.toString(),
            ),
        )
    }

    /**
     * Record that everything a snapshot already contains has been seen here.
     *
     * A snapshot is the desktop's own `meta.sqlite`: its `journal_out` holds every op it had already
     * published (so they are inside the snapshot), and its `journal_in` holds the peer ops it had
     * applied. Seeding the pull cursor from it is what makes a freshly downloaded snapshot "current"
     * instead of replaying thousands of operations that produced it.
     */
    fun seedSnapshotCursors(db: SQLiteDatabase): Int {
        // `journal_out` does not store the client as a column — it lives inside the op JSON, and a
        // `GROUP BY client` over that table is a "no such column" error, not a cursor. Read the JSON
        // and group it in Kotlin ([SnapshotCursors]).
        val ops = ArrayList<String>()
        db.rawQuery("SELECT json FROM journal_out WHERE published=1", null).use { cursor ->
            while (cursor.moveToNext()) cursor.getString(0)?.let { ops.add(it) }
        }
        val at = System.currentTimeMillis()
        for ((client, seq) in SnapshotCursors.cursors(ops)) {
            db.execSQL(
                "INSERT OR IGNORE INTO journal_in(op_id, client, seq, ts, applied, at) VALUES(?,?,?,?,?,?)",
                arrayOf("snapshot:$client", client, seq, 0L, 1, at),
            )
        }
        return db.rawQuery("SELECT COUNT(*) FROM journal_in", null).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    /** How many peer operations this device has already handled (0 for a fresh snapshot). */
    fun journalSeen(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT COUNT(*) FROM journal_in", null).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }

    /** True when this device has queued operations the bucket has not accepted yet. */
    fun unpublished(db: SQLiteDatabase): Int =
        db.rawQuery("SELECT COUNT(*) FROM journal_out WHERE published=0", null).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
}
