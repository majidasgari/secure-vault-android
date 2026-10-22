package ir.maxv.securevault.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ir.maxv.securevault.core.Learning
import ir.maxv.securevault.data.LearningCard
import ir.maxv.securevault.data.LearningView
import ir.maxv.securevault.data.VaultRow

/**
 * «یادگیری» — the notes the desktop put into their learning cycle.
 *
 * Read-only by design: a review is *recorded* on the desktop, because this device only pulls the
 * vault and never writes back. So this screen shows what is due and what is ahead, and opening a
 * card is simply opening its note (a secret one still asks for its own tap).
 */
@Composable
fun LearningScreen(
    view: LearningView,
    onOpen: (VaultRow) -> Unit,
    onSync: () -> Unit,
    busy: String?,
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { IntroCard(view = view, busy = busy, onSync = onSync) }

        if (view.total == 0) {
            item {
                Text(
                    "هیچ یادداشتی در چرخهٔ یادگیری نیست. از دسکتاپ هر یادداشتی را که می‌خواهی وارد یادگیری کن.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }

        if (view.due.isNotEmpty()) {
            item { SectionTitle("امروز و عقب‌افتاده", view.due.size) }
            items(view.due, key = { "due-${it.row.id}" }) { card ->
                LearningRow(card = card, isDue = true, onOpen = onOpen)
            }
        }

        if (view.ahead.isNotEmpty()) {
            item { SectionTitle("بعد از این", view.ahead.size) }
            items(view.ahead, key = { "ahead-${it.row.id}" }) { card ->
                LearningRow(card = card, isDue = false, onOpen = onOpen)
            }
        }
    }
}

@Composable
private fun IntroCard(view: LearningView, busy: String?, onSync: () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.School,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("چرخهٔ یادگیری", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${view.dueCount} امروز",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "هر یادداشت پس از ۱، ۲، ۴، ۸، ۱۶ و ۳۲ روز دوباره نشان داده می‌شود. " +
                    "خواندن روی این گوشی ثبت نمی‌شود؛ ثبتش را از دسکتاپ بزن.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onSync, enabled = busy == null) {
                Text("همگام‌سازی")
            }
            if (busy != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(14.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(busy, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String, count: Int) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
        Spacer(Modifier.width(8.dp))
        Text(
            "$count",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LearningRow(card: LearningCard, isDue: Boolean, onOpen: (VaultRow) -> Unit) {
    val now = System.currentTimeMillis()
    val when_ = if (isDue) {
        val late = Learning.daysOverdue(card.due, now)
        if (late > 0) "$late روز عقب" else "امروز"
    } else {
        "${Learning.daysLeft(card.due, now)} روز دیگر"
    }
    Card(
        Modifier
            .fillMaxWidth()
            .clickable { onOpen(card.row) },
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                card.row.label,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
            if (card.row.isSecret) {
                Icon(
                    Icons.Filled.Lock,
                    contentDescription = "پروندهٔ امن",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    Learning.stageLabel(card.stage),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    when_,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isDue) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
