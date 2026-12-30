package ir.maxv.securevault.data

import ir.maxv.securevault.core.PersianText
import ir.maxv.securevault.core.tr
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One row of the vault's `bookmarks` table (read from the decrypted `secure.store`). */
data class BrowserBookmark(
    val id: String,
    val url: String,
    val title: String,
    val description: String,
    val category: String,
    val source: String,
    val updatedAt: Long,
)

/** One row of the vault's `browser_history` table. */
data class BrowserHistoryEntry(
    val url: String,
    val title: String,
    val visitedAt: Long,
    val visitCount: Int,
)

/** Everything the browser section shows: bookmarks and browsing history. */
data class BrowserData(
    val bookmarks: List<BrowserBookmark>,
    val history: List<BrowserHistoryEntry>,
)

/** One day of history under its heading («امروز», «دیروز» or `yyyy/MM/dd`). */
data class HistoryDay(
    val label: String,
    val entries: List<BrowserHistoryEntry>,
)

/**
 * A minute SQL surface for reading the browser tables.
 *
 * `loadBrowser(db: SQLiteDatabase)` supplies the Android implementation (through a cursor), while
 * the JVM tests supply a thin SQLite-JDBC implementation over a temporary database file — the
 * Android `SQLiteDatabase` class is only a stub under plain JVM unit tests. The reading logic,
 * including the SQL and the row filtering, is the same in both.
 */
internal interface BrowserSqlSource {
    fun query(sql: String, args: Array<String>? = null): List<Map<String, Any?>>
}

/**
 * Read the browser section out of the store.
 *
 * An older snapshot simply has neither table: both lists then come back empty. Rows whose `url`
 * (or bookmark id) is blank are dropped instead of rendered as a broken card, and every nullable
 * column falls back to its neutral value. Columns an older schema does not have are replaced with
 * literals, the same way the metadata reader keeps `meta.sqlite` readable.
 */
internal fun loadBrowser(source: BrowserSqlSource): BrowserData {
    val bookmarks = if (tableExists(source, "bookmarks")) readBookmarks(source) else emptyList()
    val history = if (tableExists(source, "browser_history")) readHistory(source) else emptyList()
    return BrowserData(bookmarks, history)
}

private val BOOKMARK_COLUMNS = listOf(
    "bookmark_id",
    "url",
    "title",
    "description",
    "category",
    "source",
    "updated_at",
)

private val HISTORY_COLUMNS = listOf(
    "url",
    "title",
    "visited_at",
    "visit_count",
)

private val BOOKMARK_FALLBACKS = mapOf(
    "bookmark_id" to "NULL",
    "url" to "NULL",
    "title" to "NULL",
    "description" to "NULL",
    "category" to "NULL",
    "source" to "NULL",
    "updated_at" to "0",
)

private val HISTORY_FALLBACKS = mapOf(
    "url" to "NULL",
    "title" to "NULL",
    "visited_at" to "0",
    "visit_count" to "0",
)

private fun tableExists(source: BrowserSqlSource, name: String): Boolean =
    source.query(BrowserSql.TABLES, arrayOf(name)).isNotEmpty()

private fun readBookmarks(source: BrowserSqlSource): List<BrowserBookmark> {
    val known = tableColumns(source, "bookmarks")
    val cols = if (known.isEmpty()) BOOKMARK_COLUMNS.toSet() else known
    val selected = BOOKMARK_COLUMNS.joinToString(", ") { name ->
        if (name in cols) name else "${BOOKMARK_FALLBACKS.getValue(name)} AS $name"
    }
    val order = buildList {
        if ("updated_at" in cols) add("updated_at DESC")
        if ("bookmark_id" in cols) add("bookmark_id ASC")
    }.joinToString(", ")
    val sql = "SELECT $selected FROM bookmarks" + if (order.isEmpty()) "" else " ORDER BY $order"
    return source.query(sql).mapNotNull { row ->
        val id = textOf(row["bookmark_id"])
        val url = textOf(row["url"])
        if (id.isBlank() || url.isBlank()) return@mapNotNull null
        BrowserBookmark(
            id = id,
            url = url,
            title = textOf(row["title"]),
            description = textOf(row["description"]),
            category = textOf(row["category"]),
            source = textOf(row["source"]),
            updatedAt = longOf(row["updated_at"]),
        )
    }
}

private fun readHistory(source: BrowserSqlSource): List<BrowserHistoryEntry> {
    val known = tableColumns(source, "browser_history")
    val cols = if (known.isEmpty()) HISTORY_COLUMNS.toSet() else known
    val selected = HISTORY_COLUMNS.joinToString(", ") { name ->
        if (name in cols) name else "${HISTORY_FALLBACKS.getValue(name)} AS $name"
    }
    val order = buildList {
        if ("visited_at" in cols) add("visited_at DESC")
        if ("url" in cols) add("url ASC")
    }.joinToString(", ")
    val sql = "SELECT $selected FROM browser_history" + if (order.isEmpty()) "" else " ORDER BY $order"
    return source.query(sql).mapNotNull { row ->
        val url = textOf(row["url"])
        if (url.isBlank()) return@mapNotNull null
        BrowserHistoryEntry(
            url = url,
            title = textOf(row["title"]),
            visitedAt = longOf(row["visited_at"]),
            visitCount = intOf(row["visit_count"]),
        )
    }
}

/** Columns of a table; an unreadable schema falls back to the columns this build knows. */
private fun tableColumns(source: BrowserSqlSource, table: String): Set<String> =
    source.query(BrowserSql.columns(table))
        .mapNotNull { it["name"] as? String }
        .toSet()

private fun textOf(value: Any?): String = when (value) {
    null -> ""
    is String -> value
    is ByteArray -> String(value, Charsets.UTF_8)
    else -> value.toString()
}

private fun longOf(value: Any?): Long = when (value) {
    is Number -> value.toLong()
    is String -> value.trim().toLongOrNull() ?: 0L
    else -> 0L
}

private fun intOf(value: Any?): Int = when (value) {
    is Number -> value.toInt()
    is String -> value.trim().toIntOrNull() ?: 0
    else -> 0
}

/**
 * Non-empty bookmark categories with their counts, sorted by their lowercase form.
 *
 * The UI builds its category chips from this; a bookmark with no category lives under "without
 * category" instead of becoming a nameless chip.
 */
fun browserBookmarkCategories(bookmarks: List<BrowserBookmark>): List<Pair<String, Int>> =
    bookmarks.filter { it.category.isNotBlank() }
        .groupingBy { it.category }
        .eachCount()
        .toList()
        .sortedWith(compareBy({ it.first.lowercase(Locale.ROOT) }, { it.first }))

/** True when [value] contains [needle] after the same Persian/Arabic folding search uses. */
private fun foldedContains(needle: String, value: String): Boolean =
    PersianText.normalize(value).contains(needle, ignoreCase = true)

/**
 * Filter bookmarks by query, category and the "without category" chip.
 *
 * `category == null` means every category; [uncategorized] narrows to blank categories. The query
 * runs over the title, the URL and the description with Persian letter folding (Arabic yeh/kaf,
 * ZWNJ and friends), so typing the way one normally types still finds the bookmark.
 */
fun filterBookmarks(
    bookmarks: List<BrowserBookmark>,
    query: String,
    category: String?,
    uncategorized: Boolean,
): List<BrowserBookmark> {
    val needle = PersianText.normalize(query)
    return bookmarks.filter { bookmark ->
        val categoryMatches = when {
            uncategorized -> bookmark.category.isBlank()
            category != null -> bookmark.category == category
            else -> true
        }
        categoryMatches && (
            needle.isEmpty() ||
                foldedContains(needle, bookmark.title) ||
                foldedContains(needle, bookmark.url) ||
                foldedContains(needle, bookmark.description)
            )
    }
}

/** Filter browsing history by a query over the title and the URL. */
fun filterHistory(history: List<BrowserHistoryEntry>, query: String): List<BrowserHistoryEntry> {
    val needle = PersianText.normalize(query)
    return history.filter { entry ->
        needle.isEmpty() ||
            foldedContains(needle, entry.title) ||
            foldedContains(needle, entry.url)
    }
}

/**
 * Group history by the local day of `visited_at`, newest day first.
 *
 * The heading of the current day and the one before it is localised; older days are the plain
 * `yyyy/MM/dd` date. Within one day the entries keep newest-first order (then URL), so the screen
 * never reshuffles what the store delivered.
 */
fun groupHistoryByDay(
    history: List<BrowserHistoryEntry>,
    nowMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): List<HistoryDay> {
    if (history.isEmpty()) return emptyList()
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val yesterday = today.minusDays(1)
    val formatter = DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.US)
    val grouped = history.groupBy {
        Instant.ofEpochMilli(it.visitedAt).atZone(zone).toLocalDate()
    }
    return grouped.keys.sortedDescending().map { day ->
        HistoryDay(
            label = when (day) {
                today -> tr("امروز")
                yesterday -> tr("دیروز")
                else -> formatter.format(day)
            },
            entries = grouped.getValue(day).sortedWith(
                compareByDescending<BrowserHistoryEntry> { it.visitedAt }.thenBy { it.url },
            ),
        )
    }
}

/** The query strings the browser reader sends to the store; kept here so tests can inspect them. */
internal object BrowserSql {
    const val TABLES = "SELECT name FROM sqlite_master WHERE type='table' AND name=?"
    fun columns(table: String): String = "PRAGMA table_info($table)"
}
