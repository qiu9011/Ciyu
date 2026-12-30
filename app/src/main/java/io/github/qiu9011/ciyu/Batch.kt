package io.github.qiu9011.ciyu

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.qiu9011.ciyu.search.bestMatch
import kotlinx.coroutines.*
import java.io.File
import java.util.Locale

private enum class Operation(val label: String) {
    FILL("补全缺失信息"), RENAME("按标签重命名"), ALBUM("专辑回放增益")
}

private enum class Phase { SETUP, PLANNING, REVIEW, WRITING, REPORT }

private data class PlanRow(
    val track: Track,
    val description: String,
    val rename: String? = null,
    val destination: RenameDestination? = null,
    val changes: Map<String, String> = emptyMap(),
    val artwork: File? = null,
    val digest: ByteArray? = null,
    val problem: String? = null,
    val result: String? = null,
) {
    val selectable get() = problem == null && (rename != null || changes.isNotEmpty() || artwork != null)
}

private val gainNames = mapOf(
    "REPLAYGAIN_TRACK_GAIN" to "单曲增益", "REPLAYGAIN_TRACK_PEAK" to "单曲峰值",
    "REPLAYGAIN_ALBUM_GAIN" to "专辑增益", "REPLAYGAIN_ALBUM_PEAK" to "专辑峰值",
)

private fun normalizedTag(value: String) =
    value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

private suspend fun Context.prepareRow(
    track: Track, mode: Operation, template: String, gain: Map<String, String>?,
    measuredDigest: ByteArray?, folder: File,
): PlanRow {
    val digest = fileHash(track.uri)
    if (mode == Operation.ALBUM) {
        check(digest.contentEquals(measuredDigest)) { "文件与响度扫描时的版本不一致，请重新扫描" }
    }
    val current = readTags(track.uri, pictures = mode == Operation.FILL)
    val old = current.text
    if (mode == Operation.RENAME) {
        val target = fileName(template, old, track.name)
        if (target == track.name) return PlanRow(track, "文件名不变")
        val destination = checkRenameDestination(track, target)
        return PlanRow(track, "→ $target", rename = target, destination = destination, digest = digest)
    }

    var image: ByteArray? = null
    val changes = if (mode == Operation.ALBUM) {
        require(!gain.isNullOrEmpty()) { "缺少本曲的增益测量结果" }
        gain.filter { (key, value) -> key in gainNames && value.isNotBlank() && value != old[key] }
    } else {
        val duration = current.duration.takeIf { it > 0 } ?: track.duration
        if (duration <= 0) return PlanRow(track, "无法核对歌曲时长")
        val artist = old["ARTIST"].orEmpty()
        val title = old["TITLE"].orEmpty()
        val query = if (title.isNotBlank() && artist.isNotBlank()) "$artist - $title" else track.base
        val match = bestMatch(this, query, duration) ?: return PlanRow(track, "未找到可靠的同版本匹配")
        currentCoroutineContext().ensureActive()
        for (key in listOf("TITLE", "ARTIST", "ALBUM")) {
            val known = old[key].orEmpty()
            val found = match.first[key].orEmpty()
            if (known.isNotBlank() && found.isNotBlank() && normalizedTag(known) != normalizedTag(found)) {
                return PlanRow(track, "", problem = "匹配结果与现有${fields[key]}不一致")
            }
        }
        if (current.raw.pictures.isEmpty()) image = match.second
        missingTags(old, match.first)
    }
    if (changes.isEmpty() && image == null) return PlanRow(track, "没有可更新的字段")
    val picture = image?.let {
        require(it.size <= 20 * 1024 * 1024) { "匹配封面过大" }
        require(imageType(it) in setOf("image/jpeg", "image/png")) { "不支持该封面格式" }
        check(folder.usableSpace > it.size + 16 * 1024 * 1024L) { "预览空间不足" }
        File.createTempFile("cover-", ".img", folder).apply { writeBytes(it) }
    }
    val description = buildList {
        changes.forEach { (key, value) ->
            val name = fields[key] ?: gainNames[key] ?: if (key == "LYRICS") "歌词" else key
            val before = old[key]?.takeIf(String::isNotBlank)?.let { it.take(60) + " → " }.orEmpty()
            val after = if (key == "LYRICS") value.lineSequence().take(2).joinToString(" / ").take(92) + "…" else value.take(140)
            add("$name　$before$after")
        }
        if (picture != null) add("新增内嵌封面")
    }.joinToString("\n")
    return PlanRow(track, description, changes = changes, artwork = picture, digest = digest)
}

private suspend fun Context.commitRow(row: PlanRow, mode: Operation): Track {
    val track = row.track
    val digest = checkNotNull(row.digest)
    row.rename?.let {
        check(fileHash(track.uri).contentEquals(digest)) { "文件已改变，已跳过" }
        return renameTrack(track, it)
    }
    val displayName = contentResolver.query(track.uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
    check(displayName == track.name) { "文件已移动或更名，请刷新曲库" }
    val current = readTags(track.uri)
    if (mode == Operation.FILL) {
        check(row.changes.keys.all { current.text[it].isNullOrBlank() }) { "已有新标签，已跳过" }
        check(row.artwork == null || current.raw.pictures.isEmpty()) { "已有新封面，已跳过" }
    }
    val saved = writeTags(track, current, row.changes, row.artwork?.readBytes(), expectedDigest = digest)
    return track.copy(
        title = saved.text["TITLE"] ?: track.title,
        artist = saved.text["ARTIST"] ?: track.artist,
        album = saved.text["ALBUM"] ?: track.album,
        duration = saved.duration.takeIf { it > 0 } ?: track.duration,
        modified = System.currentTimeMillis() / 1000,
        size = runCatching {
            contentResolver.openFileDescriptor(track.uri, "r")?.use { it.statSize.takeIf { n -> n > 0 } }
        }.getOrNull() ?: track.size,
    )
}

private fun clearPreviews(folder: File) {
    folder.listFiles()?.forEach { if (it.isFile) it.delete() }
    folder.delete()
}

@Composable
private fun BatchCoverPreview(file: File) {
    val bitmap by produceState<android.graphics.Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 256) sample *= 2
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
    bitmap?.let {
        Image(it.asImageBitmap(), "待写入封面", Modifier.size(52.dp), contentScale = ContentScale.Crop)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchSheet(
    tracks: List<Track>,
    albumTags: Map<Uri, Map<String, String>>?,
    onDismiss: () -> Unit,
    albumDigests: Map<Uri, ByteArray>? = null,
    onRenamed: (Uri, Track) -> Unit = { _, _ -> },
    onFinished: (List<Track>) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val input = remember { tracks.distinctBy { it.uri } }
    val album = remember { albumTags }
    val folder = remember { File(context.cacheDir, "batch-" + java.util.UUID.randomUUID()) }
    var mode by remember { mutableStateOf(if (album == null) Operation.FILL else Operation.ALBUM) }
    var phase by remember { mutableStateOf(Phase.SETUP) }
    var template by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("{ARTIST} - {TITLE}") }
    val rows = remember { mutableStateListOf<PlanRow>() }
    val selected = remember { mutableStateMapOf<Int, Boolean>() }
    val completed = remember { mutableListOf<Track>() }
    var job by remember { mutableStateOf<Job?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var stop by remember { mutableStateOf(false) }
    val locked = phase == Phase.PLANNING || phase == Phase.WRITING
    val sheet = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || (phase != Phase.PLANNING && phase != Phase.WRITING) }
    )

    DisposableEffect(folder) {
        onDispose {
            val running = job
            if (running == null) clearPreviews(folder)
            else running.invokeOnCompletion { clearPreviews(folder) }
        }
    }

    fun close() {
        if (phase == Phase.WRITING || phase == Phase.PLANNING) return
        if (phase == Phase.REPORT) onFinished(completed.toList())
        onDismiss()
    }
    fun prepare() {
        if (phase != Phase.SETUP) return
        phase = Phase.PLANNING
        stop = false
        status = "准备预览"
        rows.clear()
        selected.clear()
        job = scope.launch {
            try {
                withContext(Dispatchers.IO) { clearPreviews(folder); folder.mkdirs() }
                for ((index, track) in input.withIndex()) {
                    ensureActive()
                    status = "检查 ${index + 1} / ${input.size}　${track.name}"
                    val row = try {
                        withContext(Dispatchers.IO) {
                            context.prepareRow(
                                track, mode, template, album?.get(track.uri), albumDigests?.get(track.uri), folder,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Diagnostics.report("批量预览", e)
                        PlanRow(track, "", problem = e.notice())
                    }
                    rows.add(row)
                }
                val duplicates = rows.mapNotNull { it.destination }.groupingBy { it }.eachCount()
                rows.forEachIndexed { i, row ->
                    if (row.destination != null && duplicates.getValue(row.destination) > 1) {
                        rows[i] = row.copy(problem = "多个文件将使用同一名称")
                    }
                }
                status = ""
                phase = Phase.REVIEW
            } finally {
                if (phase == Phase.PLANNING) {
                    phase = Phase.SETUP
                    status = "已停止预览，未改动文件"
                    rows.clear()
                    withContext(NonCancellable + Dispatchers.IO) { clearPreviews(folder) }
                }
                job = null
            }
        }
    }
    fun commit() {
        if (phase != Phase.REVIEW || selected.isEmpty()) return
        confirm = false
        phase = Phase.WRITING
        val indices = selected.keys.sorted()
        job = scope.launch {
            for ((step, index) in indices.withIndex()) {
                if (stop) break
                ensureActive()
                val row = rows[index]
                status = "处理 ${step + 1} / ${indices.size}　${row.track.name}"
                try {
                    val latest = withContext(Dispatchers.IO + NonCancellable) { context.commitRow(row, mode) }
                    if (row.rename != null) onRenamed(row.track.uri, latest)
                    if (row.rename != null && latest.name != row.rename) {
                        rows[index] = row.copy(problem = "文件提供方将名称改成「${latest.name}」，与预览不符")
                    } else {
                        completed.add(latest)
                        rows[index] = row.copy(result = "已完成")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Diagnostics.report("批量提交", e)
                    rows[index] = row.copy(problem = e.notice())
                }
            }
            val failures = rows.count { it.problem != null }
            status = "成功 ${completed.size} 首 · 失败 $failures 首 · 跳过 ${rows.size - completed.size - failures} 首"
            phase = Phase.REPORT
            job = null
        }
    }

    val area = LocalModalArea.current
    fun backToSetup() {
        rows.clear()
        selected.clear()
        phase = Phase.SETUP
    }
    fun dismiss() {
        if (!locked) scope.launch {
            sheet.hide()
            if (!sheet.isVisible) close()
        }
    }
    ModalBottomSheet(onDismissRequest = { close() }, sheetState = sheet,
        sheetMaxWidth = minOf(680.dp, area?.width ?: 680.dp),
        modifier = Modifier.absoluteOffset(x=area?.dx ?: 0.dp).heightIn(max=area?.height ?: androidx.compose.ui.unit.Dp.Infinity)) {
        BackHandler(phase == Phase.REVIEW && !confirm, ::backToSetup)
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 18.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (phase == Phase.REPORT) "处理结果" else "批量工具 · ${input.size} 首",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                )
                if (!locked && phase != Phase.REPORT) TextButton(onClick = { dismiss() }) { Text("关闭") }
            }
            if (phase == Phase.SETUP) {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        if (album == null) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(Operation.FILL, Operation.RENAME).forEach { op ->
                                    FilterChip(
                                        selected = mode == op, onClick = { mode = op },
                                        label = { Text(op.label) }
                                    )
                                }
                            }
                        } else Text(mode.label, style = MaterialTheme.typography.titleMedium)
                    }
                    item {
                        when (mode) {
                            Operation.RENAME -> {
                                OutlinedTextField(
                                    value = template, onValueChange = { template = it },
                                    label = { Text("文件名模板") }, singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text("可用 {TITLE}、{ARTIST}、{ALBUM}、{TRACKNUMBER}、{DATE} 等。保留扩展名，只修改音频文件名，不移动外置歌词。", style = MaterialTheme.typography.bodySmall)
                            }
                            Operation.FILL -> Text("用歌曲标签或文件名搜索，核对歌手、歌名和时长。仅补全空缺的标签、歌词与封面。")
                            Operation.ALBUM -> Text("写入同一专辑的回放增益标签，保留歌曲间原有的音量差。实际播放效果取决于播放器。")
                        }
                    }
                    item { Text("先生成预览，勾选并确认后才会修改文件。", color = MaterialTheme.colorScheme.primary) }
                    itemsIndexed(input) { _, track ->
                        Text(track.name, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            } else {
                if (phase == Phase.REVIEW) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("已勾选 ${selected.size} 首", Modifier.weight(1f))
                        TextButton(onClick = {
                            rows.forEachIndexed { i, row -> if (row.selectable) selected[i] = true }
                        }) { Text("全选") }
                        TextButton(onClick = { selected.clear() }) { Text("全不选") }
                    }
                }
                if (locked) LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(rows, key = { _, row -> row.track.uri.toString() }) { index, row ->
                        val allow = phase == Phase.REVIEW && row.selectable
                        val checked = selected.containsKey(index)
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Row(
                                Modifier.fillMaxWidth().then(
                                    if (allow) Modifier.toggleable(checked, role = Role.Checkbox) {
                                        if (it) selected[index] = true else selected.remove(index)
                                    } else Modifier
                                ).padding(13.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (allow) Checkbox(checked = checked, onCheckedChange = null)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(row.track.name, fontWeight = FontWeight.Medium)
                                    if (row.track.folder.isNotBlank()) Text(
                                        row.track.folder, style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (row.description.isNotBlank()) Text(row.description, style = MaterialTheme.typography.bodySmall)
                                    if (row.problem != null) Text(
                                        row.problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall
                                    ) else if (phase == Phase.REPORT || row.result != null) {
                                        Text(row.result ?: "已跳过", color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                row.artwork?.let { BatchCoverPreview(it) }
                            }
                        }
                    }
                }
            }
            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (phase) {
                    Phase.SETUP -> FrostButton(
                        onClick = { prepare() }, modifier = Modifier.weight(1f),
                        enabled = input.isNotEmpty() && (mode != Operation.RENAME || template.isNotBlank())
                    ) { Text("生成预览") }
                    Phase.PLANNING -> OutlinedButton(
                        onClick = { job?.cancel() }, modifier = Modifier.weight(1f)
                    ) { Text("停止预览") }
                    Phase.REVIEW -> {
                        OutlinedButton(onClick = ::backToSetup) { Text("返回") }
                        FrostButton(
                            onClick = { confirm = true }, modifier = Modifier.weight(1f),
                            enabled = selected.isNotEmpty()
                        ) { Text("应用到 ${selected.size} 首") }
                    }
                    Phase.WRITING -> OutlinedButton(
                        onClick = { stop = true }, enabled = !stop, modifier = Modifier.weight(1f)
                    ) { Text(if (stop) "等待当前歌曲处理完毕" else "处理完当前歌曲后停止") }
                    Phase.REPORT -> FrostButton(onClick = { close() }, modifier = Modifier.weight(1f)) { Text("完成") }
                }
            }
        }
    }
    if (confirm) {
        CiyuDialog(
            onDismissRequest = { confirm = false },
            title = { Text("确认${mode.label}？") },
            text = { Text("将修改勾选的 ${selected.size} 首歌曲。已完成的操作不保留历史，失败项会跳过。") },
            confirmButton = { TextButton(onClick = { commit() }) { Text("确认修改") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
        )
    }
}
