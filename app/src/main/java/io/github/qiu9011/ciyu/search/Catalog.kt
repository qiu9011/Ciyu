package io.github.qiu9011.ciyu.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal val SearchSource.domestic get() = when(this){
    Provider.QQ,Provider.NET,Provider.KG,Provider.KW -> true
    else -> false
}

internal val Provider.testQuery get() = when(this) {
    Provider.SPOTIFY -> "Jay Chou 晴天"
    Provider.AMLL -> "周杰伦 晴天"
    Provider.KW -> "张杰 逆战"
    else -> "Adele Hello"
}

private val separator = Regex("""\s+[-–—]\s+""")

internal suspend fun <T> retryCatalog(retries:Int, baseDelay:Long, call:suspend ()->T):T {
    repeat(retries) { attempt ->
        try { return call() } catch (e:RemoteIssue) {
            if (e.stop || e.reason !in setOf("HTTP 503","HTTP 502","服务暂不可用")) throw e
            delay(maxOf(e.retryAfter+50, baseDelay * (1L shl attempt)))
        }
    }
    return call()
}

internal fun Song.matchesSample(sample:String):Boolean {
    val singer=sample.substringBeforeLast(' ')
    val wanted=sample.substringAfterLast(' ')
    return title.substringBefore("-《").trim().equals(wanted,true) &&
        (artist.trim().equals(singer,true) || (singer in listOf("Jay Chou","周杰伦","周杰倫") && artist in listOf("Jay Chou","周杰伦","周杰倫")))
}

internal fun Song.alternativeArt(hits:List<Song>):Song? = hits.firstOrNull {
    it.source!=source && it.cover.isNotBlank() && (
        (isrc.isNotBlank() && isrc.equals(it.isrc,true)) ||
        (album.isNotBlank() && normalize(album)==normalize(it.album) && normalize(artist)==normalize(it.artist)
            && normalize(title)==normalize(it.title) && ms>0 && it.ms>0 && kotlin.math.abs(ms-it.ms)<2500))
}

// A forced route uses exactly one catalog adapter. Do not count automatic fallback as a healthy primary.
internal suspend fun searchRoute(source: Provider, keyword: String, backup: Boolean) = withContext(Dispatchers.IO) {
    val q=keyword.trim()
    if(q.isEmpty())return@withContext emptyList<Song>()
    val hits = if(source.domestic) retryCatalog(if(source==Provider.QQ) 2 else 1,500L) { chinaCatalog(source, q.replace(separator," "), backup) }
        else worldCatalog(source,q,backup)
    hits.asSequence().filter { it.source == source && it.id.isNotBlank() && it.title.isNotBlank() }
        .distinctBy { it.id }.take(12).map { if(backup) it.copy(backup=true) else it }.toList()
}

internal suspend fun catalog(source: SearchSource, keyword: String): List<Song> = when(source) {
    is Provider -> routes(source, {searchRoute(source,keyword,false)}, {searchRoute(source,keyword,true)})
    is PluginSource -> source.search(keyword)
}

// Only change display order. Batch writes keep their stricter duration and artist checks.
internal fun rankForDisplay(rows:List<Song>,query:String):List<Song> {
    val full=normalize(query)
    val fields=separator.split(query,2).map(::normalize).filter(String::isNotEmpty)
    if(full.isBlank() || rows.size<2) return rows
    val buckets=List(4){ArrayList<Song>()}
    for(song in rows){
        val title=normalize(song.title)
        val artist=normalize(song.artist)
        val priority=when {
            title.isEmpty() -> 3
            title==full || artist+title==full || title+artist==full -> 0
            title in fields || full.endsWith(title) || full.startsWith(title) -> 1
            fields.any { it.length>1 && title.contains(it) } -> 2
            else -> 3
        }
        buckets[priority].add(song)
    }
    return buckets.flatten()
}
