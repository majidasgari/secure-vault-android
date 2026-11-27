package ir.maxv.securevault.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.maxv.securevault.core.MarkdownEdit
import ir.maxv.securevault.core.tr

/**
 * The markdown editor.
 *
 * Multilingual by behaviour, not by buttons: direction follows each paragraph's first strong letter
 * (` TextDirection.Content`), so a Persian paragraph reads right-to-left and an English one echoes
 * LTR inside the same note — and code fences are rendered LTR in the preview, always. The toolbar's
 * manual switch exists only for the awkward case of typing Persian on a Latin keyboard.
 */
@Composable
fun NoteEditor(
    title: String,
    path: String,
    initial: String,
    saving: Boolean,
    onSave: (String, String) -> Unit,
    onClose: () -> Unit,
) {
    var value by remember(initial) { mutableStateOf(TextFieldValue(initial)) }
    // The file name is the title: renaming here renames the note (its path), not just a heading.
    var titleText by remember(initial) { mutableStateOf(title) }
    val renamed = titleText.trim().isNotEmpty() && titleText.trim() != title
    var preview by remember { mutableStateOf(false) }
    var direction by remember { mutableStateOf(Direction.Auto) }
    val undo = remember { ArrayDeque<TextFieldValue>() }
    val redo = remember { ArrayDeque<TextFieldValue>() }

    fun apply(next: TextFieldValue) {
        if (next.text == value.text && next.selection == value.selection) return
        undo.addLast(value)
        if (undo.size > 80) undo.removeFirst()
        redo.clear()
        value = next
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = tr("بازگشت"))
                }
                Column(Modifier.weight(1f)) {
                    BasicTextField(
                        value = titleText,
                        onValueChange = { titleText = it.replace("/", "") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                            textDirection = TextDirection.Content,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        if (renamed) tr("عنوان تازه — با ذخیره، فایل تغییر نام می‌دهد") else path,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                IconButton(onClick = { preview = !preview }) {
                    Icon(Icons.Filled.Visibility, contentDescription = tr("پیش‌نمایش"))
                }
                Button(
                    onClick = { onSave(value.text, titleText.trim()) },
                    enabled = !saving && (value.text != initial || renamed),
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null)
                    Spacer(Modifier.padding(2.dp))
                    Text(if (saving) "…" else tr("ذخیره"))
                }
            }

            if (preview) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                ) {
                    MarkdownView(
                        text = value.text,
                        imageLoader = { null },
                        onNeedImage = {},
                    )
                }
            } else {
                Toolbar(
                    onCommand = { command -> apply(command(value)) },
                    canUndo = undo.isNotEmpty(),
                    canRedo = redo.isNotEmpty(),
                    onUndo = {
                        if (undo.isNotEmpty()) {
                            redo.addLast(value)
                            value = undo.removeLast()
                        }
                    },
                    onRedo = {
                        if (redo.isNotEmpty()) {
                            undo.addLast(value)
                            value = redo.removeLast()
                        }
                    },
                    direction = direction,
                    onDirection = { direction = it },
                )
                BasicTextField(
                    value = value,
                    onValueChange = { next -> apply(next) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 15.sp,
                        lineHeight = 24.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        textDirection = direction.compose,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val words = value.text.split(Regex("\\s+")).count { it.isNotBlank() }
                    Text(
                        tr("%s نویسه · %s واژه · %s خط").format(value.text.length, words, value.text.count { it == '\n' } + 1),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** What a toolbar button does to the text. */
private typealias Command = (TextFieldValue) -> TextFieldValue

@Composable
private fun Toolbar(
    onCommand: (Command) -> Unit,
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    direction: Direction,
    onDirection: (Direction) -> Unit,
) {
    val items = listOf<Pair<String, Command>>(
        "H1" to { value -> MarkdownEdit.heading(value, 1) },
        "H2" to { value -> MarkdownEdit.heading(value, 2) },
        "B" to { value -> MarkdownEdit.wrap(value, "**") },
        "I" to { value -> MarkdownEdit.wrap(value, "_") },
        "S" to { value -> MarkdownEdit.wrap(value, "~~") },
        "•" to { value -> MarkdownEdit.prefix(value, "- ") },
        "1." to { value -> MarkdownEdit.prefix(value, "1. ", numbered = true) },
        "☑" to { value -> MarkdownEdit.prefix(value, "- [ ] ") },
        "❝" to { value -> MarkdownEdit.prefix(value, "> ") },
        "</>" to { value -> MarkdownEdit.codeBlock(value) },
        "🔗" to { value -> MarkdownEdit.link(value) },
        "▦" to { value -> MarkdownEdit.table(value) },
        "—" to { value: TextFieldValue ->
            val insert = "\n---\n"
            value.copy(
                text = value.text.substring(0, value.selection.min) + insert +
                    value.text.substring(value.selection.max),
                selection = androidx.compose.ui.text.TextRange(value.selection.min + insert.length),
            )
        },
    )
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onUndo, enabled = canUndo) { Text("↶") }
        TextButton(onClick = onRedo, enabled = canRedo) { Text("↷") }
        items.forEach { (label, command) ->
            TextButton(onClick = { onCommand(command) }) {
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
        }
        TextButton(onClick = { onDirection(direction.next()) }) {
            Text(direction.label, style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Typing direction: automatic per paragraph, or forced one way. */
private enum class Direction(val label: String) {
    Auto(tr("جهت: خودکار")),
    Rtl(tr("جهت: راست")),
    Ltr(tr("جهت: چپ"));

    val compose: TextDirection
        get() = when (this) {
            Auto -> TextDirection.Content
            Rtl -> TextDirection.Rtl
            Ltr -> TextDirection.Ltr
        }

    fun next(): Direction = entries[(ordinal + 1) % entries.size]
}
