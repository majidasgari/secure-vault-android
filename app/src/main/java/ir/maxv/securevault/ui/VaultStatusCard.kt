package ir.maxv.securevault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ir.maxv.securevault.data.SyncProgress
import ir.maxv.securevault.data.VaultInfo
import ir.maxv.securevault.core.tr

/**
 * "What is on this phone, what is missing."
 *
 * Exact numbers rather than a vague spinner: the vault is 2800 files, and the only question worth
 * answering at a glance is how many of them are usable offline right now.
 */
@Composable
fun VaultStatusCard(
    info: VaultInfo?,
    progress: SyncProgress?,
    busy: String?,
    onDownload: () -> Unit,
    onStop: () -> Unit,
) {
    if (info == null || info.files == 0) return
    val running = progress != null || busy != null
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    tr("روی این گوشی"),
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    tr("%s از %s فایل").format(info.downloadedFiles, info.files),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LinearProgressIndicator(
                progress = { if (info.files > 0) info.downloadedFiles.toFloat() / info.files else 0f },
                modifier = Modifier.fillMaxWidth(),
            )
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress.percent / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    tr("در حال دریافت — %s از %s فایل").format(progress.done, progress.total),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (running) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        busy ?: tr("آماده‌سازی…"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (info.remainingFiles == 0) {
                Text(
                    tr("همه‌چیز کامل روی این گوشی است."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    tr("%s فایل مانده — %s").format(info.remainingFiles, megabytes(info.remainingBytes)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (running) {
                    TextButton(onClick = onStop) { Text(tr("توقف دریافت")) }
                } else if (info.remainingFiles > 0) {
                    Button(onClick = onDownload) {
                        Icon(
                            Icons.Filled.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(tr("دریافت بقیه در پس‌زمینه"))
                    }
                }
            }
        }
    }
}

/** Bytes as whole megabytes (the vault's own unit elsewhere in the app). */
private fun megabytes(bytes: Long): String {
    val mb = bytes / (1024 * 1024)
    return if (mb >= 1) tr("%s مگابایت").format(mb) else tr("%s کیلوبایت").format(bytes / 1024)
}
