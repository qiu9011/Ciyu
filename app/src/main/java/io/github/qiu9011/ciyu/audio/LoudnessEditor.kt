package io.github.qiu9011.ciyu.audio

import io.github.qiu9011.ciyu.CiyuDialog
import io.github.qiu9011.ciyu.FrostButton
import io.github.qiu9011.ciyu.frost
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import io.github.qiu9011.ciyu.Diagnostics
import io.github.qiu9011.ciyu.fileHash
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

private fun Double.label() = String.format(Locale.US, "%.2f", this)
private fun Double.asGain() = String.format(Locale.US, "%+.2f dB", this)

@Composable
private fun Reading(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.76f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), content = content)
    }
}

@Composable
fun LoudnessEditor(
    uri: Uri,
    album: List<Uri>,
    onGainTags: (Map<String, String>) -> Unit,
    onAlbumTags: ((Map<Uri, Map<String, String>>, Map<Uri, ByteArray>) -> Unit)? = null,
    bottomInset: Dp = 0.dp,
) {
    key(uri) {
        LoudnessContent(uri, album, onGainTags, onAlbumTags, bottomInset)
    }
}

@Composable
private fun LoudnessContent(
    uri: Uri,
    album: List<Uri>,
    onGainTags: (Map<String, String>) -> Unit,
    onAlbumTags: ((Map<Uri, Map<String, String>>, Map<Uri, ByteArray>) -> Unit)?,
    bottomInset: Dp,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val tracks = remember(uri, album) { (listOf(uri) + album).distinct() }
    val preferences = remember { context.getSharedPreferences("loudness", 0) }
    var target by remember { mutableDoubleStateOf(preferences.getFloat("target", -14f).toDouble()) }
    var useTruePeak by remember { mutableStateOf(preferences.getBoolean("truePeak", false)) }
    var results by remember(tracks) { mutableStateOf<Map<Uri, Scan>>(emptyMap()) }
    var fingerprints by remember(tracks) { mutableStateOf(emptyMap<Uri,ByteArray>()) }
    var albumMode by remember(tracks) { mutableStateOf(false) }
    var manual by remember { mutableStateOf<Double?>(null) }
    var task by remember { mutableStateOf<Job?>(null) }
    var stage by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var bypass by remember { mutableStateOf(false) }
    var previewing by remember { mutableStateOf(false) }
    var showTarget by remember { mutableStateOf(false) }
    var includeTags by remember { mutableStateOf(true) }
    var showExport by remember { mutableStateOf(false) }
    val track = results[uri]
    val levels = remember(albumMode, results) {
        if (albumMode && results.size == tracks.size && results.isNotEmpty()) {
            Levels.album(results.values.map { it.levels })
        } else track?.levels
    }
    val loudness = levels?.integrated
    val requested = manual ?: loudness?.let { target - it } ?: 0.0
    val applied = if (levels != null && loudness != null) levels.protectedGain(requested, useTruePeak) else 0.0
    val exportGain = if (levels != null && loudness != null) levels.protectedGain(requested, true) else 0.0
    val auditionGain = rememberUpdatedState(if (bypass) 0.0 else exportGain)
    val busy = task != null
    val unit = if (useTruePeak) "dBTP" else "dBFS"
    val peak = levels?.peak(useTruePeak)?.takeIf { it > 0 }?.let { db(it) }

    fun start(label: String, isPreview: Boolean = false, action: suspend () -> Unit) {
        if (task != null) return
        stage = label
        message = ""
        note = ""
        previewing = isPreview
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Diagnostics.report(label, e)
                message = if (e is IllegalStateException || e is IllegalArgumentException) {
                    e.message?.takeIf { !it.contains("/") && it.length <= 70 } ?: "操作失败，请检查音频格式"
                } else "操作失败，请检查文件读取权限与剩余空间"
            } finally {
                task = null
                bypass = false
                previewing = false
                stage = ""
            }
        }
        task = job
        job.start()
    }

    fun measure(all: Boolean) {
        val list = if (all) tracks else listOf(uri)
        start(if (all) "专辑响度分析" else "单曲响度分析") {
            val digests = linkedMapOf<Uri,ByteArray>()
            val measured = linkedMapOf<Uri, Scan>()
            for ((index, item) in list.withIndex()) {
                stage = if (all) "正在计算专辑  ${index + 1} / ${list.size}" else "正在分析整首歌曲"
                val before=withContext(Dispatchers.IO){context.fileHash(item)}
                measured[item] = withContext(Dispatchers.Default) { scanAudio(context, item) }
                check(withContext(Dispatchers.IO){context.fileHash(item)}.contentEquals(before)){"文件已变化，请重新测量"}
                digests[item]=before
            }
            fingerprints = digests
            results = measured
            albumMode = all
            manual = null
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (previewing) task?.cancel()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp).padding(bottom = bottomInset),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(if (albumMode) "专辑统一增益" else "整首歌曲增益", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            if (loudness != null || manual != null) requested.asGain() else "— dB",
            fontSize = 36.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary
        )
        Column {
            Slider(
                value = requested.toFloat().coerceIn(-12f, 12f),
                onValueChange = { manual = round(it * 2.0) / 2; note = "" },
                valueRange = -12f..12f,
                enabled = !busy || previewing,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("−12", "0", "+12").forEach { Text(it, style = MaterialTheme.typography.labelMedium) }
            }
        }
        Panel {
            Reading(if (albumMode) "专辑综合响度" else "综合响度", when {
                loudness != null -> loudness.label() + " LUFS"
                levels != null -> "静音或太短"
                else -> "尚未计算"
            })
            Reading(if (useTruePeak) "真峰值 · 4× 估测" else "采样峰值", peak?.let { it.label() + " " + unit } ?: "—")
            if (loudness != null && peak != null) {
                Reading("回放增益", applied.asGain())
                Reading("预计回放峰值", (peak + applied).label() + " " + unit)
                if (applied + 0.01 < requested) Text("已按 −1 $unit 限制增益，实际响度会低于设定值。")
            }
        }
        if (busy) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stage, Modifier.weight(1f).padding(start = 10.dp))
                TextButton(onClick = { task?.cancel() }) { Text(if (previewing) "停止" else "取消") }
            }
            if (previewing) {
                OutlinedButton(onClick = { bypass = !bypass }) {
                    Text(if (bypass) "正在听原声 · 切到调响" else "正在听调响 · 切到原声")
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FrostButton(onClick = { measure(false) }, modifier = Modifier.weight(1f)) { Text("计算响度") }
                if (tracks.size > 1) {
                    OutlinedButton(onClick = { measure(true) }, modifier = Modifier.weight(1f)) {
                        Text("专辑 · ${tracks.size} 首")
                    }
                }
            }
        }
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
        if (note.isNotBlank()) Text(note, color = MaterialTheme.colorScheme.primary)
        Panel {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("目标响度", Modifier.weight(1f))
                TextButton(onClick = { showTarget = true }, enabled = !busy) {
                    Text("${target.label()} LUFS  ›")
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("回放增益峰值类型", Modifier.weight(1f))
                TextButton(onClick = {
                    useTruePeak = !useTruePeak
                    preferences.edit().putBoolean("truePeak", useTruePeak).apply()
                    note = ""
                }, enabled = !busy) { Text(if (useTruePeak) "真峰值 ⇅" else "采样峰值 ⇅") }
            }
            if (manual != null) {
                TextButton(enabled = !busy, onClick = { manual = null; note = "" }) { Text("恢复按目标自动计算") }
            }
        }
        if (levels != null && loudness == null) Text("有效片段需至少 400 毫秒。为避免意外放大，已停用导出。")
        if (levels != null && loudness != null && track != null) {
            if (albumMode) {
                Text("整张专辑共用同一增益，保留曲目之间原有的音量差。", style = MaterialTheme.typography.bodySmall)
            }
            FrostButton(
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val shared = levels.tags(applied, useTruePeak, album = albumMode)
                    if (albumMode && onAlbumTags != null) {
                        onAlbumTags(results.mapValues { (_, item) ->
                            val m = item.levels
                            val individual = m.integrated?.let { m.tags(m.protectedGain(target-it, useTruePeak), useTruePeak) }
                            shared + individual.orEmpty()
                        }, fingerprints)
                    } else {
                        onGainTags(shared)
                        note = "回放增益已加入当前编辑，请保存歌曲"
                    }
                },
            ) { Text(if (albumMode && onAlbumTags != null) "应用整张专辑回放增益" else "应用到本曲回放增益标签") }
            Text("回放增益依赖播放器支持，不会改变音频本身。", style = MaterialTheme.typography.bodySmall)
            if (abs(exportGain - applied) >= 0.005) {
                Text("试听和 WAV 导出使用真峰值保护，增益为 ${exportGain.asGain()}。")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        start("试听前 20 秒", isPreview = true) {
                            withContext(Dispatchers.IO) { preview(context, uri) { auditionGain.value } }
                        }
                    }, enabled = !busy, modifier = Modifier.weight(1f)
                ) { Text("对比试听") }
                FrostButton(onClick = { showExport = true }, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Text("导出 WAV")
                }
            }
            Text("另存为 16 位 WAV，可带上已保存的歌曲信息。原文件保持不变。", style = MaterialTheme.typography.bodySmall)
        }
    }

    if (showTarget) {
        var text by remember { mutableStateOf(target.toString()) }
        val value = text.trim().toDoubleOrNull()?.takeIf { it in -40.0..-5.0 }
        CiyuDialog(
            onDismissRequest = { showTarget = false },
            title = { Text("目标响度") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(text, { text = it }, singleLine = true, isError = value == null,
                        label = { Text("−40 至 −5 LUFS") })
                    Row(Modifier.horizontalScroll(rememberScrollState())) { listOf(-14, -18, -23).forEach { db ->
                        TextButton(onClick = { text = db.toString() }) { Text("$db") }
                    } }
                }
            },
            confirmButton = { TextButton(enabled = value != null, onClick = {
                target = checkNotNull(value)
                manual = null
                note = ""
                preferences.edit().putFloat("target", target.toFloat()).apply()
                showTarget = false
            }) { Text("确定") } },
            dismissButton = { TextButton(onClick = { showTarget = false }) { Text("取消") } }
        )
    }
    if (showExport && track != null) {
        val size = (track.frames * track.spec.channels * 2.0 / 1048576).label()
        CiyuDialog(onDismissRequest = { showExport = false },
            title = { Text("另存调响版") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("本曲增益 ${exportGain.asGain()}，音频约 $size MiB。保存到 Music/词屿。")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(includeTags, { includeTags = it })
                        Text("复制已保存的常用标签、歌词与封面")
                    }
                    Text("不复制旧的回放增益，避免重复调响。", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showExport = false
                    start("导出并复测 WAV") {
                        val (name, measured) = withContext(Dispatchers.IO) {
                            exportAudio(context, uri, track, exportGain, includeTags, fingerprints.getValue(uri))
                        }
                        val actual = measured.integrated?.label()?.plus(" LUFS") ?: "低于测量门限"
                        note = "已保存 Music/词屿/$name\n$actual · 真峰值 ${db(measured.truePeak).label()} dBTP"
                    }
                }) { Text("导出") }
            },
            dismissButton = { TextButton(onClick = { showExport = false }) { Text("取消") } }
        )
    }
}
