package ir.maxv.securevault

import ir.maxv.securevault.core.AppLang
import ir.maxv.securevault.core.Lang
import ir.maxv.securevault.core.S3Object
import ir.maxv.securevault.core.SyncState
import ir.maxv.securevault.data.BrowserBookmark
import ir.maxv.securevault.data.BrowserHistoryEntry
import ir.maxv.securevault.data.BrowserSqlSource
import ir.maxv.securevault.data.browserBookmarkCategories
import ir.maxv.securevault.data.filterBookmarks
import ir.maxv.securevault.data.filterHistory
import ir.maxv.securevault.data.groupHistoryByDay
import ir.maxv.securevault.data.loadBrowser
import ir.maxv.securevault.data.snapshotIsNewer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.sql.DriverManager
import java.sql.Types
import java.time.Instant
import java.time.ZoneId

/**
 * The pure browser logic and the SQL reader.
 *
 * The Android `SQLiteDatabase` class is only a stub under the JVM unit tests (the project sets
 * `unitTests.isReturnDefaultValues`), so the reader talks to a [BrowserSqlSource]. The Android
 * build plugs in a cursor, and these tests plug in a thin SQLite-JDBC adapter over a temporary
 * database file — the same SQL runs against real SQLite.
 */
class BrowserDataTest {

    @Before
    fun persian() {
        Lang.current = AppLang.FA
    }

    @After
    fun restore() {
        Lang.current = AppLang.FA
    }

    // ── history grouping ──────────────────────────────────────────────────────────
    @Test
    fun `history is grouped by local day with today yesterday and older dates`() {
        val now = Instant.parse("2026-01-15T12:00:00Z").toEpochMilli()
        val entries = listOf(
            entry("https://d.example", "2026-01-10T08:30:00Z"),
            entry("https://c.example", "2026-01-14T23:55:00Z"),
            entry("https://a.example", "2026-01-15T10:00:00Z"),
            entry("https://e.example", "2026-01-01T00:00:00Z"),
            entry("https://b.example", "2026-01-15T00:05:00Z"),
        )
        val days = groupHistoryByDay(entries, now, ZoneId.of("UTC"))
        assertEquals(
            listOf("امروز", "دیروز", "2026/01/10", "2026/01/01"),
            days.map { it.label },
        )
        // within a day the entries are newest first
        assertEquals(listOf("https://a.example", "https://b.example"), days[0].entries.map { it.url })
        // 23:55 yesterday is yesterday, 00:05 today is today (the day cut is local)
        assertEquals(listOf("https://c.example"), days[1].entries.map { it.url })
        assertEquals(listOf("https://d.example"), days[2].entries.map { it.url })
    }

    @Test
    fun `the day cut follows the supplied zone not UTC`() {
        val zone = ZoneId.of("Asia/Tehran") // +03:30, no DST
        // now is 23:30 on the 15th in Tehran
        val now = Instant.parse("2026-01-15T20:00:00Z").toEpochMilli()
        val entries = listOf(
            // 00:01 on the 15th in Tehran
            entry("https://today.example", "2026-01-14T20:31:00Z"),
            // 23:59 on the 14th in Tehran
            entry("https://yesterday.example", "2026-01-14T20:29:00Z"),
        )
        val days = groupHistoryByDay(entries, now, zone)
        assertEquals(listOf("امروز", "دیروز"), days.map { it.label })
        assertEquals(listOf("https://today.example"), days[0].entries.map { it.url })
        assertEquals(listOf("https://yesterday.example"), days[1].entries.map { it.url })
    }

    @Test
    fun `the same url on different days stays under its own day`() {
        val now = Instant.parse("2026-01-15T12:00:00Z").toEpochMilli()
        val entries = listOf(
            BrowserHistoryEntry("https://same.example", "Same", Instant.parse("2026-01-15T09:00:00Z").toEpochMilli(), 2),
            BrowserHistoryEntry("https://same.example", "Same", Instant.parse("2026-01-14T09:00:00Z").toEpochMilli(), 1),
        )
        val days = groupHistoryByDay(entries, now, ZoneId.of("UTC"))
        assertEquals(2, days.size)
        assertEquals(2, days[0].entries.single().visitCount)
        assertEquals(1, days[1].entries.single().visitCount)
    }

    // ── bookmark filtering ────────────────────────────────────────────────────────
    @Test
    fun `bookmark search folds Persian letters and zero-width joiners`() {
        val bookmarks = listOf(
            bookmark("1", "https://example.com/me", "می‌خواهم بروم", "یادداشت مهم", "سفر"),
            bookmark("2", "https://catalog.example", "كتاب‌ها", "", ""),
            bookmark("3", "https://other.example", "ديگر", "desc", "کار"),
        )
        // ZWNJ in the title is dropped, so the plain spelling matches
        assertEquals(listOf("1"), filterBookmarks(bookmarks, "میخواهم", null, false).map { it.id })
        // Arabic kaf in the title matches a Persian kaf query
        assertEquals(listOf("2"), filterBookmarks(bookmarks, "کتاب", null, false).map { it.id })
        // Arabic yeh in the title matches a Persian yeh query
        assertEquals(listOf("3"), filterBookmarks(bookmarks, "دیگر", null, false).map { it.id })
        // the description is searched too
        assertEquals(listOf("1"), filterBookmarks(bookmarks, "مهم", null, false).map { it.id })
        // the URL is searched case-insensitively
        assertEquals(listOf("2"), filterBookmarks(bookmarks, "CATALOG.EXAMPLE", null, false).map { it.id })
    }

    @Test
    fun `bookmark filtering honours the category and the without-category chip`() {
        val bookmarks = listOf(
            bookmark("1", "https://a.example", "A", "", "سفر"),
            bookmark("2", "https://b.example", "B", "", ""),
            bookmark("3", "https://c.example", "C", "", "کار"),
            bookmark("4", "https://d.example", "D", "", "   "),
        )
        assertEquals(bookmarks, filterBookmarks(bookmarks, "", null, false))
        assertEquals(listOf("1"), filterBookmarks(bookmarks, "", "سفر", false).map { it.id })
        assertEquals(listOf("3"), filterBookmarks(bookmarks, "", "کار", false).map { it.id })
        assertEquals(listOf("2", "4"), filterBookmarks(bookmarks, "", null, true).map { it.id })
        // category and query combine
        assertEquals(listOf("1"), filterBookmarks(bookmarks, "a.", "سفر", false).map { it.id })
    }

    @Test
    fun `bookmark categories count non-empty categories and sort by lowercase`() {
        val bookmarks = listOf(
            bookmark("1", "https://a.example", category = "سفر"),
            bookmark("2", "https://b.example", category = "کار"),
            bookmark("3", "https://c.example", category = "سفر"),
            bookmark("4", "https://d.example", category = "   "),
            bookmark("5", "https://e.example", category = "Book"),
        )
        assertEquals(
            listOf("Book" to 1, "سفر" to 2, "کار" to 1),
            browserBookmarkCategories(bookmarks),
        )
        assertTrue(browserBookmarkCategories(emptyList()).isEmpty())
    }

    // ── history filtering ────────────────────────────────────────────────────────
    @Test
    fun `history search covers title and url with the same folding`() {
        val history = listOf(
            BrowserHistoryEntry("https://a.example/کتاب", "كتاب من", 3_000, 1),
            BrowserHistoryEntry("https://b.example/ديگر", "Other", 2_000, 2),
        )
        assertEquals(listOf("https://a.example/کتاب"), filterHistory(history, "کتاب").map { it.url })
        assertEquals(listOf("https://b.example/ديگر"), filterHistory(history, "دیگر").map { it.url })
        assertEquals(listOf("https://a.example/کتاب"), filterHistory(history, "A.EXAMPLE").map { it.url })
        assertEquals(history, filterHistory(history, ""))
    }

    // ── store reading ────────────────────────────────────────────────────────────
    @Test
    fun `loadBrowser reads both tables drops blank rows and applies safe defaults`() {
        withDatabase { url ->
            exec(
                url,
                "CREATE TABLE bookmarks(bookmark_id TEXT PRIMARY KEY, url TEXT, title TEXT, " +
                    "description TEXT, category TEXT, source TEXT, created_at INTEGER, updated_at INTEGER)",
                "CREATE TABLE browser_history(url TEXT PRIMARY KEY, title TEXT, visited_at INTEGER, " +
                    "visit_count INTEGER, source TEXT, created_at INTEGER, updated_at INTEGER)",
            )
            val bookmarkSql =
                "INSERT INTO bookmarks(bookmark_id, url, title, description, category, source, created_at, updated_at) " +
                    "VALUES(?,?,?,?,?,?,?,?)"
            insert(url, bookmarkSql, listOf("b1", "https://a.example", "A", null, "کار", "hermes", 1, 100))
            insert(url, bookmarkSql, listOf("b2", "https://b.example", null, "desc", null, null, 1, 200))
            insert(url, bookmarkSql, listOf("b5", "https://e.example", "E", "", "سفر", "", 1, 200))
            insert(url, bookmarkSql, listOf("b3", "", "no url", "", "", "", 1, 300))
            insert(url, bookmarkSql, listOf("", "https://d.example", "no id", "", "", "", 1, 400))

            val historySql =
                "INSERT INTO browser_history(url, title, visited_at, visit_count, source, created_at, updated_at) " +
                    "VALUES(?,?,?,?,?,?,?)"
            insert(url, historySql, listOf("https://ha.example", "HA", 1000, 3, "hermes", 1, 1))
            insert(url, historySql, listOf("https://hb.example", null, 2000, null, null, 1, 1))
            insert(url, historySql, listOf("https://ha2.example", "HA2", 2000, 1, "", 1, 1))
            insert(url, historySql, listOf("", "no url", 3000, 5, "", 1, 1))

            val data = loadBrowser(JdbcBrowserSource(url))

            // updated_at DESC, bookmark_id ASC; the two blank rows are dropped
            assertEquals(listOf("b2", "b5", "b1"), data.bookmarks.map { it.id })
            val b2 = data.bookmarks.first()
            assertEquals("https://b.example", b2.url)
            assertEquals("", b2.title)
            assertEquals("desc", b2.description)
            assertEquals("", b2.category)
            assertEquals("", b2.source)
            assertEquals(200L, b2.updatedAt)

            // visited_at DESC, url ASC; the blank url is dropped
            assertEquals(
                listOf("https://ha2.example", "https://hb.example", "https://ha.example"),
                data.history.map { it.url },
            )
            val hb = data.history.first { it.url == "https://hb.example" }
            assertEquals("", hb.title)
            assertEquals(2000L, hb.visitedAt)
            assertEquals(0, hb.visitCount)
            assertEquals(3, data.history.first { it.url == "https://ha.example" }.visitCount)
        }
    }

    @Test
    fun `a snapshot without the browser tables gives empty lists`() {
        withDatabase { url ->
            val data = loadBrowser(JdbcBrowserSource(url))
            assertTrue(data.bookmarks.isEmpty())
            assertTrue(data.history.isEmpty())
        }
    }

    @Test
    fun `an older schema without optional columns still reads with defaults`() {
        withDatabase { url ->
            exec(
                url,
                "CREATE TABLE bookmarks(bookmark_id TEXT, url TEXT)",
                "CREATE TABLE browser_history(url TEXT)",
            )
            insert(url, "INSERT INTO bookmarks(bookmark_id, url) VALUES(?,?)", listOf("old-1", "https://old.example"))
            insert(url, "INSERT INTO browser_history(url) VALUES(?)", listOf("https://old.example/history"))

            val data = loadBrowser(JdbcBrowserSource(url))
            assertEquals(listOf("old-1"), data.bookmarks.map { it.id })
            assertEquals("https://old.example", data.bookmarks.single().url)
            assertEquals("", data.bookmarks.single().title)
            assertEquals("", data.bookmarks.single().description)
            assertEquals("", data.bookmarks.single().category)
            assertEquals("", data.bookmarks.single().source)
            assertEquals(0L, data.bookmarks.single().updatedAt)
            assertEquals(listOf("https://old.example/history"), data.history.map { it.url })
            assertEquals("", data.history.single().title)
            assertEquals(0L, data.history.single().visitedAt)
            assertEquals(0, data.history.single().visitCount)
        }
    }

    // ── snapshot freshness ───────────────────────────────────────────────────────
    @Test
    fun `a changed secure store etag makes the snapshot newer`() {
        val state = snapshotState("etag-meta", "etag-store-old", "etag-json")
        val remote = mapOf(
            "meta.sqlite" to s3("meta.sqlite", "etag-meta"),
            "secure.store" to s3("secure.store", "etag-store-new"),
            ".vault-meta.json" to s3(".vault-meta.json", "etag-json"),
        )
        assertTrue(snapshotIsNewer(remote, state))
    }

    @Test
    fun `no metadata file in the bucket means no newer snapshot`() {
        val state = snapshotState("etag-meta", "etag-store", "etag-json")
        assertFalse(snapshotIsNewer(emptyMap<String, S3Object?>(), state))
        // a listing with only blobs is just as irrelevant
        val onlyBlobs = mapOf("files/aa/aa1.enc" to s3("files/aa/aa1.enc", "etag-blob"))
        assertFalse(snapshotIsNewer(onlyBlobs, state))
    }

    @Test
    fun `an unchanged meta sqlite does not hide a new secure store`() {
        // meta.sqlite matches its recorded etag, but this device has never adopted secure.store
        val state = SyncState().apply {
            record("meta.sqlite", 100, "etag-meta")
            record(".vault-meta.json", 10, "etag-json")
        }
        val remote = mapOf(
            "meta.sqlite" to s3("meta.sqlite", "etag-meta"),
            "secure.store" to s3("secure.store", "etag-store"),
            ".vault-meta.json" to s3(".vault-meta.json", "etag-json"),
        )
        assertTrue(snapshotIsNewer(remote, state))
    }

    @Test
    fun `matching etags for every metadata file mean nothing to adopt`() {
        val state = snapshotState("etag-meta", "etag-store", "etag-json")
        val remote = mapOf(
            "meta.sqlite" to s3("meta.sqlite", "etag-meta"),
            "secure.store" to s3("secure.store", "etag-store"),
            ".vault-meta.json" to s3(".vault-meta.json", "etag-json"),
        )
        assertFalse(snapshotIsNewer(remote, state))
    }

    // ── helpers ───────────────────────────────────────────────────────────────────
    private fun bookmark(
        id: String,
        url: String,
        title: String = "",
        description: String = "",
        category: String = "",
        source: String = "",
        updatedAt: Long = 0L,
    ) = BrowserBookmark(id, url, title, description, category, source, updatedAt)

    private fun entry(url: String, visitedAtIso: String): BrowserHistoryEntry =
        BrowserHistoryEntry(url, url, Instant.parse(visitedAtIso).toEpochMilli(), 1)

    private fun s3(key: String, etag: String): S3Object =
        S3Object(key = key, size = 1L, etag = etag, modified = 0L)

    private fun snapshotState(meta: String, store: String, json: String): SyncState =
        SyncState().apply {
            record("meta.sqlite", 100, meta)
            record("secure.store", 200, store)
            record(".vault-meta.json", 10, json)
        }

    private fun withDatabase(block: (String) -> Unit) {
        val file = File.createTempFile("browser-data", ".sqlite")
        // A fresh path, so the JDBC connection starts from an empty database.
        file.delete()
        val url = "jdbc:sqlite:${file.absolutePath}"
        try {
            block(url)
        } finally {
            file.delete()
            listOf("-journal", "-wal", "-shm").forEach { File(file.absolutePath + it).delete() }
        }
    }

    private fun exec(url: String, vararg statements: String) {
        DriverManager.getConnection(url).use { connection ->
            connection.createStatement().use { statement ->
                statements.forEach { statement.execute(it) }
            }
        }
    }

    private fun insert(url: String, sql: String, values: List<Any?>) {
        DriverManager.getConnection(url).use { connection ->
            connection.prepareStatement(sql).use { statement ->
                values.forEachIndexed { index, value ->
                    if (value == null) {
                        statement.setNull(index + 1, Types.VARCHAR)
                    } else {
                        statement.setObject(index + 1, value)
                    }
                }
                statement.executeUpdate()
            }
        }
    }

    /** The JVM side of [BrowserSqlSource], backed by the real SQLite library. */
    private class JdbcBrowserSource(private val url: String) : BrowserSqlSource {
        override fun query(sql: String, args: Array<String>?): List<Map<String, Any?>> {
            DriverManager.getConnection(url).use { connection ->
                connection.prepareStatement(sql).use { statement ->
                    args?.forEachIndexed { index, value -> statement.setString(index + 1, value) }
                    statement.executeQuery().use { result ->
                        val metadata = result.metaData
                        val columns = metadata.columnCount
                        val rows = ArrayList<Map<String, Any?>>()
                        while (result.next()) {
                            val row = HashMap<String, Any?>(columns)
                            for (i in 1..columns) {
                                row[metadata.getColumnLabel(i)] = result.getObject(i)
                            }
                            rows.add(row)
                        }
                        return rows
                    }
                }
            }
        }
    }
}
