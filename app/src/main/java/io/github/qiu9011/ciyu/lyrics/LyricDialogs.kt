package io.github.qiu9011.ciyu.lyrics

import io.github.qiu9011.ciyu.FrostButton
import io.github.qiu9011.ciyu.LocalModalArea
import io.github.qiu9011.ciyu.PositionDialog
import io.github.qiu9011.ciyu.keyboardVisible
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch

@Composable
private fun EditorDialog(
    title: String, error: String, dismiss: () -> Unit, submit: () -> Unit,
    block: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = dismiss) {
        PositionDialog()
        val area = LocalModalArea.current
        Surface(modifier = Modifier.sizeIn(maxWidth=area?.width ?: 560.dp, maxHeight=area?.height ?: 680.dp).imePadding().navigationBarsPadding().padding(12.dp)
            .widthIn(max = 520.dp).fillMaxWidth().heightIn(max = 640.dp), shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                block()
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = dismiss) { Text("取消") }
                    FrostButton(onClick = submit) { Text("应用") }
                }
            }
        }
    }
}

@Composable
internal fun WordDialog(
    cue: Cue, next: Long?, player: LyricPlayer, error: String, dismiss: () -> Unit, submit: (Cue) -> Unit
) {
    val start = remember { cue.ms ?: player.now() }
    val end = next ?: minOf(start + 4000L, player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
    val initial = remember { syllables(cue.body, start, end) }
    val times = remember { initial.map { displayTime(it.ms) }.toMutableStateList() }
    val texts = remember { initial.map { it.text }.toMutableStateList() }
    var cursor by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    EditorDialog("逐字时间", problem.ifBlank { error }, dismiss, {
        try {
            require(times.isNotEmpty()) { "请先输入歌词文字" }
            val stamps = times.map { readTime(it) }
            require(stamps.zipWithNext().all { it.first <= it.second }) { "逐字时间不能倒序" }
            val body = stamps.indices.joinToString("") { i -> "<" + displayTime(stamps[i]) + ">" + texts[i] }
            val aligned = cue.move(stamps.first())
            submit(aligned.copy(lines = listOf(body) + aligned.lines.drop(1)))
        } catch (e: IllegalArgumentException) { problem = e.message.orEmpty() }
    }) {
        if (!keyboardVisible()) Text("时间可直接输入秒数。没有字轴时先均分，首字决定整句起点。",
            style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(initial) { i, _ ->
                val selected = cursor == i
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    OutlinedTextField(value = times[i], onValueChange = { times[i] = it; problem = "" },
                        modifier = Modifier.weight(1.45f), singleLine = true, label = { Text("时间") },
                        textStyle = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = texts[i], onValueChange = { texts[i] = it.replace("\n", "") },
                        modifier = Modifier.weight(1f), singleLine = true, label = { Text("字词") })
                    FilterChip(selected = selected, onClick = { cursor = i }, label = { Text((i + 1).toString()) })
                }
            }
        }
        if (!keyboardVisible()) PlayLine(player)
        if (!keyboardVisible()) FilledTonalButton(modifier = Modifier.fillMaxWidth(), enabled = player.ready && initial.isNotEmpty(),
            onClick = {
                times[cursor] = displayTime(player.now())
                if (cursor < initial.lastIndex) {
                    cursor++
                    scope.launch { list.scrollToItem((cursor - 1).coerceAtLeast(0)) }
                }
                problem = ""
            }) { Text(if (initial.isEmpty()) "本句没有文字" else "打点 · 第 " + (cursor + 1) + " 字") }
    }
}
