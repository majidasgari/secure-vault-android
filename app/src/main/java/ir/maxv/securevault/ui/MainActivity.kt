package ir.maxv.securevault.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.fragment.app.FragmentActivity
import ir.maxv.securevault.data.AutofillDatasets
import ir.maxv.securevault.data.VaultRepository
import ir.maxv.securevault.data.DueReminder
import ir.maxv.securevault.data.VaultService
import ir.maxv.securevault.data.VaultSession
import kotlinx.coroutines.flow.filterNotNull

/**
 * The single activity. A `FragmentActivity` (not a bare `ComponentActivity`) because the fingerprint
 * prompt is `BiometricPrompt`, which needs a `FragmentActivity` host — Compose is unaffected, since
 * `FragmentActivity` is itself a `ComponentActivity`.
 */
class MainActivity : FragmentActivity() {

    private val viewModel: VaultViewModel by viewModels()

    /** The two boxes of the page that asked for a fill, kept until the picker answers. */
    private var autofillUsernameId: AutofillId? = null
    private var autofillPasswordId: AutofillId? = null

    /** Android 13+ needs an explicit grant before a foreground-service notification is visible. */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        askForNotificationPermission()
        // The daily learning reminder is queued once and then kept by the system, across reboots.
        DueReminder.schedule(this)
        DueReminder.refresh(this)
        intent?.getStringExtra(VaultService.EXTRA_NOTE)?.let(viewModel::openNoteFromNotification)
        if (intent?.getBooleanExtra(VaultService.EXTRA_SEARCH, false) == true) {
            viewModel.searchFromNotification()
        }
        if (intent?.getBooleanExtra(DueReminder.EXTRA_LEARNING, false) == true) {
            viewModel.learningFromNotification(intent.getStringExtra(DueReminder.EXTRA_LEARNING_PATH))
        }
        handleAutofillIntent(intent)
        setContent {
            // The picker's answer travels back to the page that asked, so the activity — not the
            // composable tree — finishes with it.
            LaunchedEffect(viewModel) {
                viewModel.autofillResult.filterNotNull().collect { result ->
                    viewModel.clearAutofillResult()
                    when (result) {
                        is VaultViewModel.AutofillResult.Picked -> completeAutofill(result.entry)
                        VaultViewModel.AutofillResult.Cancelled -> {
                            setResult(RESULT_CANCELED)
                            finish()
                        }
                    }
                }
            }
            Surface(
                color = Color.Transparent,
                modifier = Modifier.windowInsetsPadding(WindowInsets.systemBars),
            ) {
                AppRoot(viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onResume()
    }

    override fun onPause() {
        super.onPause()
        viewModel.onPause()
    }

    /** Ask once, on the first launch, and only where the system requires it. */
    /** A second «یادداشت جدید» tap while the app is already open lands here, not in onCreate. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(VaultService.EXTRA_NOTE)?.let(viewModel::openNoteFromNotification)
        if (intent.getBooleanExtra(VaultService.EXTRA_SEARCH, false)) {
            viewModel.searchFromNotification()
        }
        if (intent.getBooleanExtra(DueReminder.EXTRA_LEARNING, false)) {
            viewModel.learningFromNotification(intent.getStringExtra(DueReminder.EXTRA_LEARNING_PATH))
        }
        handleAutofillIntent(intent)
    }

    /**
     * A fill request that came through the picker: remember the two boxes and open the picker.
     *
     * The app may be locked here — that is the normal case, since the key only lives in an unlocked
     * session — so the picker simply waits behind the unlock screen and re-reads the candidates once
     * the vault opens.
     */
    private fun handleAutofillIntent(intent: Intent?) {
        val host = intent?.getStringExtra(EXTRA_AUTOFILL_HOST)?.takeIf { it.isNotBlank() } ?: return
        autofillUsernameId = intent.autofillId(EXTRA_AUTOFILL_USERNAME_ID)
        autofillPasswordId = intent.autofillId(EXTRA_AUTOFILL_PASSWORD_ID)
        // Two numbers only: which boxes the page offered, never a value.
        VaultRepository.log(
            "autofill: picker opened host=$host user=${autofillUsernameId != null} " +
                "pass=${autofillPasswordId != null}"
        )
        viewModel.startAutofillPick(host)
    }

    /** Hand the picked login back to the page that asked for it. */
    private fun completeAutofill(entry: VaultSession.AutofillEntry) {
        val dataset = AutofillDatasets.fill(
            this,
            autofillUsernameId,
            autofillPasswordId,
            entry.username,
            entry.password,
            AutofillDatasets.label(entry),
        )
        VaultRepository.log(
            "autofill: picked user=${autofillUsernameId != null} pass=${autofillPasswordId != null} " +
                "hasUser=${entry.username.isNotEmpty()} hasPass=${entry.password.isNotEmpty()} " +
                "→ ${if (dataset != null) "fill" else "nothing to fill"}"
        )
        if (dataset == null) {
            setResult(RESULT_CANCELED)
        } else {
            setResult(
                RESULT_OK,
                Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset),
            )
        }
        finish()
    }

    private fun Intent.autofillId(name: String): AutofillId? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(name, AutofillId::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(name)
        }

    private fun askForNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    companion object {
        /** The fill request's page and its two boxes, carried to the picker. */
        const val EXTRA_AUTOFILL_HOST = "ir.maxv.securevault.autofill.HOST"
        const val EXTRA_AUTOFILL_USERNAME_ID = "ir.maxv.securevault.autofill.USERNAME_ID"
        const val EXTRA_AUTOFILL_PASSWORD_ID = "ir.maxv.securevault.autofill.PASSWORD_ID"
    }
}
