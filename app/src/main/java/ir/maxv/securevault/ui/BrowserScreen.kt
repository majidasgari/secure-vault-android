package ir.maxv.securevault.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ir.maxv.securevault.core.tr
import ir.maxv.securevault.data.BrowserBookmark
import ir.maxv.securevault.data.BrowserData
import ir.maxv.securevault.data.BrowserHistoryEntry
import ir.maxv.securevault.data.browserBookmarkCategories
import ir.maxv.securevault.data.filterBookmarks
import ir.maxv.securevault.data.filterHistory
import ir.maxv.securevault.data.groupHistoryByDay
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val HISTORY_TIME: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm", Locale.US)

/**
 * «مرورگر» — the bookmarks and browsing history the desktop (and Hermes Browser) sync into the
 * vault's content store.
 *
 * Read-only like the rest of the app: tapping a card hands the URL to the phone's browser, holding
 * it copies the URL. The two tabs are the two lists in the store; neither table makes a network
 * request by itself.
 */
@Composable
fun BrowserScreen(
    view: BrowserData,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
) {
    var tab by remember { mutableStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tab) {
            Tab(
                selected = tab == 0,
                onClick = { tab = 0 },
                text = {
                    Text(
                        tr("بوک‌مارک‌ها (%s)").format(view.bookmarks.size),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
            Tab(
                selected = tab == 1,
                onClick = { tab = 1 },
                text = {
                    Text(
                        tr("تاریخچه (%s)").format(view.history.size),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
        if (tab == 0) {
            BookmarksTab(view.bookmarks, onOpenUrl, onCopyUrl)
        } else {
            HistoryTab(view.history, onOpenUrl, onCopyUrl)
        }
    }
}

@Composable
private fun BookmarksTab(
    bookmarks: List<BrowserBookmark>,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<String?>(null) }
    var uncategorized by remember { mutableStateOf(false) }
    val categories = remember(bookmarks) { browserBookmarkCategories(bookmarks) }
    val filtered = remember(bookmarks, query, category, uncategorized) {
        filterBookmarks(bookmarks, query, category, uncategorized)
    }
    val uncategorizedCount = remember(bookmarks) { bookmarks.count { it.category.isBlank() } }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            placeholder = { Text(tr("جست‌وجو در عنوان، لینک و توضیحات…")) },
            singleLine = true,
        )
        if (bookmarks.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "all") {
                    FilterChip(
                        selected = category == null && !uncategorized,
                        onClick = {
                            category = null
                            uncategorized = false
                        },
                        label = { Text(tr("همه")) },
                    )
                }
                items(categories, key = { "cat-${it.first}" }) { (name, count) ->
                    FilterChip(
                        selected = category == name && !uncategorized,
                        onClick = {
                            category = name
                            uncategorized = false
                        },
                        label = { Text("$name ($count)") },
                    )
                }
                if (uncategorizedCount > 0) {
                    item(key = "uncategorized") {
                        FilterChip(
                            selected = uncategorized,
                            onClick = {
                                category = null
                                uncategorized = true
                            },
                            label = { Text("${tr("بدون دسته")} ($uncategorizedCount)") },
                        )
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when {
                bookmarks.isEmpty() -> EmptyState(
                    Icons.Filled.Bookmark,
                    tr("هنوز بوک‌مارکی نداری. از هرمس براوزر یا دسکتاپ همگام شود."),
                )
                filtered.isEmpty() -> EmptyState(
                    Icons.Filled.Bookmark,
                    tr("چیزی پیدا نشد."),
                )
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(filtered, key = { it.id }) { bookmark ->
                        BookmarkCard(bookmark, onOpenUrl, onCopyUrl)
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryTab(
    history: List<BrowserHistoryEntry>,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(history, query) { filterHistory(history, query) }
    val zone = ZoneId.systemDefault()
    // The day itself is state: a screen left open across midnight re-labels its groups even when
    // nothing else on the page changed.
    val today by produceState(initialValue = LocalDate.now(zone)) {
        while (true) {
            val currentZone = ZoneId.systemDefault()
            val nextMidnight = LocalDate.now(currentZone)
                .plusDays(1)
                .atStartOfDay(currentZone)
                .toInstant()
                .toEpochMilli()
            delay((nextMidnight - System.currentTimeMillis()).coerceAtLeast(1_000L))
            value = LocalDate.now(currentZone)
        }
    }
    val now = System.currentTimeMillis()
    val days = remember(filtered, today) {
        groupHistoryByDay(filtered, now, zone)
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            placeholder = { Text(tr("جست‌وجو در عنوان و لینک…")) },
            singleLine = true,
        )
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when {
                history.isEmpty() -> EmptyState(
                    Icons.Filled.History,
                    tr("هنوز تاریخچه‌ای همگام نشده است."),
                )
                days.isEmpty() -> EmptyState(
                    Icons.Filled.History,
                    tr("چیزی پیدا نشد."),
                )
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    days.forEach { day ->
                        item(key = "day-${day.label}") {
                            Text(
                                day.label,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                            )
                        }
                        items(day.entries, key = { "history-${day.label}-${it.url}" }) { entry ->
                            HistoryRow(entry, onOpenUrl, onCopyUrl)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(icon: ImageVector, text: String) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookmarkCard(
    bookmark: BrowserBookmark,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = { onOpenUrl(bookmark.url) },
                    onLongClick = { onCopyUrl(bookmark.url) },
                )
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                bookmark.title.ifBlank { bookmark.url },
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                bookmark.url,
                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (bookmark.description.isNotBlank()) {
                Text(
                    bookmark.description,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (bookmark.category.isNotBlank()) {
                SmallChip(bookmark.category)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryRow(
    entry: BrowserHistoryEntry,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
) {
    val time = remember(entry.visitedAt) {
        HISTORY_TIME.format(
            Instant.ofEpochMilli(entry.visitedAt).atZone(ZoneId.systemDefault()),
        )
    }
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onOpenUrl(entry.url) },
                onLongClick = { onCopyUrl(entry.url) },
            )
            .padding(horizontal = 2.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            time,
            style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(44.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                entry.title.ifBlank { entry.url },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                entry.url,
                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (entry.visitCount > 1) {
            Spacer(Modifier.width(8.dp))
            SmallChip(tr("%s بار").format(entry.visitCount))
        }
    }
}

/** A small rounded label: bookmark category or the "N times" badge on a history row. */
@Composable
private fun SmallChip(text: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}
