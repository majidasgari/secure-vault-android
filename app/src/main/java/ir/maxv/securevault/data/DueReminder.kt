package ir.maxv.securevault.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import ir.maxv.securevault.core.AppLang
import ir.maxv.securevault.core.Lang
import ir.maxv.securevault.core.Learning
import ir.maxv.securevault.core.VaultPaths
import ir.maxv.securevault.ui.MainActivity
import java.util.Calendar
import java.util.concurrent.TimeUnit
import ir.maxv.securevault.core.tr

/**
 * The daily «یادگیری» reminder in the notification bar.
 *
 * The schedule is plaintext metadata (`meta.sqlite.learning`), so this needs no password, no key and
 * no open session: it can count the cards and name one while the vault is locked. The count is the
 * message; a single card is named instead of counted.
 *
 * The check runs once a day (WorkManager keeps it across reboots). `shortcut: one fixed morning
 * check, so a card that falls due later today is reminded tomorrow morning; upgrade to a
 * timestamp-triggered work request per card if that ever matters.`
 */
object DueReminder {

    private const val CHANNEL = "learning"
    private const val NOTIFICATION_ID = 42
    private const val WORK = "learning-reminder"
    private const val HOUR = 9

    /** Extra that tells the app to open the learning screen (the notification's tap). */
    const val EXTRA_LEARNING = "ir.maxv.securevault.LEARNING"

    /** Extra that names the one card the reminder is about, so the tap lands on it. */
    const val EXTRA_LEARNING_PATH = "ir.maxv.securevault.LEARNING_PATH"

    /** Its own request code: an activity PendingIntent with the same code is shared, extras and all. */
    private const val OPEN_REQUEST = 4711

    /** Keep a daily check in the system's queue; an already scheduled one is left alone. */
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<DueReminderWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(millisUntilMorning(), TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Post the reminder, or clear it when nothing is left for today. Safe to call at any time. */
    fun refresh(context: Context) {
        // The worker can wake a fresh process, so the saved language is applied here, not assumed.
        Lang.current = AppLang.of(LocalMirror(context).loadSettings().lang)
        val (count, path) = dueNow(context) ?: return
        val text = Learning.reminderText(count, path?.let { VaultPaths.titleOf(it) })
        val manager = NotificationManagerCompat.from(context)
        if (text.isEmpty()) {
            manager.cancel(NOTIFICATION_ID)
            return
        }
        // Its own request code and UPDATE_CURRENT: the app's other PendingIntents go to the same
        // activity, and one created with the same code first would hand over its own extras.
        val open = PendingIntent.getActivity(
            context,
            OPEN_REQUEST,
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_LEARNING, true)
                // One card: the tap lands on that card instead of the whole list.
                .putExtra(EXTRA_LEARNING_PATH, if (count == 1) path else null)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, channel(context))
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentIntent(open)
            .setContentTitle(tr("یادگیری گنجینه"))
            .setContentText(text)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            // The reminder names a note: keep it off the lock screen, like the rest of the app.
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .build()
        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted: the reminder is simply invisible, nothing else breaks
        }
    }

    private fun channel(context: Context): String {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return CHANNEL
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, tr("یادآوری یادگیری"), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = tr("هر روز: کارت‌های یادگیری که موعدشان رسیده است")
                }
            )
        }
        return CHANNEL
    }

    /**
     * How many cards are due now, plus the path of the first one (the reminder names it when it is
     * the only one).
     *
     * `null` means there is nothing to say: no metadata on this device yet, or a mirror pushed before
     * the learning table existed.
     */
    private fun dueNow(context: Context): Pair<Int, String?>? {
        val file = LocalMirror(context).resolve(VaultPaths.META_DB)
        if (!file.isFile) return null
        return try {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery(
                    "SELECT f.logical_path FROM learning l JOIN files f ON f.id=l.file_id " +
                        "WHERE l.due>0 AND l.due<=? AND f.is_dir=0 ORDER BY l.due",
                    arrayOf(System.currentTimeMillis().toString()),
                ).use { cursor ->
                    var count = 0
                    var first: String? = null
                    while (cursor.moveToNext()) {
                        if (count == 0) first = cursor.getString(0)
                        count++
                    }
                    count to first
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Delay from now to the next [HOUR]:00 local time. */
    private fun millisUntilMorning(): Long {
        val now = Calendar.getInstance()
        val next = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, HOUR)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (!after(now)) add(Calendar.DAY_OF_MONTH, 1)
        }
        return next.timeInMillis - now.timeInMillis
    }
}

/** The daily check itself: one database read, one notification. */
class DueReminderWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        DueReminder.refresh(applicationContext)
        return Result.success()
    }
}
