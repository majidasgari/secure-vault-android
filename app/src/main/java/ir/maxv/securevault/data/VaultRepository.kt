package ir.maxv.securevault.data

import android.content.Context
import android.util.Log
import ir.maxv.securevault.core.AppStage
import ir.maxv.securevault.core.BiometricRecord
import ir.maxv.securevault.core.DownloadSummary
import ir.maxv.securevault.core.AppLang
import ir.maxv.securevault.core.Graph
import ir.maxv.securevault.core.GraphBatch
import ir.maxv.securevault.core.KdfUnavailable
import ir.maxv.securevault.core.Lang
import ir.maxv.securevault.core.Learning
import ir.maxv.securevault.core.LearningAction
import ir.maxv.securevault.core.KeyDerivation
import ir.maxv.securevault.core.RecentList
import ir.maxv.securevault.core.RelationsView
import ir.maxv.securevault.core.S3Config
import ir.maxv.securevault.core.StageLogic
import ir.maxv.securevault.core.SyncState
import ir.maxv.securevault.core.VaultMeta
import ir.maxv.securevault.core.CredentialTemplate
import ir.maxv.securevault.core.VaultPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.crypto.Cipher
import ir.maxv.securevault.core.tr

/** Which surface the app should show. */
/** Everything the UI wants to know about the local mirror and its vault. */
data class VaultInfo(
    val vaultId: String,
    val kdfAlgo: String,
    val argonMemoryMib: Int,
    val argonTimeCost: Int,
    val argonParallelism: Int,
    val notes: Int,
    val folders: Int,
    val secrets: Int,
    val downloadedNotes: Int,
    val localBytes: Long,
    val lastSyncAt: Long,
    val syncPrefix: String,
    /** Every file the vault has whose content lives in a blob (notes and attachments). */
    val files: Int = 0,
    /** How many of [files] are on this device, whole. */
    val downloadedFiles: Int = 0,
    /** Bytes still to fetch (0 when everything is here). */
    val remainingBytes: Long = 0,
) {
    /** Files still missing on this device. */
    val remainingFiles: Int get() = (files - downloadedFiles).coerceAtLeast(0)
}

data class AppState(
    val stage: AppStage = AppStage.SETUP,
    val settings: LocalSettings = LocalSettings(),
    val hasCredentials: Boolean = false,
    val info: VaultInfo? = null,
    val progress: SyncProgress? = null,
    val busy: String? = null,
    val error: String? = null,
    val notice: String? = null,
    /** How the fingerprint route stands on this device. */
    val biometric: BiometricState = BiometricState.UNAVAILABLE,
    /** True right after a password unlock when we may offer to turn the fingerprint route on. */
    val offerBiometric: Boolean = false,
)

/** One entry of the "recently opened" list, resolved against the open vault. */
data class RecentItem(
    val path: String,
    val title: String,
    val parent: String,
    val isSecret: Boolean,
    val downloaded: Boolean,
    val openedAt: Long,
    val opens: Int,
    /** The vault's emoji label for this path, when it has one. */
    val emoji: String? = null,
)

/**
 * The whole app in one place: setup, sync, unlock, browse, read, search.
 *
 * Every call that touches the network, the KDF or the mirror, runs off the main thread.
 */
class VaultRepository(private val context: Context) {



    /**
     * Deliberately sparse: one line per meaningful event (a failed request with the provider's own
     * error code, a finished sync, a refused unlock). No per-file chatter — `adb logcat -s SecureVault`
     * should stay readable.
     */
    private fun note(message: String) = Log.i(TAG, message)

    private fun warn(message: String) = Log.w(TAG, message)

    private val mirror = LocalMirror(context)
    private val biometric = BiometricUnlockStore(context)
    private val recent = RecentFilesStore(context)
    private val workDir = File(context.cacheDir, "work")
    private val mutex = Mutex()
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()

    private var session: VaultSession? = null
    private var backgroundedAt: Long = 0L

    /** True while the key is in memory: autofill may read the vault only then. */
    val isUnlocked: Boolean get() = session != null

    /**
     * The logins to offer for [host] (best match first), or an empty list while locked.
     *
     * Synchronous on purpose: the autofill framework wants an answer inside one call, and reading a
     * handful of small entries from an already-open session takes milliseconds.
     */
    fun autofillCandidates(host: String, limit: Int = 5): List<VaultSession.AutofillEntry> =
        try {
            session?.autofillMatches(host, limit) ?: emptyList()
        } catch (e: Exception) {
            warn("autofill: lookup failed ${e.javaClass.simpleName}")
            emptyList()
        }

    /** With no page host to match (a native app), offer what he used most recently instead. */
    fun recentCredentials(limit: Int = 20): List<VaultSession.AutofillEntry> =
        try {
            session?.recentCredentials(limit) ?: emptyList()
        } catch (e: Exception) {
            warn("autofill: recent lookup failed ${e.javaClass.simpleName}")
            emptyList()
        }

    /** Set by [requestDownloadStop]; the download loop reads it between files. */
    @Volatile
    private var cancelRequested: Boolean = false

    /** Minutes the vault may stay unlocked in the background; 0 means it never locks itself. */
    private val autoLockMinutes: Int get() = _state.value.settings.autoLockMinutes

    /** The language belongs to the whole process, so it is applied wherever the settings change. */
    private fun applyLanguage(settings: LocalSettings) {
        Lang.current = AppLang.of(settings.lang)
    }

    // ── setup ─────────────────────────────────────────────────────────────────────
    fun bootstrap() {
        val settings = mirror.loadSettings()
        applyLanguage(settings)
        val hasCreds = mirror.loadCredentials() != null
        // A fresh activity (a notification tap with CLEAR_TOP, a resurrected process) must not report
        // the still-open vault as locked: the session is the process's, not the activity's.
        val stage = StageLogic.stage(
            hasVaultMetadata = mirror.hasMetadata(),
            hasOpenSession = session != null,
        )
        _state.value = _state.value.copy(
            stage = stage,
            settings = settings,
            hasCredentials = hasCreds,
            info = if (mirror.hasMetadata()) readInfoWithoutNotes() else null,
        )
        refreshBiometric()
    }

    /**
     * Re-read how the fingerprint route stands.
     *
     * A record whose keystore key the system invalidated (the enrolled fingerprints changed) can
     * never be opened again, so it is dropped here rather than left to fail at the sensor, and the
     * user is told why in one line.
     */
    fun refreshBiometric() {
        var status = biometric.state()
        if (status == BiometricState.STALE) {
            warn("biometric record invalidated by the system (fingerprints changed) — dropping it")
            biometric.clear()
            status = biometric.state()
            setError(tr("کلید اثر انگشت با تغییر اثر انگشت‌های دستگاه باطل شد؛ یک‌بار با گذرواژه باز کن و دوباره فعال کن."))
        }
        _state.value = _state.value.copy(
            biometric = status,
            offerBiometric = _state.value.offerBiometric && status == BiometricState.OFF,
        )
    }

    /**
     * Let the mirror decide which screen the app belongs on.
     *
     * The stage was only ever computed at startup, so a *successful* first sync left the app sitting
     * on the setup form until it was restarted, even though the vault was already on the device.
     * Every path that changes what the mirror holds (sync, unlock, lock, wipe) comes through here.
     */
    private fun syncStage() {
        val stage = StageLogic.stage(
            hasVaultMetadata = mirror.hasMetadata(),
            hasOpenSession = session != null,
        )
        if (_state.value.stage != stage) {
            _state.value = _state.value.copy(stage = stage, info = readInfoWithoutNotes())
        }
    }

    fun saveSetup(settings: LocalSettings, accessKey: String?, secretKey: String?) {
        mirror.saveSettings(settings)
        applyLanguage(settings)
        if (!accessKey.isNullOrBlank() && !secretKey.isNullOrBlank()) {
            mirror.saveCredentials(accessKey, secretKey)
        }
        _state.value = _state.value.copy(
            settings = settings,
            hasCredentials = mirror.loadCredentials() != null,
            error = null,
        )
    }

    fun updateSettings(settings: LocalSettings) {
        mirror.saveSettings(settings)
        applyLanguage(settings)
        _state.value = _state.value.copy(settings = settings)
    }

    private fun config(meta: VaultMeta? = null): S3Config? {
        val creds = mirror.loadCredentials() ?: return null
        val settings = mirror.loadSettings()
        val sync = meta?.sync
        val config = S3Config(
            enabled = true,
            bucket = sync?.bucket?.takeIf { it.isNotBlank() } ?: settings.bucket,
            prefix = if (sync != null) sync.prefix else settings.prefix,
            endpoint = sync?.endpoint?.takeIf { it.isNotBlank() } ?: settings.endpoint,
            region = sync?.region?.takeIf { it.isNotBlank() } ?: settings.region,
            accessKey = creds.first,
            secretKey = creds.second,
        )
        return if (config.configured) config else null
    }

    suspend fun testConnection(): String = withContext(Dispatchers.IO) {
        val config = config()
            ?: return@withContext tr("اطلاعات اتصال کامل نیست یا کلیدها ذخیره نشده‌اند.").also { setError(it) }
        try {
            val count = SyncEngine(mirror, config, log = ::warn).testConnection()
            val message = tr("اتصال برقرار شد — %s شیء در مسیر مخزن.").format(count)
            note(message)
            setError(null)
            message
        } catch (e: Exception) {
            val message = tr("اتصال ناموفق: %s").format(e.message ?: e.javaClass.simpleName)
            warn("testConnection: $message")
            setError(message)
            message
        }
    }

    // ── sync ──────────────────────────────────────────────────────────────────────
    suspend fun sync(prefetch: Boolean = true): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            val existingMeta = readLocalMeta()
            val config = config(existingMeta) ?: return@withContext tr("کلیدهای S3 ذخیره نشده است.")
            val engine = SyncEngine(mirror, config, log = ::warn)
            val state = mirror.loadState()
            // A vault in multi-device mode has no fresh `meta.sqlite` to mirror: its changes live in
            // the operation log. One listing tells us which mode the bucket is in, and it is the same
            // listing the pull needs.
            val ops = try {
                JournalSync(
                    mirror,
                    config,
                    JournalStore.clientId(context, existingMeta?.vaultId ?: ""),
                    existingMeta?.vaultId ?: "",
                    log = ::warn,
                ).listOps()
            } catch (e: Exception) {
                warn("journal: listing failed, keeping the last known mode: ${e.message}")
                null
            }
            if (!ops.isNullOrEmpty()) {
                return@withContext journalSync(config, existingMeta, ops)
            }
            setBusy(tr("همگام‌سازی فهرست…"))
            try {
                val (meta, metaResult) = engine.syncMetadata(state) { p -> setProgress(p) }
                mirror.saveState(state)
                adoptCoordinates(meta)
                var result = metaResult
                if (prefetch) {
                    val settings = mirror.loadSettings()
                    val rows = localRows(meta)
                    val textRows = rows.filter {
                        !it.isDir && it.sensitivity == "normal" && it.blobId != null &&
                            VaultPaths.isTextLike(it.path) &&
                            (it.size <= settings.prefetchMaxBytes || settings.prefetchAttachments)
                    }
                    val blobResult = engine.downloadBlobs(
                        rows = textRows,
                        state = state,
                        onProgress = { p -> setProgress(p) },
                    )
                    mirror.saveState(state)
                    result = SyncResult(
                        downloaded = result.downloaded + blobResult.downloaded,
                        deleted = result.deleted + blobResult.deleted,
                        unchanged = result.unchanged + blobResult.unchanged,
                        bytes = result.bytes + blobResult.bytes,
                        failed = result.failed + blobResult.failed,
                    )
                }
                session?.let { active ->
                    // the metadata may have moved under an open session: reload it in place
                    if (active.meta.vaultId == meta.vaultId) active.reload()
                }
                refreshInfo()
                setBusy(null)
                setProgress(null)
                syncStage()
                note("sync done: downloaded=${result.downloaded} deleted=${result.deleted} bytes=${result.bytes} failed=${result.failed}")
                tr("همگام شد — %s فایل دریافت، %s کیلوبایت").format(result.downloaded, result.bytes / 1024)
            } catch (e: Exception) {
                setBusy(null)
                setProgress(null)
                warn("sync failed: ${e.javaClass.simpleName}: ${e.message}")
                setError(tr("همگام‌سازی ناموفق: %s").format(e.message ?: e.javaClass.simpleName))
                tr("همگام‌سازی ناموفق: %s").format(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /**
     * Sync a vault that is in multi-device (journal) mode: adopt a reader snapshot when the desktop
     * published a newer one, apply every operation this device has not seen, then publish ours.
     *
     * The engine writes into the *live* metadata database while a vault is unlocked — the session
     * keeps its own working copy and flushes it to the mirror on every write, so writing to the
     * mirror file here would either be overwritten or ignored.
     */
    private fun journalSync(
        config: S3Config,
        meta: VaultMeta?,
        ops: Map<String, List<Int>>,
    ): String {
        val vaultId = meta?.vaultId ?: ""
        val engine = JournalSync(
            mirror,
            config,
            JournalStore.clientId(context, vaultId),
            vaultId,
            log = ::warn,
        )
        setBusy(tr("همگام‌سازی چنددستگاهی…"))
        setProgress(null)
        val state = mirror.loadState()
        return try {
            // 1. The base. A client can only apply the log on top of a snapshot that already
            //    contains the operations published before it. A database that has never seen an
            //    operation (fresh install, or a mirror that arrived before this build) *is* such a
            //    snapshot, so its cursors are seeded from its own `journal_out`; a newer snapshot
            //    from the desktop replaces it outright — but only while this device has no
            //    unpublished operations, because replacing `meta.sqlite` takes that queue with it.
            val (unpublished, seen) = if (mirror.exists(VaultPaths.META_DB)) {
                withMetaDb(persist = false) { db ->
                    JournalDb.unpublished(db) to JournalDb.journalSeen(db)
                }
            } else {
                // A mirror without `meta.sqlite` (a fresh install, or one an interrupted write
                // emptied) has no base at all: the only way into the vault is the reader snapshot.
                0 to 0
            }
            val missing = !mirror.exists(VaultPaths.META_DB)
            var adopted = false
            if (unpublished == 0 && (missing || seen == 0 || engine.snapshotIsNewer(state))) {
                val files = engine.downloadSnapshot(state)
                mirror.saveState(state)
                session?.reload()
                readLocalMeta()?.let { adoptCoordinates(it) }
                adopted = true
                note("journal: adopted reader snapshot ($files files)")
            }
            // 2. Apply what is new, then publish what this device queued.
            val (pulled, pushed) = withMetaDb { db ->
                // A snapshot already contains every op it published, so its cursors have to be
                // seeded *whenever one was adopted* — not only when the ledger is empty: the
                // desktop's own snapshot also carries the ops it received from other clients, which
                // made the old test skip seeding and replay (as fake conflicts) what was baked in.
                if (adopted || JournalDb.journalSeen(db) == 0) {
                    val seeded = JournalDb.seedSnapshotCursors(db)
                    note("journal: seeded $seeded client cursors from the local snapshot")
                }
                val pull = engine.pull(db, ops) { done, total ->
                    setProgress(SyncProgress("ops", done, total))
                }
                val push = engine.push(db)
                pull to push
            }
            if (pulled.gap == null || pulled.applied > 0 || pushed.pushed > 0) {
                val metaEntry = state.entry(VaultPaths.META_DB)
                if (metaEntry != null) {
                    state.record(VaultPaths.META_DB, metaEntry.size, metaEntry.etag)
                } else if (mirror.exists(VaultPaths.META_DB)) {
                    state.record(VaultPaths.META_DB, mirror.length(VaultPaths.META_DB), null)
                }
                mirror.saveState(state)
            }
            setBusy(null)
            setProgress(null)
            refreshInfo()
            syncStage()
            val conflictNote = if (pulled.conflicts > 0) {
                " · " + tr("%s تعارض").format(pulled.conflicts)
            } else ""
            val gapNote = if (pulled.gap != null) {
                " · " + tr("ادامه در همگام‌سازی بعدی")
            } else ""
            note(
                "journal sync done: applied=${pulled.applied} pushed=${pushed.pushed} " +
                    "conflicts=${pulled.conflicts} skipped=${pulled.skipped} gap=${pulled.gap} more=${pulled.more}"
            )
            tr("همگام شد — %s تغییر، %s فایل، %s کیلوبایت")
                .format(pulled.applied, pulled.downloaded, pulled.bytes / 1024) +
                conflictNote + gapNote
        } catch (e: Exception) {
            setBusy(null)
            setProgress(null)
            warn("journal sync failed: ${e.javaClass.simpleName}: ${e.message}")
            setError(tr("همگام‌سازی ناموفق: %s").format(e.message ?: e.javaClass.simpleName))
            tr("همگام‌سازی ناموفق: %s").format(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Run [block] against the authoritative metadata database.
     *
     * While unlocked that is the session's working copy (flushed back to the mirror afterwards);
     * while locked it is the mirror file itself, opened for this run and closed again.
     */
    private inline fun <T> withMetaDb(
        persist: Boolean = true,
        block: (android.database.sqlite.SQLiteDatabase) -> T,
    ): T {
        val active = session
        if (active != null) {
            val db = active.metaDatabase()
            // The phone wrote into this copy before the journal tables could travel in it.
            JournalStore.ensureSchema(db)
            return try {
                block(db)
            } finally {
                if (persist) active.commitExternalChanges()
            }
        }
        val db = JournalDb.open(mirror)
        return try {
            block(db)
        } finally {
            db.close()
        }
    }

    /** Download every normal blob (notes and attachments). Runs from the UI or a service. */
    suspend fun downloadEverything(
        onProgress: ((SyncProgress) -> Unit)? = null,
    ): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            val rows = localRows(readLocalMeta()) ?: return@withContext tr("ابتدا یک‌بار همگام‌سازی کن.")
            val config = config(readLocalMeta()) ?: return@withContext tr("کلیدهای S3 ذخیره نشده است.")
            val engine = SyncEngine(mirror, config, log = ::warn)
            val state = mirror.loadState()
            cancelRequested = false
            setBusy(tr("دریافت همهٔ فایل‌ها…"))
            return@withContext try {
                val result = engine.downloadBlobs(
                    rows = rows.filter { !it.isDir && it.blobId != null },
                    state = state,
                    onProgress = { p -> setProgress(p); onProgress?.invoke(p) },
                    phase = "all",
                    shouldStop = { cancelRequested },
                )
                mirror.saveState(state)
                setBusy(null)
                setProgress(null)
                refreshInfo()
                val tail = if (result.failed.isEmpty()) "" else tr("، %s ناموفق").format(result.failed.size)
                when {
                    result.cancelled -> tr("متوقف شد — %s فایل دریافت شد%s").format(result.downloaded, tail)
                    else -> tr("دریافت کامل شد — %s فایل (%s مگابایت)%s").format(result.downloaded, result.bytes / 1024 / 1024, tail)
                }
            } catch (e: Exception) {
                setBusy(null)
                setProgress(null)
                refreshInfo()
                tr("دریافت ناموفق: %s").format(e.message)
            }
        }
    }

    /** Ask a running [downloadEverything] to stop after the file in flight. */
    fun requestDownloadStop() {
        cancelRequested = true
    }

    private fun adoptCoordinates(meta: VaultMeta) {
        val settings = mirror.loadSettings()
        val merged = settings.copy(
            bucket = settings.bucket.ifBlank { meta.sync.bucket },
            prefix = if (settings.bucket.isBlank()) meta.sync.prefix else settings.prefix,
            endpoint = settings.endpoint.ifBlank { meta.sync.endpoint },
            region = settings.region.ifBlank { meta.sync.region },
        )
        if (merged != settings) mirror.saveSettings(merged)
    }

    // ── unlock ────────────────────────────────────────────────────────────────────
    suspend fun unlock(password: String): Boolean = mutex.withLock {
        withContext(Dispatchers.Default) {
            val metaFile = mirror.resolve(VaultPaths.META_FILE)
            if (!metaFile.isFile) {
                val message = tr("فایل متادیتا پیدا نشد؛ اول همگام‌سازی کن.")
                warn("unlock: $message (${metaFile.absolutePath})")
                setError(message)
                return@withContext false
            }
            setBusy(tr("باز کردن قفل… (Argon2id)"))
            try {
                val meta = VaultMeta.parse(metaFile.readText(Charsets.UTF_8))
                val argon = if (meta.kdf.algo == "argon2id") AndroidArgon2() else null
                val key = KeyDerivation.deriveMasterKey(password, meta.kdf, argon)
                if (!ir.maxv.securevault.core.Blob.checkCanary(key, meta.canary)) {
                    key.fill(0)
                    setBusy(null)
                    // Only the fact is logged, never the password or any derived material.
                    warn("unlock: canary mismatch (kdf=${meta.kdf.algo})")
                    setError(tr("گذرواژه نادرست است."))
                    return@withContext false
                }
                val active = openSession(meta, key)
                session?.close()
                session = active
                setBusy(null)
                setError(null)
                syncStage()
                refreshInfo()
                offerFingerprintIfUseful()
                true
            } catch (e: KdfUnavailable) {
                setBusy(null)
                warn("unlock: ${e.message}")
                setError(tr("این والت با الگوریتم پشتیبانی‌نشده ساخته شده است (%s).").format(e.message))
                false
            } catch (e: Exception) {
                setBusy(null)
                warn("unlock failed: ${e.javaClass.simpleName}: ${e.message}")
                setError(tr("باز کردن قفل ناموفق: %s").format(e.message ?: e.javaClass.simpleName))
                false
            }
        }
    }

    fun lock() {
        session?.close()
        session = null
        File(workDir, "store.dec").delete()
        _state.value = _state.value.copy(error = null, notice = null, offerBiometric = false)
        refreshBiometric()
        syncStage()
    }

    // ── fingerprint unlock (device-local, opt-in) ──────────────────────────────────
    /**
     * Offer the fingerprint route once, right after a *successful* password unlock.
     *
     * Nothing is asked before the user has proved they hold the password, and the offer disappears
     * for good once the record exists — the password can always be used instead.
     */
    private fun offerFingerprintIfUseful() {
        refreshBiometric()
        if (_state.value.biometric == BiometricState.OFF) {
            _state.value = _state.value.copy(offerBiometric = true)
        }
    }

    fun dismissBiometricOffer() {
        _state.value = _state.value.copy(offerBiometric = false)
    }

    /** A cipher to seal the master key with; the prompt must authorize it before [enableBiometric]. */
    fun biometricEncryptCipher(): Cipher? = biometric.encryptCipher()

    /** A cipher to read the sealed record with; the prompt must authorize it before [unlockWithBiometric]. */
    fun biometricDecryptCipher(): Cipher? = biometric.decryptCipher()

    /** Seal the running session's master key into the device keystore record. */
    suspend fun enableBiometric(cipher: Cipher): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            val active = session
            if (active == null) {
                setError(tr("برای فعال‌کردن اثر انگشت، اول گنجینه را با گذرواژه باز کن."))
                return@withContext false
            }
            val key = active.keyCopy()
            if (key == null) {
                setError(tr("کلید گنجینه در این نشست پیدا نشد؛ دوباره باز کن."))
                return@withContext false
            }
            val sealed = try {
                biometric.write(cipher, BiometricRecord(active.meta.vaultId, key))
            } finally {
                // the record holds its own copy; this one is ours to destroy
                key.fill(0)
            }
            if (!sealed) {
                warn("biometric: sealing the master key failed")
                setError(tr("ذخیرهٔ کلید اثر انگشت ناموفق بود."))
                return@withContext false
            }
            note("biometric unlock enabled (vault=${active.meta.vaultId.take(8)})")
            _state.value = _state.value.copy(offerBiometric = false)
            refreshBiometric()
            true
        }
    }

    /**
     * Open the vault from the sealed record instead of the password.
     *
     * Three things can go wrong and each is handled as "use the password": the sensor is bypassed
     * (no cipher), the record belongs to another vault / a recreated vault, or the key does not
     * decrypt the canary. In the last two the record is dropped, because it can never be good again.
     */
    suspend fun unlockWithBiometric(cipher: Cipher): Boolean = mutex.withLock {
        withContext(Dispatchers.Default) {
            val metaFile = mirror.resolve(VaultPaths.META_FILE)
            if (!metaFile.isFile) {
                val message = tr("فایل متادیتا پیدا نشد؛ اول همگام‌سازی کن.")
                warn("biometric unlock: $message")
                setError(message)
                return@withContext false
            }
            setBusy(tr("باز کردن قفل… (اثر انگشت)"))
            try {
                val meta = VaultMeta.parse(metaFile.readText(Charsets.UTF_8))
                val record = biometric.read(cipher)
                if (record == null) {
                    setBusy(null)
                    warn("biometric unlock: no readable record")
                    refreshBiometric()
                    setError(tr("خواندن کلید اثر انگشت ناموفق بود؛ با گذرواژه باز کن."))
                    return@withContext false
                }
                if (!record.matches(meta)) {
                    record.masterKey.fill(0)
                    biometric.clear()
                    setBusy(null)
                    warn("biometric unlock: record does not belong to this vault")
                    refreshBiometric()
                    setError(tr("کلید اثر انگشت با این گنجینه نمی‌خواند؛ با گذرواژه باز کن."))
                    return@withContext false
                }
                val active = openSession(meta, record.masterKey)
                session?.close()
                session = active
                setBusy(null)
                setError(null)
                syncStage()
                refreshInfo()
                refreshBiometric()
                note("unlocked with fingerprint")
                true
            } catch (e: Exception) {
                setBusy(null)
                warn("biometric unlock failed: ${e.javaClass.simpleName}: ${e.message}")
                setError(tr("باز کردن قفل با اثر انگشت ناموفق بود؛ با گذرواژه امتحان کن."))
                false
            }
        }
    }

    /** Turn the fingerprint route off: the sealed record and its keystore key both go. */
    fun disableBiometric() {
        biometric.clear()
        note("biometric unlock disabled")
        refreshBiometric()
    }

    fun onBackgrounded() {
        backgroundedAt = System.currentTimeMillis()
    }

    /** Lock after [autoLockMinutes] in the background (called when the app resumes). */
    fun onForegrounded() {
        if (backgroundedAt == 0L || session == null) return
        val minutes = (System.currentTimeMillis() - backgroundedAt) / 60_000.0
        if (autoLockMinutes > 0 && minutes >= autoLockMinutes) lock()
        backgroundedAt = 0L
    }

    private fun openSession(meta: VaultMeta, key: ByteArray): VaultSession {
        val active = VaultSession(context, mirror, meta, key, workDir)
        active.open()
        // The vault lives in the notification bar from the moment it is open: minimising the app
        // must not mean coming back to a cold start (or a dead download).
        VaultService.start(context)
        return active
    }

    // ── reading ───────────────────────────────────────────────────────────────────
    private fun activeSession(): VaultSession? = session

    fun children(folder: String): List<VaultRow> = activeSession()?.index?.children(folder).orEmpty()

    fun folderNote(folder: String): String? = activeSession()?.index?.folderNote(folder)

    fun fileNote(row: VaultRow): String? = activeSession()?.index?.fileNote(row.id)

    fun tagsOf(row: VaultRow): List<String> = activeSession()?.index?.tagsOf(row.id).orEmpty()

    fun row(path: String): VaultRow? = activeSession()?.index?.row(path)

    /** A note's infobox fields and the links pointing at it (metadata, so it reads while locked). */
    fun relationsOf(path: String): RelationsView =
        activeSession()?.index?.relationsOf(path) ?: RelationsView(emptyList(), emptyList())

    /** One page of the knowledge graph (the desktop `vault.graph` contract). */
    fun graphBatch(
        limit: Int = Graph.BATCH_SIZE,
        seeds: Collection<String>? = null,
        exclude: Collection<String>? = null,
    ): GraphBatch = activeSession()?.index?.graphBatch(limit, seeds, exclude)
        ?: GraphBatch(emptyList(), emptyList(), 0, 0, false)

    /** The learning cycle as the metadata describes it, split into due and ahead. */
    fun learningCards(now: Long = System.currentTimeMillis()): LearningView =
        activeSession()?.index?.learningCards(now) ?: LearningView(emptyList(), emptyList())

    /** Bookmarks and browsing history from the decrypted content store (empty while locked). */
    fun browserData(): BrowserData = session?.browserData() ?: BrowserData(emptyList(), emptyList())

    /**
     * Apply one review action and report it in one line; `null` when the vault is locked.
     *
     * The schedule is plaintext metadata, so this also refreshes the notification bar: whatever is
     * still due is reminded, and an empty day clears the reminder.
     */
    suspend fun learning(row: VaultRow, action: LearningAction): String? =
        withContext(Dispatchers.IO) {
            val active = activeSession() ?: return@withContext null
            val change = active.learning(row, action)
            refreshInfo()
            DueReminder.refresh(context)
            val title = VaultPaths.titleOf(change.path)
            when {
                // A finished cycle drops the row exactly like a stop, but it is not the same news.
                change.stage >= Learning.TOTAL -> tr("«%s»: دورهٔ یادگیری تمام شد.").format(title)
                change.removed -> tr("«%s» از یادگیری خارج شد.").format(title)
                else -> tr("ثبت شد؛ کارت بعدی %s").format(dueDate(change.due))
            }
        }

    /** A due moment as the plain «YYYY-MM-DD» the desktop's own toast shows. */
    private fun dueDate(due: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(due))

    /**
     * Create a new note in [folder] and return its row.
     *
     * The name is the first free «یادداشت N» in that folder, so the list reads in creation order and a
     * second tap never overwrites the first note.
     */
    suspend fun createNote(folder: String): VaultRow? = withContext(Dispatchers.IO) {
        val active = activeSession() ?: return@withContext null
        val base = if (folder.isBlank()) "" else folder.trimEnd('/') + "/"
        var index = 1
        while (active.index.row("${base}یادداشت $index.md") != null) index++
        val row = active.createNote("${base}یادداشت $index.md")
        rememberNoteFolder(folder)
        refreshInfo()
        row
    }

    /**
     * Create a standard credential entry (`/رمزها/...`, sensitivity `secretfile`) and return its row.
     *
     * The body is the shared template, so the entry shows up in the credential card and the browser
     * add-on exactly like a migrated one — no separate "credential format" on the phone.
     */
    suspend fun createCredential(
        site: String,
        category: String = "",
        username: String = "",
        password: String = "",
        url: String = "",
        otp: String = "",
    ): VaultRow? = withContext(Dispatchers.IO) {
        val active = activeSession() ?: return@withContext null
        val body = CredentialTemplate.body(site, category, username, password, url, otp)
        var path = CredentialTemplate.path(site, category)
        var suffix = 2
        while (active.index.row(path) != null) {
            path = CredentialTemplate.path("${site.trim()} (${suffix})", category)
            suffix++
        }
        val row = active.createNote(path, body, sensitivity = "secretfile")
        refreshInfo()
        row
    }

    /** The folder the last note lived in — where the notification's «یادداشت جدید» writes. */
    fun lastNoteFolder(): String =
        context.getSharedPreferences(NOTE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LAST_FOLDER, "")
            .orEmpty()

    private fun rememberNoteFolder(folder: String) {
        context.getSharedPreferences(NOTE_PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LAST_FOLDER, folder).apply()
    }

    /**
     * Save an edited note: seal it, index it, queue the operation. Returns the refreshed row, or
     * `null` when the vault is locked.
     */
    suspend fun saveNote(path: String, text: String, newTitle: String? = null): VaultRow? =
        withContext(Dispatchers.IO) {
        val active = activeSession() ?: return@withContext null
        var row = active.index.row(path) ?: return@withContext null
        val wanted = newTitle?.trim()
        if (!wanted.isNullOrEmpty() && wanted != VaultPaths.titleOf(row.path)) {
            val parent = VaultPaths.parentOf(row.path)
            val name = VaultPaths.nameOf(row.path)
            val extension = name.substringAfterLast('.', "")
            val target = (if (parent.isEmpty()) "" else "$parent/") + wanted +
                (if (extension.isEmpty()) "" else ".$extension")
            if (active.index.row(target) == null) row = active.renameNote(row, target)
        }
        val refreshed = active.saveNote(row, text)
        rememberNoteFolder(VaultPaths.parentOf(row.path))
        refreshInfo()
        note("saved ${row.path} at revision ${refreshed.path}")
        refreshed
    }

    fun readNote(row: VaultRow): NoteContent = activeSession()?.note(row)
        ?: throw IllegalStateException("vault_locked")

    fun imageFor(url: String): ByteArray? {
        val active = activeSession() ?: return null
        if (url.startsWith("data:")) return active.dataUriBytes(url)
        val row = active.attachmentRow(url) ?: return null
        return active.imageBytes(row)
    }

    fun attachmentDownloaded(url: String): Boolean {
        val active = activeSession() ?: return false
        val row = active.attachmentRow(url) ?: return false
        return active.isDownloaded(row)
    }

    fun isDownloaded(row: VaultRow): Boolean = activeSession()?.isDownloaded(row) ?: false

    fun attachmentRow(url: String): VaultRow? = activeSession()?.attachmentRow(url)

    suspend fun downloadRow(row: VaultRow): Boolean = withContext(Dispatchers.IO) {
        val config = config(session?.meta) ?: return@withContext false
        val engine = SyncEngine(mirror, config, log = ::warn)
        val ok = engine.downloadOne(row)
        if (ok) {
            val state = mirror.loadState()
            val blobId = row.blobId
            if (blobId != null) state.record(VaultPaths.blobPath(blobId), row.size, null)
            mirror.saveState(state)
            refreshInfo()
        }
        ok
    }

    /**
     * Recover a file row whose blob id was blanked by a `note` op (fixed in [JournalIndex]).
     *
     * The put op that created the file is still the newest one for that path in the op log; taking
     * its payload restores the blob id and size without touching the revision (the op was already
     * applied, so moving the revision here would desync this device). Returns the reloaded row.
     */
    suspend fun repairRow(path: String): VaultRow? = mutex.withLock {
        withContext(Dispatchers.IO) {
            // Two screens can ask for the same note at once; the first repair already fixed it.
            val current = activeSession()?.index?.row(path)
            if (current != null && current.blobId != null) return@withContext current
            val meta = session?.meta ?: readLocalMeta() ?: return@withContext null
            val config = config(meta) ?: return@withContext null
            val sync = JournalSync(
                mirror,
                config,
                JournalStore.clientId(context, meta.vaultId),
                meta.vaultId,
                log = ::warn,
            )
            val op = try {
                sync.findPut(path)
            } catch (e: Exception) {
                warn("repair: ${e.javaClass.simpleName}: ${e.message}")
                null
            } ?: return@withContext null
            val payload = op.optJSONObject("payload") ?: return@withContext null
            val repaired = withMetaDb(persist = true) { db -> JournalDb.repairRow(db, path, payload) }
            if (!repaired) return@withContext null
            note("repair: restored $path")
            activeSession()?.index?.row(path)
        }
    }

    suspend fun search(
        query: String,
        titlesOnly: Boolean = false,
        secretsOnly: Boolean = false,
    ): SearchOutcome? = withContext(Dispatchers.Default) {
        val active = activeSession() ?: return@withContext null
        active.search(query, titlesOnly, secretsOnly) { done, total ->
            setProgress(SyncProgress(tr("جست‌وجو"), done, total))
        }.also {
            setProgress(null)
        }
    }

    fun notesMissingLocally(): Int = activeSession()?.missingTextCount() ?: 0

    // ── recently opened (device-local) ────────────────────────────────────────────
    /**
     * The files opened on this device, newest first, resolved against the open vault.
     *
     * Entries whose file no longer exists are left out of the view (the desktop may have deleted or
     * moved it); a stale row costs nothing and ages out of the bounded file by itself.
     */
    fun recentItems(limit: Int = RecentList.MAX_ENTRIES): List<RecentItem> {
        val active = activeSession() ?: return emptyList()
        return recent.load().take(limit).mapNotNull { entry ->
            val row = active.index.row(entry.path)?.takeIf { !it.isDir } ?: return@mapNotNull null
            RecentItem(
                path = row.path,
                title = row.title,
                parent = VaultPaths.parentOf(row.path),
                isSecret = row.isSecret,
                downloaded = active.isDownloaded(row),
                openedAt = entry.openedAt,
                opens = entry.opens,
                emoji = row.emoji,
            )
        }
    }

    /** Remember a note that was actually opened (never called for a folder). */
    fun recordOpened(path: String) {
        if (path.isBlank()) return
        recent.record(path)
    }

    fun clearRecent() {
        recent.clear()
        note("recently-opened list cleared")
    }

    // ── maintenance ───────────────────────────────────────────────────────────────
    fun wipeLocalCopy() {
        session?.close()
        session = null
        biometric.clear()
        recent.clear()
        mirror.clear()
        mirror.clearCredentials()
        mirror.saveState(SyncState())
        File(workDir, "store.dec").delete()
        _state.value = AppState(stage = AppStage.SETUP)
        refreshBiometric()
    }

    /** True once the vault's own metadata is on the device (i.e. a sync has landed). */
    fun hasLocalVault(): Boolean = mirror.hasMetadata()

    fun refreshInfo() {
        _state.value = _state.value.copy(info = readInfo())
    }

    private fun readInfo(): VaultInfo? {
        val meta = readLocalMeta() ?: return null
        val indexSize = localRowCount()
        val notesCount = noteRowCount()
        val downloaded = downloadedTextCount()
        val stats = downloadStats(meta)
        return VaultInfo(
            vaultId = meta.vaultId,
            kdfAlgo = meta.kdf.algo,
            argonMemoryMib = meta.kdf.memoryKib / 1024,
            argonTimeCost = meta.kdf.timeCost,
            argonParallelism = meta.kdf.parallelism,
            notes = notesCount.first,
            folders = notesCount.second,
            secrets = secretsCount(),
            downloadedNotes = downloaded,
            localBytes = mirror.sizeBytes(),
            lastSyncAt = mirror.loadState().lastSyncAt(),
            syncPrefix = meta.sync.prefix.ifBlank { mirror.loadSettings().prefix },
            files = stats.files,
            downloadedFiles = stats.downloaded,
            remainingBytes = stats.remainingBytes,
        )
    }

    /** The exact local state: how many files exist, how many are here whole, what is left. */
    private fun downloadStats(meta: VaultMeta?): DownloadSummary.Summary {
        val rows = localRows(meta).filter { !it.isDir && it.blobId != null }
        return DownloadSummary.of(
            sizes = rows.map { it.size },
            localLengths = rows.map { row -> mirror.length(VaultPaths.blobPath(row.blobId!!)) },
        )
    }

    /** The info we can show while locked: metadata is plaintext by design (docs/SECURITY.md §2). */
    private fun readInfoWithoutNotes(): VaultInfo? = readInfo()

    private fun readLocalMeta(): VaultMeta? = try {
        mirror.readText(VaultPaths.META_FILE)?.let { VaultMeta.parse(it) }
    } catch (e: Exception) {
        null
    }

    private fun localRowCount(): Int = mirror.countFiles()

    /** Counts read straight from the plaintext meta.sqlite, no key needed. */
    private fun noteRowCount(): Pair<Int, Int> {
        val source = mirror.resolve(VaultPaths.META_DB)
        if (!source.isFile) return 0 to 0
        return try {
            val copy = VaultIndex.workingCopy(source, workDir, "counts.sqlite")
            val db = android.database.sqlite.SQLiteDatabase.openDatabase(copy.absolutePath, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)
            val files = db.rawQuery("SELECT COUNT(*) FROM files WHERE is_dir=0", null).use { it.moveToFirst(); it.getInt(0) }
            val dirs = db.rawQuery("SELECT COUNT(*) FROM files WHERE is_dir=1", null).use { it.moveToFirst(); it.getInt(0) }
            db.close()
            copy.delete()
            files to dirs
        } catch (e: Exception) {
            0 to 0
        }
    }

    private fun secretsCount(): Int {
        val source = mirror.resolve(VaultPaths.META_DB)
        if (!source.isFile) return 0
        return try {
            val copy = VaultIndex.workingCopy(source, workDir, "counts2.sqlite")
            val db = android.database.sqlite.SQLiteDatabase.openDatabase(copy.absolutePath, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)
            val count = db.rawQuery("SELECT COUNT(*) FROM files WHERE is_dir=0 AND sensitivity<>'normal'", null).use { it.moveToFirst(); it.getInt(0) }
            db.close()
            copy.delete()
            count
        } catch (e: Exception) {
            0
        }
    }

    private fun downloadedTextCount(): Int {
        val active = session ?: return 0
        return active.index.textFiles().count { active.isDownloaded(it) }
    }

    /** Rows out of the local metadata without opening a session (used by sync prefetch). */
    private fun localRows(meta: VaultMeta?): List<VaultRow> {
        val source = mirror.resolve(VaultPaths.META_DB)
        if (!source.isFile) return emptyList()
        return try {
            val copy = VaultIndex.workingCopy(source, workDir, "sync-rows.sqlite")
            val db = android.database.sqlite.SQLiteDatabase.openDatabase(copy.absolutePath, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)
            val index = VaultIndex.load(db)
            db.close()
            copy.delete()
            index.rows
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun setBusy(text: String?) {
        _state.value = _state.value.copy(busy = text)
    }

    private fun setProgress(progress: SyncProgress?) {
        _state.value = _state.value.copy(progress = progress)
    }

    private fun setError(text: String?) {
        _state.value = _state.value.copy(error = text)
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null, notice = null)
    }

    /** Export a small JSON breadcrumb of the local mirror (used by the self-check screen). */
    fun localInventory(): String {
        val rows = mirror.walk()
        val json = JSONArray()
        rows.sorted().take(500).forEach { json.put(it) }
        return JSONObject()
            .put("files", rows.size)
            .put("bytes", mirror.sizeBytes())
            .put("sample", json)
            .toString(2)
    }

    companion object {
        /** `adb logcat -s SecureVault` */
        const val TAG = "SecureVault"

        /** One log line from anywhere in the app, under the one tag logcat filters on. */
        fun log(message: String) {
            android.util.Log.i(TAG, message)
        }

        /** Where the notification's «یادداشت جدید» remembers to write. */
        private const val NOTE_PREFS = "securevault.notes"
        private const val KEY_LAST_FOLDER = "last_folder"

        @Volatile
        private var sharedRepo: VaultRepository? = null

        /**
         * The one repository of this process.
         *
         * The download service and the UI must look at the same state — otherwise background
         * progress is invisible until the screen is recreated.
         */
        fun shared(context: Context): VaultRepository =
            sharedRepo ?: synchronized(this) {
                sharedRepo ?: VaultRepository(context.applicationContext).also { sharedRepo = it }
            }
    }
}
