package ir.maxv.securevault.data

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import ir.maxv.securevault.core.Graph
import ir.maxv.securevault.core.GraphBatch
import ir.maxv.securevault.core.GraphEdge
import ir.maxv.securevault.core.GraphNode
import ir.maxv.securevault.core.Labels
import ir.maxv.securevault.core.Learning
import ir.maxv.securevault.core.LearningState
import ir.maxv.securevault.core.RelationField
import ir.maxv.securevault.core.RelationsView
import ir.maxv.securevault.core.VaultPaths
import ir.maxv.securevault.core.VaultSql
import java.io.File
import java.text.Collator
import java.util.Locale

/** One row of `meta.sqlite.files`. */
data class VaultRow(
    val id: Long,
    val path: String,
    val blobId: String?,
    val isDir: Boolean,
    val size: Long,
    val sensitivity: String,
    val mtime: Long,
    /** The vault's emoji label for this path (plaintext metadata, `null` on an older mirror). */
    val emoji: String? = null,
) {
    val name: String get() = VaultPaths.nameOf(path)
    val title: String get() = if (isDir) name else VaultPaths.titleOf(path)
    val isSecret: Boolean get() = sensitivity != "normal"

    /** What the lists show: the emoji label in front of the name, when the vault has one. */
    val label: String get() = Labels.withEmoji(title, emoji)
}

/**
 * Read the browser bookmarks and history from the decrypted content store.
 *
 * A broken or older store must not take the whole screen down with it, so any SQLite failure is
 * reported as one short warning and answered with empty lists. A store that simply lacks the two
 * tables (an older snapshot) is already handled by the reader itself.
 */
fun loadBrowser(db: SQLiteDatabase): BrowserData = try {
    loadBrowser(AndroidBrowserSource(db))
} catch (e: Exception) {
    Log.w("SecureVault", "browser: store read failed (${e.javaClass.simpleName})")
    BrowserData(emptyList(), emptyList())
}

/** The Android side of [BrowserSqlSource]: one raw query, rows keyed by their column names. */
private class AndroidBrowserSource(private val db: SQLiteDatabase) : BrowserSqlSource {
    override fun query(sql: String, args: Array<String>?): List<Map<String, Any?>> {
        val rows = ArrayList<Map<String, Any?>>()
        db.rawQuery(sql, args).use { cursor ->
            val names = cursor.columnNames
            while (cursor.moveToNext()) {
                val row = HashMap<String, Any?>(names.size)
                for (index in names.indices) {
                    row[names[index]] = when (cursor.getType(index)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
                        Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(index)
                        else -> cursor.getString(index)
                    }
                }
                rows.add(row)
            }
        }
        return rows
    }
}

/** A folder's or file's note (stored inside the encrypted `secure.store`). */
typealias NoteMap = Map<String, String>

/** One note in the learning cycle, with the row it belongs to. */
data class LearningCard(val row: VaultRow, val state: LearningState) {
    val stage: Int get() = state.stage
    val due: Long get() = state.due
}

/** The split the learning screen shows: what is due now, and what is still ahead. */
data class LearningView(val due: List<LearningCard>, val ahead: List<LearningCard>) {
    val dueCount: Int get() = due.size
    val total: Int get() = due.size + ahead.size
}

/** One row of `meta.sqlite.relations` (a note's infobox field; a non-empty [target] is also an edge). */
data class RelationRow(val src: String, val label: String, val target: String, val value: String)

/**
 * The plaintext metadata index (`meta.sqlite`) plus the notes out of the decrypted content
 * store, held in memory.
 *
 * The whole table is ~2.8k rows for Max's vault, so loading it once per unlock is simpler and
 * far more robust than building `LIKE` queries over paths that contain `_` (a LIKE wildcard)
 * and every Persian letter.
 */
class VaultIndex(
    val rows: List<VaultRow>,
    val tags: Map<Long, List<String>>,
    val folderNotes: NoteMap,
    val fileNotes: Map<Long, String>,
    /** `meta.sqlite.learning` by file id; empty on a mirror pushed before the cycle existed. */
    val learning: Map<Long, LearningState> = emptyMap(),
    /** `meta.sqlite.relations`, keyed by the source note's path; empty on an older mirror. */
    val relations: List<RelationRow> = emptyList(),
) {

    private val byPath: Map<String, VaultRow> = rows.associateBy { it.path }

    private val byId: Map<Long, VaultRow> = rows.associateBy { it.id }

    private val childrenMap: Map<String, List<VaultRow>> = rows
        .filter { !it.isDir }
        .groupBy { VaultPaths.parentOf(it.path) }
        .toMutableMap()
        .apply {
            rows.filter { it.isDir }.groupBy { VaultPaths.parentOf(it.path) }
                .forEach { (parent, dirs) -> merge(parent, dirs) { a, b -> a + b } }
        }

    private val collator: Collator = try {
        Collator.getInstance(Locale("fa", "IR"))
    } catch (e: Exception) {
        Collator.getInstance()
    }

    val fileCount: Int = rows.count { !it.isDir }

    val folderCount: Int = rows.count { it.isDir }

    fun row(id: Long): VaultRow? = byId[id]

    fun row(path: String): VaultRow? = byPath[VaultPaths.normalize(path)]

    fun folderNote(path: String): String? = folderNotes[VaultPaths.normalize(path)]

    fun fileNote(id: Long): String? = fileNotes[id]

    fun tagsOf(id: Long): List<String> = tags[id].orEmpty()

    /** Children of a folder: folders first, then notes, each name-sorted with a Persian collator. */
    fun children(folder: String): List<VaultRow> {
        val key = VaultPaths.normalize(folder)
        val list = childrenMap[key].orEmpty()
        val comparator = Comparator<VaultRow> { a, b ->
            val byName = collator.compare(a.name, b.name)
            if (byName != 0) byName else a.name.compareTo(b.name)
        }
        val dirs = list.filter { it.isDir }.sortedWith(comparator)
        val files = list.filter { !it.isDir }.sortedWith(comparator)
        return dirs + files
    }

    /**
     * The learning cycle split into what is due now and what is still ahead.
     *
     * A learning row whose note is missing from the mirror is skipped rather than shown as a blank
     * line — the metadata and the rows come from the same file, so that only happens mid-download.
     */
    fun learningCards(now: Long = System.currentTimeMillis()): LearningView {
        val cards = learning.mapNotNull { (id, state) ->
            val row = byId[id] ?: return@mapNotNull null
            if (row.isDir) null else LearningCard(row, state)
        }
        return LearningView(
            due = cards.filter { Learning.isDue(it.due, now) }.sortedBy { it.due },
            ahead = cards.filter { it.due > now }.sortedBy { it.due },
        )
    }

    fun folderCount(folder: String): Int = children(folder).count { it.isDir }

    fun fileCountIn(folder: String): Int = children(folder).count { !it.isDir }

    /**
     * A note's fields in both directions (the desktop `Index.relations_of`): [RelationsView.out]
     * keeps every row of this note — a link resolves to its target note, a plain value has no
     * target — and [RelationsView.incoming] is the links other notes make to this path.
     */
    fun relationsOf(path: String): RelationsView {
        val key = VaultPaths.normalize(path)
        val out = relations.asSequence()
            .filter { it.src.equals(key, ignoreCase = true) }
            .sortedWith(compareBy({ it.label.lowercase() }, { it.target.lowercase() }, { it.value.lowercase() }))
            .map { row ->
                val target = row.target.takeIf { it.isNotEmpty() }
                    ?.let { byPath[it] }?.takeIf { !it.isDir }
                RelationField(
                    label = row.label,
                    value = row.value,
                    target = target?.path.orEmpty(),
                    emoji = target?.emoji,
                )
            }
            .toList()
        val incoming = relations.asSequence()
            .filter { it.target.isNotEmpty() && it.target.equals(key, ignoreCase = true) }
            .mapNotNull { row ->
                val source = byPath[row.src]?.takeIf { !it.isDir } ?: return@mapNotNull null
                RelationField(row.label, row.value, source.path, source.emoji)
            }
            .sortedBy { it.target.lowercase() }
            .toList()
        return RelationsView(out, incoming)
    }

    /** The whole knowledge graph, or the next page of it when [seeds] or [exclude] are given. */
    fun graphBatch(
        limit: Int = Graph.BATCH_SIZE,
        seeds: Collection<String>? = null,
        exclude: Collection<String>? = null,
    ): GraphBatch {
        val data = graphData
        return Graph.batch(data.first, data.second, limit, seeds, exclude)
    }

    /**
     * Every live edge and the notes on its two ends (desktop `Index.graph`): a row whose target is
     * empty is a text field, and a row naming a note the vault no longer has is dead, so neither
     * becomes an edge. Built once per index and cached.
     */
    private val graphData: Pair<List<GraphNode>, List<GraphEdge>> by lazy {
        val edges = ArrayList<GraphEdge>()
        val emojis = HashMap<String, String?>()
        val degrees = HashMap<String, Int>()
        for (row in relations) {
            if (row.target.isEmpty()) continue
            val source = byPath[row.src]?.takeIf { !it.isDir } ?: continue
            val target = byPath[row.target]?.takeIf { !it.isDir } ?: continue
            edges.add(GraphEdge(source.path, target.path, row.label))
            for (node in listOf(source, target)) {
                degrees[node.path] = (degrees[node.path] ?: 0) + 1
                emojis.putIfAbsent(node.path, node.emoji)
            }
        }
        val nodes = emojis.map { (path, emoji) ->
            val folder = VaultPaths.parentOf(path)
            GraphNode(
                path = path,
                name = VaultPaths.titleOf(path),
                emoji = emoji,
                type = if (folder.isEmpty()) "" else VaultPaths.nameOf(folder),
                degree = degrees[path] ?: 0,
            )
        }
        nodes to edges
    }

    /** Every note-like file that can be read as text (search corpus / prefetch candidates). */
    fun textFiles(maxBytes: Long? = null): List<VaultRow> = rows.filter { row ->
        !row.isDir && row.sensitivity == "normal" && row.blobId != null &&
            VaultPaths.isTextLike(row.path) &&
            (maxBytes == null || row.size <= maxBytes)
    }

    /** Every normal blob (used by "download everything"). */
    fun normalFiles(): List<VaultRow> = rows.filter { !it.isDir && it.sensitivity == "normal" && it.blobId != null }

    fun childrenCountRecursive(folder: String): Int {
        val prefix = VaultPaths.normalize(folder)
        return rows.count { row ->
            row.path.startsWith(if (prefix.isEmpty()) "" else "$prefix/") &&
                row.path != prefix
        }
    }

    companion object {
        private const val TAG = "SecureVault"

        /** Read a metadata database. The caller owns the connection. */
        fun load(db: SQLiteDatabase): VaultIndex {
            val rows = ArrayList<VaultRow>()
            // The mirror's schema is whatever the desktop pushed, so the query is built from the
            // columns that actually exist (see VaultSql) instead of failing on a missing one.
            val cols = columns(db, "files")
            require(VaultSql.hasUsableKey(cols)) { VaultSql.unusableKeyMessage(cols) }
            Log.i(TAG, "meta files columns: " + cols.sorted().joinToString(", "))
            try {
                readRows(db, VaultSql.filesSelect(cols), rows)
            } catch (e: Exception) {
                // A WITHOUT ROWID table has no rowid to stand in for a missing id.
                Log.w(TAG, "files select failed, retrying with literals: ${e.message}")
                rows.clear()
                readRows(db, VaultSql.filesSelectWithoutRowId(cols), rows)
            }
            val tags = HashMap<Long, MutableList<String>>()
            try {
                db.rawQuery(
                    "SELECT ft.file_id, t.name FROM file_tags ft JOIN tags t ON t.id = ft.tag_id",
                    null,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        tags.getOrPut(cursor.getLong(0)) { ArrayList() }.add(cursor.getString(1) ?: "")
                    }
                }
            } catch (e: Exception) {
                // tags are optional metadata
            }
            val learning = HashMap<Long, LearningState>()
            try {
                db.rawQuery("SELECT file_id, stage, due FROM learning", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        learning[cursor.getLong(0)] = LearningState(cursor.getInt(1), cursor.getLong(2))
                    }
                }
            } catch (e: Exception) {
                // The mirror was pushed before the learning cycle existed: nothing is scheduled.
            }
            val relations = ArrayList<RelationRow>()
            try {
                val paths = rows.associate { it.id to it.path }
                db.rawQuery("SELECT src_id, label, target, value FROM relations", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val src = paths[cursor.getLong(0)] ?: continue
                        relations.add(
                            RelationRow(
                                src = src,
                                label = cursor.getString(1) ?: "",
                                target = cursor.getString(2) ?: "",
                                value = cursor.getString(3) ?: "",
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                // An older mirror has no relations table: the knowledge graph is empty.
            }
            return VaultIndex(rows, tags, emptyMap(), emptyMap(), learning, relations)
        }

        /** Notes live in the decrypted content store (`secure.store`). */
        fun loadNotes(store: SQLiteDatabase): Pair<NoteMap, Map<Long, String>> {
            val folderNotes = HashMap<String, String>()
            try {
                store.rawQuery("SELECT folder_path, note_text FROM folder_notes", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        folderNotes[VaultPaths.normalize(cursor.getString(0) ?: "")] = cursor.getString(1) ?: ""
                    }
                }
            } catch (e: Exception) {
                // an older store may not have the table
            }
            val fileNotes = HashMap<Long, String>()
            try {
                store.rawQuery("SELECT file_id, note_text FROM file_notes", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        fileNotes[cursor.getLong(0)] = cursor.getString(1) ?: ""
                    }
                }
            } catch (e: Exception) {
                // ditto
            }
            return folderNotes to fileNotes
        }

        /** Copy a database file into a writable working directory before opening it. */
        fun workingCopy(source: File, workDir: File, name: String): File {
            workDir.mkdirs()
            val target = File(workDir, name)
            if (target.exists()) target.delete()
            source.copyTo(target, overwrite = true)
            // A stale WAL from a previous run would shadow the fresh copy.
            File(workDir, "$name-wal").delete()
            File(workDir, "$name-shm").delete()
            return target
        }

        /** Read `files` rows into `into`, in the order VaultSql.FILE_COLUMNS lists them. */
        private fun readRows(db: SQLiteDatabase, sql: String, into: MutableList<VaultRow>) {
            db.rawQuery(sql, null).use { cursor ->
                while (cursor.moveToNext()) {
                    into.add(
                        VaultRow(
                            id = cursor.getLong(0),
                            path = cursor.getString(1) ?: "",
                            blobId = cursor.getString(2),
                            isDir = cursor.getInt(3) != 0,
                            size = cursor.getLong(4),
                            sensitivity = cursor.getString(5) ?: "normal",
                            mtime = cursor.getLong(6),
                            emoji = cursor.getString(7),
                        )
                    )
                }
            }
        }

        /** Columns of a table — used to stay compatible with an older mirror's schema. */
        fun columns(db: SQLiteDatabase, table: String): Set<String> {
            val names = HashSet<String>()
            try {
                db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        names.add(cursor.getString(1) ?: "")
                    }
                }
            } catch (e: Exception) {
                // Unreadable schema: the caller falls back to the columns it knows.
            }
            return names
        }
    }
}
