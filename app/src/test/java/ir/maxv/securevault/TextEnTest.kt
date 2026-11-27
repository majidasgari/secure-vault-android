package ir.maxv.securevault

import ir.maxv.securevault.core.AppLang
import ir.maxv.securevault.core.EN_TEXT
import ir.maxv.securevault.core.Lang
import ir.maxv.securevault.core.tr
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The English table: one line per Persian line, and no line silently left in Persian. */
class TextEnTest {

    @After
    fun restore() {
        Lang.current = AppLang.FA
    }

    @Test
    fun everyLineKeepsItsPlaceholders() {
        val broken = EN_TEXT.filter { (fa, en) ->
            fa.count { it == '%' } != en.count { it == '%' } || en.isBlank()
        }
        assertEquals(emptySet<String>(), broken.keys)
    }

    @Test
    fun theLanguageSwitchUsesTheTable() {
        Lang.current = AppLang.EN
        assertEquals("Close", tr("بستن"))
        // Not in the table: the Persian line comes back instead of an empty screen.
        assertEquals("یک متن تازه", tr("یک متن تازه"))
        Lang.current = AppLang.FA
        assertEquals("بستن", tr("بستن"))
    }

    /**
     * Every `tr("…")` in the app's own code must have a row above; otherwise an English user sees
     * that one line in Persian. Skipped when the sources are not beside the test's working directory.
     */
    @Test
    fun everyCallSiteHasATranslation() {
        val root = File("src/main/java/ir/maxv/securevault")
        if (!root.isDirectory) return
        val call = Regex("""tr\("((?:[^"\\]|\\.)*)"\)""")
        val missing = sortedSetOf<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            call.findAll(file.readText()).forEach { m ->
                val key = m.groupValues[1].unescape()
                if (key !in EN_TEXT) missing += "$file: $key"
            }
        }
        assertTrue("missing English lines:\n" + missing.joinToString("\n"), missing.isEmpty())
    }

    private fun String.unescape(): String = replace("\\n", "\n").replace("\\\"", "\"")
        .replace("\\\\", "\\")
}
