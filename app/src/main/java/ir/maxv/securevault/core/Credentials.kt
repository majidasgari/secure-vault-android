package ir.maxv.securevault.core

import java.util.Locale

/** The fields of one credential entry — the same ones the desktop client and the add-on read. */
data class CredentialFields(
    val site: String = "",
    val category: String = "",
    val username: String = "",
    val password: String = "",
    val otp: String = "",
    val url: String = "",
    //: A Shetab card is the same body shape: a bank, a number, an expiry and the payment fields.
    val bank: String = "",
    val number: String = "",
    val expiry: String = "",
    val cvv2: String = "",
    val pin2: String = "",
    val account: String = "",
    val sheba: String = "",
    val holder: String = "",
    /** The free text below `##` (the note proper), away from the `label: value` lines. */
    val note: String = "",
) {
    val hasPassword: Boolean get() = password.isNotEmpty()
    val hasOtp: Boolean get() = otp.isNotEmpty()
    val hasUsername: Boolean get() = username.isNotEmpty()
    val hasCard: Boolean get() = number.isNotEmpty() || sheba.isNotEmpty() || cvv2.isNotEmpty()
    val hasAnyField: Boolean get() = hasPassword || hasOtp || hasUsername || hasCard
}

/**
 * The credential body parser, mirroring the desktop client's `core/credentials.py`.
 *
 * `/رمزها` entries are `secretfile`s whose body is a `label: value` block (the migration wrote
 * them), so finding the live fields — a user name to copy, a password, an `otpauth://` value — is a
 * line scan with the *same* labels the desktop uses. Getting this wrong would show a code for the
 * wrong entry, which is worse than showing nothing, so the label sets are kept verbatim:
 *
 * * one line may hold several fields separated by `|` (`سایت: x | دسته: y`);
 * * the first occurrence of a label wins;
 * * a line starting with `##` ends the field region (everything below is free-text notes);
 * * a label is matched exactly first, then by keyword — which is what catches the migration's
 *   `کد یکبارمصرف (otp): …` line (its key *contains* `otp`).
 */
object Credentials {

    val USERNAME_LABELS = listOf(
        "نام کاربری", "نامکاربری", "نام کاربری/ایمیل", "یوزرنیم", "username", "user name", "user", "login",
    )
    val PASSWORD_LABELS = listOf("گذرواژه", "گذر واژه", "رمز عبور", "پسورد", "password", "pass")
    val OTP_LABELS = listOf(
        "کد یکبارمصرف", "کد یک بار مصرف", "کد یکبار مصرف", "otp", "totp", "2fa", "2fa code",
    )
    val SITE_LABELS = listOf("سایت", "وبسایت", "site")
    val CATEGORY_LABELS = listOf("دسته", "دسته بندی", "category", "group")
    val URL_LABELS = listOf("آدرس", "نشانی", "آدرس سایت", "url", "website", "web site", "site url", "link")

    private val USERNAME_KEYWORDS = listOf("username", "user name", "نام کاربری", "email", "ایمیل")
    private val PASSWORD_KEYWORDS = listOf("password", "pass", "گذرواژه", "رمز عبور")
    private val OTP_KEYWORDS = listOf("otp", "totp", "2fa", "یکبارمصرف", "یک بار مصرف")
    private val URL_KEYWORDS = listOf("url", "آدرس", "نشانی", "website")

    //: Card labels, the same spellings the desktop writer uses (``core/credentials.py``).
    val BANK_LABELS = listOf("بانک", "نام بانک", "bank")
    val NUMBER_LABELS = listOf("شماره کارت", "شمارهٔ کارت", "کارت", "card number", "card")
    val EXPIRY_LABELS = listOf("تاریخ انقضا", "تاریخ انقضاء", "انقضا", "expiry", "expiry date", "exp")
    val CVV2_LABELS = listOf("cvv2", "cv2", "cvv", "cvv2 (سه رقم)")
    val PIN2_LABELS = listOf("رمز دوم", "رمز دوم پویا", "رمز دوم ثابت", "رمز اینترنتی", "pin2")
    val ACCOUNT_LABELS = listOf("شماره حساب", "حساب", "account", "account number")
    val SHEBA_LABELS = listOf("شبا", "شماره شبا", "sheba", "iban")
    val HOLDER_LABELS = listOf("صاحب حساب", "نام صاحب حساب", "card holder", "holder")

    /** Markers the migration writes when a field has no value. */
    private val EMPTY_MARKERS = setOf("", "—", "-")

    private const val SECTION_MARKER = "##"

    /** Parse one credential body into its fields. Never logs, never throws. */
    fun parse(body: String): CredentialFields {
        val fields = LinkedHashMap<String, String>()
        var inNotes = false
        var noteStart = -1
        val lines = body.split("\n")
        lines.forEachIndexed { index, raw ->
            val line = raw.trim()
            if (!inNotes && line.startsWith(SECTION_MARKER)) noteStart = index
        }
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith(SECTION_MARKER)) {
                inNotes = true
                continue
            }
            if (inNotes) continue
            if (line.startsWith("#")) continue
            for (segment in line.split("|")) {
                val split = segment.indexOf(':')
                if (split < 0) continue
                val key = clean(segment.substring(0, split)).lowercase(Locale.ROOT)
                val value = clean(segment.substring(split + 1))
                if (key.isNotEmpty() && !fields.containsKey(key)) fields[key] = value
            }
        }

        fun firstOf(labels: List<String>): String {
            for (label in labels) {
                val value = fields[label.lowercase(Locale.ROOT)]
                if (!value.isNullOrEmpty()) return value
            }
            return ""
        }

        fun byKeyword(keywords: List<String>): String {
            for ((key, value) in fields) {
                if (value.isNotEmpty() && keywords.any { key.contains(it) }) return value
            }
            return ""
        }

        return CredentialFields(
            site = firstOf(SITE_LABELS),
            category = firstOf(CATEGORY_LABELS),
            username = firstOf(USERNAME_LABELS).ifEmpty { byKeyword(USERNAME_KEYWORDS) },
            password = firstOf(PASSWORD_LABELS).ifEmpty { byKeyword(PASSWORD_KEYWORDS) },
            otp = firstOf(OTP_LABELS).ifEmpty { byKeyword(OTP_KEYWORDS) },
            url = firstOf(URL_LABELS).ifEmpty { byKeyword(URL_KEYWORDS) },
            bank = firstOf(BANK_LABELS),
            number = firstOf(NUMBER_LABELS),
            expiry = firstOf(EXPIRY_LABELS),
            cvv2 = firstOf(CVV2_LABELS),
            pin2 = firstOf(PIN2_LABELS),
            account = firstOf(ACCOUNT_LABELS),
            sheba = firstOf(SHEBA_LABELS),
            holder = firstOf(HOLDER_LABELS),
            //: The `##` line is a section marker, not prose: the note starts on the next one.
            note = if (noteStart >= 0) lines.drop(noteStart + 1).joinToString("\n").trim() else "",
        )
    }

    /**
     * Return ``body`` with its OTP field set to ``value`` (replacing an existing one, or inserted
     * before the ``##`` note section). ``null`` when the value is blank.
     */
    fun setOtp(body: String, value: String): String? {
        val text = value.trim()
        if (text.isEmpty()) return null
        val label = OTP_LABELS.first()
        val lines = body.split("\n").toMutableList()
        val wanted = OTP_LABELS.map { it.lowercase(Locale.ROOT) }.toSet()
        var replaced = false
        for (index in lines.indices) {
            val line = lines[index]
            val split = line.indexOf(':')
            if (split < 0) continue
            val key = clean(line.substring(0, split)).lowercase(Locale.ROOT)
            if (!replaced && key in wanted) {
                lines[index] = "$label: $text"
                replaced = true
            }
        }
        if (!replaced) {
            val cut = lines.indexOfFirst { it.trim().startsWith(SECTION_MARKER) }
            val at = if (cut >= 0) cut else lines.size
            lines.add(at, "$label: $text")
            if (cut >= 0) lines.add(at + 1, "")
        }
        return lines.joinToString("\n")
    }

    private fun clean(value: String): String {
        val text = value.trim()
        return if (EMPTY_MARKERS.contains(text.lowercase(Locale.ROOT))) "" else text
    }
}
