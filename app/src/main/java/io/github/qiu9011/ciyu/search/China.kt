package io.github.qiu9011.ciyu.search

import android.text.Html
import android.util.Base64
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.abs

internal suspend fun chinaCatalog(source: Provider, q: String, backup: Boolean): List<Song> =
    when (source) {
        Provider.QQ -> qqCatalog(q, backup)
        Provider.NET -> neteaseCatalog(q, backup)
        Provider.KG -> kugouCatalog(q, backup)
        Provider.KW -> kuwoCatalog(q, backup)
        else -> error("Unsupported provider: ${source.name}")
    }

private suspend fun qqCatalog(query: String, desktop: Boolean): List<Song> {
    val comm = JSONObject().put("ct", "19").put("cv", "1873").put("uin", "0")
    val params = JSONObject().put("grp", 1).put("query", query).put("page_num", 1)
        .put("num_per_page", 12).put("highlight", 0).put("search_type", 0)
    val request = JSONObject()
        .put("module", "music.search.SearchCgiService")
        .put("method", if (desktop) "DoSearchForQQMusicDesktop" else "DoSearchForQQMusicMobile")
        .put("param", params)
    val payload = JSONObject().put("comm", comm).put("req_0", request)
    val host = if (desktop) "shu6.y.qq.com" else "u.y.qq.com"
    val result = json(
        "https://$host/cgi-bin/musicu.fcg",
        payload.toString().toRequestBody("application/json".toMediaType()),
        "https://y.qq.com/"
    ).getJSONObject("req_0")
    if (result.optInt("code", -1) != 0) throw RemoteIssue("服务暂不可用")

    val block = result.getJSONObject("data").getJSONObject("body")
    return block.rows("item_song").ifEmpty { block.obj("song").rows("list") }.map { row ->
        val album = row.obj("album")
        val cover = album.str("mid").takeIf(String::isNotBlank)?.let {
            "https://y.gtimg.cn/music/photo_new/T002R800x800M000$it.jpg"
        }.orEmpty()
        val tags = buildMap {
            if (row.optInt("index_album") > 0) put("TRACKNUMBER", row.str("index_album"))
            if (row.optInt("index_cd", -1) >= 0) put("DISCNUMBER", (row.optInt("index_cd") + 1).toString())
            put("QQMUSIC_ID", row.str("id"))
        }
        Song(Provider.QQ, row.str("id"), row.str("title", "name"), row.names("singer"), album.str("name"),
            row.optLong("interval") * 1000, cover, row.str("time_public"), tags, altId = row.str("mid"))
    }
}

private suspend fun neteaseCatalog(query: String, backup: Boolean): List<Song> {
    val root = if (backup) {
        json(url("https://interface.music.163.com/api/search/get/web",
            "s" to query, "type" to "1", "limit" to "12", "offset" to "0"), referer = "https://music.163.com/")
    } else {
        val form = FormBody.Builder().add("s", query).add("type", "1").add("limit", "12").add("offset", "0")
        json("https://music.163.com/api/cloudsearch/pc", form.build(), "https://music.163.com/")
    }
    if (root.optInt("code") != 200) throw RemoteIssue("服务暂不可用")
    return root.getJSONObject("result").rows("songs").map { row ->
        val album = row.optJSONObject("al") ?: row.obj("album")
        val date = row.optLong("publishTime").takeIf { it > 0 }?.let {
            Instant.ofEpochMilli(it).atOffset(ZoneOffset.ofHours(8)).toLocalDate().toString()
        }.orEmpty()
        val fields = buildMap {
            if (row.optInt("no") > 0) put("TRACKNUMBER", row.str("no"))
            val disc = row.str("cd", "disc")
            if ((disc.toIntOrNull() ?: 0) > 0) put("DISCNUMBER", disc)
            put("NETEASE_ID", row.str("id"))
        }
        Song(Provider.NET, row.str("id"), row.str("name"), row.names("ar").ifBlank { row.names("artists") },
            album.str("name"), row.optLong("dt", row.optLong("duration")), album.str("picUrl"), date, fields)
    }
}

private suspend fun kugouCatalog(query: String, backup: Boolean): List<Song> {
    val root = if (backup) {
        json(url("https://msearch.kugou.com/api/v3/search/song", "keyword" to query, "page" to "1",
            "pagesize" to "12", "format" to "json", "plat" to "0", "version" to "9108"))
    } else {
        json(url("https://songsearch.kugou.com/song_search_v2", "keyword" to query, "page" to "1",
            "pagesize" to "12", "platform" to "WebFilter"))
    }
    if (root.optInt("status") != 1) throw RemoteIssue("服务暂不可用")
    return root.getJSONObject("data").rows(if (backup) "info" else "lists").map { row ->
        val details = row.obj("trans_param")
        val cover = row.str("Image", "AlbumImage").ifBlank { details.str("union_cover") }.replace("{size}", "500")
        Song(Provider.KG, row.str("FileHash", "hash").lowercase(Locale.ROOT),
            row.str("SongName", "OriSongName", "songname", "songname_original"),
            row.names("Singers").ifBlank { row.str("SingerName", "singername") },
            row.str("AlbumName", "album_name"), row.optLong("Duration", row.optLong("duration")) * 1000,
            cover, row.str("PublishDate").substringBefore(' '), mapOf("LANGUAGE" to details.str("language")))
    }
}

private suspend fun kuwoCatalog(query: String, backup: Boolean): List<Song> {
    val endpoint = if (backup) "https://www.kuwo.cn/search/searchMusicBykeyWord" else "https://search.kuwo.cn/r.s"
    val root = json(url(endpoint, "all" to query, "ft" to "music", "rformat" to "json",
        "encoding" to "utf8", (if (backup) "mobi" else "pcjson") to "1", "rn" to "12", "pn" to "0"),
        referer = "https://www.kuwo.cn/")
    return root.getJSONArray("abslist").items().map { row ->
        val path = row.str("web_albumpic_short")
        val cover = path.takeIf(String::isNotBlank)?.let {
            "https://img1.kuwo.cn/star/albumcover/500/" + it.substringAfter('/')
        }.orEmpty()
        Song(Provider.KW, row.str("DC_TARGETID", "MUSICRID").removePrefix("MUSIC_"),
            row.str("SONGNAME", "NAME"), row.str("ARTIST").replace("&", " / "),
            row.str("ALBUM"), row.optLong("DURATION") * 1000, cover)
    }
}

internal suspend fun chinaCoverAddress(song: Song): String {
    if (song.cover.isNotBlank()) return song.cover
    val id = song.id.takeIf { it.matches(Regex("[0-9]{1,20}")) }.orEmpty()
    if (id.isEmpty()) return ""
    return when (song.source) {
        Provider.NET -> json(url("https://music.163.com/api/song/detail", "ids" to "[$id]", "id" to id),
            referer = "https://music.163.com/").rows("songs").firstOrNull()?.obj("album")?.str("picUrl").orEmpty()
        Provider.KW -> json(url("https://wapi.kuwo.cn/api/www/music/musicInfo", "mid" to id),
            referer = "https://www.kuwo.cn/").obj("data").str("albumpic")
            .takeIf { "/albumcover/" in it }.orEmpty()
        else -> ""
    }
}

internal suspend fun chinaLyrics(song: Song): Lyrics = when (song.source) {
    Provider.QQ -> qqLyrics(song)
    Provider.NET -> {
        val root = json(url("https://music.163.com/api/song/lyric", "id" to song.id,
            "lv" to "-1", "kv" to "-1", "tv" to "-1", "rv" to "-1"))
        if (root.optInt("code") != 200) throw RemoteIssue("歌词暂不可用")
        if (root.optBoolean("nolyric")) throw RemoteIssue("纯音乐")
        Lyrics(root.obj("lrc").str("lyric"), root.obj("tlyric").str("lyric"), root.obj("romalrc").str("lyric"))
    }
    Provider.KG -> kugouLyrics(song)
    Provider.KW -> {
        suspend fun query(base:String): List<String> {
            val root = json(url(base, "musicId" to song.id),referer="https://www.kuwo.cn/")
            return root.obj("data").rows("lrclist").mapNotNull {
                line(it.optDouble("time"), it.str("lineLyric")).takeIf(String::isNotBlank)
            }
        }
        Lyrics(routes(Provider.KW,
            { query("https://www.kuwo.cn/openapi/v1/www/lyric/getlyric") },
            { query("https://m.kuwo.cn/newh5/singles/songinfoandlrc") }
        ).joinToString("\n"))
    }
    else -> error("Unsupported provider: ${song.source.name}")
}

private suspend fun qqLyrics(song: Song): Lyrics {
    val queries = listOf("songmid" to song.altId, "songid" to song.id).filter { it.second.isNotBlank() }
    val attempts = queries.map { param ->
        suspend {
            val root = json(url("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg",
                "format" to "json", "nobase64" to "1", param), referer = "https://y.qq.com/")
            if (root.optInt("code", -1) != 0) throw RemoteIssue("歌词暂不可用")
            listOf(Lyrics(qqUnescape(root.str("lyric")), qqUnescape(root.str("trans")), qqUnescape(root.str("roma"))))
                .filter { it.original.isNotBlank() }
        }
    }
    return routes(Provider.QQ, *attempts.toTypedArray()).firstOrNull() ?: Lyrics("")
}

private fun qqUnescape(text: String) = text.lines().joinToString("\n") {
    if ("&" in it) Html.fromHtml(it, Html.FROM_HTML_MODE_LEGACY).toString() else it
}

private suspend fun kugouLyrics(song: Song): Lyrics {
    val root = json(url("https://lyrics.kugou.com/search", "ver" to "1", "man" to "yes",
        "client" to "pc", "keyword" to "${song.artist} ${song.title}", "hash" to song.id,
        "duration" to song.ms.toString()))
    val artist = normalize(song.artist)
    val title = normalize(song.title)
    val match = root.rows("candidates").firstOrNull { entry ->
        val duration = entry.optLong("duration")
        val singer = normalize(entry.str("singer"))
        val name = normalize(entry.str("song"))
        (song.ms == 0L || duration == 0L || abs(duration - song.ms) < 3500) &&
            (singer.isEmpty() || artist.contains(singer) || singer.contains(artist)) &&
            (name.isEmpty() || name == title)
    } ?: throw RemoteIssue("暂无匹配的歌词")
    val encoded = json(url("https://lyrics.kugou.com/download", "ver" to "1", "client" to "pc",
        "id" to match.str("id"), "accesskey" to match.str("accesskey"), "fmt" to "lrc", "charset" to "utf8"))
        .str("content")
    return Lyrics(Base64.decode(encoded, Base64.DEFAULT).toString(Charsets.UTF_8).removePrefix("\uFEFF"))
}
