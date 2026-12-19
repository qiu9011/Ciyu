package io.github.qiu9011.ciyu.search

import android.content.Context
import android.util.AtomicFile
import java.io.*
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import org.json.*

private const val MIB = 1024 * 1024
internal fun InputStream.bounded(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16384)
    while (true) {
        val n = read(buf)
        if (n < 0) break
        if (out.size() + n > limit) throw RemoteIssue("文件或响应过大")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

// Android's recursive JSON parser needs a depth bound on untrusted inputs.
internal fun checkedJson(text: String): String {
    var depth = 0
    var quote = ' '
    var escape = false
    var tokens = 0
    for (c in text) {
        when {
            escape -> escape = false
            quote != ' ' -> if (c == '\\') escape = true else if (c == quote) quote = ' '
            c == '"' || c == '\'' -> quote = c
            c == '[' || c == '{' -> { depth++; tokens++ }
            c == ']' || c == '}' -> depth--
            c == ',' -> tokens++
            c == '/' || c == '#' -> throw RemoteIssue("请使用标准 JSON")
        }
        if (depth !in 0..48 || tokens > 90000) throw RemoteIssue("数据结构过于复杂")
    }
    return text
}

internal val pluginFunctions = listOf("searchSongs", "getLyrics", "searchCovers")
internal fun JSONObject.strings(key: String): List<String> {
    val a = optJSONArray(key) ?: return emptyList()
    return List(a.length()) { a.optString(it) }
}

internal class PluginPackage(val json: JSONObject) {
    val manifest = json.getJSONObject("manifest")
    val files = json.getJSONObject("files")
    val locale = json.obj("locale")
    val id = manifest.getString("id")
    val entry = manifest.optString("entry","source.js")
    val module = manifest.str("scriptType") == "module"
    val capabilities get() = manifest.strings("capabilities")
    fun local(value: String) = if (value.startsWith("@")) locale.optString(value.drop(1), id) else value
    val title = local(manifest.str("name")).ifBlank { id }.take(48)
    val version = manifest.str("versionName","versionCode")
    val fields = manifest.rows("configFields").filter { it.str("type") != "markdown" && it.str("key").isNotBlank() }
    val config = JSONObject().apply {
        fields.forEach { put(it.str("key"), it.optString("defaultValue","")) }
        val saved = json.obj("config")
        saved.keys().forEach { put(it, saved.optString(it)) }
    }
    val enabled get() = json.optBoolean("enabled",false)

    fun code(): String {
        if (module) return "import * as __plugin from './" + entry + "';\n"
        val dirs = manifest.strings("includeDirs").map { it.trimEnd('/') + "/" }
        return (files.keys().asSequence().filter { name ->
            name != entry && dirs.any { name.startsWith(it) }
        }.sorted().toList() + entry).joinToString("\n;\n") { files.getString(it) }
    }
}

private fun validPath(path: String) = path.length in 1..240 && !path.contains('\\') &&
    ':' !in path && '\u0000' !in path && path.split('/').none { it.isEmpty() || it == "." || it == ".." }

internal fun unpackPlugin(name: String, input: InputStream): List<PluginPackage> {
    val bytes = input.bounded(8 * MIB)
    val files = linkedMapOf<String,String>()
    if (name.endsWith(".js", true) || !bytes.take(2).toByteArray().contentEquals("PK".toByteArray())) {
        require(bytes.size in 1..MIB && (name.endsWith(".js",true) || '.' !in name))
        val script = bytes.decodeToString(throwOnInvalidSequence=true)
        val title = name.substringBeforeLast('.').take(48)
        val id = "js." + java.util.UUID.nameUUIDFromBytes(title.toByteArray())
        files["manifest.json"] = JSONObject().put("id",id).put("name",title)
            .put("scriptType",if(Regex("(?m)^\\s*(export|import)\\s").containsMatchIn(script)) "module" else "script").toString()
        files["source.js"] = script
    } else ZipInputStream(bytes.inputStream()).use { zip ->
        var left = 12 * MIB
        var count = 0
        while (true) {
            val entry = zip.nextEntry ?: break
            val path = entry.name.removeSuffix("/")
            require(++count <= 768 && validPath(path) && path !in files)
            val data = zip.bounded(minOf(left, 2 * MIB))
            left -= data.size
            if (path.endsWith(".js") || path.endsWith(".json"))
                files[path] = data.decodeToString(throwOnInvalidSequence=true).removePrefix("\uFEFF")
        }
    }
    val roots = files.keys.filter { it.substringAfterLast('/') == "manifest.json" }
    require(roots.size in 1..40)
    val ids = mutableSetOf<String>()
    return roots.map { path ->
        val base = path.removeSuffix("manifest.json")
        val manifest = JSONObject(checkedJson(files.getValue(path)))
        require(manifest.optInt("minHostApiVersion",1) <= 5 && manifest.optInt("apiVersion",5) in 1..5)
        val localePath = manifest.obj("i18n").obj("resources").str("zh-Hans","en")
        val locale = files[base+localePath]?.let { JSONObject(checkedJson(it)) } ?: JSONObject()
        val scripts = files.filterKeys { it.startsWith(base) && it.endsWith(".js") &&
            roots.none { root -> root.length > path.length && it.startsWith(root.removeSuffix("manifest.json")) }
        }.mapKeys { it.key.removePrefix(base) }
        require(files.getValue(path).length <= 131072 && locale.toString().length <= 131072)
        require(scripts.size in 1..80 && scripts.values.sumOf { it.length } <= MIB)
        val pkg = PluginPackage(JSONObject().put("manifest",manifest).put("locale",locale).put("files",JSONObject(scripts)))
        require(pkg.id.matches(Regex("[a-zA-Z0-9_-][a-zA-Z0-9._-]{0,119}")) && ids.add(pkg.id.lowercase()))
        require(pkg.entry in scripts && pkg.entry.matches(Regex("[a-zA-Z0-9_./-]+")) && pkg.fields.size <= 64)
        pkg
    }
}

internal class PluginStore(context: Context) {
    private val dir = File(context.noBackupFilesDir, "search-plugins")
    fun list(): List<PluginPackage> = dir.listFiles().orEmpty().filter { it.extension == "json" }
        .mapNotNull { file -> runCatching {
            PluginPackage(JSONObject(AtomicFile(file).readFully().decodeToString()))
        }.getOrNull() }.sortedBy { it.title }

    fun save(pkg: PluginPackage) {
        dir.mkdirs()
        val file = AtomicFile(File(dir, pkg.id+".json"))
        val data = pkg.json.toString().toByteArray()
        val used = dir.listFiles().orEmpty().filter { it.extension=="json" && it != file.baseFile }
        if (used.size >= 64 || used.sumOf { it.length() } + data.size > 16 * MIB)
            throw RemoteIssue("插件存储已满，请先移除不用的插件")
        val stream = file.startWrite()
        try {
            stream.write(data)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
    fun remove(pkg: PluginPackage) = AtomicFile(File(dir,pkg.id+".json")).delete()
}

internal fun enabledSources(context: Context, spotifyLink: Boolean = false): List<SearchSource> {
    val builtins = Provider.entries.filter { it.enabled(context) && (!spotifyLink || it == Provider.SPOTIFY) }
    if (spotifyLink) return builtins
    return builtins + PluginStore(context).list().filter { it.enabled }.map { PluginSource(context.applicationContext,it) }
}
