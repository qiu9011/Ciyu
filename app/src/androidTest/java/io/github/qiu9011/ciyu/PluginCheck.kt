package io.github.qiu9011.ciyu

import android.app.Instrumentation
import android.os.Bundle
import io.github.qiu9011.ciyu.search.*
import kotlinx.coroutines.*
import java.io.*
import java.util.zip.*

fun Instrumentation.pluginCheck(options: Bundle) {
    val ctx = targetContext
    CatalogDns.init(ctx)
    CatalogDns.enabled = true
    val report = Bundle()
    val dir = File(ctx.filesDir,"fixture")
    var fail = false
    fun test(key:String, action:suspend () -> String) {
        try { report.putString(key,runBlocking(Dispatchers.IO){ action() }) }
        catch (e:Throwable) { fail=true; report.putString(key,e.stackTraceToString().take(480)) }
    }
    fun script(js:String) = unpackPlugin("probe.js",js.byteInputStream()).single()
    fun zip(vararg files:Pair<String,String>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z ->
            for ((name,text) in files) {
                z.putNextEntry(ZipEntry(name));z.write(text.toByteArray());z.closeEntry()
            }
        }
    }.toByteArray().inputStream()
    test("offline") {
        val demo = File(dir,"Ciyu-Demo.js").inputStream().use { unpackPlugin("demo.js",it).single() }
        demo.validate(ctx)
        check(!demo.enabled)
        val source = PluginSource(ctx,demo)
        val song = catalog(source,"云☁️🌙 ' \"/ \n测试").single()
        check(song.title.contains("🌙") && song.tags["TRACKNUMBER"]=="1")
        val text = lyrics(song)
        check(text.original.startsWith("[00:00.500]<00:00.500>屋檐<00:01.450>落雨") && text.translation.contains("pond"))
        "PASS Unicode, metadata, internal, words, translation"
    }
    test("install") {
        val id = "test." + java.util.UUID.randomUUID()
        val pkg = unpackPlugin("single.zip",zip(
            "manifest.json" to """{"id":"$id","name":"@title","includeDirs":["lib"],"i18n":{"resources":{"zh-Hans":"zh.json"}},"configFields":[{"key":"prefix","defaultValue":"OK"}]}""",
            "source.js" to """function searchSongs(q){Platform.cache.set("id","test",60000);return [{title:prefix+q.config.prefix,id:'5'}]}
                function getLyrics(q){return [{rawPlainLrc:Platform.cache.get("id")}]}""",
            "zh.json" to """{"title":"本地测试"}""",
            "lib/1.js" to "const prefix='Test';"
        )).single()
        val store = PluginStore(ctx)
        try {
            pkg.validate(ctx)
            store.save(pkg)
            check(store.list().single{ it.id==id }.title=="本地测试")
            check(enabledSources(ctx).none { it.name=="js:"+id })
            pkg.json.put("enabled",true)
            store.save(pkg)
            val source = enabledSources(ctx).single { it.name=="js:"+id }
            val song = catalog(source,"check").single()
            check(song.title=="TestOK" && lyrics(song).original=="test")
        } finally { store.remove(pkg) }
        check(store.list().none { it.id==id })
        "PASS private storage, enable, config, locale, includes, cache, removal"
    }
    test("modules") {
        val pkg = unpackPlugin("module.zip",zip(
            "manifest.json" to """{"id":"test.demo","name":"probe","entry":"source.js","scriptType":"module"}""",
            "source.js" to """import {n} from "./lib/lib.js"; export async function searchSongs(q){return [{id:'42',title:n+q.keyword,picUrl:'https://example.org/a.jpg'}]}""",
            "lib/lib.js" to "export const n='ESM';"
        )).single()
        pkg.validate(ctx)
        val song = catalog(PluginSource(ctx,pkg),"ok").single()
        check(song.title=="ESMok" && song.canProvideCover)
        "PASS ESM, async, artwork URL"
    }
    test("limits") {
        check(runCatching { unpackPlugin("bad.zip",zip("../manifest.json" to "{}")) }.isFailure)
        check(runCatching { script("function nope(){}").validate(ctx) }.isFailure)
        check(runCatching { script("function searchSongs(").validate(ctx) }.isFailure)
        check(runCatching { script("Platform.http.get('https://example.com'); function searchSongs(){}").validate(ctx) }.isFailure)
        val error = runCatching { script("while(true){}").validate(ctx) }.exceptionOrNull()
        check(error?.message=="插件执行超时")
        val local = script("function searchSongs(){return Platform.http.get('file:///etc/hosts')}")
        local.validate(ctx)
        check(runCatching { catalog(PluginSource(ctx,local),"test") }.isFailure)
        "PASS traversal, invalid API, syntax, offline import, loop interrupt, local URL"
    }
    val bundle = File(dir,"plugins.zip")
    if (bundle.isFile) {
        val plugins = bundle.inputStream().use { unpackPlugin(bundle.name,it) }
        test("bundle") {
            val bad = mutableListOf<String>()
            for (p in plugins) try { p.validate(ctx) } catch (e:Exception) { bad+=p.id+" "+issue(e) }
            check(bad.isEmpty()) { bad.joinToString() }
            "PASS "+plugins.size+" manifests and entry points"
        }
        for (id in options.getString("online","").split(",").filter(String::isNotEmpty)) {
            test("network-"+id) {
                val p = plugins.first { it.id=="com."+id+".source" }
                val source = PluginSource(ctx,p)
                val query = when (id) {
                    "kuwo" -> "张杰 - 逆战"
                    "amll" -> "周杰伦 - 晴天"
                    else -> "Adele - Hello"
                }
                val rows = catalog(source,query)
                val item = rows.firstOrNull { it.title.substringBefore("-《").trim().equals(query.substringAfter(" - "),true)
                    && it.artist.contains(query.substringBefore(" - "),true) } ?: error("Sample not found, rows="+rows.size)
                report.putString("search-"+id,"PASS "+rows.size)
                val cover = if(source.cover) picture(item).size else 0
                if (cover > 0) report.putString("cover-"+id,"PASS "+cover)
                val lrc = if(source.lyrics) lyrics(item).original.length else 0
                "PASS results="+rows.size+" lyricChars="+lrc+" coverBytes="+cover
            }
        }
    }
    finish(if(fail)0 else -1,report)
}
