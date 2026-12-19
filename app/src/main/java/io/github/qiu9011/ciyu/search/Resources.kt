package io.github.qiu9011.ciyu.search

import android.content.Context


import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

internal data class Lyrics(val original: String, val translation: String = "", val romanization: String = "") {
    fun combine(includeTranslation: Boolean, includeRoman: Boolean): String {
        val translated = translation.takeIf { includeTranslation && it.isNotBlank() && it != original }
        val roman = romanization.takeIf { includeRoman && it.isNotBlank() && it != original && it != translated }
        val tracks = listOfNotNull(original.takeIf(String::isNotBlank), translated, roman)
        if (tracks.size < 2) return tracks.firstOrNull().orEmpty()
        val timed = Regex("""^\[(\d+):(\d{1,2})(?:[.:](\d{1,3}))?]""")
        // Sort only when every track has timestamps. Untimed verses may repeat intentionally.
        val lines = tracks.map { track -> track.lines().filter { it.isNotBlank() } }
        if (lines.any { group -> group.none { timed.containsMatchIn(it) } }) return tracks.joinToString("\n\n")
        val merged = mutableListOf<Pair<Long, String>>()
        val counts = mutableMapOf<Long, Int>()
        for ((index, group) in lines.withIndex()) {
            val isRoman = tracks[index] == roman
            for (line in group) {
                val tag = timed.find(line)
                val part = tag?.groupValues
                val ms = if (part == null) -1L else (part[1].toLongOrNull() ?: 0)*60000L +
                    part[2].toLong()*1000L + part[3].padEnd(3,'0').toLong()
                // The second equal-time line is the translation, even when only romanization was selected.
                if (isRoman && tag != null && counts[ms] == 1) merged.add(ms to tag.value)
                merged.add(ms to line)
                counts[ms] = counts.getOrDefault(ms, 0) + 1
            }
        }
        return merged.sortedBy { it.first }.joinToString("\n") { it.second }
    }
}

internal fun line(seconds: Double, text: String): String {
    if (!seconds.isFinite() || seconds < 0 || text.isBlank()) return ""
    val ms = (seconds*1000).roundToLong()
    return String.format(Locale.ROOT,"[%02d:%02d.%03d]%s",ms/60000,ms/1000%60,ms%1000,text)
}

internal suspend fun lyrics(song: Song): Lyrics = withContext(Dispatchers.IO) {
    val lyrics = when {
        song.source is PluginSource -> song.source.words(song)
        song.source.domestic -> chinaLyrics(song)
        else -> worldLyrics(song)
    }
    if (lyrics.original.isBlank()) throw RemoteIssue("暂无歌词")
    if (lyrics.original.length + lyrics.translation.length + lyrics.romanization.length > 300_000 ||
        lyrics.original.startsWith("<html",ignoreCase=true)) throw RemoteIssue("歌词格式异常")
    lyrics
}

internal fun normalize(value: String) = value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

private suspend fun <T> optional(p: SearchSource, operation: String, call: suspend () -> T): T? = try {
    call()
} catch (e: Exception) {
    report(p,operation,e)
    null
}

internal fun confident(song: Song, query: String, durationMs: Long): Boolean {
    if (song.artist.isBlank() || song.title.isBlank() || durationMs <= 0 || song.ms <= 0 || abs(durationMs-song.ms)>2500) return false
    val title = normalize(song.title)
    val artist = normalize(song.artist)
    if (title.isBlank() || artist.isBlank()) return false
    val term = query.trim()
    // Require an actual separator, avoiding collisions such as "AB - C" and "A - BC".
    val dash = Regex("""\s+[-–—]\s+""").findAll(term).toList()
    val separators = dash.ifEmpty { Regex("""\s+|[-–—]""").findAll(term).toList() }
    return separators.any { sep ->
        val left = normalize(term.substring(0,sep.range.first))
        val right = normalize(term.substring(sep.range.last+1))
        (left == artist && right == title) || (left == title && right == artist)
    }
}

// Never mix unrelated results. Only combine exact title/artist matches within 2.5 seconds of this file.
suspend fun bestMatch(context: Context, query: String, durationMs: Long): Pair<Map<String,String>,ByteArray?>? =
    withContext(Dispatchers.IO) {
        if (durationMs <= 0 || query.isBlank()) return@withContext null
        val enabled = enabledSources(context)
        val fields = linkedMapOf<String,String>()
        var pic: ByteArray? = null
        withTimeoutOrNull(20_000) {
          for (group in enabled.chunked(3)) {
            val hits = group.map { p -> async {
                optional(p,"批量匹配") { catalog(p,query).filter { confident(it,query,durationMs) }.minByOrNull { abs(it.ms-durationMs) } }
            } }.awaitAll().filterNotNull()
            for (hit in hits) {
                hit.tags.forEach { (k,v) -> if (!k.endsWith("_ID")) fields.putIfAbsent(k,v) }
                val words = async {
                    if (hit.canProvideLyrics && "LYRICS" !in fields) optional(hit.source,"批量歌词") { lyrics(hit).original }
                    else null
                }
                if (pic == null && hit.canProvideCover) {
                    pic = optional(hit.source, "批量封面") { picture(hit, setOf("image/jpeg", "image/png")) }
                }
                words.await()?.let { fields["LYRICS"] = it }
                if (pic!=null && "LYRICS" in fields && "ALBUM" in fields) break
            }
            if (pic!=null && "LYRICS" in fields && "ALBUM" in fields) break
          }
        }
        if (fields.isEmpty()) null else fields.toMap() to pic
    }
