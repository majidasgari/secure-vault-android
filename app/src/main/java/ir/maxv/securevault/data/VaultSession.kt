package ir.maxv.securevault.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import ir.maxv.securevault.core.Blob
import ir.maxv.securevault.core.AutofillMatch
import ir.maxv.securevault.core.Credentials
import ir.maxv.securevault.core.CredentialMatch
import ir.maxv.securevault.core.LiteralHit
import ir.maxv.securevault.core.LiteralSearch
import ir.maxv.securevault.core.Learning
import ir.maxv.securevault.core.LearningAction
import ir.maxv.securevault.core.LearningChange
import ir.maxv.securevault.core.SearchScope
import ir.maxv.securevault.core.TamperDetected
import ir.maxv.securevault.core.VaultMeta
import ir.maxv.securevault.core.VaultPaths
import java.io.File

/** One note as the UI needs it. */
data class NoteContent(
    val row: VaultRow,
    val text: String,
    val note: String?,
    val tags: List<String>,
)

/** One search hit group (a note with its matches). */
data class SearchResult(
    val row: VaultRow,
    val title: String,
    val hits: List<LiteralHit>,
    val snippet: String,
    val snippetMatchStart: Int,
    /** True when only the file's title matched: its body was never searched (secret, or not text). */
    val titleOnly: Boolean = false,
    /**
     * For a credential found by its fields (user name, site, address…): which fields matched.
     * Always empty for a body hit, and never contains the value that matched.
     */
    val matchedFields: List<String> = emptyList(),
)

/** Outcome of a literal search run. */
data class SearchOutcome(
    val query: String,
    val results: List<SearchResult>,
    val scanned: Int,
    val notDownloaded: Int,
    val elapsedMs: Long,
    /** How many of [results] came from a title match alone. */
    val titleOnly: Int = 0,
    /** Whether the run itself was the "titles only" mode. */
    val titlesOnly: Boolean = false,
    /** Notes too big to scan on a phone heap (they are named so the count is never a silent gap). */
    val skipped: Int = 0,
)

/**
 * An unlocked vault: the master key, the plaintext metadata index, the decrypted content store
 * and the decryption cache. Everything here dies on [close].
 */
class VaultSession(
    private val context: Context,
    private val mirror: LocalMirror,
    val meta: VaultMeta,
    private var masterKey: ByteArray,
    private val workDir: File,
) {

    private var metaDb: SQLiteDatabase? = null
    private var storeDb: SQLiteDatabase? = null
    private var decryptedStore: File? = null

    lateinit var index: VaultIndex
        private set

    /** Decrypted bodies, keyed by file id (bounded; see [MAX_CACHE_BYTES]). */
    private val bodyCache = LinkedHashMap<Long, String>()
    private var cacheBytes = 0L

    /** Decrypted images, keyed by file id. */
    private val imageCache = LinkedHashMap<Long, ByteArray>()
    private var imageCacheBytes = 0L

    /** Bookmarks and history, read from the content store once and kept while the session lives. */
    private var browserCache: BrowserData? = null

    val vaultId: String get() = meta.vaultId

    /**
     * A copy of the master key, for sealing into the device's biometric record. Never logged, never
     * written anywhere by the caller, and zeroed by the caller as soon as it is sealed.
     */
    fun keyCopy(): ByteArray? = if (masterKey.isEmpty()) null else masterKey.copyOf()

    /** Decrypt the content store and load the metadata index. */
    fun open(): VaultIndex {
        browserCache = null
        val metaSource = mirror.resolve(VaultPaths.META_DB)
        val storeSource = mirror.resolve(VaultPaths.STORE_FILE)
        require(metaSource.isFile) { "meta.sqlite is missing" }
        require(storeSource.isFile) { "secure.store is missing" }

        val metaCopy = VaultIndex.workingCopy(metaSource, workDir, VaultPaths.META_DB)
        // read-write: the phone writes its own notes and journal here (phase 5 of multi-client sync)
        metaDb = SQLiteDatabase.openDatabase(metaCopy.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)

        val storePlain = Blob.decryptStore(masterKey, storeSource.readBytes())
        val storeCopy = File(workDir, "store.dec")
        storeCopy.writeBytes(storePlain)
        decryptedStore = storeCopy
        storeDb = SQLiteDatabase.openDatabase(storeCopy.absolutePath, null, SQLiteDatabase.OPEN_READONLY)

        val base = VaultIndex.load(metaDb!!)
        val (folderNotes, fileNotes) = VaultIndex.loadNotes(storeDb!!)
        index = VaultIndex(base.rows, base.tags, folderNotes, fileNotes, base.learning, base.relations)
        return index
    }

    /**
     * The browser section: bookmarks and history out of the decrypted content store.
     *
     * Read on first use and held for the life of this session; [reload] and [close] drop it so a
     * sync while unlocked cannot leave the screen showing what the previous snapshot held.
     */
    fun browserData(): BrowserData {
        browserCache?.let { return it }
        val db = storeDb ?: return BrowserData(emptyList(), emptyList())
        return loadBrowser(db).also { browserCache = it }
    }

    /** Decrypt one file's content straight from the mirror. */
    fun readBytes(row: VaultRow): ByteArray {
        val blobId = row.blobId ?: throw IllegalStateException("not_a_blob")
        val relative = VaultPaths.blobPath(blobId)
        val blob = mirror.readBytes(relative) ?: throw NoSuchElementException("blob_not_downloaded")
        return Blob.decrypt(masterKey, blobId, blob, row.sensitivity)
    }

    fun isDownloaded(row: VaultRow): Boolean {
        val blobId = row.blobId ?: return false
        return mirror.exists(VaultPaths.blobPath(blobId))
    }

    /** Decrypted text of a note, cached while the session lives. */
    fun readText(row: VaultRow, cache: Boolean = true): String {
        bodyCache[row.id]?.let {
            // refresh LRU order
            bodyCache.remove(row.id)
            bodyCache[row.id] = it
            return it
        }
        val bytes = readBytes(row)
        val text = String(bytes, Charsets.UTF_8)
        if (cache && bytes.size <= CACHE_PER_FILE_LIMIT) {
            bodyCache[row.id] = text
            cacheBytes += heapCost(text)
            trimCache()
        }
        return text
    }

    /**
     * What a cached string really costs the heap.
     *
     * The old accounting added the UTF-8 byte count, but the retained object is a `String`: Latin
     * text is 1 byte per char, everything else (`Persian`, Cyrillic, emoji) is 2. Counting 2 bytes
     * per char is the honest upper bound and keeps the LRU from quietly holding twice what it
     * thinks it does.
     */
    private fun heapCost(text: String): Long = 2L * text.length

    fun note(row: VaultRow): NoteContent = NoteContent(
        row = row,
        text = readText(row),
        note = index.fileNote(row.id),
        tags = index.tagsOf(row.id),
    )

    private fun trimCache() {
        while (cacheBytes > MAX_CACHE_BYTES && bodyCache.isNotEmpty()) {
            val oldest = bodyCache.keys.first()
            val value = bodyCache.remove(oldest) ?: continue
            cacheBytes -= heapCost(value)
        }
    }

    // ── images ────────────────────────────────────────────────────────────────────
    /** Resolve an image reference from a note body to a vault file row. */
    fun attachmentRow(url: String): VaultRow? {
        val clean = url.trim().removePrefix("<").removeSuffix(">").trim()
        if (clean.isEmpty() || clean.startsWith("data:") || clean.startsWith("http")) return null
        val path = clean
            .removePrefix("vault:/")
            .removePrefix("vault:")
            .substringBefore('?')
            .substringBefore('#')
        val normalized = VaultPaths.normalize(path)
        index.row(normalized)?.let { return it }
        val name = VaultPaths.nameOf(normalized)
        if (name.isEmpty()) return null
        // Joplin imports reference attachments relatively (`../../../../assets/<name>`), while
        // the importer stores every resource under `attachments/`; fall back to the basename.
        return index.rows.firstOrNull { !it.isDir && it.name == name && VaultPaths.isImage(it.path) }
            ?: index.rows.firstOrNull { !it.isDir && it.name == name }
    }

    /** Decrypted image bytes for inline `data:` URIs. */
    fun dataUriBytes(url: String): ByteArray? = try {
        val payload = url.substringAfter(",", "")
        Base64.decode(payload, Base64.DEFAULT)
    } catch (e: Exception) {
        null
    }

    /** Decrypted bytes of an image blob (in-memory cache, never written to disk). */
    fun imageBytes(row: VaultRow): ByteArray? {
        imageCache[row.id]?.let {
            imageCache.remove(row.id)
            imageCache[row.id] = it
            return it
        }
        val bytes = try {
            readBytes(row)
        } catch (e: Exception) {
            return null
        }
        if (bytes.size <= IMAGE_CACHE_PER_FILE) {
            imageCache[row.id] = bytes
            imageCacheBytes += bytes.size
            while (imageCacheBytes > IMAGE_CACHE_BYTES && imageCache.isNotEmpty()) {
                val oldest = imageCache.keys.first()
                val value = imageCache.remove(oldest) ?: continue
                imageCacheBytes -= value.size
            }
        }
        return bytes
    }

    // ── search ────────────────────────────────────────────────────────────────────
    /**
     * Literal search over the vault.
     *
     * *Every* file's title is a candidate (titles are plaintext metadata), while bodies are only
     * scanned for `normal`, text-like files — `secret`/`secretfile` content is never decrypted here,
     * it needs the explicit reveal in the reader. A secret file that matches its title is reported
     * with [SearchResult.titleOnly] set, without any snippet.
     *
     * Bodies are read *without* filling the session cache: a search walks the whole vault, and
     * caching every note is how the phone ran out of heap. Only the snippet of each hit survives.
     */
    fun search(
        query: String,
        titlesOnly: Boolean = false,
        secretsOnly: Boolean = false,
        onProgress: ((Int, Int) -> Unit)? = null,
    ): SearchOutcome {
        val started = System.currentTimeMillis()
        // "Credential files only": the vault's `secretfile` level — the rows behind /رمزها.
        val candidates = index.rows.filter {
            !it.isDir && (!secretsOnly || it.sensitivity == "secretfile")
        }
        val results = ArrayList<SearchResult>()
        var scanned = 0
        var missing = 0
        var skipped = 0
        var titleMatches = 0

        for ((position, row) in candidates.withIndex()) {
            onProgress?.invoke(position + 1, candidates.size)

            val textLike = VaultPaths.isTextLike(row.path)
            val scope = SearchScope.of(row.sensitivity, textLike)
            val titleHit = LiteralSearch.firstHit(row.title, query)

            // Titles first: a hit here is worth reporting even when the body cannot be read.
            fun titleResult(): SearchResult {
                titleMatches++
                return SearchResult(
                    row = row,
                    title = row.title,
                    hits = listOf(titleHit!!),
                    snippet = row.path,
                    snippetMatchStart = 0,
                    titleOnly = !titlesOnly,
                )
            }

            val size = if (row.size > 0) row.size else 0L
            val bodyAllowed = !titlesOnly && row.blobId != null &&
                SearchScope.scansBody(row.sensitivity, textLike, size)
            if (!bodyAllowed) {
                titleHit?.let { results.add(titleResult()) }
                if (!titlesOnly && row.blobId != null && !SearchScope.titlesOnly(scope) && size > SearchScope.MAX_BODY_BYTES) {
                    // normal text, just too big to scan on a phone heap: reported, never hidden
                    skipped++
                }
                continue
            }
            if (!isDownloaded(row)) {
                // only count bodies we would have scanned: secret/attachment rows are never here
                missing++
                titleHit?.let { results.add(titleResult()) }
                continue
            }
            scanned++
            try {
                val text = readText(row, cache = false)
                val hits = LiteralSearch.findAll(text, query, maxHits = MAX_HITS_PER_NOTE)
                if (hits.isEmpty()) {
                    titleHit?.let { results.add(titleResult()) }
                    continue
                }
                val first = hits.first()
                results.add(
                    SearchResult(
                        row = row,
                        title = row.title,
                        hits = hits,
                        snippet = LiteralSearch.snippet(text, first),
                        snippetMatchStart = LiteralSearch.matchStartInSnippet(text, first),
                        titleOnly = false,
                    )
                )
            } catch (e: TamperDetected) {
                // a blob that fails authentication is skipped, never silently trusted
            } catch (e: Exception) {
                // unreadable file: skip it, keep searching
            }
        }

        results.sortWith(
            compareByDescending<SearchResult> { it.hits.size }
                .thenBy { it.row.title.length }
        )
        if (secretsOnly) results.addAll(credentialHits(query, results))
        return SearchOutcome(
            query = query,
            results = results,
            scanned = scanned,
            notDownloaded = missing,
            elapsedMs = System.currentTimeMillis() - started,
            titleOnly = titleMatches,
            titlesOnly = titlesOnly,
            skipped = skipped,
        )
    }

    /**
     * Credential entries whose *fields* match [query] (a user name, a site, an address…).
     *
     * The password and the one-time secret are not in [CredentialMatch.FIELDS], so they cannot be
     * matched even by accident; a hit reports field names, never the value. Only entries whose blob
     * is on the device can be read, which is why this is limited to downloaded files.
     *
     * The parsed field map is cached for the life of the session and dropped when the number of
     * downloaded credentials changes (a download or a sync while unlocked).
     */
    private fun credentialHits(query: String, already: List<SearchResult>): List<SearchResult> {
        val fields = credentialFieldIndex()
        val seen = already.mapTo(HashSet()) { it.row.path }
        val hits = ArrayList<SearchResult>()
        for ((path, values) in fields) {
            if (path in seen) continue
            val matched = CredentialMatch.matchedFields(values, query)
            if (matched.isEmpty()) continue
            val row = index.row(path) ?: continue
            hits.add(
                SearchResult(
                    row = row,
                    title = row.title,
                    hits = emptyList(),
                    snippet = row.path,
                    snippetMatchStart = 0,
                    titleOnly = true,
                    matchedFields = matched,
                )
            )
        }
        return hits
    }

    /** path → its searchable credential fields (never a password), built once per session state. */
    private var credentialFields: Map<String, Map<String, String>>? = null
    private var credentialFieldsReady = -1

    /** One stored login, as autofill needs it: the label to show and the two values to type. */
    data class AutofillEntry(
        val path: String,
        val label: String,
        val username: String,
        val password: String,
        val score: Int = 0,
        /** The values this entry answers for: its site, its address, the site folder and its path. */
        val hosts: List<String> = emptyList(),
    )

    private var autofillEntries: List<AutofillEntry>? = null
    private var autofillReady = -1

    /**
     * Every downloaded login, parsed once per session state.
     *
     * Kept separate from [credentialFieldIndex] because filling needs the password: it lives only in
     * this session's memory and is never written anywhere or built into a search structure.
     */
    private fun parsedCredentials(): List<AutofillEntry> {
        val rows = index.rows.filter { !it.isDir && it.sensitivity == "secretfile" && it.blobId != null }
        val present = rows.count { isDownloaded(it) }
        autofillEntries?.let { if (present == autofillReady) return it }
        val built = ArrayList<AutofillEntry>(present)
        for (row in rows) {
            if (!isDownloaded(row)) continue
            val text = try {
                readText(row, cache = false)
            } catch (e: Exception) {
                continue
            }
            val fields = Credentials.parse(text)
            val segments = row.path.split("/")
            built.add(
                AutofillEntry(
                    path = row.path,
                    label = fields.site.ifBlank { row.title },
                    username = fields.username,
                    password = fields.password,
                    hosts = listOfNotNull(
                        fields.site,
                        fields.url,
                        segments.getOrNull(segments.size - 2).orEmpty(),
                        row.path,
                    ),
                )
            )
        }
        autofillEntries = built
        autofillReady = present
        return built
    }

    /**
     * The logins to offer for [host], best match first.
     *
     * Only entries whose own hosts answer for the page are returned (see [AutofillMatch]); an entry
     * with neither a user name nor a password is dropped, because filling nothing is not a suggestion.
     */
    fun autofillMatches(host: String, limit: Int = 5): List<AutofillEntry> =
        parsedCredentials()
            .map { it.copy(score = AutofillMatch.bestScore(host, it.hosts)) }
            .filter { it.score > 0 && (it.username.isNotEmpty() || it.password.isNotEmpty()) }
            .sortedWith(compareByDescending<AutofillEntry> { it.score }.thenBy { it.label })
            .take(limit)

    /** The newest logins, for a fill request that names no page host. */
    fun recentCredentials(limit: Int = 20): List<AutofillEntry> {
        val newest = index.rows
            .filter { !it.isDir && it.sensitivity == "secretfile" && it.blobId != null }
            .sortedByDescending { it.mtime }
            .map { it.path }
        val entries = parsedCredentials().associateBy { it.path }
        return newest.mapNotNull { entries[it] }
            .filter { it.username.isNotEmpty() || it.password.isNotEmpty() }
            .take(limit)
    }

    private fun credentialFieldIndex(): Map<String, Map<String, String>> {
        val rows = index.rows.filter { !it.isDir && it.sensitivity == "secretfile" && it.blobId != null }
        val present = rows.count { isDownloaded(it) }
        credentialFields?.let { if (present == credentialFieldsReady) return it }
        val built = HashMap<String, Map<String, String>>(present * 2)
        for (row in rows) {
            if (!isDownloaded(row)) continue
            val text = try {
                readText(row, cache = false)
            } catch (e: TamperDetected) {
                continue
            } catch (e: Exception) {
                continue
            }
            // Only the four searchable values are kept: the parsed password never enters the cache.
            built[row.path] = CredentialMatch.searchable(Credentials.parse(text))
        }
        credentialFields = built
        credentialFieldsReady = present
        return built
    }

    /** Note text lines split for the reader (kept here so the UI stays dumb). */
    fun lineCount(row: VaultRow): Int = try {
        readText(row).count { it == '\n' } + 1
    } catch (e: Exception) {
        0
    }

    /** How many readable notes are still missing locally. */
    fun missingTextCount(): Int = index.textFiles().count { !isDownloaded(it) }

    /**
     * Write [text] back into the vault as a new revision of [row].
     *
     * Order matters: the sealed blob is on disk *before* the row points at it, and the operation is
     * queued in the same transaction as the row, so a crash leaves either "nothing happened" or
     * "queued for upload" — never a row pointing at content that does not exist.
     *
     * shortcut: the previous blob file is left in the mirror until the sync prunes unreferenced blobs;
     * deleting it here would break the other device mid-history.
     */
    fun saveNote(row: VaultRow, text: String): VaultRow {
        val db = metaDb ?: throw IllegalStateException("vault_locked")
        require(!row.isDir) { "not_a_file" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val blobId = newBlobId()
        mirror.writeBytes(
            VaultPaths.blobPath(blobId),
            Blob.encrypt(masterKey, blobId, bytes, row.sensitivity),
        )
        val client = JournalStore.clientId(context, vaultId)
        val baseRev = JournalStore.currentRev(db, row.path)
        val rev = baseRev + 1
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            JournalStore.ensureSchema(db)
            db.execSQL(
                "UPDATE files SET blob_id=?, size=?, encrypted=1, mtime=?, rev=?, last_writer=? " +
                    "WHERE logical_path=? COLLATE NOCASE",
                arrayOf(blobId, bytes.size, now, rev, client, row.path),
            )
            JournalStore.record(
                db, client, "put", row.path, baseRev, rev,
                mapOf(
                    "blob_id" to blobId,
                    "size" to bytes.size,
                    "encrypted" to 1,
                    "sensitivity" to row.sensitivity,
                    "mtime" to now,
                ),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        persistMeta()
        reload()
        return index.row(row.path) ?: row
    }

    /**
     * Create a new note at [path] and return its row.
     *
     * Same guarantees as [saveNote]: the blob exists before the row, and the row is born in the same
     * transaction as its operation (`base_rev` 0, `rev` 1 — a create, which a peer only refuses when a
     * tombstone says the path was deleted after the creator's snapshot).
     */
    fun createNote(path: String, text: String = "", sensitivity: String = "normal"): VaultRow {
        val db = metaDb ?: throw IllegalStateException("vault_locked")
        val logical = VaultPaths.normalize(path)
        require(index.row(logical) == null) { "already_exists" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val blobId = newBlobId()
        mirror.writeBytes(
            VaultPaths.blobPath(blobId),
            Blob.encrypt(masterKey, blobId, bytes, sensitivity),
        )
        val client = JournalStore.clientId(context, vaultId)
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            JournalStore.ensureSchema(db)
            db.execSQL(
                "INSERT INTO files(logical_path, blob_id, is_dir, size, encrypted, sensitivity, mtime, " +
                    "created, source, rev, last_writer) VALUES(?,?,0,?,1,?,?,?,'ui',1,?)",
                arrayOf(logical, blobId, bytes.size, sensitivity, now, now, client),
            )
            JournalStore.record(
                db, client, "put", logical, 0, 1,
                mapOf(
                    "blob_id" to blobId,
                    "size" to bytes.size,
                    "encrypted" to 1,
                    "sensitivity" to sensitivity,
                    "mtime" to now,
                ),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        persistMeta()
        reload()
        return index.row(logical) ?: throw IllegalStateException("create_failed")
    }

    /**
     * Rename a note (its path, and so its title) without touching its content.
     *
     * The blob does not change: a rename is an index operation, and the peer applies it as a move.
     */
    fun renameNote(row: VaultRow, newPath: String): VaultRow {
        val db = metaDb ?: throw IllegalStateException("vault_locked")
        require(!row.isDir) { "not_a_file" }
        val from = VaultPaths.normalize(row.path)
        val to = VaultPaths.normalize(newPath)
        require(from != to) { "same_path" }
        require(index.row(to) == null) { "already_exists" }
        val client = JournalStore.clientId(context, vaultId)
        val baseRev = JournalStore.currentRev(db, from)
        val rev = baseRev + 1
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            JournalStore.ensureSchema(db)
            db.execSQL(
                "UPDATE files SET logical_path=?, mtime=?, rev=?, last_writer=? " +
                    "WHERE logical_path=? COLLATE NOCASE",
                arrayOf(to, now, rev, client, from),
            )
            JournalStore.record(db, client, "rename", to, baseRev, rev, mapOf("from" to from))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        persistMeta()
        reload()
        return index.row(to) ?: throw IllegalStateException("rename_failed")
    }

    /**
     * Apply one review action to [row]'s card and queue it for the peers.
     *
     * Mirrors `session.learning_seen/_reset/_stop`: the sixth review ends the cycle and drops the row,
     * and every change is one `learning` op — metadata, so it never moves the note's own revision
     * (`base_rev` stays current while `rev` is the op's, exactly like the desktop's `bump=False`).
     */
    fun learning(
        row: VaultRow,
        action: LearningAction,
        now: Long = System.currentTimeMillis(),
    ): LearningChange {
        val db = metaDb ?: throw IllegalStateException("vault_locked")
        require(!row.isDir) { "not_a_file" }
        val current = learningRow(db, row)
        if (action != LearningAction.RESET && current == null) {
            throw NoSuchElementException("not_in_learning")
        }
        val next = when (action) {
            LearningAction.SEEN -> Learning.reviewed(current!!.first, now)
            LearningAction.RESET -> Learning.started(now)
            LearningAction.STOP -> null
        }
        val started = if (action == LearningAction.RESET) now else current?.second ?: now
        val removed = next == null || next.due <= 0L
        val client = JournalStore.clientId(context, vaultId)
        val baseRev = JournalStore.currentRev(db, row.path)
        db.beginTransaction()
        try {
            JournalStore.ensureSchema(db)
            if (removed) {
                db.execSQL("DELETE FROM learning WHERE file_id=?", arrayOf<Any?>(row.id))
                JournalStore.record(
                    db, client, "learning", row.path, baseRev, baseRev + 1,
                    mapOf("removed" to true),
                )
            } else {
                db.execSQL(
                    "INSERT INTO learning(file_id, stage, due, started, seen) VALUES(?,?,?,?,?) " +
                        "ON CONFLICT(file_id) DO UPDATE SET stage=excluded.stage, " +
                        "due=excluded.due, started=excluded.started, seen=excluded.seen",
                    arrayOf<Any?>(row.id, next.stage, next.due, started, now),
                )
                JournalStore.record(
                    db, client, "learning", row.path, baseRev, baseRev + 1,
                    mapOf(
                        "stage" to next.stage,
                        "due" to next.due,
                        "started" to started,
                        "seen" to now,
                    ),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        persistMeta()
        reload()
        return LearningChange(row.path, next?.stage ?: 0, next?.due ?: 0L, removed)
    }

    /** The card's `(stage, started)` in the table, or `null` when the note is not in learning. */
    private fun learningRow(db: SQLiteDatabase, row: VaultRow): Pair<Int, Long>? =
        db.rawQuery(
            "SELECT stage, started FROM learning WHERE file_id=?",
            arrayOf(row.id.toString()),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) to cursor.getLong(1) else null }

    /** A fresh blob id: 16 random hex characters, the same shape the desktop hands out. */
    private fun newBlobId(): String {
        val bytes = ByteArray(8)
        java.security.SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * The live metadata database, for the journal engine.
     *
     * It is the session's own working copy, not `mirror/meta.sqlite`: the session writes here and
     * flushes with [commitExternalChanges], so applying a peer's operations anywhere else would be
     * overwritten by the next note this device saves.
     */
    fun metaDatabase(): SQLiteDatabase = metaDb ?: throw IllegalStateException("vault_locked")

    /** Flush the working metadata to the mirror and re-read the index (after a peer batch landed). */
    fun commitExternalChanges() {
        if (metaDb == null) return
        persistMeta()
        reload()
    }

    /** Flush the working metadata back into the mirror, so the next unlock and the sync see it. */
    private fun persistMeta() {
        val db = metaDb ?: return
        try {
            db.execSQL("PRAGMA wal_checkpoint(TRUNCATE)")
        } catch (e: Exception) {
            // a non-WAL database has nothing to checkpoint
        }
        val working = File(workDir, VaultPaths.META_DB)
        if (working.isFile) mirror.writeBytes(VaultPaths.META_DB, working.readBytes())
    }

    /** Re-read the metadata/content store after a sync while staying unlocked. */
    fun reload() {
        if (masterKey.isEmpty()) return
        storeDb?.close()
        metaDb?.close()
        storeDb = null
        metaDb = null
        decryptedStore?.delete()
        bodyCache.clear()
        cacheBytes = 0
        browserCache = null
        open()
    }

    fun close() {
        try {
            storeDb?.close()
        } catch (e: Exception) {
        }
        try {
            metaDb?.close()
        } catch (e: Exception) {
        }
        storeDb = null
        metaDb = null
        decryptedStore?.delete()
        File(workDir, VaultPaths.META_DB).delete()
        File(workDir, "${VaultPaths.META_DB}-wal").delete()
        File(workDir, "${VaultPaths.META_DB}-shm").delete()
        decryptedStore = null
        bodyCache.clear()
        imageCache.clear()
        cacheBytes = 0
        imageCacheBytes = 0
        browserCache = null
        for (i in masterKey.indices) masterKey[i] = 0
        masterKey = ByteArray(0)
    }

    companion object {
        /**
         * Cache bounds, sized for a phone heap (256 MB on the test device), not for a desktop.
         *
         * The cache used to allow 96 MB *of UTF-8*, i.e. up to ~192 MB of Java chars, which is how a
         * content search ended in an `OutOfMemoryError` while a 6 MB substring was being built.
         */
        private const val CACHE_PER_FILE_LIMIT = 256 * 1024
        private const val MAX_CACHE_BYTES = 32L * 1024 * 1024
        private const val IMAGE_CACHE_PER_FILE = 4 * 1024 * 1024
        private const val IMAGE_CACHE_BYTES = 24L * 1024 * 1024
        private const val MAX_HITS_PER_NOTE = 50
    }
}
