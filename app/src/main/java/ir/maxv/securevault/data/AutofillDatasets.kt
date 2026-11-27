package ir.maxv.securevault.data

import android.content.Context
import android.service.autofill.Dataset
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import ir.maxv.securevault.R
import ir.maxv.securevault.core.tr

/**
 * Builds the one dataset the framework actually fills.
 *
 * Shared by the service (one-tap suggestions) and the picker activity (the one the user chose), so a
 * filled value is put together in a single place — and a password never leaves this function.
 */
object AutofillDatasets {

    /** How a suggestion reads in the framework's list: the site and the account it fills. */
    fun label(entry: VaultSession.AutofillEntry): String =
        if (entry.username.isBlank()) entry.label else "${entry.label} — ${entry.username}"

    fun presentation(context: Context, text: String): RemoteViews =
        RemoteViews(context.packageName, R.layout.autofill_dataset).apply {
            setTextViewText(R.id.autofill_label, text)
        }

    /**
     * The dataset for one entry, or `null` when it would fill nothing.
     *
     * Only the boxes the page actually has are set: a bank that asks for the user name first gets the
     * user name alone, and nothing is ever typed into a field the form did not ask for.
     */
    fun fill(
        context: Context,
        usernameId: AutofillId?,
        passwordId: AutofillId?,
        username: String,
        password: String,
        text: String,
    ): Dataset? {
        val builder = Dataset.Builder(presentation(context, text))
        var filled = false
        if (usernameId != null && username.isNotEmpty()) {
            builder.setValue(usernameId, AutofillValue.forText(username))
            filled = true
        }
        if (passwordId != null && password.isNotEmpty()) {
            builder.setValue(passwordId, AutofillValue.forText(password))
            filled = true
        }
        return if (filled) builder.build() else null
    }

    /**
     * The picker's label. While the vault is locked it says so, because tapping it is what opens the
     * app for the fingerprint — the key never leaves an unlocked session, so that has to come first.
     */
    fun pickerText(unlocked: Boolean): String =
        if (unlocked) tr("انتخاب از گنجینه…") else tr("گنجینه — باز کردن قفل با اثر انگشت")
}
