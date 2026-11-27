package ir.maxv.securevault.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import ir.maxv.securevault.core.Labels
import ir.maxv.securevault.core.PersianText
import ir.maxv.securevault.data.SearchOutcome
import ir.maxv.securevault.data.SearchResult
import ir.maxv.securevault.data.SyncProgress
import ir.maxv.securevault.core.tr

/**
 * Literal search.
 *
 * The query is matched as a plain substring (after Persian letter/digit/diacritic
 * normalisation) against the decrypted bodies of every locally available note — not through a
 * token index, so a partial word, a path fragment or a code snippet all hit.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    results: SearchOutcome?,
    searching: Boolean,
    progress: SyncProgress?,
    missingNotes: Int,
    onSearch: (String, Boolean, Boolean) -> Unit,
    onOpen: (SearchResult) -> Unit,
    onDownloadAll: () -> Unit,
    focusInput: Boolean = false,
) {
    var query by remember { mutableStateOf(results?.query ?: "") }
    // Arriving from the notification means "let me type": take the caret and open the keyboard.
    val inputField = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(focusInput) {
        if (focusInput) inputField.requestFocus()
    }
    // The three controls are actions, not toggles: each one searches in its own mode right away.
    // The keyboard's Search key repeats the mode last used.
    var lastMode by remember { mutableStateOf(SearchMode.TEXT) }
    // A search is a finished action: dropping focus is what actually closes the soft keyboard.
    val focus = LocalFocusManager.current

    fun runSearch(mode: SearchMode) {
        lastMode = mode
        focus.clearFocus()
        onSearch(query, mode.titlesOnly, mode.secretsOnly)
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(tr("جست‌وجوی لفظی")) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { runSearch(lastMode) }),
                modifier = Modifier.fillMaxWidth().focusRequester(inputField),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Three peer actions, no selection state and no fourth "search" button: each one
                // runs its own search immediately.
                SearchMode.entries.forEach { candidate ->
                    FilledTonalButton(
                        onClick = { runSearch(candidate) },
                        enabled = query.isNotBlank(),
                    ) {
                        Text(tr(candidate.label))
                    }
                }
            }
            Text(
                tr("محتوای فایل‌های محرمانه جست‌وجو نمی‌شود؛ اگر عنوانشان بخورد، همان عنوان نشان داده می‌شود و متن را با تأیید صریح در خودِ یادداشت می‌بینی. در حالت «فایل‌های رمزدار»، سایت، دسته، آدرس و نام کاربری هم جست‌وجو می‌شوند — هرگز پسورد."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (searching) {
                progress?.let { p ->
                    LinearProgressIndicator(
                        progress = { p.percent / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        tr("اسکن %s از %s یادداشت…").format(p.done, p.total),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } ?: Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.height(16.dp).width(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("آماده‌سازی…"), style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        results?.let { outcome ->
            if (outcome.notDownloaded > 0 || missingNotes > 0) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 14.dp), shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            tr("%s یادداشت روی این دستگاه نیست و در جست‌وجو نیامده است.").format(outcome.notDownloaded),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = onDownloadAll) {
                            Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("دریافت یادداشت‌های متنی"))
                        }
                    }
                }
            }
            Text(
                tr("%s نتیجه در %s یادداشت (%s میلی‌ثانیه)")
                    .format(outcome.results.size, outcome.scanned, outcome.elapsedMs) +
                    if (!outcome.titlesOnly && outcome.titleOnly > 0) {
                        tr(" — %s مورد فقط با عنوان پیدا شد").format(outcome.titleOnly)
                    } else {
                        ""
                    } +
                    if (outcome.skipped > 0) {
                        tr(" — %s یادداشت بزرگ‌تر از ۴ مگابایت بود و اسکن نشد").format(outcome.skipped)
                    } else {
                        ""
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(outcome.results, key = { it.row.id }) { result ->
                    ResultRow(result, query) { onOpen(result) }
                }
            }
        }
    }
}

@Composable
private fun ResultRow(result: SearchResult, query: String, onClick: () -> Unit) {
    Card(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (result.titleOnly) highlight(Labels.withEmoji(result.title, result.row.emoji), query)
                    else AnnotatedString(Labels.withEmoji(result.title, result.row.emoji)),
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (result.titleOnly) {
                    Text(
                        tr("فقط عنوان"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                if (result.row.isSecret) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    "${result.hits.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
            Text(
                result.row.path,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            if (result.matchedFields.isNotEmpty()) {
                // Why it matched — a field name, never the value (the search never sees one).
                Text(
                    tr("در %s پیدا شد").format(
                        result.matchedFields.joinToString(tr("، ")) { field ->
                            tr(ir.maxv.securevault.core.CredentialMatch.LABELS[field] ?: field)
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
            when {
                result.matchedFields.isNotEmpty() -> Unit
                // The body of a secret file is never decrypted for a search, so there is no snippet
                // to show — saying so beats an empty box the user would read as "no match".
                result.titleOnly && result.row.isSecret ->
                    Text(
                        tr("محتوای این فایل محرمانه است و جست‌وجو نمی‌شود؛ عنوانش خورده است."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                result.titleOnly -> Unit

                else -> HighlightedSnippet(result.snippet, query)
            }
        }
    }
}

/** The snippet with every hit painted, used for the body and for title-only hits. */
private fun highlight(text: String, query: String): AnnotatedString = buildAnnotatedString {
    append(text)
    ir.maxv.securevault.core.LiteralSearch.findAll(text, query, maxHits = 40).forEach { hit ->
        val end = (hit.offset + hit.length).coerceAtMost(text.length)
        if (hit.offset < end) {
            addStyle(
                SpanStyle(background = HighlightColor, fontWeight = FontWeight.Bold),
                hit.offset,
                end,
            )
        }
    }
}

@Composable
private fun HighlightedSnippet(snippet: String, query: String) {
    val annotated: AnnotatedString = remember(snippet, query) { highlight(snippet, query) }
    Text(
        annotated,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 3,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
            .padding(8.dp),
    )
}

private val HighlightColor = androidx.compose.ui.graphics.Color(0x66FFC95C)

/**
 * The three ways a literal search can look at the vault — one at a time, never a combination.
 *
 * Modelled as one value instead of two independent switches: "titles only" and "credential files"
 * are not toggles that can contradict each other, they are modes.
 */
private enum class SearchMode(
    val titlesOnly: Boolean,
    val secretsOnly: Boolean,
    val label: String,
) {
    TITLES(titlesOnly = true, secretsOnly = false, label = "فقط عنوان‌ها"),
    TEXT(titlesOnly = false, secretsOnly = false, label = "متن"),
    CREDENTIALS(titlesOnly = false, secretsOnly = true, label = "فایل‌های رمزدار"),
}
