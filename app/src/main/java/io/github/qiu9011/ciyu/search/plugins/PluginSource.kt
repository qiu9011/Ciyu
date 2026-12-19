package io.github.qiu9011.ciyu.search

import android.content.Context
import io.github.qiu9011.ciyu.lyrics.displayTime
import org.json.*

private fun JSONObject.artwork() = str("picUrl","coverUrl","cover","url").ifBlank { obj("fields").str("cover_url") }
private val tagKeys = mapOf("album_artist" to "ALBUMARTIST","albumArtist" to "ALBUMARTIST",
    "track_number" to "TRACKNUMBER","trackNumber" to "TRACKNUMBER","disc_number" to "DISCNUMBER",
    "discNumber" to "DISCNUMBER","genre" to "GENRE","language" to "LANGUAGE","composer" to "COMPOSER",
    "lyricist" to "LYRICIST","comment" to "COMMENT")

internal class PluginSource(private val context: Context, private val pkg: PluginPackage) : SearchSource {
    private val cache = PluginCache()
    override val name = "js:"+pkg.id
    override val label = pkg.title+" · 插件"
    override val lyrics = "getLyrics" in pkg.capabilities
    override val cover = "searchCovers" in pkg.capabilities
    val songs = "searchSongs" in pkg.capabilities

    private suspend fun run(function: String, keyword: String, song: JSONObject? = null): JSONArray {
        val parts = keyword.split(Regex("""\s+[-–—]\s+"""),limit=2)
        val request = JSONObject().put("keyword",parts.joinToString(" ")).put("page",1).put("pageSize",12).put("separator"," / ")
            .put("config",pkg.config).put("metadata",true)
        if (parts.size == 2) request.put("artist",parts.first()).put("title",parts.last())
        if (song != null) request.put("song",song)
        return PluginEngine(pkg,cache).invoke(context,function,request)
    }

    suspend fun search(keyword: String): List<Song> {
        if (!songs && !cover) {
            val parts = keyword.split(Regex("""\s+[-–—]\s+"""),limit=2)
            val local = JSONObject().put("id","local-song").put("title",parts.last())
                .put("artist",if (parts.size == 2) parts.first() else "").put("album","")
            return listOf(Song(this,"local-song",local.str("title"),local.str("artist"),"",0,pluginData=local.toString()))
        }
        val rows = run(if (songs) "searchSongs" else "searchCovers",keyword)
        return (0 until minOf(32,rows.length())).mapNotNull { i ->
            val item = rows.optJSONObject(i) ?: return@mapNotNull null
            val fields = item.obj("fields")
            fun value(k: String) = item.str(k).ifBlank { fields.str(k) }
            val title = value("title").ifBlank { if (songs) "" else keyword }.take(1024)
            if (title.isEmpty()) return@mapNotNull null
            val tags = buildMap {
                for ((key,tag) in tagKeys) value(key).takeIf { it.isNotBlank() }?.let { put(tag,it.take(4096)) }
            }
            Song(this,item.str("id").ifBlank { "#"+i }.take(1024), title, value("artist").take(1024), value("album").take(1024),
                item.optLong("duration",0).coerceAtLeast(0), item.artwork().take(8192),value("date").take(64),tags,
                isrc=value("isrc"),pluginData=item.toString())
        }.distinctBy { it.id }.take(12)
    }

    suspend fun words(song: Song): Lyrics {
        val result = run("getLyrics",song.query(),JSONObject(song.pluginData))
        for (i in 0 until minOf(result.length(),20)) {
            val value = result.opt(i)
            if (value is String && value.isNotBlank()) return Lyrics(value)
            if (value !is JSONObject) continue
            val original = value.track("original").ifBlank { value.str("rawPlainLrc","lrc","lyrics") }
            if (original.isNotBlank()) return Lyrics(original,value.track("translated").ifBlank { value.track("translation") },
                value.track("romanization"))
            if (value.str("rawTtml").isNotBlank()) return parseAmll(value.getString("rawTtml"))
        }
        throw RemoteIssue("暂无歌词")
    }

    suspend fun coverFor(song: Song): String {
        val candidates = run("searchCovers",song.query(),JSONObject(song.pluginData)).items()
        return candidates.firstOrNull { it.str("id") == song.id || (
            normalize(it.str("title")) == normalize(song.title) && normalize(it.str("artist")) == normalize(song.artist))
        }?.artwork().orEmpty()
    }

    private fun Song.query() = listOf(artist,title).filter { it.isNotBlank() }.joinToString(" ")
}

private fun JSONObject.track(key: String): String {
    val lines = optJSONArray(key) ?: return (opt(key) as? String).orEmpty()
    return buildString {
        for (i in 0 until lines.length()) {
            val row = lines.optJSONArray(i) ?: continue
            val start = row.optLong(0,-1)
            if (start !in 0..59999999999L) continue
            val words = row.optJSONArray(2)
            val text = if (words == null) (row.opt(2) as? String).orEmpty() else buildString {
                for (j in 0 until words.length()) {
                    val word = words.optJSONArray(j) ?: continue
                    val ms = word.optLong(0,start).coerceIn(0,59999999999L)
                    append("<").append(displayTime(ms)).append(">").append(word.optString(2,""))
                }
            }
            if (text.isNotBlank()) append("[").append(displayTime(start)).append("]").appendLine(text)
        }
    }.trimEnd()
}
