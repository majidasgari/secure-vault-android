package ir.maxv.securevault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.material.icons.filled.QrCodeScanner
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import ir.maxv.securevault.core.OtpUriParser
import ir.maxv.securevault.core.tr

/**
 * A standard credential entry, filled in once and written into `/رمزها` as a `secretfile`.
 *
 * Only the site is required: an entry created here is the *same* body the desktop migration wrote, so
 * it shows up in the credential card, in search by field, and in the browser add-on's list.
 */
@Composable
fun NewCredentialDialog(
    onDismiss: () -> Unit,
    onCreate: (
        site: String,
        category: String,
        username: String,
        password: String,
        url: String,
        otp: String,
    ) -> Unit,
) {
    var site by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var otp by remember { mutableStateOf("") }
    var scanProblem by remember { mutableStateOf<String?>(null) }

    // The camera is Google Authenticator's own setup flow: scan the QR, get the otpauth URI, and the
    // title/username fill themselves in when the operator has not typed them yet.
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents
        val parsed = OtpUriParser.parse(raw)
        scanProblem = when {
            raw == null -> null // cancelled: say nothing
            parsed == null -> tr("این QR یک کد یکبارمصرف نبود.")
            else -> {
                otp = parsed.uri
                if (site.isBlank()) site = parsed.suggestedSite
                if (username.isBlank()) username = parsed.account
                null
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("فایل رمز جدید")) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    site,
                    { site = it },
                    label = { Text(tr("سایت / عنوان *")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    category,
                    { category = it },
                    label = { Text(tr("دسته (پوشه)")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    username,
                    { username = it },
                    label = { Text(tr("نام کاربری")) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    password,
                    { password = it },
                    label = { Text(tr("گذرواژه")) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    url,
                    { url = it },
                    label = { Text(tr("آدرس")) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    otp,
                    { otp = it },
                    label = { Text(tr("کد یکبارمصرف (otpauth:// یا کلید پایه)")) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    trailingIcon = {
                        androidx.compose.material3.IconButton(onClick = {
                            scan.launch(
                                ScanOptions()
                                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    .setPrompt(tr("QR کد یکبارمصرف را اسکن کن"))
                                    .setBeepEnabled(false)
                                    .setOrientationLocked(false)
                            )
                        }) {
                            androidx.compose.material3.Icon(
                                androidx.compose.material.icons.Icons.Filled.QrCodeScanner,
                                contentDescription = tr("اسکن QR"),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                scanProblem?.let {
                    Text(
                        it,
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    tr("خالی‌ها نوشته نمی‌شوند؛ فایل در «رمزها» و با سطح «فایل رمز» ساخته می‌شود."),
                    style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = site.isNotBlank(),
                onClick = {
                    onCreate(site.trim(), category.trim(), username.trim(), password, url.trim(), otp.trim())
                    onDismiss()
                },
            ) { Text(tr("بساز")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("بی‌خیال")) } },
    )
}
