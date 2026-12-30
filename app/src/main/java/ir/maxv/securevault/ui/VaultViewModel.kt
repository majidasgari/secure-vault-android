package ir.maxv.securevault.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ir.maxv.securevault.data.VaultService
import ir.maxv.securevault.data.LocalSettings
import ir.maxv.securevault.data.RecentItem
import ir.maxv.securevault.data.SearchOutcome
import ir.maxv.securevault.data.VaultRepository
import ir.maxv.securevault.data.VaultRow
import ir.maxv.securevault.data.VaultSession
import ir.maxv.securevault.core.AppStage
import ir.maxv.securevault.core.LearningAction
import ir.maxv.securevault.core.RelationsView
import ir.maxv.securevault.core.VaultPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.crypto.Cipher
import ir.maxv.securevault.core.tr

/** Where the unlocked app currently is. */
sealed class Route {
    data class Folder(val path: String) : Route()
    data class Note(
        val path: String,
        val highlight: String? = null,
        /** Open straight into the editor (a note that was just created has nothing to read). */
        val edit: Boolean = false,
    ) : Route()
    data class Search(
        /** Opened from the notification: focus the query field so he can just type. */
        val focus: Boolean = false,
    ) : Route()
    data object Recent : Route()
    data object Folders : Route()
    /** The knowledge graph: entity notes and their labelled edges. */
    data object Graph : Route()
    /** Bookmarks and browsing history synced into the vault. */
    data object Browser : Route()
    /** [focus] is the card the learning reminder named, so the screen can land on it. */
    data class Learning(val focus: String? = null) : Route()
}

class VaultViewModel(application: Application) : AndroidViewModel(application) {

    /** The process-wide repository: the download service updates the same state the UI reads. */
    val repository = VaultRepository.shared(application)

    val state = repository.state

    private val _routes = MutableStateFlow<Route>(Route.Recent)
    val routes: StateFlow<Route> = _routes.asStateFlow()

    private val _search = MutableStateFlow<SearchOutcome?>(null)
    val search: StateFlow<SearchOutcome?> = _search.asStateFlow()

    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching.asStateFlow()

    private val _note = MutableStateFlow<NoteView?>(null)
    private val _saving = MutableStateFlow(false)
    private val _pendingNote = MutableStateFlow<String?>(null)
    private val _pendingSearch = MutableStateFlow(false)
    val note: StateFlow<NoteView?> = _note.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Set when the user taps an image whose blob is not on the device yet. */
    private val _pendingImage = MutableStateFlow<String?>(null)
    val pendingImage: StateFlow<String?> = _pendingImage.asStateFlow()

    /** Bumped after every learning action: the learning screen re-reads the schedule on it. */
    private val _learningRev = MutableStateFlow(0)
    val learningRev: StateFlow<Int> = _learningRev.asStateFlow()

    /** Bumped after sync, unlock and learning actions: the browser screen re-reads its tables. */
    private val _browserRev = MutableStateFlow(0)
    val browserRev: StateFlow<Int> = _browserRev.asStateFlow()

    /** A pending fingerprint prompt the UI must run (the prompt needs an Activity). */
    private val _biometricRequest = MutableStateFlow<BiometricRequest?>(null)
    val biometricRequest: StateFlow<BiometricRequest?> = _biometricRequest.asStateFlow()

    /** Files opened on this device, newest first — the shortcut back to what he actually uses. */
    private val _recents = MutableStateFlow<List<RecentItem>>(emptyList())
    val recents: StateFlow<List<RecentItem>> = _recents.asStateFlow()

    private var lastOpenedPath: String? = null
    private var lastOpenedAt: Long = 0L

    // ── autofill picker ──────────────────────────────────────────────────────────
    /** The host the picker is open for (set from the fill request), or null when it is closed. */
    private val _autofillHost = MutableStateFlow<String?>(null)
    val autofillHost: StateFlow<String?> = _autofillHost.asStateFlow()

    private val _autofillOptions = MutableStateFlow<List<VaultSession.AutofillEntry>>(emptyList())
    val autofillOptions: StateFlow<List<VaultSession.AutofillEntry>> = _autofillOptions.asStateFlow()

    private val _autofillResult = MutableStateFlow<AutofillResult?>(null)
    val autofillResult: StateFlow<AutofillResult?> = _autofillResult.asStateFlow()

    /** How the picker ended; the activity turns a pick into the fill the system asked for. */
    sealed interface AutofillResult {
        data class Picked(val entry: VaultSession.AutofillEntry) : AutofillResult
        data object Cancelled : AutofillResult
    }

    fun startAutofillPick(host: String) {
        _autofillHost.value = host
        refreshAutofillOptions()
    }

    /** Re-read the candidates (cheap when the session is open, empty while it is locked). */
    fun refreshAutofillOptions() {
        val host = _autofillHost.value ?: return
        _autofillOptions.value = repository.autofillCandidates(host, limit = 20)
    }

    fun pickAutofill(entry: VaultSession.AutofillEntry) {
        _autofillResult.value = AutofillResult.Picked(entry)
        _autofillHost.value = null
    }

    fun cancelAutofill() {
        _autofillResult.value = AutofillResult.Cancelled
        _autofillHost.value = null
        _autofillOptions.value = emptyList()
    }

    fun clearAutofillResult() {
        _autofillResult.value = null
    }


    /** What the prompt is for. */
    enum class BiometricMode { UNLOCK, ENABLE }

    data class BiometricRequest(
        val cipher: Cipher,
        val mode: BiometricMode,
        val title: String,
        val subtitle: String,
        val negative: String,
    )

    data class NoteView(
        val row: VaultRow,
        val text: String?,
        val note: String?,
        val tags: List<String>,
        val locked: Boolean,
        val error: String?,
        /** The note's infobox fields and the links pointing at it (metadata, shown even when locked). */
        val relations: RelationsView = RelationsView(emptyList(), emptyList()),
    )

    init {
        repository.bootstrap()
    }

    fun consumeMessage() {
        _message.value = null
        repository.clearError()
    }

    fun onResume() = repository.onForegrounded()

    fun onPause() = repository.onBackgrounded()

    // ── setup / connection ────────────────────────────────────────────────────────
    fun saveSetup(settings: LocalSettings, access: String?, secret: String?) {
        repository.saveSetup(settings, access, secret)
    }

    fun testConnection() = viewModelScope.launch {
        _message.value = repository.testConnection()
    }

    fun sync() = viewModelScope.launch {
        val result = repository.sync()
        _message.value = result
        refreshOpenNote()
        refreshRecents()
        _browserRev.value += 1
    }

    /**
     * Download the rest of the vault inside the background service, so minimising the app (or the
     * screen sleeping) does not stop it. Progress arrives through [state]; the notification shows
     * it too.
     */
    fun downloadEverything() {
        val app = getApplication<Application>()
        if (repository.hasLocalVault() && state.value.info?.remainingFiles == 0) {
            _message.value = tr("همهٔ فایل‌ها روی این گوشی است.")
            return
        }
        VaultService.download(app)
        _message.value = tr("دریافت در پس‌زمینه ادامه دارد — پیشرفتش را از نوار اعلان ببین.")
    }

    fun stopDownload() {
        VaultService.stopDownload(getApplication())
        _message.value = tr("درخواست توقف ثبت شد.")
    }

    fun unlock(password: String) = viewModelScope.launch {
        val ok = repository.unlock(password)
        if (ok) afterUnlock()
    }

    /**
     * Where to land once the vault opens.
     *
     * The pending targets are applied **here**, not from a `LaunchedEffect`: the stage turns
     * UNLOCKED inside the repository, so a UI effect can run before this coroutine resumes, and the
     * plain `Route.Recent` it sets afterwards would wipe the screen the notification asked for.
     */
    private fun afterUnlock() {
        _search.value = null
        refreshRecents()
        _browserRev.value += 1
        val learning = _pendingLearning.value
        val note = _pendingNote.value
        val search = _pendingSearch.value
        _pendingLearning.value = null
        _pendingNote.value = null
        _pendingSearch.value = false
        when {
            learning != null -> _routes.value = learning
            note != null -> openNote(note, edit = true)
            search -> openSearch(focus = true)
            else -> _routes.value = Route.Recent
        }
    }

    fun lock() {
        repository.lock()
        _note.value = null
        _search.value = null
        _recents.value = emptyList()
    }

    fun wipe() {
        repository.wipeLocalCopy()
        _note.value = null
        _search.value = null
        _routes.value = Route.Folder("")
        _recents.value = emptyList()
    }

    fun updateSettings(settings: LocalSettings) = repository.updateSettings(settings)

    // ── fingerprint ───────────────────────────────────────────────────────────────
    /** Ask for the sensor, then open the vault from the sealed record. */
    fun requestBiometricUnlock() = viewModelScope.launch {
        val cipher = withContext(Dispatchers.IO) { repository.biometricDecryptCipher() }
        if (cipher == null) {
            _message.value = tr("کلید اثر انگشت روی این دستگاه در دسترس نیست؛ با گذرواژه باز کن.")
            repository.refreshBiometric()
            return@launch
        }
        _biometricRequest.value = BiometricRequest(
            cipher = cipher,
            mode = BiometricMode.UNLOCK,
            title = tr("گشودن گنجینه"),
            subtitle = tr("اثر انگشتت را روی حسگر بگذار"),
            negative = tr("گذرواژه"),
        )
    }

    /** Ask for the sensor to seal the running key, so later unlocks need no password. */
    fun requestBiometricEnable() = viewModelScope.launch {
        repository.dismissBiometricOffer()
        val cipher = withContext(Dispatchers.IO) { repository.biometricEncryptCipher() }
        if (cipher == null) {
            _message.value = tr("حسگر اثر انگشت در دسترس نیست یا اثری ثبت نشده است.")
            repository.refreshBiometric()
            return@launch
        }
        _biometricRequest.value = BiometricRequest(
            cipher = cipher,
            mode = BiometricMode.ENABLE,
            title = tr("گشودن با اثر انگشت"),
            subtitle = tr("برای مهر کردن کلید گنجینه، اثر انگشتت را بگذار"),
            negative = tr("بی‌خیال"),
        )
    }

    /** The UI swallowed the request (e.g. no Activity); drop it. */
    fun consumeBiometricRequest() {
        _biometricRequest.value = null
    }

    fun onBiometricResult(outcome: BiometricOutcome, request: BiometricRequest) = viewModelScope.launch {
        _biometricRequest.value = null
        when (outcome) {
            is BiometricOutcome.Cancelled -> Unit

            is BiometricOutcome.Failed -> _message.value = outcome.message

            is BiometricOutcome.Unlocked -> when (request.mode) {
                BiometricMode.UNLOCK -> {
                    val ok = repository.unlockWithBiometric(outcome.cipher)
                    if (ok) afterUnlock()
                }

                BiometricMode.ENABLE -> {
                    val ok = repository.enableBiometric(outcome.cipher)
                    _message.value = if (ok) tr("از این پس می‌توانی گنجینه را با اثر انگشت باز کنی.") else null
                }
            }
        }
    }

    fun dismissBiometricOffer() = repository.dismissBiometricOffer()

    /** Settings switch: on asks the sensor first, off drops the sealed record immediately. */
    fun setBiometricEnabled(enabled: Boolean) {
        if (enabled) requestBiometricEnable() else repository.disableBiometric()
    }

    // ── navigation ────────────────────────────────────────────────────────────────
    fun openFolder(path: String) {
        _routes.value = Route.Folder(path)
    }

    fun openSearch(focus: Boolean = false) {
        _routes.value = Route.Search(focus)
    }

    /** The learning cycle. Reading is not recorded here: the phone is read-only by design. */
    fun openRecents() {
        _routes.value = Route.Recent
        refreshRecents()
    }

    fun openFolders() {
        _routes.value = Route.Folders
    }

    fun openGraph() {
        _routes.value = Route.Graph
    }

    /** The browser section: bookmarks and history from the vault's content store. */
    fun openBrowser() {
        _routes.value = Route.Browser
    }

    fun openLearning(focus: String? = null) {
        _routes.value = Route.Learning(focus)
    }

    fun openNote(path: String, highlight: String? = null, edit: Boolean = false) {
        val row = repository.row(path)
        if (row == null) {
            _message.value = tr("یادداشت پیدا نشد: %s").format(path)
            return
        }
        rememberOpened(row.path)
        _routes.value = Route.Note(path, highlight, edit)
        loadNote(row, reveal = !row.isSecret)
    }

    // ── recently opened ───────────────────────────────────────────────────────────
    /**
     * Count one open.
     *
     * The same note gets opened twice in a row by the UI (the tap, then the screen's own load
     * effect), so repeats inside a few seconds do not bump the counter again — otherwise "۹ بار"
     * would just mean "he scrolled past it".
     */
    private fun rememberOpened(path: String) {
        val now = System.currentTimeMillis()
        if (path == lastOpenedPath && now - lastOpenedAt < OPEN_DEDUPE_MS) return
        lastOpenedPath = path
        lastOpenedAt = now
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.recordOpened(path) }
            refreshRecents()
        }
    }

    /** Re-read the list (a disk read, so never on the main thread). */
    fun refreshRecents() = viewModelScope.launch {
        _recents.value = withContext(Dispatchers.IO) { repository.recentItems() }
    }

    fun clearRecents() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.clearRecent() }
            _recents.value = emptyList()
        }
    }

    /**
     * Create a note next to the one being read (or in the folder being browsed) and open its editor.
     */
    fun newNote() {
        val folder = when (val current = _routes.value) {
            is Route.Folder -> current.path
            is Route.Note -> ir.maxv.securevault.core.VaultPaths.parentOf(current.path)
            // The folders page has no "current folder": write where the last note was, like the
            // notification action does, and fall back to the root.
            else -> repository.lastNoteFolder()
        }
        viewModelScope.launch {
            val row = repository.createNote(folder)
            if (row == null) {
                _message.value = tr("ساخت یادداشت ناموفق بود — والت قفل است.")
            } else {
                _routes.value = Route.Note(row.path, edit = true)
                loadNote(row, reveal = true)
            }
        }
    }

    /** A standard credential entry, created from a small form and opened for filling in. */
    fun newCredential(
        site: String,
        category: String,
        username: String,
        password: String,
        url: String,
        otp: String,
    ) {
        viewModelScope.launch {
            val row = repository.createCredential(site, category, username, password, url, otp)
            if (row == null) {
                _message.value = tr("ساخت فایل رمز ناموفق بود — والت قفل است.")
            } else {
                _routes.value = Route.Note(row.path, edit = true)
                loadNote(row, reveal = true)
            }
        }
    }

    /**
     * A target a notification asked for while the vault was locked. `afterUnlock()` applies it.
     *
     * Deciding here instead of in a `LaunchedEffect` is deliberate: the stage turns UNLOCKED inside
     * the repository, so a UI effect can run *before* the unlock coroutine resumes and its own
     * `Route.Recent` then wipes the screen the notification asked for.
     */
    private val _pendingLearning = MutableStateFlow<Route.Learning?>(null)

    fun learningFromNotification(path: String?) {
        val target = Route.Learning(path)
        if (unlocked()) _routes.value = target else _pendingLearning.value = target
    }

    fun searchFromNotification() {
        if (unlocked()) openSearch(focus = true) else _pendingSearch.value = true
    }

    fun openNoteFromNotification(path: String) {
        if (unlocked()) openNote(path, edit = true) else _pendingNote.value = path
    }

    private fun unlocked(): Boolean = state.value.stage == AppStage.UNLOCKED

    /**
     * Apply a review action on the learning screen and re-read the schedule.
     *
     * [learningRev] is bumped so the screen's `remember` key changes: the card that was just reviewed
     * must leave the due list without a sync.
     */
    fun learning(row: VaultRow, action: LearningAction) = viewModelScope.launch {
        val message = try {
            repository.learning(row, action)
        } catch (e: Exception) {
            tr("ثبت نشد: %s").format(e.message)
        }
        _message.value = message ?: tr("ذخیره نشد — والت قفل است.")
        _learningRev.value += 1
        _browserRev.value += 1
    }

    /** Whether a save is in flight (the editor disables its button). */
    val saving: StateFlow<Boolean> get() = _saving

    /**
     * Write the open note's raw markdown into [uri] (the file the system's save dialog handed back).
     *
     * The text is already decrypted in [note]; nothing new is read from the vault, and a secret note
     * can only be exported after it was revealed.
     */
    fun exportNote(uri: Uri) = viewModelScope.launch {
        val open = _note.value ?: return@launch
        val text = open.text ?: return@launch
        _message.value = try {
            withContext(Dispatchers.IO) {
                val stream = getApplication<Application>().contentResolver.openOutputStream(uri)
                    ?: error(tr("مقصد باز نشد"))
                stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            }
            tr("ذخیره شد: %s").format(VaultPaths.nameOf(open.row.path))
        } catch (e: Exception) {
            tr("ذخیره نشد: %s").format(e.message)
        }
    }

    /**
     * Save the edited body and stay on the note, now at the new revision.
     *
     * The write seals the content and queues the operation inside the vault, so a failed save is
     * reported instead of leaving the screen claiming success.
     */
    fun saveNote(text: String, title: String? = null) = viewModelScope.launch {
        val current = _note.value ?: return@launch
        _saving.value = true
        try {
            val row = repository.saveNote(current.row.path, text, title)
            if (row == null) {
                _message.value = tr("ذخیره نشد — والت قفل است.")
            } else {
                loadNote(row, reveal = true)
            }
        } catch (e: Exception) {
            _message.value = tr("ذخیره نشد: %s").format(e.message)
        } finally {
            _saving.value = false
        }
    }

    fun back() {
        val current = _routes.value
        _routes.value = when (current) {
            is Route.Note -> Route.Folder(ir.maxv.securevault.core.VaultPaths.parentOf(current.path))
            is Route.Search -> Route.Folder("")
            Route.Recent -> Route.Folder("")
            Route.Folders -> Route.Folder("")
            Route.Graph -> Route.Folder("")
            Route.Browser -> Route.Folder("")
            is Route.Learning -> Route.Folder("")
            is Route.Folder -> if (current.path.isEmpty()) Route.Recent else Route.Folder(
                ir.maxv.securevault.core.VaultPaths.parentOf(current.path)
            )
        }
    }

    /** True on the app's home screen (the recents page) — the one place back means "leave". */
    fun atRoot(): Boolean = _routes.value is Route.Recent

    // ── note reading ──────────────────────────────────────────────────────────────
    private fun loadNote(row: VaultRow, reveal: Boolean) = viewModelScope.launch {
        var target = row
        if (!target.isDir && target.blobId == null) {
            // A note op blanked this row's blob id in an older build; the put op still has it.
            target = repository.repairRow(target.path) ?: target
        }
        if (!reveal && target.isSecret) {
            _note.value = NoteView(
                target, null, null, emptyList(), locked = true, error = null,
                relations = repository.relationsOf(target.path),
            )
            return@launch
        }
        if (!repository.isDownloaded(target)) {
            val ok = repository.downloadRow(target)
            if (!ok) {
                _note.value = NoteView(
                    target, null, null, emptyList(), locked = false, error = tr("دریافت فایل ناموفق بود."),
                    relations = repository.relationsOf(target.path),
                )
                return@launch
            }
        }
        try {
            val content = repository.readNote(target)
            _note.value = NoteView(
                row = content.row,
                text = content.text,
                note = content.note,
                tags = content.tags,
                locked = false,
                error = null,
                relations = repository.relationsOf(content.row.path),
            )
        } catch (e: Exception) {
            _note.value = NoteView(
                target, null, null, emptyList(), locked = false, error = e.message ?: tr("خطای ناشناخته"),
                relations = repository.relationsOf(target.path),
            )
        }
    }

    fun revealSecret() {
        val current = _note.value ?: return
        loadNote(current.row, reveal = true)
    }

    private fun refreshOpenNote() {
        val current = _note.value ?: return
        val row = repository.row(current.row.path) ?: return
        loadNote(row, reveal = true)
    }

    // ── search ────────────────────────────────────────────────────────────────────
    fun runSearch(query: String, titlesOnly: Boolean, secretsOnly: Boolean = false) = viewModelScope.launch {
        if (query.isBlank()) {
            _search.value = null
            return@launch
        }
        _searching.value = true
        _search.value = repository.search(query, titlesOnly, secretsOnly)
        _searching.value = false
    }

    fun clearSearch() {
        _search.value = null
    }

    // ── images ────────────────────────────────────────────────────────────────────
    fun imageBytes(url: String): ByteArray? = repository.imageFor(url)

    fun imageDownloaded(url: String): Boolean = repository.attachmentDownloaded(url)

    fun requestImage(url: String) = viewModelScope.launch {
        val row = repository.attachmentRow(url)
        if (row == null) {
            _message.value = tr("این تصویر در والت پیدا نشد.")
            return@launch
        }
        val ok = repository.downloadRow(row)
        _message.value = if (ok) tr("تصویر دریافت شد.") else tr("دریافت تصویر ناموفق بود.")
        refreshOpenNote()
    }

    companion object {
        /** Two opens of the same note inside this window count as one (the UI loads a note twice). */
        private const val OPEN_DEDUPE_MS = 5_000L
    }
}
