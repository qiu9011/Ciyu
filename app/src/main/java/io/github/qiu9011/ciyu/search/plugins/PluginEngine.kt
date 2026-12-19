package io.github.qiu9011.ciyu.search

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.*

private val slots = Semaphore(2)

// Cache lives only for a single search and its resource lookups, scoped to one plugin.
internal class PluginCache {
    private val entries = object : android.util.LruCache<String,Pair<Long,String>>(256 * 1024) {
        override fun sizeOf(key: String, value: Pair<Long,String>) = key.length + value.second.length + 32
    }
    fun get(key: String) = entries.get(key)?.takeIf { it.first > SystemClock.elapsedRealtime() }?.second
    fun set(key: String, value: String, ttl: Long) {
        entries.put(key,(SystemClock.elapsedRealtime()+ttl.coerceIn(1,86400000)) to value)
    }
    fun remove(key: String) { entries.remove(key) }
}

private val network by lazy {
    OkHttpClient.Builder().dns(CatalogDns).connectTimeout(4,TimeUnit.SECONDS)
        .readTimeout(6,TimeUnit.SECONDS).callTimeout(8,TimeUnit.SECONDS)
        .followSslRedirects(false).retryOnConnectionFailure(false)
        .addNetworkInterceptor(publicHttps).build()
}

private fun String.script() = (this + '\u0000').toByteArray()
private fun String.decoded() = Base64.decode(this,Base64.DEFAULT)
private fun ByteArray.encoded() = Base64.encodeToString(this,Base64.NO_WRAP)
private fun JSONArray.bytes(): ByteArray {
    require(length() <= 250000)
    return ByteArray(length()) { getInt(it).toByte() }
}

internal class PluginEngine(private val pkg: PluginPackage, private val cache: PluginCache = PluginCache()) {
    companion object { init { System.loadLibrary("mtquickjs") } }
    private external fun execute(setup: ByteArray, code: ByteArray, module: Boolean): String?
    private lateinit var job: Job
    private var operation = ""
    private var request = JSONObject()
    private var failure: String? = null
    private var calls = 0
    private var requests = 0
    private var deadline = 0L

    suspend fun invoke(context: Context, op: String = "", input: JSONObject = JSONObject()): JSONArray =
        withContext(Dispatchers.IO) {
            slots.withPermit {
                job = currentCoroutineContext().job
                operation = op
                request = input
                deadline = SystemClock.elapsedRealtime() + 15000
                val setup = context.assets.open("platform.js").bufferedReader().use { it.readText() }
                val code = pkg.code() + if (pkg.module) "\n;__invoke(__plugin.default || __plugin)"
                    else "\n;__invoke({"+pluginFunctions.joinToString(",") { it+":typeof "+it+"==='function'?"+it+":null" }+"})"
                val raw = execute(setup.script(),code.script(),pkg.module)
                ensureActive()
                if (raw == "!timeout") throw RemoteIssue("插件执行超时")
                if (raw == null) throw RemoteIssue(failure ?: "脚本执行失败，请检查语法、依赖或返回值")
                val result = when (val v = JSONTokener(checkedJson(raw)).nextValue()) {
                    is JSONArray -> v
                    else -> JSONArray().put(v)
                }
                if (result.length() == 0 && failure != null) throw RemoteIssue(checkNotNull(failure))
                result
            }
        }

    // JNI only sees JSON and module bytes from this package. No reflection or local URLs.
    private fun module(name: String): ByteArray? = if (pkg.files.has(name)) pkg.files.getString(name).script() else null

    private fun call(raw: String): String? = try {
        job.ensureActive()
        require(++calls <= 2048 && SystemClock.elapsedRealtime() < deadline)
        val args = JSONArray(checkedJson(raw))
        val op = args.getString(0)
        val s = args.optString(1)
        val result: Any = when (op) {
            "request" -> JSONArray().put(operation).put(request)
            "local" -> pkg.locale.optString(s,s)
            "http","text" -> http(args)
            "get" -> cache.get(s) ?: JSONObject.NULL
            "set" -> { cache.set(s,args.optString(2),args.optLong(3,60000)); true }
            "remove" -> { cache.remove(s); true }
            "encodeText" -> s.toByteArray().encoded()
            "decodeText" -> s.decoded().decodeToString()
            "decodeUrlText" -> Base64.decode(s,Base64.URL_SAFE).decodeToString()
            "encodeBytes" -> args.getJSONArray(1).bytes().encoded()
            "decodeBytes" -> {
                val b = s.decoded()
                require(b.size <= 250000)
                JSONArray().apply { b.forEach { put(it.toInt() and 255) } }
            }
            "dropBytes" -> s.decoded().let { it.copyOfRange(args.getInt(2),it.size).encoded() }
            "xorBase64" -> {
                val key = args.getJSONArray(2).bytes()
                s.decoded().apply { for (i in indices) this[i] = (this[i].toInt() xor key[i % key.size].toInt()).toByte() }.encoded()
            }
            "inflateBase64ToText","inflateBytesToText" -> {
                val b = if (op == "inflateBase64ToText") s.decoded() else args.getJSONArray(1).bytes()
                val stream = if (b[0].toInt() == 31 && b[1].toInt() == -117) GZIPInputStream(b.inputStream())
                    else InflaterInputStream(b.inputStream())
                stream.use { it.bounded(2 * 1024 * 1024).decodeToString() }
            }
            "md5" -> MessageDigest.getInstance("MD5").digest(s.toByteArray()).toHexString()
            "aesEcbPkcs5EncryptBase64","aesEcbPkcs5EncryptHex","aesEcbPkcs5DecryptBase64ToText" -> {
                val decrypt = op.contains("Decrypt")
                val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
                cipher.init(if (decrypt) Cipher.DECRYPT_MODE else Cipher.ENCRYPT_MODE, SecretKeySpec(args.getString(2).toByteArray(),"AES"))
                val bytes = cipher.doFinal(if (decrypt) s.decoded() else s.toByteArray())
                when { decrypt -> bytes.decodeToString(); op.endsWith("Hex") -> bytes.toHexString(); else -> bytes.encoded() }
            }
            else -> error("unknown API")
        }
        if (op == "text") (result as JSONObject).getString("body") else JSONArray().put(result).toString()
    } catch (e: Exception) {
        failure = if (e is java.io.IOException) issue(e) else "插件请求或参数不受支持"
        null
    }

    private fun http(a: JSONArray): JSONObject {
        require(operation.isNotEmpty() && ++requests <= 18)
        val url = a.getString(1).toHttpUrl()
        require(url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty())
        val options = a.optJSONObject(3) ?: JSONObject()
        val headers = options.obj("headers")
        val builder = Request.Builder().url(url).header("User-Agent","Ciyu/0.3 (Android)")
        headers.keys().forEach { key ->
            if (key.lowercase() !in setOf("host","connection","content-length","transfer-encoding","proxy-authorization","accept-encoding"))
                builder.header(key,headers.getString(key))
        }
        if (!a.isNull(2)) builder.post(a.getString(2).toRequestBody(
            options.optString("contentType",headers.optString("Content-Type","application/x-www-form-urlencoded")).toMediaTypeOrNull()))
        val client = CatalogDns.transport(network)
        val call = (if (options.optBoolean("followRedirects",true)) client else client.newBuilder().followRedirects(false).build())
            .newCall(builder.build())
        call.timeout().timeout((deadline-SystemClock.elapsedRealtime()).coerceIn(1L,8000L),TimeUnit.MILLISECONDS)
        return call.execute().use { r ->
            if (!r.isSuccessful) failure = "HTTP "+r.code
            val data = r.body.byteStream().bounded(if (a.getString(0)=="text") 5 * 1024 * 1024 else 2 * 1024 * 1024)
            JSONObject().put("code",r.code).put("message",r.message)
                .put("headers",JSONObject().apply { r.headers.names().forEach {
                    val values = r.headers(it)
                    put(it, if (values.size == 1) values.first() else JSONArray(values))
                } })
                .apply { if (a.optBoolean(4)) put("bodyBase64",data.encoded()) else put("body",data.decodeToString()) }
        }
    }
}

internal suspend fun PluginPackage.validate(context: Context) {
    val available = PluginEngine(this).invoke(context)
    val methods = List(available.length()) { available.getString(it) }.filter { it in pluginFunctions }
    val declared = capabilities
    val supported = methods.filter { declared.isEmpty() || it in declared }
    if (supported.isEmpty() || !methods.containsAll(declared.filter { it in pluginFunctions }))
        throw RemoteIssue("找不到插件声明的搜索或歌词函数")
    manifest.put("capabilities",JSONArray(supported))
}
