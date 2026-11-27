package ir.maxv.securevault.data

import android.app.PendingIntent
import android.content.Intent
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import ir.maxv.securevault.ui.MainActivity

/**
 * Offers the vault's logins on a login page.
 *
 * Two shapes, both his: when the vault is open, one dataset per matching entry (one tap fills it);
 * and always a «انتخاب از گنجینه…» dataset that opens the app — that is also the only route while the
 * vault is locked, because the key is only ever in the unlocked app's memory.
 *
 * What it never does: fill a field the page did not ask for, fill an entry that merely *looks* like
 * the page (see [ir.maxv.securevault.core.AutofillMatch]), or save anything — autofill is read-only
 * here, so a password never travels back out of the vault.
 */
class VaultAutofillService : AutofillService() {

    override fun onFillRequest(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback,
    ) {
        try {
            respond(request, cancellationSignal, callback)
        } catch (e: Exception) {
            VaultRepository.log("autofill: failed ${e.javaClass.simpleName}: ${e.message}")
            callback.onSuccess(null)
        }
    }

    private fun respond(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback,
    ) {
        val structure = request.fillContexts.lastOrNull()?.structure
        val reading = structure?.let { AutofillReader.read(it) }
        if (reading == null || reading.target == null || reading.target.isEmpty) {
            // Logged on purpose: a silent "no suggestion" is indistinguishable from "never asked".
            VaultRepository.log(
                "autofill: request ignored — ${reading?.reason ?: "no structure"} " +
                    "(fields=${reading?.fields ?: 0}) ${reading?.described?.joinToString(" | ") ?: ""}"
            )
            callback.onSuccess(null)
            return
        }
        val target = reading.target
        val repository = VaultRepository.shared(this)
        val candidates = if (target.host.isEmpty()) {
            repository.recentCredentials(AUTOFILL_FALLBACK)
        } else {
            repository.autofillCandidates(target.host)
        }
        val pending = pickerIntent(target)
        val response = FillResponse.Builder()
        var offered = 0
        for (entry in candidates) {
            val dataset = AutofillDatasets.fill(
                context = this,
                usernameId = target.usernameId,
                passwordId = target.passwordId,
                username = entry.username,
                password = entry.password,
                text = AutofillDatasets.label(entry),
            ) ?: continue
            response.addDataset(dataset)
            offered++
        }
        // The picker is always there: with the vault locked it is the only way in, and with several
        // accounts it is how he chooses instead of guessing from a label.
        response.addDataset(picker(pending, target, repository.isUnlocked))
        callback.onSuccess(response.build())
        // The host and the count only: never a user name and never a value.
        VaultRepository.log(
            "autofill: host=${target.host.ifEmpty { "-" }} fields=${reading.fields} " +
                "unlocked=${repository.isUnlocked} → $offered suggestion(s)"
        )
    }

    /** Opens the app on this page's fields — the vault's answers are prepared there. */
    private fun pickerIntent(target: AutofillTarget): PendingIntent {
        // No FLAG_ACTIVITY_NEW_TASK: the client starts this PendingIntent *for result*, and a new
        // task swallows the result — the app came back with the chosen login and the page was never
        // filled. CLEAR_TOP + SINGLE_TOP keep one instance and deliver it through onNewIntent.
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(MainActivity.EXTRA_AUTOFILL_HOST, target.host)
            putExtra(MainActivity.EXTRA_AUTOFILL_USERNAME_ID, target.usernameId)
            putExtra(MainActivity.EXTRA_AUTOFILL_PASSWORD_ID, target.passwordId)
        }
        return PendingIntent.getActivity(
            this,
            PICKER_REQUEST,
            intent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
    }

    /**
     * The «choose it in the app» dataset: authentication means "let the activity answer".
     *
     * The fields are declared with a null value on purpose — the values are only known after the
     * unlock — and `Dataset.Builder.build()` refuses a dataset that names no field, which used to
     * crash the service on every fill request.
     */
    private fun picker(pending: PendingIntent, target: AutofillTarget, unlocked: Boolean): Dataset {
        val text = AutofillDatasets.pickerText(unlocked)
        val presentation = AutofillDatasets.presentation(this, text)
        val builder = Dataset.Builder(presentation).setAuthentication(pending.intentSender)
        target.usernameId?.let { builder.setValue(it, null, presentation) }
        target.passwordId?.let { builder.setValue(it, null, presentation) }
        return builder.build()
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        // Saving a typed login is a separate feature; until it exists, declining is the honest
        // answer — the framework then simply does not offer to save.
        callback.onSuccess()
    }

    private companion object {
        /** One picker PendingIntent is enough: it is rebuilt for every fill request. */
        const val PICKER_REQUEST = 41
        /** With no page host (a native app) the picker offers this many recent logins. */
        const val AUTOFILL_FALLBACK = 20
    }
}
