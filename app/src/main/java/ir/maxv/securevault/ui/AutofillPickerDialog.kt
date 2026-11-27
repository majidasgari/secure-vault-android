package ir.maxv.securevault.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ir.maxv.securevault.core.tr
import ir.maxv.securevault.data.VaultSession

/**
 * The «choose it in the app» half of autofill: the logins that answer for the page being filled.
 *
 * Only the site and the account are shown — never the password, not even masked, because this screen
 * is what a shoulder-surfer sees. The chosen entry goes back to the activity, which hands the two
 * values to the page it came from.
 */
@Composable
fun AutofillPickerDialog(
    host: String,
    options: List<VaultSession.AutofillEntry>,
    onPick: (VaultSession.AutofillEntry) -> Unit,
    onCancel: () -> Unit,
    onRefresh: () -> Unit,
) {
    // The list is re-read whenever the dialog opens for another page (or after an unlock).
    LaunchedEffect(host) { onRefresh() }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(tr("پر کردن از گنجینه")) },
        text = {
            Column(modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                Text(
                    if (host.isBlank()) tr("این صفحه آدرسی نمی‌فرستد؛ از آخرین ورودی‌ها انتخاب کن.")
                    else tr("برای «%s» کدام ورودی؟").format(host)
                )
                if (options.isEmpty()) {
                    Text(tr("ورودی ذخیره‌شده‌ای برای این سایت پیدا نشد."))
                }
                for (entry in options) {
                    TextButton(onClick = { onPick(entry) }) {
                        Text(
                            if (entry.username.isBlank()) entry.label
                            else "${entry.label} — ${entry.username}"
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onRefresh) { Text(tr("دوباره بخوان")) }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text(tr("لغو")) }
        },
    )
}
