package ir.maxv.securevault.core

/**
 * The standard credential entry: the body the desktop writes, and the add-on reads.
 *
 * `/رمزها` entries are `secretfile`s in a `label: value` block, one row per field, `## یادداشت`
 * marking the end of the fields (everything below is prose). Building the body here — and having
 * `Credentials.parse` read it back in the test — is what keeps a phone-created entry indistinguishable
 * from a migrated one.
 */
object CredentialTemplate {

    /** Folder every credential lives under; the credential index only looks inside it. */
    const val ROOT = "/رمزها"

    /** Extra fields are only written when they have a value: an empty label would read as "no value". */
    fun body(
        site: String,
        category: String = "",
        username: String = "",
        password: String = "",
        url: String = "",
        otp: String = "",
        notes: String = "",
    ): String {
        val title = site.trim().ifBlank { "ورودی رمز" }
        val lines = StringBuilder()
        lines.append("# ").append(title).append('\n')
        val head = listOfNotNull(
            "سایت: $title",
            category.trim().takeIf { it.isNotEmpty() }?.let { "دسته: $it" },
        ).joinToString(" | ")
        lines.append(head).append('\n')
        if (username.isNotBlank()) lines.append("نام کاربری: ").append(username.trim()).append('\n')
        if (password.isNotEmpty()) lines.append("گذرواژه: ").append(password).append('\n')
        if (url.isNotBlank()) lines.append("آدرس: ").append(url.trim()).append('\n')
        if (otp.isNotBlank()) lines.append("کد یکبارمصرف: ").append(otp.trim()).append('\n')
        lines.append('\n').append("## یادداشت").append('\n')
        if (notes.isNotBlank()) lines.append(notes.trim()).append('\n')
        return lines.toString()
    }

    /** Where a new entry goes: its category folder, or a plain «عمومی» one. */
    fun path(site: String, category: String = ""): String {
        val folder = category.trim().ifBlank { "عمومی" }.replace("/", "-")
        val name = site.trim().ifBlank { "ورودی رمز" }.replace("/", "-")
        return "$ROOT/$folder/$name.md"
    }
}
