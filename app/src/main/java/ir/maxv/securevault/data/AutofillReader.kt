package ir.maxv.securevault.data

import android.app.assist.AssistStructure
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import ir.maxv.securevault.core.AutofillForm
import ir.maxv.securevault.core.FieldInfo

/** What a fill request turned out to be: the page's host and the two boxes to fill. */
data class AutofillTarget(
    val host: String,
    val usernameId: AutofillId?,
    val passwordId: AutofillId?,
) {
    val isEmpty: Boolean get() = usernameId == null && passwordId == null
}

/** Why a fill request produced what it did, so the log can say it instead of failing silently. */
data class AutofillReading(
    val target: AutofillTarget?,
    val reason: String,
    val fields: Int,
    /** One line per field the walk saw — static markup only, for the log. */
    val described: List<String> = emptyList(),
)

/**
 * Reads one `AssistStructure` into the little the vault needs: the page's host and the user-name and
 * password fields.
 *
 * The shape of the hierarchy is read — never a value the page already holds. A browser's fields have
 * to be recognised from what the web engine exposes: `autofillHints` when it gives them, and
 * otherwise the `htmlInfo` attributes (`type=password`, `name=username`, `autocomplete=…`). Without
 * that second source a bank login (no hints, no ids) looks like "nothing to fill" and no suggestion
 * ever appears.
 */
object AutofillReader {

    /** How many nodes the log keeps; a page can hold hundreds and logcat is not a dump target. */
    private const val MAX_DESCRIBED = 40

    fun read(structure: AssistStructure): AutofillReading {
        val fields = ArrayList<FieldInfo>()
        val ids = HashMap<String, AutofillId>()
        val described = ArrayList<String>()
        var host = ""
        for (window in 0 until structure.windowNodeCount) {
            val root = structure.getWindowNodeAt(window).rootViewNode ?: continue
            visit(root) { node ->
                if (host.isEmpty()) host = node.webDomain?.trim().orEmpty()
                val id = node.autofillId ?: return@visit
                // Everything with an id goes into the log: a field the walk misses is the one thing
                // that must never happen silently.
                if (described.size < MAX_DESCRIBED) described.add(describe(node))
                if (!isEditableText(node)) return@visit
                val key = id.toString()
                ids[key] = id
                fields.add(fieldInfo(node, key))
            }
        }
        if (fields.isEmpty()) return AutofillReading(null, "no editable text field", 0, described)
        val (usernameKey, passwordKey) = AutofillForm.choose(fields)
        if (usernameKey == null && passwordKey == null) {
            return AutofillReading(null, "no username/password field", fields.size, described)
        }
        val target = AutofillTarget(host, ids[usernameKey], ids[passwordKey])
        return AutofillReading(
            target,
            if (host.isEmpty()) "no web domain" else "ok",
            fields.size,
            described,
        )
    }

    /** Static facts about one field, for the log: markup only, never what the user typed. */
    fun describe(node: AssistStructure.ViewNode): String {
        val attributes = node.htmlInfo?.attributes
            ?.mapNotNull { pair -> pair.first?.toString()?.trim()?.lowercase() }
            ?.filter { it.isNotEmpty() }
            ?.joinToString(",")
            ?: ""
        val safe = listOf("type", "name", "id", "autocomplete", "placeholder")
            .mapNotNull { wanted ->
                node.htmlInfo?.attributes
                    ?.firstOrNull { it.first?.toString()?.trim()?.lowercase() == wanted }
                    ?.second?.toString()?.trim()
                    ?.let { "$wanted=$it" }
            }
            .joinToString(" ")
        return "class=${node.className?.toString()?.substringAfterLast('.') ?: "-"} " +
            "type=0x${node.inputType.toString(16)} enabled=${node.isEnabled} vis=${node.visibility} " +
            "af=${node.autofillType} hints=${node.autofillHints?.joinToString(",") ?: "-"} " +
            "idEntry=${node.idEntry ?: "-"} html=[$attributes] ($safe)"
    }

    /** Everything the classifier may use: hints, the html attributes a browser exposes, the name. */
    private fun fieldInfo(node: AssistStructure.ViewNode, key: String): FieldInfo {
        val hints = ArrayList<String>()
        node.autofillHints?.forEach { hints.add(it) }
        val attributes = HashMap<String, String>()
        node.htmlInfo?.attributes?.forEach { pair ->
            val name = pair.first?.toString()?.trim()?.lowercase().orEmpty()
            val value = pair.second?.toString()?.trim().orEmpty()
            if (name.isNotEmpty() && value.isNotEmpty()) attributes[name] = value
        }
        // `autocomplete="username"` / `"current-password"` is what a well-made form declares; `name`,
        // `id`, `placeholder` and `type` are the material left when it declares nothing.
        for (key2 in listOf("autocomplete", "placeholder", "hint", "name", "id", "type")) {
            attributes[key2]?.let { hints.add(it) }
        }
        val htmlType = attributes["type"].orEmpty()
        val name = node.idEntry?.takeIf { it.isNotBlank() }
            ?: attributes["name"]
            ?: attributes["id"]
            ?: ""
        return FieldInfo(
            id = key,
            hints = hints,
            password = looksSecret(node.inputType) || htmlType.equals("password", ignoreCase = true),
            name = name,
        )
    }

    /** The controls that never take free text, even when the page calls them `<input>`. */
    private val NON_TEXT_INPUTS = setOf(
        "hidden", "button", "submit", "reset", "image", "file", "checkbox", "radio", "color", "range",
    )

    private fun isEditableText(node: AssistStructure.ViewNode): Boolean {
        if (node.visibility != View.VISIBLE) return false
        val type = node.inputType
        if (type != 0) {
            val cls = type and InputType.TYPE_MASK_CLASS
            if (cls == InputType.TYPE_CLASS_TEXT || cls == InputType.TYPE_CLASS_NUMBER) return true
        }
        if (node.autofillType == View.AUTOFILL_TYPE_TEXT) return true
        // A browser's field, judged by its markup: `isEnabled` is unreliable for web nodes, so it is
        // not part of the test — the html tag and type are.
        val html = node.htmlInfo ?: return false
        val htmlType = html.attributes
            ?.firstOrNull { it.first?.toString()?.trim()?.equals("type", true) == true }
            ?.second?.toString()?.trim()?.lowercase()
            .orEmpty()
        return htmlType !in NON_TEXT_INPUTS
    }

    /** Password-ish boxes: the platform's own password variations (numeric PINs included). */
    private fun looksSecret(type: Int): Boolean {
        val cls = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        return when (cls) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun visit(node: AssistStructure.ViewNode, action: (AssistStructure.ViewNode) -> Unit) {
        action(node)
        for (child in 0 until node.childCount) {
            visit(node.getChildAt(child), action)
        }
    }
}
