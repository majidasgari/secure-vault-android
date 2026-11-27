package ir.maxv.securevault.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.maxv.securevault.core.Labels
import ir.maxv.securevault.core.VaultPaths
import ir.maxv.securevault.data.RecentItem
import ir.maxv.securevault.data.VaultRow
import ir.maxv.securevault.core.tr

/**
 * The two pages the sidebar opens: 「اخیراً باز شده」 and 「پوشهها」.
 *
 * They are pages, not panels inside the drawer, so the drawer itself stays five buttons.
 */
@Composable
fun RecentsScreen(
    items: List<RecentItem>,
    onOpen: (String) -> Unit,
    onClear: () -> Unit,
) {
    if (items.isEmpty()) {
        EmptyHint(tr("هنوز چیزی باز نکرده‌ای."))
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(items, key = { it.path }) { item ->
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpen(item.path) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.History,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            VaultPaths.parentOf(item.path).ifEmpty { "/" },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        item {
            TextButton(onClick = onClear, modifier = Modifier.fillMaxWidth()) {
                Text(tr("پاک کردن فهرست"))
            }
        }
    }
}

@Composable
fun FoldersScreen(
    childrenOf: (String) -> List<VaultRow>,
    onOpenFolder: (String) -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        item {
            FolderTreeRow("", 0, tr("خانه"), null, childrenOf, onOpenFolder, expandedByDefault = true)
        }
    }
}

@Composable
private fun EmptyHint(text: String) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One folder, and its children when expanded — read from the index only at that moment.
 *
 * The row is the home list's row (card, emoji label as ``label``, «پوشه» subtitle), so a folder looks
 * the same wherever it appears.
 */
@Composable
private fun FolderTreeRow(
    path: String,
    depth: Int,
    label: String,
    emoji: String?,
    childrenOf: (String) -> List<VaultRow>,
    onOpenFolder: (String) -> Unit,
    expandedByDefault: Boolean = false,
) {
    var expanded by remember(path) { mutableStateOf(expandedByDefault) }
    val folders = remember(path, expanded) {
        if (expanded) childrenOf(path).filter { it.isDir }.sortedBy { it.title } else emptyList()
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = (depth * 18).dp, top = 3.dp, bottom = 3.dp),
    ) {
        Card(
            Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            shape = RoundedCornerShape(12.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onOpenFolder(path) }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                //: The folder's own emoji is its icon; the blue folder glyph is only the fallback.
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    val glyph = Labels.clean(emoji)
                    if (glyph.isEmpty()) {
                        Icon(
                            Icons.Filled.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Text(glyph, maxLines = 1, softWrap = false, fontSize = 17.sp)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (path.isEmpty()) tr("خانه") else tr("پوشه"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    if (expanded) Icons.Filled.ExpandMore else Icons.Filled.ChevronRight,
                    contentDescription = if (expanded) tr("بستن") else tr("باز کردن"),
                    modifier = Modifier
                        .size(22.dp)
                        .clickable { expanded = !expanded },
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    folders.forEach { folder ->
        FolderTreeRow(
            path = folder.path,
            depth = depth + 1,
            label = folder.title,
            emoji = folder.emoji,
            childrenOf = childrenOf,
            onOpenFolder = onOpenFolder,
        )
    }
}
