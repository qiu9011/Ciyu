package io.github.qiu9011.ciyu.lyrics

import io.github.qiu9011.ciyu.CiyuDialog
import io.github.qiu9011.ciyu.frost
import io.github.qiu9011.ciyu.GlassStack
import androidx.compose.ui.platform.LocalDensity
import io.github.qiu9011.ciyu.LocalPageActive
import io.github.qiu9011.ciyu.liveGlass
import io.github.qiu9011.ciyu.keyboardVisible
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.qiu9011.ciyu.Diagnostics
import kotlinx.coroutines.*
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException



@Composable
private fun InlineTimestamp(initialMs: Long, onDone: (String) -> Unit, onCancel: () -> Unit) {
    val initial = initialMs.toBigDecimal().movePointLeft(3).toPlainString()
    val field = rememberTextFieldState(initial)
    val focus = remember { FocusRequester() }
    val scheme = MaterialTheme.colorScheme
    LaunchedEffect(Unit) {
        field.edit { selectAll() }
        focus.requestFocus()
    }
    Row(Modifier.padding(horizontal = 4.dp).background(scheme.surface, RoundedCornerShape(10.dp))
        .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            state = field,
            modifier = Modifier.width(86.dp).padding(vertical = 12.dp).focusRequester(focus)
                .semantics { contentDescription = "句首时间（秒）" },
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = scheme.primary, fontFamily = FontFamily.Monospace
            ),
            cursorBrush = SolidColor(scheme.primary),
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            onKeyboardAction = { onDone(field.text.toString()) }
        )
        Text("秒", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
    }
    IconButton(onClick = { onDone(field.text.toString()) }) {
        Icon(Icons.Rounded.Check, "确认时间", tint = scheme.primary)
    }
    IconButton(onClick = onCancel) {
        Icon(Icons.Rounded.Close, "取消修改时间", tint = scheme.onSurfaceVariant)
    }
}

@Composable
private fun ToolAction(label: String, enabled: Boolean = true, action: () -> Unit) {
    TextButton(onClick = action, enabled = enabled, contentPadding = PaddingValues(horizontal = 10.dp)) {
        Text(label, maxLines = 1)
    }
}

@Composable
fun LyricsEditor(uri: Uri, lyrics: String, onChange: (String) -> Unit) {
    LyricsEditor(uri, lyrics, onChange, remember(uri) { LyricSession() })
}

@Composable
internal fun LyricsEditor(
    uri: Uri, lyrics: String, onChange: (String) -> Unit, state: LyricSession
) {
    key(uri, state) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxHeight < 365.dp || LocalDensity.current.fontScale >= 1.45f
            Column(Modifier.fillMaxSize()) {
                Editor(uri, lyrics, onChange, state, compact)
            }
        }
    }
}

@Composable
private fun Editor(
    uri: Uri, lyrics: String, onChange: (String) -> Unit, state: LyricSession,
    compact: Boolean
) {
    val player = rememberLyricPlayer(uri, state)
    val activePage = LocalPageActive.current
    LaunchedEffect(activePage) { if (!activePage) player.pause() }
    val doc = remember(lyrics) { Lrc.parse(lyrics) }
    val index = state.selected.coerceIn(0, doc.rows.lastIndex.coerceAtLeast(0))
    val cue = doc.rows.getOrNull(index)
    val list = rememberLazyListState(index)
    val edit = state.edit
    LaunchedEffect(edit, index) {
        if (edit == null || edit is LyricEdit.Raw) return@LaunchedEffect
        // Keep the entire row above the keyboard as the IME and validation text resize the list.
        snapshotFlow { list.layoutInfo.viewportEndOffset - list.layoutInfo.afterContentPadding }.collect { bottom ->
            val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
            if (row == null) {
                list.scrollToItem(index)
            } else {
                val overflow = row.offset + row.size - bottom
                if (row.offset < 0 || row.size > bottom) list.scrollToItem(index)
                else if (overflow > 0) list.scrollBy(overflow.toFloat())
            }
        }
    }
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    var exportName by remember { mutableStateOf("歌词.lrc") }
    var wordsOpen by remember { mutableStateOf(false) }
    var message by remember(edit) { mutableStateOf("") }
    var resetOpen by remember { mutableStateOf(false) }
    var loop by remember { mutableStateOf(false) }
    var marking by remember { mutableStateOf(false) }

    LaunchedEffect(uri) {
        val fileName = withContext(Dispatchers.IO) {
            try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            } catch (e: Exception) { null }
        }
        val base = fileName?.substringBeforeLast('.') ?: uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')
        exportName = (base?.take(96)?.takeIf { it.isNotBlank() } ?: "歌词") + ".lrc"
    }
    LaunchedEffect(lyrics) {
        if (state.bind(uri.toString(), lyrics)) {
            // A search result or file reload superseded the open editor.
            wordsOpen = false
            marking = false
            loop = false
            message = ""
            player.pause()
            if (player.ready) player.seek(0)
            list.scrollToItem(0)
        }
    }
    LaunchedEffect(message) {
        if (message.isNotEmpty()) {
            delay(3600)
            message = ""
        }
    }
    fun applyText(text: String, rememberOld: Boolean = true) {
        if (text != lyrics) {
            if (rememberOld) state.push(lyrics)
            state.previous = text
            onChange(text)
        }
        message = ""
        wordsOpen = false
    }
    fun commit(block: () -> Lrc): Boolean {
        return try {
            applyText(block().encode(player.duration))
            true
        } catch (e: IllegalArgumentException) {
            message = e.message.orEmpty()
            false
        }
    }
    fun select(i: Int) {
        state.selected = i
        marking = false
        doc.rows[i].ms?.let { player.seek(it) }
    }
    fun startEditing(target: LyricEdit, row: Int = index) {
        player.pause()
        marking = false
        loop = false
        state.selected = row
        state.edit = target
    }

    fun applyRaw(raw: LyricEdit.Raw) {
        val text = raw.field.text.toString()
        try {
            require(text.length <= 1_048_576) { "歌词太长，最多可编辑 1,048,576 个字符" }
            Lrc.parse(text).encode(player.duration)
            applyText(text)
            state.edit = null
            if (text != lyrics) {
                state.selected = 0
                list.requestScrollToItem(0)
            }
        } catch (e: IllegalArgumentException) {
            message = e.message.orEmpty()
        }
    }

    fun finishLine(): Boolean {
        if (edit !is LyricEdit.Line || state.edit !== edit) return true
        val current = cue ?: return false
        val updated = edit.result(current)
        if (updated != current && !commit { doc.edit(index, updated) }) return false
        state.edit = null
        return true
    }

    fun editLine(row: Int, part: Int) {
        if (!finishLine()) return
        val target = doc.rows[row]
        if (part > 0 && target.ms == null) {
            message = "请先为本句打点，再添加译文或音译"
            return
        }
        startEditing(LyricEdit.Line(target, part), row)
    }

    if (edit is LyricEdit.Line) {
        val imeVisible = keyboardVisible()
        var keyboardOpened by remember(edit) { mutableStateOf(false) }
        LaunchedEffect(edit, imeVisible) {
            if (imeVisible) keyboardOpened = true
            else if (keyboardOpened) finishLine()
        }
    }

    val readFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null) scope.launch {
            try {
                val next = withContext(Dispatchers.IO) {
                    val bytes = requireNotNull(resolver.openInputStream(file)).use { stream ->
                        val buffer = ByteArray(1024 * 1024 + 1)
                        var size = 0
                        while (size < buffer.size) {
                            val count = stream.read(buffer, size, buffer.size - size)
                            if (count <= 0) break
                            size += count
                        }
                        require(size < buffer.size)
                        buffer.copyOf(size)
                    }
                    val utf16 = bytes.size > 1 && ((bytes[0] == (-1).toByte() && bytes[1] == (-2).toByte()) ||
                        (bytes[0] == (-2).toByte() && bytes[1] == (-1).toByte()))
                    val text = if (utf16) String(bytes, Charsets.UTF_16) else try {
                        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
                    } catch (_: CharacterCodingException) {
                        charset("GB18030").newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
                    }
                    require('\u0000' !in text && text.isNotBlank())
                    text.removePrefix("\uFEFF")
                }
                if (state.previous == lyrics) {
                    startEditing(LyricEdit.Raw(next))
                } else message = "歌词已更新，请重新导入"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                message = "读取失败，请选择 1 MB 以内的 LRC 或 TXT 文件"
                Diagnostics.report("导入歌词", e)
            }
        }
    }
    val writeFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { file ->
        if (file != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(resolver.openOutputStream(file, "wt")).bufferedWriter().use { it.write(lyrics) }
                }
                message = "已导出歌词"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                message = "导出失败，请重新选择目标"
                Diagnostics.report("导出歌词", e)
            }
        }
    }
    val timed = remember(doc) { doc.rows.withIndex().filter { it.value.ms != null }.sortedBy { it.value.ms } }
    val active by remember(timed, player) {
        derivedStateOf {
            val now = player.position
            val p = timed.binarySearchBy(now) { it.value.ms!! }
            timed.getOrNull(if (p >= 0) p else -p - 2)?.index ?: -1
        }
    }
    LaunchedEffect(active, player.playing, loop, marking, wordsOpen, edit) {
        if (player.playing && active >= 0 && !marking && !loop && !wordsOpen && edit == null) {
            state.selected = active
            list.animateScrollToItem((active - 1).coerceAtLeast(0))
        }
    }
    LaunchedEffect(loop, index, doc, player.playing) {
        val start = cue?.ms ?: return@LaunchedEffect
        if (loop && player.playing) {
            val end = doc.nextTime(index) ?: player.duration
            snapshotFlow { player.position }.collect { if (it >= end && end > start) player.seek(start) }
        }
    }
    LaunchedEffect(loop, player.playing, player.duration) {
        if (loop && !player.playing && player.duration > 0 && player.position >= player.duration && cue?.ms != null) {
            player.seek(cue.ms)
            player.toggle()
        }
    }
    val scheme = MaterialTheme.colorScheme
    if (edit is LyricEdit.Raw) {
        EditHeader("歌词原文", onCancel = { state.edit = null }, onApply = { applyRaw(edit) })
        RawLyricsInput(edit, message)
        return
    }
    GlassStack(Modifier.fillMaxSize(), content = { inset ->
        if (cue == null) {
            Column(Modifier.fillMaxSize().padding(bottom = inset), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Box(Modifier.size(72.dp).background(scheme.primaryContainer.copy(.8f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Lyrics, null, Modifier.size(34.dp), tint = scheme.primary)
                }
                Spacer(Modifier.height(14.dp))
                Text("还没有歌词", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { startEditing(LyricEdit.Raw(lyrics)) }) { Text("输入歌词，或导入 LRC / TXT") }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), state = list,
                userScrollEnabled = !state.editing, verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = inset + if (state.editing) 32.dp else 8.dp)) {
                itemsIndexed(doc.rows) { i, row ->
                    val selected = index == i
                    val colors = MaterialTheme.colorScheme
                    val fill by animateColorAsState(
                        if (selected) colors.primaryContainer else Color.Transparent,
                        tween(180), label = "lyric selection"
                    )
                    val timestamp = if (selected) colors.primary else colors.secondary
                    val line = if (selected) edit as? LyricEdit.Line else null
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(fill)
                        .clickable(enabled = edit != LyricEdit.Time) { if (finishLine()) select(i) }.heightIn(min = 54.dp).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (selected && edit == LyricEdit.Time) {
                            InlineTimestamp(
                                initialMs = row.ms ?: player.position,
                                onDone = { value ->
                                    if (commit { doc.edit(i, row.move(readTime(value))) }) state.edit = null
                                },
                                onCancel = { state.edit = null }
                            )
                        } else {
                            TextButton(onClick = { if (finishLine()) startEditing(LyricEdit.Time, i) },
                                enabled = edit != LyricEdit.Time, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text(row.ms?.let { displayTime(it) } ?: "设置时间", color = timestamp,
                                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        Column(Modifier.weight(1f).padding(vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            val lastPart = if (selected && edit == LyricEdit.Time) 0
                                else maxOf(row.lines.lastIndex, line?.part ?: 0)
                            for (part in 0..lastPart) {
                                val text = plain(row.lines.getOrNull(part).orEmpty())
                                if (part > 0 && text.isBlank() && line?.part != part) continue
                                LyricText(
                                    part, text, selected, edit == LyricEdit.Time, line,
                                    onEdit = { editLine(i, part) },
                                    onDone = { finishLine() }
                                )
                            }
                        }
                        if (selected && edit != LyricEdit.Time) {
                            IconButton(
                                onClick = { if (line == null) editLine(i, 0) else finishLine() },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(if (line == null) Icons.Rounded.Edit else Icons.Rounded.Check,
                                    if (line == null) "编辑" else "完成编辑", Modifier.size(19.dp), tint = colors.primary)
                            }
                        }
                    }
                }
            }
        }
    }) { page ->
        val status = message.ifBlank { player.failure.orEmpty() }
        if (status.isNotEmpty()) {
            Text(status, Modifier.fillMaxWidth().liveGlass(page, RoundedCornerShape(12.dp)).padding(8.dp),
                style = MaterialTheme.typography.labelMedium, color = scheme.secondary)
        }
        if (state.editing) return@GlassStack
        fun undoChange() {
            if (state.undo.isNotEmpty()) {
                applyText(state.undo.removeLast(), false)
                state.canUndo = state.undo.isNotEmpty()
                marking = false
            }
        }
        Row(Modifier.fillMaxWidth().liveGlass(page).horizontalScroll(rememberScrollState()).padding(4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            PlaybackControls(player, Modifier)
            ToolAction(if (marking) "下一句" else "打点", cue != null && player.ready) {
                if (cue != null && commit { doc.edit(index, cue.move(player.now())) }) {
                    val next = index + 1
                    marking = next < doc.rows.size
                    loop = false
                    if (marking) {
                        state.selected = next
                        scope.launch { list.scrollToItem((next - 1).coerceAtLeast(0)) }
                    } else message = "已标记末句"
                }
            }
            if (compact) {
                ToolAction(if (state.whole) "整首" else "本句") { state.whole = !state.whole }
                for (delta in listOf(-500L, 500L)) {
                    ToolAction(if (delta < 0) "提前 0.5 秒" else "延后 0.5 秒",
                        if (state.whole) timed.isNotEmpty() else cue?.ms != null) {
                        commit { doc.shift(index, delta, state.whole) }
                    }
                }
                ToolAction("撤销", state.canUndo, ::undoChange)
            }
            ToolAction(if (loop) "停循环" else "循环", cue?.ms != null && player.ready) {
                loop = !loop
                if (loop && cue?.ms != null) {
                    player.seek(cue.ms)
                    if (!player.playing) player.toggle()
                }
            }
            VerticalDivider(Modifier.height(18.dp).padding(horizontal = 4.dp))
            ToolAction("原文") { startEditing(LyricEdit.Raw(lyrics)) }
            ToolAction("导入") { readFile.launch(arrayOf("*/*")) }
            ToolAction("译文", cue != null) { editLine(index, 1) }
            ToolAction("音译", cue != null) { editLine(index, 2) }
            ToolAction("导出", lyrics.isNotBlank()) { writeFile.launch(exportName) }
            ToolAction("逐字", cue != null) {
                marking = false
                loop = false
                message = ""
                wordsOpen = true
            }
            ToolAction("重置", lyrics != state.baseline) { resetOpen = true }
        }
        if (compact) return@GlassStack
        Spacer(Modifier.height(6.dp))
        Surface(modifier = Modifier.liveGlass(page, RoundedCornerShape(26.dp)),
            shape = RoundedCornerShape(26.dp), color = Color.Transparent) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    for (whole in listOf(false, true)) {
                        val selected = state.whole == whole
                        Surface(selected = selected, onClick = { state.whole = whole },
                            color = if (selected) scheme.primary.copy(alpha = .82f) else Color.Transparent,
                            contentColor = if (selected) scheme.onPrimary else scheme.onSurface,
                            shape = CircleShape) {
                            Text(if (whole) "整首" else "本句", Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                    TextButton(enabled = state.canUndo, onClick = ::undoChange) {
                        Text("撤销")
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Rounded.Undo, null, Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (delta in listOf(-500L, 500L)) {
                        Button(onClick = { commit { doc.shift(index, delta, state.whole) } },
                            enabled = if (state.whole) timed.isNotEmpty() else cue?.ms != null,
                            colors = ButtonDefaults.buttonColors(containerColor = scheme.primaryContainer.copy(alpha = .68f),
                                contentColor = scheme.onPrimaryContainer),
                            modifier = Modifier.weight(1f).heightIn(min = 50.dp), contentPadding = PaddingValues(4.dp)) {
                            Text(if (delta < 0) "提前 0.5 秒" else "延后 0.5 秒", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
    if (resetOpen) {
        CiyuDialog(onDismissRequest = { resetOpen = false }, title = { Text("重置歌词？") },
            text = { Text("恢复到本次校时开始时的歌词和时间。") },
            confirmButton = {
                TextButton(onClick = {
                    resetOpen = false
                    player.pause()
                    player.seek(0)
                    loop = false
                    marking = false
                    state.selected = 0
                    applyText(state.baseline)
                    scope.launch { list.scrollToItem(0) }
                }) { Text("重置") }
            },
            dismissButton = { TextButton(onClick = { resetOpen = false }) { Text("取消") } })
    }
    if (wordsOpen && cue != null) {
        WordDialog(cue, doc.nextTime(index), player, message, { wordsOpen = false; message = "" }) {
            commit { doc.edit(index, it) }
        }
    }
}

@Composable
private fun PlaybackControls(player: LyricPlayer, modifier: Modifier) {
    IconButton(onClick = player::toggle, enabled = player.ready, modifier = Modifier.frost(accent = true)) {
        Icon(if (player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            if (player.playing) "暂停" else "播放")
    }
    val duration = player.duration.coerceAtLeast(1).toFloat()
    var drag by remember { mutableStateOf<Float?>(null) }
    val fraction = drag ?: player.position / duration
    val elapsed = displayTime(drag?.let { (it * duration).toLong() } ?: player.position).substringBefore('.')
    val total = displayTime(player.duration).substringBefore('.')
    val slider = remember { SliderState() }
    SideEffect { slider.value = fraction }
    Box(modifier.padding(horizontal = 6.dp).height(48.dp), contentAlignment = Alignment.Center) {
        Text("$elapsed / $total", style = MaterialTheme.typography.labelMedium, maxLines = 1)
        Slider(
            state = slider,
            onValueChange = { drag = it },
            enabled = player.ready && player.duration > 0,
            onValueChangeFinished = {
                drag?.let { player.seek((it * duration).toLong()) }
                drag = null
            },
            thumb = { Spacer(Modifier.size(1.dp)) },
            track = {
                Box(Modifier.fillMaxWidth().padding(top = 30.dp).height(2.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant, CircleShape)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(fraction)
                        .background(MaterialTheme.colorScheme.primary, CircleShape))
                }
            },
            modifier = Modifier.matchParentSize().semantics { contentDescription = "播放进度" }
        )
    }
    ToolAction(if (player.slow) "0.75×" else "1×", player.ready, player::speed)
}

@Composable
internal fun PlayLine(player: LyricPlayer) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PlaybackControls(player, Modifier.weight(1f))
    }
}
