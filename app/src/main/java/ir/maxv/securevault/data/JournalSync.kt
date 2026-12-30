package ir.maxv.securevault.data

import android.database.sqlite.SQLiteDatabase
import ir.maxv.securevault.core.Journal
import ir.maxv.securevault.core.JournalPull
import ir.maxv.securevault.core.S3Client
import ir.maxv.securevault.core.S3Config
import ir.maxv.securevault.core.S3Object
import ir.maxv.securevault.core.SyncState
import ir.maxv.securevault.core.VaultPaths
import ir.maxv.securevault.core.tr
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max

/** What one pull applied, and why it stopped when it did. */
data class JournalPullStats(
    val applied: Int = 0,
    val conflicts: Int = 0,
    val downloaded: Int = 0,
    val bytes: Long = 0L,
    /** `client#seq` of the first hole (an op is not in the bucket yet). */
    val gap: String? = null,
    /** True when more operations are waiting for the next run. */
    val more: Boolean = false,
    /** `put` ops stepped over because their blob is gone from the bucket for good. */
    val skipped: Int = 0,
)

/** What one push published. */
data class JournalPushStats(val pushed: Int = 0, val failed: Int = 0)

/**
 * The operation-log transport (docs/SYNC.md §11) for the phone.
 *
 * The desktop writes one object per change under `ops/<client>/<seq>.json` and never mirrors
 * `meta.sqlite`/`secure.store` any more, so a reader that only downloads the legacy mirror object
 * stops updating the day the vault switched modes — which is exactly what happened on this phone.
 *
 * This class is the missing half: it lists every client's stream, applies what this device has not
 * seen (through [JournalDb], which is where the SQLite writes live), fetches the blobs those ops
 * name, and publishes this device's own queued operations. It never deletes anything from the
 * bucket and never touches the legacy mirror objects except to adopt a fresh reader snapshot.
 */
class JournalSync(
    private val mirror: LocalMirror,
    private val config: S3Config,
    private val clientId: String,
    private val vaultId: String,
    private val log: ((String) -> Unit)? = null,
) {

    private val prefix: String = config.normalizedPrefix()

    /** `<prefix>ops/` — the parent of every client's stream. */
    val opsRoot: String = prefix + "ops/"

    private fun s3(): S3Client = S3Client(config, log = log)

    private fun note(message: String) {
        log?.invoke(message)
    }

    /** Client id → the sequence numbers the bucket holds for it (empty for a legacy vault). */
    fun listOps(client: S3Client = s3()): Map<String, List<Int>> {
        val out = LinkedHashMap<String, LinkedHashSet<Int>>()
        for (obj in client.list(opsRoot)) {
            val rest = obj.key.removePrefix(opsRoot)
            val name = rest.substringBefore('/', "")
            val file = rest.substringAfter('/', "")
            if (name.isEmpty() || !file.endsWith(".json")) continue
            val seq = file.removeSuffix(".json").toIntOrNull() ?: continue
            out.getOrPut(name) { LinkedHashSet() }.add(seq)
        }
        return out.mapValues { it.value.sorted() }
    }

    /**
     * True when any of the reader snapshot files (`meta.sqlite`, `secure.store`,
     * `.vault-meta.json`) in the bucket is not the copy this device last adopted.
     *
     * The desktop can add bookmarks or browsing history to `secure.store` without touching
     * `meta.sqlite`, so comparing only the metadata database would silently skip that snapshot.
     * One listing answers for all three files; a file present in the bucket with no local state
     * (or a different etag) makes the whole snapshot newer.
     */
    fun snapshotIsNewer(state: SyncState, client: S3Client = s3()): Boolean {
        val remote = client.list(prefix).associateBy { it.key.removePrefix(prefix) }
        return snapshotIsNewer(remote, state)
    }

    /**
     * Adopt the reader snapshot the desktop publishes (`.vault-meta.json`, `meta.sqlite`,
     * `secure.store`) — the *base* a client needs before it can apply the op log.
     *
     * Only reached when this device has no unpublished operations: replacing `meta.sqlite` would
     * take its queue with it (docs/SYNC.md §11 says the same).
     */
    fun downloadSnapshot(state: SyncState, client: S3Client = s3()): Int {
        val remote = client.list(prefix).associateBy { it.key }
        var count = 0
        for (relative in VaultPaths.METADATA_FILES) {
            val obj = remote[prefix + relative] ?: continue
            val known = state.entry(relative)
            if (known != null && !obj.etag.isNullOrEmpty() && obj.etag == known.etag &&
                mirror.exists(relative)
            ) {
                continue
            }
            // `download` writes a `.part` file and renames it, so a half-written database is
            // never left where the next start would open it.
            val written = client.download(prefix + relative, mirror.resolve(relative))
                ?: throw IllegalStateException(
                    tr("دریافت %s از باکت ناموفق بود.").format(relative)
                )
            note("snapshot: $relative ($written bytes)")
            state.record(relative, obj.size, obj.etag)
            count++
        }
        return count
    }

    /**
     * Apply every operation this device has not seen yet.
     *
     * Stops at the first hole per client — an op whose `seq` is missing from the bucket — because
     * applying past it would put this device in a state no peer agrees with. A `put` whose blob is
     * gone for good is different: it can never be applied, and stopping there would freeze every
     * later op of that stream, so it is stepped over (the desktop `sync_ops.pull` does the same).
     * The work is idempotent, so the next sync simply continues at the cursor.
     */
    fun pull(
        db: SQLiteDatabase,
        listing: Map<String, List<Int>>,
        maxOps: Int = 4000,
        onProgress: ((Int, Int) -> Unit)? = null,
    ): JournalPullStats {
        var applied = 0
        var conflicts = 0
        var downloaded = 0
        var bytes = 0L
        var gap: String? = null
        var more = false
        var skipped = 0
        val index = JournalDb.load(db)
        // Plan first: the denominator of the progress must be the work left, not every operation in
        // the bucket (the first run after adopting a snapshot has nothing to do and must not look
        // like a 7000-object download).
        val work = LinkedHashMap<String, JournalPull.Plan>()
        var remaining = 0
        for ((peer, seqs) in listing) {
            if (peer == clientId) continue
            val plan = JournalPull.plan(seqs, JournalStore.appliedThrough(db, peer), maxOps)
            work[peer] = plan
            remaining += plan.seqs.size
        }
        val total = remaining
        val client = s3()

        for ((peer, plan) in work) {
            for (seq in plan.seqs) {
                val index_ = "$opsRoot$peer/" + "%06d".format(seq) + ".json"
                // Fetch first, then write: the transaction below must never wait on the network
                // (a blocked writer would freeze the app that owns this database). A transport
                // failure is retried and then thrown: only a missing object (404) is a real gap.
                val body = getWithRetry(client, index_)
                if (body == null) {
                    gap = "$peer#$seq"
                    break
                }
                val json = try {
                    JSONObject(String(body, Charsets.UTF_8))
                } catch (e: Exception) {
                    gap = "$peer#$seq"
                    break
                }
                val remoteVault = json.optString("vault_id")
                if (remoteVault.isNotEmpty() && vaultId.isNotEmpty() && remoteVault != vaultId) {
                    throw IllegalStateException(
                        tr("این مخزن با این والت هم‌خوان نیست (شناسهٔ والت جور نیست).")
                    )
                }
                val op = opOf(json)
                if (op == null) {
                    note("journal: malformed op at $peer#$seq")
                    gap = "$peer#$seq"
                    break
                }
                val blobId = (op.payload["blob_id"] as? String)?.takeIf { it.isNotEmpty() }
                if (op.kind == "put" && blobId != null) {
                    val fetched = ensureBlob(blobId, client)
                    if (fetched == null) {
                        // The op object is published, so its blob was there when it went out; one
                        // that is gone now can never be applied, and stopping here would freeze
                        // every later op of this stream for good (desktop `sync_ops.pull` steps
                        // over it the same way: no ledger row, the cursor advances with the next op).
                        note("journal: $peer#$seq skipped, blob $blobId gone")
                        skipped++
                        onProgress?.invoke(applied + conflicts + skipped, total)
                        continue
                    }
                    if (fetched > 0) {
                        downloaded++
                        bytes += fetched
                    }
                }
                db.beginTransaction()
                try {
                    val before = JournalStore.currentRev(db, op.path)
                    when (index.apply(op)) {
                        Journal.Decision.APPLY -> {
                            JournalDb.persist(db, index, json)
                            applied++
                        }
                        Journal.Decision.CONFLICT -> {
                            JournalDb.conflict(db, json, before)
                            conflicts++
                        }
                        Journal.Decision.NOOP -> Unit
                    }
                    JournalStore.ledger(db, op)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                onProgress?.invoke(applied + conflicts, total)
            }
            if (plan.more) more = true
        }
        note("journal pull: applied=$applied conflicts=$conflicts skipped=$skipped gap=$gap more=$more")
        return JournalPullStats(applied, conflicts, downloaded, bytes, gap, more, skipped)
    }

    /** Publish this device's queued operations (content first, then the op, then the ledger). */
    fun push(db: SQLiteDatabase, client: S3Client = s3()): JournalPushStats {
        var pushed = 0
        var failed = 0
        var lastSeq = 0
        while (true) {
            val pending = JournalStore.pending(db, limit = 200)
            if (pending.isEmpty()) break
            val accepted = ArrayList<String>()
            for (json in pending) {
                val seq = json.optInt("seq", 0)
                val owner = json.optString("client").ifEmpty { clientId }
                val kind = json.optString("kind")
                val payload = json.optJSONObject("payload") ?: JSONObject()
                if (kind == "put") {
                    val blobId = payload.optString("blob_id").takeIf { it.isNotEmpty() }
                    if (blobId != null && !uploadBlob(blobId, client)) {
                        failed++
                        continue
                    }
                }
                val body = JSONObject(json.toString())
                if (vaultId.isNotEmpty()) body.put("vault_id", vaultId)
                val key = "$opsRoot$owner/" + "%06d".format(seq) + ".json"
                val ok = try {
                    client.put(key, body.toString().toByteArray(Charsets.UTF_8))
                } catch (e: Exception) {
                    note("journal: PUT $key failed: ${e.message}")
                    false
                }
                if (ok) {
                    accepted.add(json.optString("op_id"))
                    lastSeq = max(lastSeq, seq)
                    pushed++
                } else {
                    failed++
                }
            }
            JournalStore.markPublished(db, accepted)
            if (accepted.isEmpty()) break
        }
        if (lastSeq > 0) writeHead(lastSeq, client)
        note("journal push: pushed=$pushed failed=$failed")
        return JournalPushStats(pushed, failed)
    }

    /**
     * Find the newest `put` for [path] in the peers' streams.
     *
     * This only serves the repair of a row whose blob id a `note` op blanked in an older build: the
     * op that created the file is still in the bucket and is normally a handful of steps behind the
     * head. At most [lookback] operations per stream are fetched (and [budget] in total), so a path
     * that is older than that costs the bound and returns null; nothing is applied or written here.
     */
    fun findPut(path: String, lookback: Int = 80, budget: Int = 200): JSONObject? {
        val client = s3()
        val streams = listOps(client).entries
            .filter { it.key != clientId }
            .sortedByDescending { it.value.maxOrNull() ?: 0 }
        var left = budget
        for ((peer, seqs) in streams) {
            for (seq in seqs.sortedDescending().take(lookback)) {
                if (left <= 0) return null
                left--
                val key = "$opsRoot$peer/" + "%06d".format(seq) + ".json"
                val body = try {
                    client.get(key)
                } catch (e: Exception) {
                    note("journal: repair GET $key failed: ${e.message}")
                    continue
                } ?: continue
                val json = try {
                    JSONObject(String(body, Charsets.UTF_8))
                } catch (e: Exception) {
                    continue
                }
                if (json.optString("kind") != "put" || json.optString("path") != path) continue
                val payload = json.optJSONObject("payload") ?: continue
                if (payload.optString("blob_id").isEmpty()) continue
                note("journal: repair $path from $key")
                return json
            }
        }
        return null
    }

    private fun writeHead(seq: Int, client: S3Client) {        val body = JSONObject()
            .put("client", clientId)
            .put("seq", seq)
            .put("vault_id", vaultId)
            .put("at", System.currentTimeMillis())
        try {
            client.put(
                "$opsRoot$clientId/HEAD",
                body.toString().toByteArray(Charsets.UTF_8),
                contentType = "application/json",
            )
        } catch (e: Exception) {
            note("journal: HEAD write failed (ignored): ${e.message}")
        }
    }

    /**
     * Make sure one blob is on this device (it is immutable and content-addressed).
     *
     * Returns the bytes fetched (0 when it was already here), or `null` when the bucket really has
     * no such object (404). A transport failure throws instead, so a dropped connection is never
     * mistaken for content that is gone for good (desktop `_ensure_blob` does the same).
     */
    private fun ensureBlob(blobId: String, client: S3Client): Long? {
        val relative = VaultPaths.blobPath(blobId)
        if (mirror.exists(relative)) return 0L
        return downloadWithRetry(client, prefix + relative, mirror.resolve(relative))
    }

    /** GET one object, retrying transport failures — a phone loses its network for a second often. */
    private fun getWithRetry(client: S3Client, key: String): ByteArray? {
        var failure: Exception? = null
        for (attempt in 1..ATTEMPTS) {
            try {
                return client.get(key)
            } catch (e: Exception) {
                failure = e
                note("journal: GET $key failed (try $attempt): ${e.message}")
                if (attempt < ATTEMPTS) Thread.sleep(700L * attempt)
            }
        }
        throw failure ?: IllegalStateException("GET $key failed")
    }

    /** Stream one blob with the same retry rule as [getWithRetry]. */
    private fun downloadWithRetry(client: S3Client, key: String, target: File): Long? {
        var failure: Exception? = null
        for (attempt in 1..ATTEMPTS) {
            try {
                return client.download(key, target)
            } catch (e: Exception) {
                failure = e
                note("journal: GET $key failed (try $attempt): ${e.message}")
                if (attempt < ATTEMPTS) Thread.sleep(700L * attempt)
            }
        }
        throw failure ?: IllegalStateException("GET $key failed")
    }

    private fun uploadBlob(blobId: String, client: S3Client): Boolean {
        val relative = VaultPaths.blobPath(blobId)
        val data = mirror.readBytes(relative) ?: return false
        return try {
            client.put(prefix + relative, data, ifNoneMatch = true)
            true
        } catch (e: Exception) {
            note("journal: blob upload $blobId failed: ${e.message}")
            false
        }
    }

    private fun opOf(json: JSONObject): Journal.Op? {
        val opId = json.optString("op_id")
        val owner = json.optString("client")
        val kind = json.optString("kind")
        if (opId.isEmpty() || owner.isEmpty() || kind.isEmpty()) return null
        if (kind !in Journal.KINDS) {
            note("journal: unknown op kind '$kind' at $owner#${json.optInt("seq", 0)}, stepping over")
        }
        return Journal.Op(
            opId = opId,
            client = owner,
            seq = json.optInt("seq", 0),
            kind = kind,
            path = json.optString("path"),
            baseRev = json.optInt("base_rev", 0),
            rev = json.optInt("rev", 0),
            resolution = json.has("resolution_of") && !json.isNull("resolution_of"),
            payload = plain(json.optJSONObject("payload") ?: JSONObject()),
        )
    }

    private fun plain(json: JSONObject): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for (key in json.keys()) {
            out[key] = when (val value = json.get(key)) {
                is JSONObject -> plain(value)
                is JSONArray -> (0 until value.length()).map { i -> value.get(i) }
                JSONObject.NULL -> null
                else -> value
            }
        }
        return out
    }

    private companion object {
        const val ATTEMPTS = 3
    }
}

/**
 * The pure half of [JournalSync.snapshotIsNewer]: [remote] holds the bucket listing keyed by the
 * vault-relative name (`meta.sqlite`, `secure.store`, …), so a JVM test can answer the question
 * without an S3 connection.
 *
 * Every reader-snapshot file the bucket actually has is compared: a different etag, or a file
 * with no recorded local state, makes the snapshot newer. When none of them is in the listing,
 * there is nothing to adopt and the answer is false.
 */
internal fun snapshotIsNewer(remote: Map<String, S3Object?>, state: SyncState): Boolean {
    for (relative in VaultPaths.METADATA_FILES) {
        val objectInBucket = remote[relative] ?: continue
        val known = state.entry(relative) ?: return true
        if (objectInBucket.etag != known.etag) return true
    }
    return false
}
