package ir.maxv.securevault.core

/** The app's two languages; [code] is what the settings file stores. */
enum class AppLang(val code: String) {
    FA("fa"),
    EN("en");

    val rtl: Boolean get() = this == FA

    companion object {
        fun of(code: String?): AppLang = entries.firstOrNull { it.code == code } ?: FA
    }
}

/** The one global every screen reads; set from the saved settings, never from a UI event. */
object Lang {
    @Volatile
    var current: AppLang = AppLang.FA
}

/**
 * Texts are written in Persian and passed through here.
 *
 * The Persian line is its own key, so a string without an English entry stays Persian instead of
 * breaking the screen. Lines with values inside arrive as `%s` templates and are finished with
 * `String.format`.
 */
fun tr(fa: String): String = if (Lang.current == AppLang.FA) fa else EN_TEXT[fa] ?: fa
