package ir.maxv.securevault.core

/** What one field of a login form is asking for. */
enum class AutofillKind { USERNAME, PASSWORD, NONE }

/** One text field of the page, as far as the autofill framework tells us about it. */
data class FieldInfo(
    val id: String,
    val hints: List<String> = emptyList(),
    val password: Boolean = false,
    val name: String = "",
)

/**
 * Which field of a login form gets the user name and which gets the password.
 *
 * Deliberately conservative: a wrong guess puts a password into a visible box, so anything unclear
 * is left alone (filling one field is normal — a bank's first step asks only for the user name).
 * Pure functions, so the rules are unit-tested without Android.
 */
object AutofillForm {

    private val USERNAME_HINTS = setOf(
        "username", "user", "login", "email", "emailaddress", "phone", "phonenumber",
        "account", "userid", "identifier",
    )

    private val PASSWORD_HINTS = setOf("password", "currentpassword", "pass")

    /** Hints that mark a *new* password (sign-up / change), which autofill must not fill. */
    private val NEW_PASSWORD_HINTS = setOf("newpassword")

    /** `new-password`, `new_password` and `newPassword` are the same hint to Android's own docs. */
    private fun normalize(value: String): String =
        value.trim().lowercase().replace("_", "").replace("-", "")

    private fun hintsOf(field: FieldInfo): Set<String> =
        field.hints.map(::normalize).filter { it.isNotEmpty() }.toSet()

    /** Classify one field: by its hints first, then by the input type, then by its view name. */
    fun kindOf(field: FieldInfo): AutofillKind {
        val hints = hintsOf(field)
        if (hints.any { it in NEW_PASSWORD_HINTS }) return AutofillKind.NONE
        if (hints.any { it in PASSWORD_HINTS }) return AutofillKind.PASSWORD
        if (field.password) return AutofillKind.PASSWORD
        if (hints.any { it in USERNAME_HINTS }) return AutofillKind.USERNAME
        val name = normalize(field.name)
        if (listOf("user", "email", "login", "phone").any { name.contains(it) }) {
            return AutofillKind.USERNAME
        }
        return AutofillKind.NONE
    }

    /**
     * The ids to fill: `username` → user name box, `password` → password box (either may be absent).
     *
     * The first password field wins (a form rarely has two, and the current one comes first), and the
     * user name is the first USERNAME field that is not that same field.
     */
    fun choose(fields: List<FieldInfo>): Pair<String?, String?> {
        val kinds = fields.map { it to kindOf(it) }
        val password = kinds.firstOrNull { it.second == AutofillKind.PASSWORD }?.first?.id
        val username = kinds.firstOrNull {
            it.second == AutofillKind.USERNAME && it.first.id != password
        }?.first?.id
        return username to password
    }
}
