package ir.maxv.securevault

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import ir.maxv.securevault.core.MarkdownEdit
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The toolbar's operations: they must act on the selection and be undoable by pressing again.
 *
 * These are pure text transforms, so they are tested here rather than by clicking buttons.
 */
class MarkdownEditTest {

    private fun value(text: String, start: Int = text.length, end: Int = start) =
        TextFieldValue(text = text, selection = TextRange(start, end))

    @Test
    fun `bold wraps a selection and keeps it selected`() {
        val result = MarkdownEdit.wrap(value("سلام دنیا", 0, 4), "**")
        assertEquals("**سلام** دنیا", result.text)
        assertEquals(TextRange(2, 6), result.selection)
    }

    @Test
    fun `bold with no selection inserts the pair and puts the caret between`() {
        val result = MarkdownEdit.wrap(value("ab"), "**")
        assertEquals("ab****", result.text)
        assertEquals(TextRange(4), result.selection)
    }

    @Test
    fun `pressing bold again removes it`() {
        val once = MarkdownEdit.wrap(value("اینجا", 0, 5), "_")
        val twice = MarkdownEdit.wrap(once, "_")
        assertEquals("اینجا", twice.text)
    }

    @Test
    fun `a list prefixes every touched line and toggles off`() {
        val bulleted = MarkdownEdit.prefix(value("یک\nدو\nسه", 0, 8), "- ")
        assertEquals("- یک\n- دو\n- سه", bulleted.text)
        val plain = MarkdownEdit.prefix(bulleted.copy(selection = TextRange(0, bulleted.text.length)), "- ")
        assertEquals("یک\nدو\nسه", plain.text)
    }

    @Test
    fun `a numbered list counts the lines`() {
        val numbered = MarkdownEdit.prefix(value("a\nb", 0, 3), "1. ", numbered = true)
        assertEquals("1. a\n2. b", numbered.text)
    }

    @Test
    fun `heading replaces an existing marker and toggles off`() {
        val heading = MarkdownEdit.heading(value("عنوان", 0), 2)
        assertEquals("## عنوان", heading.text)
        val again = MarkdownEdit.heading(heading.copy(selection = TextRange(heading.text.length)), 2)
        assertEquals("عنوان", again.text)
        val deeper = MarkdownEdit.heading(heading.copy(selection = TextRange(heading.text.length)), 1)
        assertEquals("# عنوان", deeper.text)
    }

    @Test
    fun `a code block is fenced and the caret lands inside`() {
        val result = MarkdownEdit.codeBlock(value("x = 1", 0, 5))
        assertEquals("\n```\nx = 1\n```\n", result.text)
        // caret after the opening fence, i.e. the body starts there
        assertEquals("x", result.text.substring(result.selection.start, result.selection.start + 1))
    }

    @Test
    fun `a link wraps the selection and puts the caret in the url slot`() {
        val result = MarkdownEdit.link(value("متن", 0, 3))
        assertEquals("[متن]()", result.text)
        assertEquals(TextRange(6), result.selection)
    }

    @Test
    fun `a table inserts a skeleton`() {
        val result = MarkdownEdit.table(value("", 0), rows = 2, columns = 2)
        assertEquals("\n| ستون 1 | ستون 2 |\n| --- | --- |\n|   |   |\n", result.text)
    }
}
