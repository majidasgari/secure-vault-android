package ir.maxv.securevault.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import ir.maxv.securevault.core.AppLang
import ir.maxv.securevault.core.AppStage
import ir.maxv.securevault.core.Lang
import ir.maxv.securevault.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ir.maxv.securevault.core.tr

/**
 * Keeps the gallery resident while the vault is open, and downloads inside it.
 *
 * A foreground service is what makes "the app stays in the background" true: it holds a permanent
 * notification (the user can minimise the app and come back from it, or lock the vault from it) and
 * it is the only place a long download survives — the system kills a plain backgrounded process
 * whenever it likes. The download itself needs no vault key (blobs are fetched as they are), so it
 * still works after the session auto-locks.
 *
 * Android 14+ caps a `dataSync` service at six hours per day; when the cap is reached the system
 * stops this service and the app simply behaves like a normal background app again.
 */
class VaultService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null
    private var autoSyncJob: Job? = null
    private var observing = false

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        // A system restart can bring this service back without the activity: read the language.
        Lang.current = AppLang.of(LocalMirror(this).loadSettings().lang)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_LOCK -> {
                VaultRepository.shared(this).lock()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP_DOWNLOAD -> {
                VaultRepository.shared(this).requestDownloadStop()
                notify(buildNotification(null, null))
                return START_STICKY
            }
            ACTION_NEW_NOTE -> {
                createNoteAndOpen()
                return START_STICKY
            }
            ACTION_SEARCH -> {
                openApp(null, search = true)
                return START_STICKY
            }
            ACTION_DOWNLOAD -> startDownload()
        }
        // Everything else (including a restart after the process was killed) just stands by.
        startForeground(NOTIFICATION_ID, buildNotification(null, null))
        observeSession()
        return START_STICKY
    }

    /**
     * Watches the lock state.
     *
     * While the vault is open this service stays in the foreground (so the notification — and its
     * «یادداشت جدید» — is always there) and runs the automatic sync cadence. When the vault locks it
     * lets the foreground go but leaves a plain notification standing, so the app stays one tap away
     * from the shade without holding a `dataSync` service that has nothing to do (and that Android 14
     * would stop after its six-hour daily cap anyway).
     */
    private fun observeSession() {
        if (observing) return
        observing = true
        scope.launch {
            VaultRepository.shared(this@VaultService).state.collect { state ->
                if (state.stage == AppStage.UNLOCKED) {
                    startAutoSync()
                    return@collect
                }
                if (downloadJob?.isActive == true) return@collect
                autoSyncJob?.cancel()
                autoSyncJob = null
                notify(standbyNotification())
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
    }

    /**
     * Sync from S3 every `settings.syncMinutes` (0 = off), as long as nothing else is running.
     *
     * The interval is re-read each turn, so changing it in the settings applies without a restart; a
     * failed sync (offline, wrong keys) is logged and waited out, never fatal to the loop.
     */
    private fun startAutoSync() {
        if (autoSyncJob?.isActive == true) return
        autoSyncJob = scope.launch {
            while (isActive) {
                val repo = VaultRepository.shared(this@VaultService)
                val minutes = repo.state.value.settings.syncMinutes
                if (minutes <= 0) {
                    delay(60_000L)
                    continue
                }
                delay(minutes * 60_000L)
                val state = repo.state.value
                if (state.stage != AppStage.UNLOCKED) continue
                if (state.busy != null || downloadJob?.isActive == true) continue
                try {
                    repo.sync(prefetch = false)
                } catch (e: Exception) {
                    Log.w(TAG, "auto sync failed: ${e.message}")
                }
            }
        }
    }

    override fun onDestroy() {
        downloadJob?.cancel()
        autoSyncJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    // ── download ──────────────────────────────────────────────────────────────────
    private fun startDownload() {
        if (downloadJob?.isActive == true) return
        startForeground(NOTIFICATION_ID, buildNotification(SyncProgress("all", 0, 0), null))
        downloadJob = scope.launch {
            val repo = VaultRepository.shared(this@VaultService)
            var lastPercent = -1
            val message = try {
                repo.downloadEverything { progress ->
                    // One redraw per percent: 2339 files must not mean 2339 notification updates.
                    if (progress.percent != lastPercent) {
                        lastPercent = progress.percent
                        notify(buildNotification(progress, null))
                    }
                }
            } catch (e: Exception) {
                tr("دریافت ناموفق: %s").format(e.message)
            }
            // Back to standing by: the service outlives a finished download.
            notify(buildNotification(null, message))
            // A download started while the vault was open may finish after it auto-locked.
            if (VaultRepository.shared(this@VaultService).state.value.stage != AppStage.UNLOCKED) {
                stopSelf()
            }
        }
    }

    // ── notification ──────────────────────────────────────────────────────────────
    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, tr("گنجینه در پس‌زمینه"), NotificationManager.IMPORTANCE_LOW).apply {
                description = tr("باز ماندن گنجینه و پیشرفت دریافت فایل‌ها")
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(progress: SyncProgress?, message: String?): Notification {
        val open = openPending()
        val downloading = progress != null
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(if (downloading) android.R.drawable.stat_sys_download else android.R.drawable.checkbox_on_background)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
        when {
            progress != null && progress.total > 0 -> builder
                .setContentTitle(tr("دریافت گنجینه"))
                .setContentText(tr("%s از %s فایل").format(progress.done, progress.total))
                .setProgress(progress.total, progress.done, false)
                .addAction(0, tr("توقف"), actionPending(ACTION_STOP_DOWNLOAD, 1))
            downloading -> builder
                .setContentTitle(tr("دریافت گنجینه"))
                .setContentText(tr("آماده‌سازی…"))
                .setProgress(0, 0, true)
                .addAction(0, tr("توقف"), actionPending(ACTION_STOP_DOWNLOAD, 1))
            else -> builder
                .setContentTitle(tr("گنجینه باز است"))
                .setContentText(message ?: tr("برای قفل کردن یا برگشتن به برنامه، همین اعلان."))
                .addAction(0, tr("جستجو"), actionPending(ACTION_SEARCH, 4))
                .addAction(0, tr("یادداشت جدید"), actionPending(ACTION_NEW_NOTE, 3))
                .addAction(0, tr("قفل کردن"), actionPending(ACTION_LOCK, 2))
        }
        return builder.build()
    }

    /**
     * «یادداشت جدید» from the notification: write it where the last note lived, then open it.
     *
     * A locked vault cannot be written to, so in that case the app is simply brought forward (and the
     * note is created from the editor's own button once unlocked) — no half-open state.
     */
    private fun createNoteAndOpen() {
        val repo = VaultRepository.shared(this)
        if (repo.state.value.stage != AppStage.UNLOCKED) {
            openApp(null)
            return
        }
        scope.launch {
            val folder = repo.lastNoteFolder()
            val row = repo.createNote(folder)
            openApp(row?.path)
        }
    }

    /** Bring the app forward, optionally straight into [path] or into a focused search. */
    private fun openApp(path: String?, search: Boolean = false) {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (path != null) intent.putExtra(EXTRA_NOTE, path)
        if (search) intent.putExtra(EXTRA_SEARCH, true)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            // no launcher for the app (unlikely); the notification stays usable
        }
    }

    /** The notification a locked vault leaves behind: no service, just a way back in. */
    private fun standbyNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.checkbox_on_background)
            .setContentIntent(openPending())
            .setContentTitle(tr("گنجینه"))
            .setContentText(tr("برای دیدن یادداشت‌ها باز کنید."))
            .setOnlyAlertOnce(true)
            .setOngoing(false)
            .setAutoCancel(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .addAction(0, tr("جستجو"), actionPending(ACTION_SEARCH, 4))
            .addAction(0, tr("باز کردن"), openPending())
            .build()

    private fun openPending(): PendingIntent = PendingIntent.getActivity(
        this,
        // Not 0: an activity PendingIntent is shared by request code, and the reminder's own
        // intent must keep its extras.
        4721,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun actionPending(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        this,
        requestCode,
        Intent(this, VaultService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun notify(notification: Notification) {
        try {
            // Without POST_NOTIFICATIONS the service still runs; the state is just invisible.
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // nothing to do: the vault and its downloads are unaffected
        }
    }

    companion object {
        private const val CHANNEL = "vault"
        private const val NOTIFICATION_ID = 41
        private const val TAG = "VaultService"

        const val ACTION_DOWNLOAD = "ir.maxv.securevault.DOWNLOAD"
        const val ACTION_STOP_DOWNLOAD = "ir.maxv.securevault.STOP_DOWNLOAD"
        const val ACTION_LOCK = "ir.maxv.securevault.LOCK"
        const val ACTION_NEW_NOTE = "ir.maxv.securevault.NEW_NOTE"
        const val ACTION_SEARCH = "ir.maxv.securevault.SEARCH"

        /** Extra that says "open the search screen with the caret in the field". */
        const val EXTRA_SEARCH = "ir.maxv.securevault.SEARCH_FOCUS"

        /** Extra that tells the app which note to open (created from the notification). */
        const val EXTRA_NOTE = "ir.maxv.securevault.NOTE_PATH"

        /** The vault is open: stand by in the notification bar. */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, VaultService::class.java))
        }

        /** Download the rest of the vault from inside the service. */
        fun download(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, VaultService::class.java).setAction(ACTION_DOWNLOAD),
            )
        }

        /** Ask a running download to stop after the file in flight. */
        fun stopDownload(context: Context) {
            try {
                context.startService(
                    Intent(context, VaultService::class.java).setAction(ACTION_STOP_DOWNLOAD)
                )
            } catch (e: Exception) {
                // the service is not running: nothing to stop
            }
        }

        /** The vault locked (or was wiped): stop standing by. */
        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, VaultService::class.java))
            } catch (e: Exception) {
                // already gone
            }
        }
    }
}
