package ir.maxv.securevault.core

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * The editing operations behind the markdown toolbar, kept out of the UI so they can be tested.
 *
 * Everything works on the *selection*, and everything is reversible by pressing the same button again
 * (that is what makes a toolbar usable while typing rather than a set of one-way insertions).
 */
object MarkdownEdit {

    /** Wrap the selection in [marker] (`**`, `_`, `~~`); with no selection, insert the pair. */
    fun wrap(value: TextFieldValue, marker: String): TextFieldValue {
        val text = value.text
        val start = value.selection.min
        val end = value.selection.max
        val selected = text.substring(start, end)
        // Pressing the same button again removes the markers — including when the markers sit just
        // outside the selection, which is where the first press leaves them.
        val outer = text.substring((start - marker.length).coerceAtLeast(0), start) == marker &&
            text.substring(end, (end + marker.length).coerceAtMost(text.length)) == marker
        if (outer) {
            val from = start - marker.length
            val to = end + marker.length
            return value.copy(
                text = text.substring(0, from) + selected + text.substring(to),
                selection = TextRange(from, from + selected.length),
            )
        }
        if (selected.startsWith(marker) && selected.endsWith(marker) && selected.length > marker.length * 2) {
            val inner = selected.substring(marker.length, selected.length - marker.length)
            return value.copy(
                text = text.substring(0, start) + inner + text.substring(end),
                selection = TextRange(start, start + inner.length),
            )
        }
        val next = text.substring(0, start) + marker + selected + marker + text.substring(end)
        return value.copy(
            text = next,
            selection = if (start == end) {
                TextRange(start + marker.length)
            } else {
                TextRange(start + marker.length, start + marker.length + selected.length)
            },
        )
    }

    /**
     * Prefix every line the selection touches with [prefix]; [numbered] numbers the lines (`1.`, `2.`).
     * Pressing it again on an already prefixed block removes the prefixes.
     */
    fun prefix(value: TextFieldValue, prefix: String, numbered: Boolean = false): TextFieldValue {
        val text = value.text
        val blockStart = text.lastIndexOf('\n', (value.selection.min - 1).coerceAtLeast(0))
            .let { if (it < 0) 0 else it + 1 }
            .let { start -> if (value.selection.min == 0) 0 else start }
        val blockEnd = text.indexOf('\n', value.selection.max).let { if (it < 0) text.length else it }
        val block = text.substring(blockStart, blockEnd)
        val lines = block.split("\n")
        val pattern = if (numbered) Regex("^\\d+\\. ") else Regex("^" + Regex.escape(prefix))
        val already = lines.isNotEmpty() && lines.all { pattern.containsMatchIn(it) || it.isBlank() }
        val updated = lines.mapIndexed { index, line ->
            when {
                already -> line.replaceFirst(pattern, "")
                numbered -> "${index + 1}. $line"
                else -> prefix + line
            }
        }.joinToString("\n")
        val next = text.substring(0, blockStart) + updated + text.substring(blockEnd)
        return value.copy(text = next, selection = TextRange(blockStart, blockStart + updated.length))
    }

    /** Make the selection a heading line (`## `), replacing an existing heading marker. */
    fun heading(value: TextFieldValue, level: Int): TextFieldValue {
        val marker = "#".repeat(level.coerceIn(1, 6)) + " "
        val text = value.text
        val blockStart = text.lastIndexOf('\n', (value.selection.min - 1).coerceAtLeast(0))
            .let { if (it < 0) 0 else it + 1 }
        val existing = Regex("^#{1,6} ").find(text.substring(blockStart))?.value
        return when {
            existing == marker -> // same level again: back to a paragraph
                value.copy(
                    text = text.removeRange(blockStart, blockStart + marker.length),
                )
            existing != null ->
                value.copy(
                    text = text.replaceRange(blockStart, blockStart + existing.length, marker),
                )
            else ->
                value.copy(
                    text = text.substring(0, blockStart) + marker + text.substring(blockStart),
                    selection = TextRange(value.selection.min + marker.length, value.selection.max + marker.length),
                )
        }
    }

    /** Fence the selection as a code block; code is always rendered LTR. */
    fun codeBlock(value: TextFieldValue): TextFieldValue {
        val selected = value.text.substring(value.selection.min, value.selection.max)
        val fence = if (selected.contains("```")) "````" else "```"
        val body = selected.ifBlank { "" }
        val next = value.text.substring(0, value.selection.min) +
            "\n$fence\n$body\n$fence\n" +
            value.text.substring(value.selection.max)
        // The caret goes to the start of the body, which is where typing continues.
        val caret = value.selection.min + 1 + fence.length + 1
        return value.copy(text = next, selection = TextRange(caret))
    }

    /** Insert `[selected](url)` with the caret in the url slot. */
    fun link(value: TextFieldValue): TextFieldValue {
        val selected = value.text.substring(value.selection.min, value.selection.max)
        val next = value.text.substring(0, value.selection.min) + "[" + selected + "]()" +
            value.text.substring(value.selection.max)
        val caret = value.selection.min + selected.length + 3
        return value.copy(text = next, selection = TextRange(caret))
    }

    /** Insert a table skeleton sized to what a note usually needs. */
    fun table(value: TextFieldValue, rows: Int = 3, columns: Int = 3): TextFieldValue {
        val header = "| " + (1..columns).joinToString(" | ") { tr("ستون %s").format(it) } + " |"
        val divider = "| " + (1..columns).joinToString(" | ") { "---" } + " |"
        val body = (2..rows).joinToString("\n") { "| " + (1..columns).joinToString(" | ") { " " } + " |" }
        val block = "\n" + listOf(header, divider, body).joinToString("\n") + "\n"
        val next = value.text.substring(0, value.selection.min) + block + value.text.substring(value.selection.max)
        return value.copy(text = next, selection = TextRange(value.selection.min + block.length))
    }
}
