package io.github.qiu9011.ciyu.search

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

private val trackCode=Regex("[A-Za-z0-9]{22}")
private val spotifyUri=Regex("""(?:spotify:track:|https://open\.spotify\.com/(?:intl-[a-zA-Z-]+/)?(?:embed/)?track/)([a-zA-Z0-9]{22})(?:[?#].*)?""")
internal fun spotifyId(value:String)=spotifyUri.matchEntire(value.trim())?.groupValues?.get(1)
private val embedPayload=Regex("""<script[^>]*id=["']__NEXT_DATA__["'][^>]*>(.*?)</script>""",RegexOption.DOT_MATCHES_ALL)
private data class Reference(val id:String,val artist:String = "")

internal suspend fun spotifyCatalog(q:String, backup:Boolean):List<Song> {
    val direct=spotifyId(q)
    if(direct!=null)return listOf(publicTrack(Reference(direct),backup))
    if(!backup) {
        val token=SpotifyLogin.accessToken()
        if(token!=null) {
            val address=url("https://api.spotify.com/v1/search","type" to "track","q" to q.replace(" - "," "),"limit" to "10")
            val results=JSONObject(fetch(address,spotifyToken=token).toString(Charsets.UTF_8))
            return results.getJSONObject("tracks").rows("items").map { r ->
                val album=r.obj("album")
                Song(Provider.SPOTIFY,r.str("id"),r.str("name"),r.names("artists"),album.str("name"),
                    r.optLong("duration_ms"),album.rows("images").firstOrNull()?.str("url").orEmpty(),album.str("release_date"),
                    mapOf("TRACKNUMBER" to r.str("track_number"),"DISCNUMBER" to r.str("disc_number"),
                        "ALBUMARTIST" to album.names("artists")),isrc=r.obj("external_ids").str("isrc"))
            }
        }
    }
    // Only resolve public identifiers here. Every displayed title and cover comes from Spotify.
    val preferAmll = backup || q.any { it.code in 0x3400..0x9fff } || spotifyTerms(q).isEmpty()
    suspend fun resolve(useAmll:Boolean) = if(useAmll) amllIds(q) else lookupIds(q)
    val first = try { withTimeoutOrNull(5200L){ resolve(preferAmll) }.orEmpty() }
        catch(e:Exception) {
            if(e is CancellationException || (e is RemoteIssue && e.stop))throw e
            report(Provider.SPOTIFY,"曲目编号查询",e)
            emptyList()
        }
    val refs=first.ifEmpty { resolve(!preferAmll) }
    if(refs.isEmpty())return emptyList()
    return coroutineScope {
        // One stalled edition should never hide another successful Spotify response.
        val ready=Channel<Result<Song>>(2)
        val jobs=refs.distinctBy { it.id }.take(2).map { ref -> launch {
            val result=try { Result.success(publicTrack(ref,backup)) }
            catch(e:Exception){ if(e is CancellationException)throw e; Result.failure(e) }
            ready.send(result)
        }}
        try {
            val firstTrack=ready.receive()
            if(jobs.size==1) return@coroutineScope listOf(firstTrack.getOrThrow())
            if(firstTrack.isFailure) return@coroutineScope listOf(ready.receive().getOrThrow())
            val other=withTimeoutOrNull(270L) { ready.receive().getOrNull() }
            listOfNotNull(firstTrack.getOrThrow(),other)
        } finally { jobs.forEach { it.cancel() } }
    }
}

internal fun spotifyTerms(q:String):List<Pair<String,String>> {
    val pair=q.split(Regex("""\s+[-–—]\s+"""),limit=2)
    if(pair.size==2) return listOf(pair.first() to pair.last(),pair.last() to pair.first())
    val breaks=Regex("""\s+""").findAll(q).toList()
    return (breaks.take(2)+breaks.takeLast(1)).distinctBy { it.range }.flatMap {
        val a=q.substring(0,it.range.first)
        val b=q.substring(it.range.last+1)
        listOf(a to b,b to a)
    }
}

private suspend fun lookupIds(q:String):List<Reference> {
    val names=spotifyTerms(q)
    if(names.isEmpty())return emptyList()
    val body=JSONArray()
    for((artist,title) in names) body.put(JSONObject().put("artist_name",artist)
        .put("track_name",title).put("release_name",""))
    val response=fetch("https://labs.api.listenbrainz.org/spotify-id-from-metadata/json",
        body.toString().toRequestBody("application/json".toMediaType()))
    return JSONArray(response.toString(Charsets.UTF_8)).items().flatMap { item ->
        codes(item.optJSONArray("spotify_track_ids"),item.str("artist_name"))
    }
}

private fun codes(ids:JSONArray?,artist:String):List<Reference> =
    (0 until (ids?.length()?:0)).mapNotNull { i -> ids?.optString(i)?.takeIf(trackCode::matches)?.let { Reference(it,artist) } }

private suspend fun amllIds(q:String):List<Reference>{
    val terms=spotifyTerms(q)
    val title=terms.firstOrNull()?.second?:q
    fun artistKey(name:String) = when(val k=normalize(name)) {
        "jaychou","周杰倫" -> "周杰伦"
        else -> k
    }
    suspend fun search(term:String)=json(url("https://api.amll.dev/v1/lyrics/search","musicName" to term))
        .obj("data").rows("items").flatMap { row ->
            val names=row.optJSONArray("artistNames")
            val artist=names?.optString(0).orEmpty()
            val matches=row.optJSONArray("musicNames")?.optString(0)?.let { normalize(it)==normalize(term) }==true
            val correctArtist = term==q || terms.any { (a,t) ->
                t==term && (0 until (names?.length()?:0)).any { i -> artistKey(a)==artistKey(names!!.optString(i)) }
            }
            if(!matches || !correctArtist)emptyList() else codes(row.optJSONArray("spotifyIds"),artist)
        }
    val last=q.substringAfterLast(' ')
    val candidates=if(last.any { it.code in 0x3400..0x9fff }) listOf(last,title,q) else listOf(title,q)
    for(term in candidates.distinct().take(2)) search(term).takeIf { it.isNotEmpty() }?.let { return it }
    return emptyList()
}

internal suspend fun spotifyThumbnail(id:String):String =
    json(url("https://open.spotify.com/oembed","url" to "https://open.spotify.com/track/$id")).str("thumbnail_url")

private suspend fun publicTrack(ref:Reference,backup:Boolean):Song {
    val id=ref.id
    if(backup) {
        val info=json(url("https://open.spotify.com/oembed","url" to "https://open.spotify.com/track/$id"))
        return Song(Provider.SPOTIFY,id,info.str("title"),ref.artist,"",0,info.str("thumbnail_url"))
    }
    val html=fetch("https://open.spotify.com/embed/track/$id").toString(Charsets.UTF_8)
    val payload=embedPayload.find(html)?.groupValues?.get(1)?:throw RemoteIssue("Spotify 曲目页格式变化")
    val track=JSONObject(payload).obj("props").obj("pageProps").obj("state").obj("data").obj("entity")
    if(track.str("id")!=id || track.str("type")!="track") throw RemoteIssue("Spotify 曲目不匹配")
    val art=track.obj("visualIdentity").rows("image").maxByOrNull{it.optInt("maxWidth")}
    return Song(Provider.SPOTIFY,id,track.str("title","name"),track.names("artists").ifEmpty { ref.artist },
        track.obj("album").str("name"),track.optLong("duration"),art?.str("url").orEmpty(),
        track.obj("releaseDate").str("isoString").substringBefore('T'))
}
