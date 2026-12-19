package io.github.qiu9011.ciyu.search

import android.content.Context
import android.graphics.BitmapFactory
import io.github.qiu9011.ciyu.Diagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal sealed interface SearchSource {
    val name: String
    val label: String
    val lyrics: Boolean
    val cover: Boolean
}

internal enum class Provider(
    override val label: String, override val lyrics: Boolean = true, override val cover: Boolean = true, val default: Boolean = true
) : SearchSource {
    QQ("QQ 音乐"), NET("网易云音乐"), KG("酷狗音乐"), APPLE("Apple Music", lyrics = false),
    KW("酷我音乐"), LRC("LRCLIB", cover = false), RED("lrc.red", default = false),
    SPOTIFY("Spotify", lyrics = false, default = false), AMLL("AMLL", cover = false, default = false);

    val capabilities get() = listOfNotNull("标签", "歌词".takeIf { lyrics }, "封面".takeIf { cover }).joinToString(" · ")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("providers", Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean(name, default)
    fun set(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean(name, enabled).apply()
}

internal data class Song(
    val source: SearchSource,
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val ms: Long,
    val cover: String = "",
    val date: String = "",
    val extras: Map<String, String> = emptyMap(),
    val lrc: String = "",
    val altId: String = "",
    val backup: Boolean = false,
    val lazyLyrics: Boolean = false,
    val isrc: String = "",
    val pluginData: String = ""
) {
    val canProvideCover get() = cover.isNotBlank() || (source is PluginSource && source.cover) || source == Provider.NET || source == Provider.KW
    val canProvideLyrics get() = source.lyrics && (source != Provider.LRC || lrc.isNotBlank() || lazyLyrics)
    val tags get() = if (source is PluginSource && !source.songs) emptyMap() else (mapOf("TITLE" to title, "ARTIST" to artist, "ALBUM" to album, "DATE" to date) +
        extras).filterValues { it.isNotBlank() }
}

internal class RemoteIssue(val reason: String, val stop: Boolean = false, val retryAfter:Long=0L) : IOException(reason)

internal fun issue(error: Throwable) = when (error) {
    is RemoteIssue -> error.reason
    is java.io.InterruptedIOException -> "请求超时"
    is java.net.UnknownHostException -> "域名解析失败"
    is javax.net.ssl.SSLException -> "安全连接失败"
    is org.json.JSONException -> "响应格式变化"
    else -> "请求失败"
}

internal fun report(source: SearchSource, operation: String, error: Throwable) {
    if (error is CancellationException) throw error
    // Do not pass response bodies, query strings or full request URLs to diagnostics.
    val safe = RemoteIssue(issue(error)).apply { stackTrace = error.stackTrace }
    Diagnostics.report(source.label + " · " + operation + " · " + issue(error), safe)
}

internal fun JSONObject.str(vararg keys: String): String = keys.firstNotNullOfOrNull {
    if (isNull(it)) null else optString(it).replace(Regex("</?em>"), "").trim().takeIf(String::isNotEmpty)
}.orEmpty()
internal fun JSONObject.obj(key: String) = optJSONObject(key) ?: JSONObject()
internal fun JSONArray?.items(): List<JSONObject> = if (this == null) emptyList()
    else (0 until length()).mapNotNull { optJSONObject(it) }
internal fun JSONObject.rows(key: String) = optJSONArray(key).items()
internal fun JSONObject.names(key: String) = rows(key).map { it.str("name","Name") }.filter(String::isNotBlank).joinToString(" / ")
internal fun url(root: String, vararg params: Pair<String, String>): String =
    root.toHttpUrl().newBuilder().apply { params.forEach { (k,v) -> addQueryParameter(k,v) } }.build().toString()

// Check literal IPs and redirects as well as names resolved through CatalogDns.
internal val publicHttps = Interceptor { chain ->
    val target = chain.request().url
    val ip = chain.connection()?.route()?.socketAddress?.address
    if (!target.isHttps || target.port != 443 || target.username.isNotEmpty() || target.password.isNotEmpty()
        || ip == null || !publicAddress(ip)) throw RemoteIssue("资源地址不可用")
    chain.proceed(chain.request())
}

private val client by lazy { OkHttpClient.Builder()
    .connectTimeout(3, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
    .callTimeout(8, TimeUnit.SECONDS).followSslRedirects(false).retryOnConnectionFailure(false)
    .dns(CatalogDns)
    .build() }
private val pluginImages by lazy { client.newBuilder().addNetworkInterceptor(publicHttps).build() }

private val limitedUntil = ConcurrentHashMap<String,Long>()

internal suspend fun fetch(
    address: String,
    body: RequestBody? = null,
    referer: String? = null,
    image: Boolean = false,
    spotifyToken: String? = null,
    pluginImage: Boolean = false
): ByteArray {
    if (!address.startsWith("https://")) throw RemoteIssue("资源地址不可用")
    val target = address.toHttpUrl()
    val host = target.host
    if (target.username.isNotEmpty() || target.password.isNotEmpty() || target.port != 443)
        throw RemoteIssue("资源地址不可用")
    if ((limitedUntil[host] ?: 0L) > System.currentTimeMillis())
        throw RemoteIssue("访问频繁，请稍后再试",true)
    val builder = Request.Builder().url(target)
    if(spotifyToken!=null){
        require(host=="api.spotify.com")
        builder.header("Authorization","Bearer "+spotifyToken)
    }
    if (body != null) builder.post(body)
    if (referer != null) builder.header("Referer", referer)
    builder.header("User-Agent", when (host) {
        "labs.api.listenbrainz.org", "lrclib.net", "lrc.red" -> "Ciyu/0.3 (Android; io.github.qiu9011.ciyu)"
        else -> "Mozilla/5.0"
    })
    val limit = if (image) 12 * 1024 * 1024 else 3 * 1024 * 1024
    return suspendCancellableCoroutine { pending ->
        val transport=CatalogDns.transport(if (pluginImage) pluginImages else client)
        val safe=if(spotifyToken==null) transport else transport.newBuilder().followRedirects(false).build()
        val call = safe.newCall(builder.build())
        pending.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { pending.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val content = response.use {
                        when (it.code) {
                            401,403 -> throw RemoteIssue("HTTP ${it.code} · 服务拒绝访问", true)
                            503 -> {
                                val wait = it.header("Retry-After")?.toLongOrNull()
                                if (wait != null && wait > 0) {
                                    limitedUntil[host] = System.currentTimeMillis()+wait.coerceAtMost(86400)*1000
                                    throw RemoteIssue("HTTP 503",wait>6,wait.coerceAtMost(86400)*1000)
                                }
                                throw RemoteIssue("HTTP 503")
                            }
                            429 -> {
                                val seconds = it.header("Retry-After")?.toLongOrNull()?.coerceIn(1,86400) ?: 60L
                                limitedUntil[host] = System.currentTimeMillis()+seconds*1000
                                throw RemoteIssue("访问频繁，请稍后再试", true)
                            }
                            !in 200..299 -> throw RemoteIssue("HTTP " + it.code)
                        }
                        val stream = it.body.byteStream()
                        if (it.body.contentLength() > limit) throw RemoteIssue("资源过大")
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = stream.read(buf)
                            if (read < 0) break
                            if (out.size() + read > limit) throw RemoteIssue("资源过大")
                            out.write(buf, 0, read)
                        }
                        out.toByteArray()
                    }
                    pending.resume(content)
                } catch (e: Exception) {
                    pending.resumeWithException(e)
                }
            }
        })
    }
}

internal suspend fun json(address: String, body: RequestBody? = null, referer: String? = null) =
    JSONObject(fetch(address, body, referer).toString(Charsets.UTF_8))

internal suspend fun picture(
    song: Song,
    formats: Set<String> = setOf("image/jpeg", "image/png", "image/webp")
): ByteArray = withContext(Dispatchers.IO) {
    val raw = when {
        song.source is PluginSource && song.cover.isBlank() -> song.source.coverFor(song)
        song.source.domestic -> chinaCoverAddress(song)
        else -> song.cover
    }
    if (raw.isBlank()) throw RemoteIssue("没有专辑封面")
    val address = if (raw.startsWith("http://")) "https://" + raw.removePrefix("http://") else raw
    val data = try {
        if(song.source==Provider.SPOTIFY && !song.backup)
            withTimeoutOrNull(5400L){fetch(address,image=true)} ?: throw java.net.SocketTimeoutException()
        else if(song.source==Provider.RED) retryRedResource { fetch(address,image=true) }
        else fetch(address,image=true,pluginImage=song.source is PluginSource)
    } catch (e: IOException) {
        if(song.source!=Provider.SPOTIFY || song.backup || e is RemoteIssue && e.stop) throw e
        val alternate=spotifyThumbnail(song.id)
        if(!alternate.startsWith("https://") || alternate==address)throw e
        fetch(alternate,image=true)
    }
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, info)
    if (info.outWidth < 1 || info.outHeight < 1 || info.outWidth.toLong() * info.outHeight > 40_000_000L ||
        info.outMimeType !in formats) throw RemoteIssue("封面格式或尺寸不受支持")
    data
}

internal suspend fun <T> routes(source: Provider, vararg steps: suspend () -> List<T>): List<T> =
    runRoutes(steps.toList(), source.routeTimeout) { index, error -> report(source, "查询路线 " + (index+1), error) }

internal val SearchSource.routeTimeout get() = when {
    this is PluginSource -> 9000L
    this==Provider.SPOTIFY -> 11500L
    domestic -> 4500L
    else -> 7000L
}

internal suspend fun <T> runRoutes(
    steps: List<suspend () -> List<T>>,
    timeoutMs: Long,
    failed: (Int, Exception) -> Unit
): List<T> {
    var last: Exception? = null
    for ((i,step) in steps.withIndex()) {
        currentCoroutineContext().ensureActive()
        try {
            val items = withTimeoutOrNull(timeoutMs) { step() } ?: throw RemoteIssue("请求超时")
            if (items.isNotEmpty()) return items
            last = null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            failed(i,e)
            if ((e as? RemoteIssue)?.stop == true) throw e
            last = e
        }
    }
    last?.let { throw it }
    return emptyList()
}
