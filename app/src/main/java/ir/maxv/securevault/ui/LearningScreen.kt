package ir.maxv.securevault.ui

import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ir.maxv.securevault.core.Learning
import ir.maxv.securevault.core.LearningAction
import ir.maxv.securevault.data.LearningCard
import ir.maxv.securevault.data.LearningView
import ir.maxv.securevault.data.VaultRow
import ir.maxv.securevault.core.tr

/**
 * «یادگیری» — the notes the desktop put into their learning cycle.
 *
 * The actions are the desktop panel's own three: «خوندم» (a review, moving the card to its next
 * interval), «از اول» (restart the cycle) and «خروج از یادگیری». They write the schedule here and
 * queue it as a `learning` operation, so the phone is no longer read-only about its own reviews;
 * opening a card is still just opening its note (a secret one asks for its own tap).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LearningScreen(
    view: LearningView,
    onOpen: (VaultRow) -> Unit,
    onSync: () -> Unit,
    onLearning: (VaultRow, LearningAction) -> Unit,
    busy: String?,
    /** The card the reminder named: scrolled to and marked, so the tap lands where it pointed. */
    focusPath: String? = null,
) {
    // A progress-destroying action asks first, like every other destructive tap in this app.
    var pending by remember { mutableStateOf<Pair<VaultRow, LearningAction>?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(focusPath, view.due.size, view.ahead.size) {
        val index = focusIndex(view.total, view.due.map { it.row.path }, view.ahead.map { it.row.path }, focusPath)
        if (index != null) listState.animateScrollToItem(index)
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { IntroCard(view = view, busy = busy, onSync = onSync) }

        if (view.total == 0) {
            item {
                Text(
                    tr("هیچ یادداشتی در چرخهٔ یادگیری نیست. از دسکتاپ هر یادداشتی را که می‌خواهی وارد یادگیری کن."),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }

        if (view.due.isNotEmpty()) {
            item { SectionTitle(tr("امروز و عقب‌افتاده"), view.due.size) }
            items(view.due, key = { "due-${it.row.id}" }) { card ->
                LearningRow(
                    card = card,
                    isDue = true,
                    focused = card.row.path == focusPath,
                    onOpen = onOpen,
                    onAct = { action -> act(card.row, action, onLearning) { pending = it } },
                )
            }
        }

        if (view.ahead.isNotEmpty()) {
            item { SectionTitle(tr("بعد از این"), view.ahead.size) }
            items(view.ahead, key = { "ahead-${it.row.id}" }) { card ->
                LearningRow(
                    card = card,
                    isDue = false,
                    focused = card.row.path == focusPath,
                    onOpen = onOpen,
                    onAct = { action -> act(card.row, action, onLearning) { pending = it } },
                )
            }
        }
    }

    pending?.let { (row, action) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(tr("چرخهٔ یادگیری")) },
            text = {
                Text(
                    if (action == LearningAction.STOP) tr("این یادداشت از یادگیری خارج شود؟")
                    else tr("این کارت از اول شروع شود؟")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    onLearning(row, action)
                }) { Text(tr("بله")) }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text(tr("نه")) }
            },
        )
    }
}

/**
 * Route one tap: a review happens at once, the two schedule-destroying ones ask first.
 *
 * [ask] receives the pair the dialog needs, so the screen keeps a single place that asks.
 */
private fun act(
    row: VaultRow,
    action: LearningAction,
    onLearning: (VaultRow, LearningAction) -> Unit,
    ask: (Pair<VaultRow, LearningAction>) -> Unit,
) {
    if (action == LearningAction.SEEN) onLearning(row, action) else ask(row to action)
}

/**
 * The LazyColumn position of [path]: the intro card, the "nothing here" line and the two section
 * titles all take a slot, so the index is not just the list position.
 *
 * `null` when that card is not in the list (nothing named, or it was reviewed on another device
 * since the reminder was posted).
 */
internal fun focusIndex(total: Int, due: List<String>, ahead: List<String>, path: String?): Int? {
    if (path == null) return null
    var index = 1 // the intro card
    if (total == 0) index++ // the "no note in the cycle" line
    if (due.isNotEmpty()) {
        val at = due.indexOf(path)
        if (at >= 0) return index + 1 + at
        index += 1 + due.size
    }
    if (ahead.isNotEmpty()) {
        val at = ahead.indexOf(path)
        if (at >= 0) return index + 1 + at
    }
    return null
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
                Text(tr("چرخهٔ یادگیری"), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                Text(
                    text = tr("%s امروز").format(view.dueCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                tr("هر یادداشت پس از ۱، ۲، ۴، ۸، ۱۶ و ۳۲ روز دوباره نشان داده می‌شود. «خوندم» مرحلهٔ بعد را ثبت می‌کند و بعد از مرحلهٔ ششم کارت از چرخه بیرون می‌رود."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onSync, enabled = busy == null) {
                Text(tr("همگام‌سازی"))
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LearningRow(
    card: LearningCard,
    isDue: Boolean,
    focused: Boolean,
    onOpen: (VaultRow) -> Unit,
    onAct: (LearningAction) -> Unit,
) {
    val now = System.currentTimeMillis()
    val when_ = if (isDue) {
        val late = Learning.daysOverdue(card.due, now)
        if (late > 0) tr("%s روز عقب").format(late) else tr("امروز")
    } else {
        tr("%s روز دیگر").format(Learning.daysLeft(card.due, now))
    }
    Card(
        Modifier.fillMaxWidth().then(
            if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
            else Modifier
        ),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(card.row) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    card.row.label,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    modifier = Modifier.weight(1f),
                )
                if (card.row.isSecret) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = tr("پروندهٔ امن"),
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
            // FlowRow, not a Row: three Persian labels do not fit one 385 dp phone line.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // «خوندم» only on a due card: an early tap would silently skip a whole interval.
                if (isDue) {
                    FilledTonalButton(onClick = { onAct(LearningAction.SEEN) }) { Text(tr("خوندم")) }
                }
                TextButton(onClick = { onAct(LearningAction.RESET) }) { Text(tr("از اول")) }
                TextButton(onClick = { onAct(LearningAction.STOP) }) { Text(tr("خروج از یادگیری")) }
            }
        }
    }
}
