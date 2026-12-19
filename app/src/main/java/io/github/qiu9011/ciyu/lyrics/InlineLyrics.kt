package io.github.qiu9011.ciyu.lyrics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

internal sealed interface LyricEdit {
    data object Time : LyricEdit

    class Raw(text: String) : LyricEdit {
        val field = TextFieldState(text)
    }

    class Line(cue: Cue, val part: Int) : LyricEdit {
        val field = TextFieldState(cue.lines.getOrNull(part).orEmpty())

        fun result(cue: Cue): Cue {
            val value = field.text.toString().replace("\r", "").replace("\n", "")
            if (value == cue.lines.getOrNull(part).orEmpty()) return cue
            val lines = cue.lines.toMutableList()
            // Keep the empty translation slot when adding just a romanization.
            while (lines.size <= part) lines.add("")
            lines[part] = value
            return cue.copy(lines = lines.dropLastWhile(String::isBlank).ifEmpty { listOf("") })
        }
    }
}

@Composable
internal fun EditHeader(title: String, onCancel: () -> Unit, onApply: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = onCancel) { Text("取消") }
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        TextButton(onClick = onApply) { Text("应用", fontWeight = FontWeight.Bold) }
    }
}

@Composable
internal fun RawLyricsInput(draft: LyricEdit.Raw, error: String) {
    val focus = remember { FocusRequester() }
    val scheme = MaterialTheme.colorScheme
    LaunchedEffect(draft) { focus.requestFocus() }
    Column(Modifier.fillMaxSize().padding(bottom = 12.dp)) {
        if (error.isNotBlank()) Text(error, Modifier.padding(vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall, color = scheme.error)
        BasicTextField(
            state = draft.field,
            modifier = Modifier.fillMaxWidth().weight(1f).focusRequester(focus)
                .semantics { contentDescription = "歌词 / LRC" },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
            cursorBrush = SolidColor(scheme.primary),
            decorator = { input ->
                Box(Modifier.fillMaxSize().background(scheme.surface.copy(.6f), RoundedCornerShape(18.dp))
                    .padding(14.dp)) {
                    if (draft.field.text.isEmpty()) Text("每句一行，或粘贴 LRC 歌词", color = scheme.onSurfaceVariant)
                    input()
                }
            }
        )
    }
}

private fun partLabel(part: Int) = when (part) {
    0 -> "原文"
    1 -> "译文"
    2 -> "音译"
    else -> "附加行 $part"
}

@Composable
internal fun LyricText(
    part: Int,
    text: String,
    selected: Boolean,
    editingTime: Boolean,
    draft: LyricEdit.Line?,
    onEdit: () -> Unit,
    onDone: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val label = partLabel(part)
    val ink = when {
        part == 0 && selected -> scheme.onSurface
        part == 1 -> scheme.secondary
        else -> scheme.onSurfaceVariant
    }
    val style = when (part) {
        0 -> if (selected) typography.titleMedium.copy(fontWeight = FontWeight.Bold) else typography.bodyLarge
        1 -> typography.bodyMedium
        else -> typography.bodySmall
    }
    val editing = draft?.part == part
    val target = if (!editing && !editingTime) {
        Modifier.clickable(onClickLabel = "编辑$label", onClick = onEdit)
    } else Modifier
    Row(Modifier.then(target).padding(vertical = if (part == 0) 0.dp else 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (part > 0) {
            val mark = when (part) { 1 -> "译"; 2 -> "音"; else -> "+" }
            Text(mark, Modifier.background(ink.copy(.10f), RoundedCornerShape(5.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp), color = ink, style = typography.labelSmall)
        }
        if (draft != null && editing) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(draft) { focus.requestFocus() }
            BasicTextField(
                state = draft.field,
                modifier = Modifier.weight(1f).focusRequester(focus)
                    .semantics { contentDescription = "编辑$label" },
                textStyle = style.copy(color = ink),
                cursorBrush = SolidColor(scheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
                onKeyboardAction = { onDone() },
                decorator = { input ->
                    Box {
                        if (draft.field.text.isEmpty()) Text("输入$label", color = ink.copy(.6f), style = style)
                        input()
                    }
                }
            )
        } else {
            Text(text.ifBlank { "♪" }, color = ink, style = style,
                maxLines = if (selected && editingTime) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        }
    }
}
