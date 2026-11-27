package ir.maxv.securevault.core

/**
 * Which fields of a credential a search is allowed to look at — and the rule that a password is
 * never one of them.
 *
 * Kept out of the Android layer so the rule is tested instead of trusted: the field list below is
 * the whole surface, so there is no code path where a password or a one-time secret could be
 * compared against a query string.
 */
object CredentialMatch {

    /** The fields a query is matched against, in the order a hit reports them. */
    val FIELDS = listOf("site", "category", "url", "username")

    /** Persian names for those fields, so a result can say *why* it matched. Translated on display. */
    val LABELS = mapOf(
        "site" to "سایت",
        "category" to "دسته",
        "url" to "آدرس",
        "username" to "نام کاربری",
    )

    /** The searchable values of an entry: everything the vault's importer writes except secrets. */
    fun searchable(fields: CredentialFields): Map<String, String> = mapOf(
        "site" to fields.site,
        "category" to fields.category,
        "url" to fields.url,
        "username" to fields.username,
    )

    /**
     * Field names whose value matches [query] — substring, or every whitespace-separated token.
     *
     * Takes the *searchable* map (see [searchable]), not the parsed entry, so a password cannot be
     * handed in by mistake. Matching uses the same Persian normalisation as the note search, so
     * `ی`/`ي`, ZWNJ and Persian digits behave exactly as they do for file names.
     */
    fun matchedFields(values: Map<String, String>, query: String): List<String> {
        val needle = PersianText.normalize(query)
        // A whitespace-only query normalises to itself here, and `tokens.all { }` on an empty list
        // is true — which would match every entry. Refuse it before that can happen.
        if (needle.isBlank()) return emptyList()
        val tokens = needle.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return FIELDS.filter { name ->
            val value = PersianText.normalize(values[name] ?: "")
            value.isNotEmpty() && (needle in value || tokens.all { it in value })
        }
    }
}
