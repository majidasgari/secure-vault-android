package ir.maxv.securevault.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ir.maxv.securevault.core.CredentialFields
import ir.maxv.securevault.core.Credentials
import ir.maxv.securevault.core.tr

/**
 * A credential note, read as a form: the card/login tab (where the values are) and the note tab.
 *
 * Everything the tab shows comes from the body that is already decrypted on the device: the OTP
 * code is generated locally, and the only way a value leaves the screen is the copy button, which
 * marks the clipboard content sensitive. The note is read-only — the values are what one edits.
 */
@Composable
fun CredentialNoteBody(
    fields: CredentialFields,
    body: String,
    title: String,
    onSave: (String, String) -> Unit,
    imageLoader: (String) -> ByteArray?,
    onNeedImage: (String) -> Unit,
) {
    var tab by remember { mutableStateOf(0) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(tr("کارت / رمز")) })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(tr("یادداشت")) })
        }
        if (tab == 0) {
            if (fields.hasCard) BankCardView(fields)
            CredentialFieldsCard(fields)
            if (fields.hasOtp || fields.hasPassword || fields.hasUsername) {
                CredentialCard(fields)
            }
            OtpAction(fields, body, title, onSave)
        } else {
            if (fields.note.isBlank()) {
                Text(
                    tr("یادداشتی ندارد."),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                MarkdownView(
                    text = fields.note,
                    imageLoader = imageLoader,
                    onNeedImage = onNeedImage,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun CredentialFieldsCard(fields: CredentialFields) {
    val context = LocalContext.current
    val rows = buildList {
        if (fields.username.isNotEmpty()) add(Triple("نام کاربری", fields.username, false))
        if (fields.password.isNotEmpty()) add(Triple("گذرواژه", fields.password, true))
        if (fields.url.isNotEmpty()) add(Triple("نشانی", fields.url, false))
        if (fields.site.isNotEmpty() && fields.url.isEmpty()) add(Triple("سایت", fields.site, false))
        if (fields.hasCard) {
            if (fields.bank.isNotEmpty()) add(Triple("بانک", fields.bank, false))
            if (fields.holder.isNotEmpty()) add(Triple("صاحب حساب", fields.holder, false))
            if (fields.expiry.isNotEmpty()) add(Triple("تاریخ انقضا", fields.expiry, false))
            if (fields.cvv2.isNotEmpty()) add(Triple("CVV2", fields.cvv2, true))
            if (fields.pin2.isNotEmpty()) add(Triple("رمز دوم", fields.pin2, true))
            if (fields.account.isNotEmpty()) add(Triple("شماره حساب", fields.account, false))
            if (fields.sheba.isNotEmpty()) add(Triple("شبا", fields.sheba, false))
        }
    }
    if (rows.isEmpty()) return
    var reveal by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            rows.forEachIndexed { index, (label, value, secret) ->
                if (index > 0) HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            tr(label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            if (secret && !reveal) "•".repeat(minOf(value.length, 12)) else value,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                textDirection = TextDirection.Ltr,
                            ),
                            fontFamily = if (secret) FontFamily.Monospace else FontFamily.Default,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (secret) {
                        IconButton(onClick = { reveal = !reveal }) {
                            Icon(
                                if (reveal) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = tr(if (reveal) "پنهان کردن" else "نمایش"),
                            )
                        }
                    }
                    TextButton(onClick = { copyValue(context, label, value) }) { Text(tr("رونوشت")) }
                }
            }
        }
    }
}

@Composable
private fun OtpAction(
    fields: CredentialFields,
    body: String,
    title: String,
    onSave: (String, String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf("") }
    TextButton(
        onClick = {
            value = fields.otp
            open = true
        },
    ) {
        Text(tr(if (fields.hasOtp) "تغییر کد یکبارمصرف" else "افزودن کد یکبارمصرف"))
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(tr(if (fields.hasOtp) "تغییر کد یکبارمصرف" else "افزودن کد یکبارمصرف")) },
            text = {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    label = { Text(tr("otpauth:// یا کلید Base32")) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val updated = Credentials.setOtp(body, value)
                        if (updated != null) onSave(updated, title)
                        open = false
                    },
                ) { Text(tr("ذخیره")) }
            },
            dismissButton = {
                TextButton(onClick = { open = false }) { Text(tr("انصراف")) }
            },
        )
    }
}

/** Copy one value, marked sensitive so the system's clipboard preview does not show it. */
private fun copyValue(context: Context, label: String, value: String) {
    if (value.isEmpty()) return
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, value)
    clip.description.extras = android.os.PersistableBundle().apply {
        putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    clipboard.setPrimaryClip(clip)
}
