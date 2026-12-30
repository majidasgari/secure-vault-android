package ir.maxv.securevault.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import ir.maxv.securevault.core.Lang
import ir.maxv.securevault.core.VaultPaths
import ir.maxv.securevault.core.AppStage
import ir.maxv.securevault.data.BiometricState
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import ir.maxv.securevault.core.tr

/** The whole app shell: which screen, the top bar, the snackbar and the breadcrumb of routes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(viewModel: VaultViewModel) {
    val state by viewModel.state.collectAsState()
    val route by viewModel.routes.collectAsState()
    val note by viewModel.note.collectAsState()
    val saving by viewModel.saving.collectAsState()
    var fabMenu by remember { mutableStateOf(false) }
    var showCredentialDialog by remember { mutableStateOf(false) }

    val search by viewModel.search.collectAsState()
    val searching by viewModel.searching.collectAsState()
    val message by viewModel.message.collectAsState()
    val autofillHost by viewModel.autofillHost.collectAsState()
    val autofillOptions by viewModel.autofillOptions.collectAsState()
    val recents by viewModel.recents.collectAsState()
    val learningRev by viewModel.learningRev.collectAsState()
    val browserRev by viewModel.browserRev.collectAsState()

    var showSettings by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    val biometricRequest by viewModel.biometricRequest.collectAsState()
    val context = LocalContext.current
    val activity = context as? FragmentActivity

    // The prompt needs an Activity, so the ViewModel hands the cipher here and the UI runs it.
    LaunchedEffect(biometricRequest) {
        val request = biometricRequest ?: return@LaunchedEffect
        if (activity == null) {
            viewModel.consumeBiometricRequest()
            return@LaunchedEffect
        }
        promptForBiometric(
            activity = activity,
            cipher = request.cipher,
            title = request.title,
            subtitle = request.subtitle,
            negative = request.negative,
        ) { outcome -> viewModel.onBiometricResult(outcome, request) }
    }

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    SecureVaultTheme {
        // Changing the language rebuilds this tree: tr() reads a plain global, not Compose state.
        key(Lang.current) {
        CompositionLocalProvider(
            LocalLayoutDirection provides
                if (Lang.current.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
            val drawer = rememberDrawerState(DrawerValue.Closed)
            val drawerScope = rememberCoroutineScope()

            ModalNavigationDrawer(
                drawerState = drawer,
                drawerContent = {
                    ModalDrawerSheet(modifier = Modifier.width(292.dp)) {
                        VaultSidebar(
                            info = state.info,
                            settings = state.settings,
                            onSearch = {
                                viewModel.openSearch()
                                drawerScope.launch { drawer.close() }
                            },
                            onRecents = {
                                viewModel.openRecents()
                                drawerScope.launch { drawer.close() }
                            },
                            onFolders = {
                                viewModel.openFolders()
                                drawerScope.launch { drawer.close() }
                            },
                            onGraph = {
                                viewModel.openGraph()
                                drawerScope.launch { drawer.close() }
                            },
                            onLearning = {
                                viewModel.openLearning()
                                drawerScope.launch { drawer.close() }
                            },
                            onBrowser = {
                                viewModel.openBrowser()
                                drawerScope.launch { drawer.close() }
                            },
                            onSettings = {
                                showSettings = true
                                drawerScope.launch { drawer.close() }
                            },
                            onLock = {
                                viewModel.lock()
                                drawerScope.launch { drawer.close() }
                            },
                            onSync = {
                                viewModel.sync()
                                drawerScope.launch { drawer.close() }
                            },
                        )
                    }
                },
            ) {
            Scaffold(
                snackbarHost = { SnackbarHost(snackbar) },
                containerColor = MaterialTheme.colorScheme.background,
                floatingActionButton = {
                    if (state.stage == AppStage.UNLOCKED &&
                        (route is Route.Folder || route is Route.Folders)
                    ) {
                        Box {
                            FloatingActionButton(onClick = { fabMenu = true }) {
                                Icon(Icons.Filled.Add, contentDescription = tr("افزودن"))
                            }
                            DropdownMenu(expanded = fabMenu, onDismissRequest = { fabMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(tr("یادداشت جدید")) },
                                    leadingIcon = { Icon(Icons.Filled.NoteAdd, contentDescription = null) },
                                    onClick = {
                                        fabMenu = false
                                        viewModel.newNote()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(tr("فایل رمز جدید")) },
                                    leadingIcon = { Icon(Icons.Filled.Key, contentDescription = null) },
                                    onClick = {
                                        fabMenu = false
                                        showCredentialDialog = true
                                    },
                                )
                            }
                        }
                    }
                },
                topBar = {
                    if (state.stage == AppStage.UNLOCKED) {
                        TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                            ),
                            title = {
                                Text(
                                    when (val current = route) {
                                        is Route.Folder -> if (current.path.isEmpty()) tr("گنجینه") else VaultPaths.nameOf(current.path)
                                        is Route.Note -> VaultPaths.titleOf(current.path)
                                        is Route.Search -> tr("جست‌وجوی لفظی")
                                        Route.Recent -> tr("اخیراً باز شده")
                                        Route.Folders -> tr("پوشه‌ها")
                                        Route.Graph -> tr("گراف دانش")
                                        Route.Browser -> tr("مرورگر")
                                        is Route.Learning -> tr("یادگیری")
                                    },
                                    maxLines = 1,
                                )
                            },
                            navigationIcon = {
                                val canGoBack = route !is Route.Recent
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = {
                                        if (state.stage == AppStage.UNLOCKED) {
                                            viewModel.refreshRecents()
                                            drawerScope.launch { drawer.open() }
                                        }
                                    }) {
                                        Icon(Icons.Filled.Menu, contentDescription = tr("منو"))
                                    }
                                    if (canGoBack) {
                                        IconButton(onClick = { viewModel.back() }) {
                                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("بازگشت"))
                                        }
                                    }
                                }
                            },
                            actions = {
                                IconButton(onClick = { viewModel.openSearch() }) {
                                    Icon(Icons.Filled.Search, contentDescription = tr("جست‌وجو"))
                                }
                            },
                        )
                    }
                },
            ) { padding ->
                Surface(
                    Modifier
                        .fillMaxSize()
                        .padding(padding),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    when (state.stage) {
                        AppStage.SETUP -> SetupScreen(
                            initial = state.settings,
                            hasCredentials = state.hasCredentials,
                            busy = state.busy,
                            error = state.error,
                            onTest = { settings, access, secret ->
                                viewModel.saveSetup(settings, access.ifBlank { null }, secret.ifBlank { null })
                                viewModel.testConnection()
                            },
                            onSync = { settings, access, secret ->
                                viewModel.saveSetup(settings, access.ifBlank { null }, secret.ifBlank { null })
                                viewModel.sync()
                            },
                            onDismissError = viewModel::consumeMessage,
                        )

                        AppStage.LOCKED -> UnlockScreen(
                            info = state.info,
                            busy = state.busy,
                            progress = state.progress,
                            error = state.error,
                            biometricEnabled = state.biometric == BiometricState.ON,
                            onUnlock = viewModel::unlock,
                            onBiometricUnlock = viewModel::requestBiometricUnlock,
                            onSync = viewModel::sync,
                            onSettings = { showSettings = true },
                            onDismissError = viewModel::consumeMessage,
                        )

                        AppStage.UNLOCKED -> Box(Modifier.fillMaxSize()) {
                            when (val current = route) {
                                is Route.Folder -> {
                                    val children = remember(
                                        current.path,
                                        state.info?.lastSyncAt,
                                        state.info?.downloadedNotes,
                                    ) { viewModel.repository.children(current.path) }
                                    FolderScreen(
                                        folder = current.path,
                                        children = children,
                                        folderNote = remember(current.path, state.info?.lastSyncAt) {
                                            viewModel.repository.folderNote(current.path)
                                        },
                                        notePreview = { row -> viewModel.repository.fileNote(row) },
                                        downloaded = { row -> viewModel.repository.isDownloaded(row) },
                                        onOpenFolder = viewModel::openFolder,
                                        onOpenNote = { row -> viewModel.openNote(row.path) },
                                        onCrumb = viewModel::openFolder,
                                        header = {
                                            // the shortcut belongs on the vault's front page only
                                            if (current.path.isEmpty()) {
                                                VaultStatusCard(
                                                    info = state.info,
                                                    progress = state.progress,
                                                    busy = state.busy,
                                                    onDownload = viewModel::downloadEverything,
                                                    onStop = viewModel::stopDownload,
                                                )
                                                Spacer(Modifier.height(8.dp))
                                                RecentFilesCard(
                                                    items = recents,
                                                    onOpen = { path -> viewModel.openNote(path) },
                                                    onClear = { viewModel.clearRecents() },
                                                )
                                            }
                                        },
                                        busy = state.busy,
                                    )
                                }

                                is Route.Note -> {
                                    val currentNote = note
                                    if (currentNote == null || currentNote.row.path != current.path) {
                                        Box(Modifier.fillMaxSize()) {
                                            androidx.compose.material3.CircularProgressIndicator(
                                                modifier = Modifier.padding(24.dp)
                                            )
                                        }
                                        LaunchedEffect(current.path) { viewModel.openNote(current.path, current.highlight) }
                                    } else {
                                        NoteScreen(
                                            view = currentNote,
                                            highlight = current.highlight,
                                            imageLoader = { url -> viewModel.imageBytes(url) },
                                            onNeedImage = viewModel::requestImage,
                                            onReveal = viewModel::revealSecret,
                                            onDownload = { viewModel.openNote(currentNote.row.path) },
                                            onExport = viewModel::exportNote,
                                            onSave = { text, title -> viewModel.saveNote(text, title) },
                                            onOpenRelation = { path -> viewModel.openNote(path) },
                                            saving = saving,
                                            startEditing = current.edit,
                                        )
                                    }
                                }

                                is Route.Learning -> LearningScreen(
                                    view = remember(state.info?.lastSyncAt, learningRev) {
                                        viewModel.repository.learningCards()
                                    },
                                    onOpen = { row -> viewModel.openNote(row.path) },
                                    onSync = viewModel::sync,
                                    onLearning = viewModel::learning,
                                    busy = state.busy,
                                    focusPath = current.focus,
                                )

                                Route.Recent -> RecentsScreen(
                                    items = recents,
                                    onOpen = { path -> viewModel.openNote(path) },
                                    onClear = viewModel::clearRecents,
                                )

                                Route.Folders -> FoldersScreen(
                                    childrenOf = { folder -> viewModel.repository.children(folder) },
                                    onOpenFolder = { path -> viewModel.openFolder(path) },
                                )

                                Route.Graph -> GraphScreen(
                                    loadBatch = { limit, seeds, exclude ->
                                        viewModel.repository.graphBatch(limit, seeds, exclude)
                                    },
                                    onOpenNote = { path -> viewModel.openNote(path) },
                                    reloadKey = state.info?.lastSyncAt,
                                )

                                Route.Browser -> BrowserScreen(
                                    view = remember(state.info?.lastSyncAt, browserRev) {
                                        viewModel.repository.browserData()
                                    },
                                    onOpenUrl = { url ->
                                        try {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                        } catch (e: ActivityNotFoundException) {
                                            drawerScope.launch {
                                                snackbar.showSnackbar(
                                                    tr("مرورگری برای باز کردن این لینک نیست."),
                                                )
                                            }
                                        }
                                    },
                                    onCopyUrl = { url ->
                                        val clipboard =
                                            context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(ClipData.newPlainText(tr("لینک"), url))
                                        drawerScope.launch {
                                            snackbar.showSnackbar(tr("لینک رونوشت شد."))
                                        }
                                    },
                                )

                                is Route.Search -> SearchScreen(
                                    results = search,
                                    searching = searching,
                                    progress = state.progress,
                                    missingNotes = viewModel.repository.notesMissingLocally(),
                                    onSearch = viewModel::runSearch,
                                    onOpen = { result ->
                                        viewModel.openNote(result.row.path, result.snippet.let { _ -> search?.query })
                                    },
                                    onDownloadAll = viewModel::downloadEverything,
                                    focusInput = (current as Route.Search).focus,
                                )
                            }
                        }
                    }
                }
            }
            }

            if (showCredentialDialog) {
                NewCredentialDialog(
                    onDismiss = { showCredentialDialog = false },
                    onCreate = { site, category, username, password, url, otp ->
                        viewModel.newCredential(site, category, username, password, url, otp)
                    },
                )
            }

            if (state.stage == AppStage.UNLOCKED && state.offerBiometric && state.biometric == BiometricState.OFF) {
                AlertDialog(
                    onDismissRequest = viewModel::dismissBiometricOffer,
                    icon = { Icon(Icons.Filled.Fingerprint, contentDescription = null) },
                    title = { Text(tr("گشودن با اثر انگشت")) },
                    text = {
                        Text(
                            tr("از این پس می‌توانی گنجینه را به‌جای گذرواژه با اثر انگشت باز کنی.\n\nکلید گنجینه با کلید سخت‌افزاری همین گوشی مهر می‌شود و فقط پس از تأیید اثر انگشت باز می‌شود؛ گذرواژه سر جایش می‌ماند و اگر اثر انگشت‌های دستگاه عوض شوند، همان گذرواژه دوباره کار می‌کند.")
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = viewModel::requestBiometricEnable) { Text(tr("فعال کن")) }
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::dismissBiometricOffer) { Text(tr("بعداً")) }
                    },
                )
            }

            if (autofillHost != null && state.stage == AppStage.UNLOCKED) {
                val host = autofillHost.orEmpty()
                AutofillPickerDialog(
                    host = host,
                    options = autofillOptions,
                    onPick = viewModel::pickAutofill,
                    onCancel = viewModel::cancelAutofill,
                    onRefresh = viewModel::refreshAutofillOptions,
                )
            }

            if (showSettings) {
                SettingsSheet(
                    settings = state.settings,
                    info = state.info,
                    autoLockMinutes = state.settings.autoLockMinutes,
                    busy = state.busy,
                    vaultUnlocked = state.stage == AppStage.UNLOCKED,
                    biometricState = state.biometric,
                    onDismiss = { showSettings = false },
                    onSave = { settings, access, secret, autoLock ->
                        viewModel.saveSetup(
                            settings.copy(autoLockMinutes = autoLock),
                            access,
                            secret,
                        )
                    },
                    onBiometricToggle = viewModel::setBiometricEnabled,
                    onLanguage = { viewModel.updateSettings(state.settings.copy(lang = it)) },
                    onSync = viewModel::sync,
                    onDownloadAll = viewModel::downloadEverything,
                    onOpenAutofillSettings = { activity?.let { openAutofillSettings(it) } },
                    onLock = {
                        showSettings = false
                        viewModel.lock()
                    },
                    onWipe = {
                        showSettings = false
                        viewModel.wipe()
                    },
                )
            }

            // Back walks up the route stack; on the home page it takes two presses to leave, so a
            // stray tap does not throw away where you were.
            var lastBackAt by remember { mutableLongStateOf(0L) }
            BackHandler(enabled = state.stage == AppStage.UNLOCKED) {
                if (!viewModel.atRoot()) {
                    viewModel.back()
                } else {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastBackAt < 2000L) {
                        activity?.finish()
                    } else {
                        lastBackAt = now
                        drawerScope.launch {
                            snackbar.showSnackbar(tr("برای خروج، دوباره دکمهٔ بازگشت را بزن"))
                        }
                    }
                }
            }
        }
        }
    }
}

/** Opens the system page where گنجینه is chosen as the autofill service (one-time switch). */
private fun openAutofillSettings(context: android.content.Context) {
    val intent = android.content.Intent(android.provider.Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE)
        .setData(android.net.Uri.parse("package:" + context.packageName))
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: Exception) {
        // Some OEM builds answer this action with a generic settings screen; the app's own text then
        // still tells the user where to look.
    }
}
