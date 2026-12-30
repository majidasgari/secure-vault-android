package ir.maxv.securevault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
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
import ir.maxv.securevault.core.VaultPaths
import ir.maxv.securevault.data.LocalSettings
import ir.maxv.securevault.data.RecentItem
import ir.maxv.securevault.data.VaultInfo
import ir.maxv.securevault.data.VaultRow
import ir.maxv.securevault.core.tr

/**
 * The drawer: where you are, what you opened last, and the folder tree — the three things a phone app
 * needs one tap away, instead of walking back up the breadcrumb.
 *
 * The tree is built from the index on demand (a folder's children are read when it is expanded), so a
 * vault with a thousand folders never expands all of them just to draw the list.
 */
@Composable
fun VaultSidebar(
    info: VaultInfo?,
    settings: LocalSettings,
    onRecents: () -> Unit,
    onFolders: () -> Unit,
    onGraph: () -> Unit,
    onLearning: () -> Unit,
    onBrowser: () -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onLock: () -> Unit,
    onSync: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(tr("گنجینه"), style = MaterialTheme.typography.titleLarge)
            Text(
                when {
                    info == null -> "…"
                    info.lastSyncAt > 0 -> tr("%s فایل · %s پوشه").format(info.files, info.folders)
                    else -> tr("بدون همگام‌سازی")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Column(Modifier.padding(horizontal = 4.dp)) {
            SidebarAction(tr("جست‌وجو"), Icons.Filled.Search, onSearch)
            SidebarAction(tr("اخیراً باز شده"), Icons.Filled.History, onRecents)
            SidebarAction(tr("پوشه‌ها"), Icons.Filled.Folder, onFolders)
            SidebarAction(tr("گراف دانش"), Icons.Filled.Hub, onGraph)
            SidebarAction(tr("یادگیری"), Icons.Filled.School, onLearning)
            SidebarAction(tr("مرورگر"), Icons.Filled.Public, onBrowser)
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            SidebarAction(tr("تنظیمات"), Icons.Filled.Settings, onSettings)
            SidebarAction(tr("قفل کردن"), Icons.Filled.Lock, onLock)
        }
        Spacer(Modifier.weight(1f))

        // The one thing to do from the bottom of the drawer: pull the bucket now.
        Column(Modifier.padding(horizontal = 4.dp)) {
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            SidebarAction(tr("همگام‌سازی"), Icons.Filled.Sync, onSync)
        }

        if (settings.syncMinutes > 0) {
            Text(
                tr("همگام‌سازی خودکار هر %s دقیقه").format(settings.syncMinutes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 2.dp),
    )
}

@Composable
private fun SidebarAction(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    NavigationDrawerItem(
        label = { Text(label, style = MaterialTheme.typography.bodyMedium) },
        icon = { Icon(icon, contentDescription = null, Modifier.size(18.dp)) },
        selected = false,
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
    )
}
