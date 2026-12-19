package io.github.qiu9011.ciyu.search

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToLong

internal suspend fun worldCatalog(source: Provider, q: String, backup: Boolean): List<Song> = when (source) {
    Provider.APPLE -> appleCatalog(q, backup)
    Provider.LRC -> lrclibCatalog(q, backup)
    Provider.RED -> redCatalog(q, backup)
    Provider.SPOTIFY -> spotifyCatalog(q, backup)
    Provider.AMLL -> amllSearch(q,backup)
    else -> error("Unsupported international search provider")
}

private val searchSeparator = Regex("""\s+[-–—]\s+""")
private val searchSpace = Regex("""\s+""")

private fun plainWorldQuery(q: String) = q.replace(searchSeparator, " ")

private fun artistAndTitle(q: String): List<String> {
    val fields = q.split(searchSeparator, limit = 2)
    if (fields.size == 2) return fields
    val words = q.split(searchSpace)
    return if (words.size == 2) words else emptyList()
}

private fun JSONObject.seconds(key: String): Long = optDouble(key, 0.0)
    .takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000).roundToLong() } ?: 0L

private suspend fun appleCatalog(q: String, backup: Boolean): List<Song> {
    val han = q.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
    // Each storefront has its own recordings and localized display names.
    val country = if (han) {
        if (backup) "HK" else "TW"
    } else {
        if (backup) "GB" else "US"
    }
    return json(url("https://itunes.apple.com/search", "term" to plainWorldQuery(q),
        "media" to "music", "entity" to "song", "country" to country, "limit" to "12"))
        .getJSONArray("results").items().map { row ->
            Song(
                Provider.APPLE, row.str("trackId"), row.str("trackName"), row.str("artistName"),
                row.str("collectionName"), row.optLong("trackTimeMillis"),
                row.str("artworkUrl100").replace("100x100bb", "1000x1000bb"),
                row.str("releaseDate").substringBefore('T'),
                mapOf(
                    "TRACKNUMBER" to row.str("trackNumber"),
                    "DISCNUMBER" to row.str("discNumber"),
                    "ALBUMARTIST" to row.str("collectionArtistName"),
                    "GENRE" to row.str("primaryGenreName")
                )
            )
        }
}

private const val lrclibApi = "https://lrclib.net/api"

private fun JSONObject.lrclibWords() =
    if (optBoolean("instrumental")) "" else str("syncedLyrics", "plainLyrics")

private suspend fun lrclibCatalog(q: String, backup: Boolean): List<Song> {
    val endpoint = if (backup) "$lrclibApi/v2/search" else "$lrclibApi/search"
    val data = fetch(url(endpoint, "q" to plainWorldQuery(q))).toString(Charsets.UTF_8)
    return JSONArray(data).items().map { row ->
        Song(
            Provider.LRC, row.str("id"), row.str("trackName", "name"), row.str("artistName"),
            row.str("albumName"), row.seconds("duration"), lrc = row.lrclibWords(),
            lazyLyrics = backup && !row.optBoolean("instrumental") &&
                (row.optBoolean("hasSyncedLyrics") || row.optBoolean("hasPlainLyrics"))
        )
    }
}

private const val redApi = "https://lrc.red"

internal suspend fun <T> retryRedResource(request:suspend ()->T):T {
    return try {
        kotlinx.coroutines.withTimeoutOrNull(4900L){request()} ?: throw java.net.SocketTimeoutException()
    } catch (_:java.io.InterruptedIOException) {
        kotlinx.coroutines.delay(300)
        request()
    }
}

private suspend fun redCatalog(q: String, backup: Boolean): List<Song> {
    val fields = artistAndTitle(q)
    val endpoint = when {
        !backup -> url("$redApi/search.json", "q" to plainWorldQuery(q))
        fields.size == 2 -> url("$redApi/match.json", "artist" to fields[0], "track" to fields[1])
        else -> url("$redApi/match.json", "track" to plainWorldQuery(q))
    }
    return json(endpoint).getJSONArray("hits").items().map { row ->
        Song(
            Provider.RED, row.str("isrc"), row.str("title"), row.str("artist"), row.str("album"),
            row.seconds("duration"), row.str("cover"), row.str("year"), isrc=row.str("isrc")
        )
    }
}

internal suspend fun worldLyrics(song: Song): Lyrics = when (song.source) {
    Provider.AMLL -> amllLyrics(song)
    Provider.LRC -> {
        if (song.lrc.isNotBlank()) Lyrics(song.lrc)
        else if (song.lazyLyrics && song.id.all(Char::isDigit) && song.id.isNotEmpty())
            Lyrics(json("$lrclibApi/get/${song.id}").lrclibWords())
        else Lyrics("")
    }
    Provider.RED -> {
        require(song.id.matches(Regex("[a-zA-Z0-9-]{1,40}")))
        val rows = retryRedResource { json("$redApi/s/${song.id}.song.json") }.obj("lyrics").rows("lines")
        Lyrics(rows.mapNotNull { row ->
            val text = row.str("text")
            if (text.isBlank()) null
            else if (row.optBoolean("timed", true) && row.has("begin")) line(row.optDouble("begin"), text)
            else text
        }.joinToString("\n"))
    }
    else -> Lyrics("")
}
