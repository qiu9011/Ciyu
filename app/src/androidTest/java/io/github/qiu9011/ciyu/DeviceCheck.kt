package io.github.qiu9011.ciyu

import android.app.Instrumentation
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.content.ContentValues
import android.provider.MediaStore
import io.github.qiu9011.ciyu.audio.*
import kotlinx.coroutines.*
import java.io.*
import kotlin.math.abs

/** Only opens synthetic inputs passed via run-as in the debug app's private test folder. */
class DeviceCheck:Instrumentation(){
    private var options:Bundle?=null
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);options=arguments;start()}
    override fun onStart(){
        if(options?.getString("plugins")=="true")return pluginCheck(requireNotNull(options))
        if(options?.getString("catalogOnly")=="true")return catalogCheck(requireNotNull(options))
        val ctx=targetContext
        val report=Bundle()
        var failed=false
        val folder=File(ctx.filesDir,"fixture")
        fun record(key:String,action:suspend ()->String){
            try{ report.putString(key,runBlocking(Dispatchers.IO){action()}) }
            catch(e:Throwable){failed=true;report.putString(key,e.stackTraceToString().take(620))}
        }
        record("renameTemplate") {
            val tags = mapOf("ARTIST" to "青屿", "TITLE" to "晴/雨")
            check(fileName("{ARTIST} - {TITLE}", tags, "1.flac") == "青屿 - 晴_雨.flac")
            check(runCatching { fileName("{ARTIST} - {TITLE", tags, "1.flac") }.isFailure)
            "PASS Android template expansion and malformed input"
        }
        val bytes=ByteArrayOutputStream().also{Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG,100,it)}.toByteArray()
        listOf("mp3","flac","m4a","aac","ogg","opus","wav").forEach{ext->
            record(ext){
                val src=File(folder,"sample."+ext)
                val dest=File(folder,"check."+ext)
                src.copyTo(dest,true)
                val uri=Uri.fromFile(dest)
                val t=Track(uri,dest.name,size=dest.length())
                val meta=ctx.readTags(uri)
                val changes=mapOf("TITLE" to "山谷の風","ARTIST" to "青屿","ALBUM" to "试听","DATE" to "2026","LYRICS" to "[00:00.50]山谷\n[00:02.00]回声")
                val after=ctx.writeTags(t,meta,changes,bytes)
                check(after.cover!!.data.contentEquals(bytes))
                val again=ctx.writeTags(t,after,mapOf("DATE" to "2025"),null)
                check(again.text["DATE"]=="2025" && ctx.coverData(uri)!!.contentEquals(bytes))
                val cleaned=ctx.writeTags(t,again,mapOf("LYRICS" to ""),null)
                val end=ctx.writeTags(t,cleaned,emptyMap(),null,true)
                check(end.cover==null&&end.text["LYRICS"].isNullOrBlank())
                "PASS "+after.duration
            }
        }
        record("shared"){
            val resolver=ctx.contentResolver
            val values=ContentValues().apply{
                put("_display_name","fixture-"+System.nanoTime()+".mp3")
                put("mime_type","audio/mpeg")
                put("relative_path","Music/CiyuTest0218/")
            }
            val dest=checkNotNull(resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,values))
            try{
                resolver.openOutputStream(dest)!!.use{output->File(folder,"sample.mp3").inputStream().use{it.copyTo(output)}}
                val t=Track(dest,values.getAsString("_display_name"),folder=values.getAsString("relative_path"))
                val before=ctx.readTags(dest)
                val result=ctx.writeTags(t,before,mapOf("TITLE" to "雨声","ARTIST" to "青屿",
                    "LYRICS" to "[00:00.500]山间清风\n[00:02.000]落在湖面\n[00:04.000]雨声渐近",
                    "REPLAYGAIN_TRACK_GAIN" to "+2.00 dB","REPLAYGAIN_TRACK_PEAK" to "0.100000"),bytes)
                val firstHash=ctx.fileHash(dest)
                check(runCatching{ctx.writeTags(t,result,mapOf("TITLE" to "拒绝覆盖"),null,expectedDigest=ByteArray(32))}.isFailure)
                check(ctx.fileHash(dest).contentEquals(firstHash))
                val next=ctx.renameTrack(t,"test-"+System.nanoTime()+".mp3")
                check(ctx.readTags(next.uri).text["TITLE"]=="雨声")
                val analysis=scanAudio(ctx, next.uri)
                val (name,_)=exportAudio(ctx,next.uri,analysis,2.0,true,ctx.fileHash(next.uri))
                val copy=ctx.mediaTracks().single { it.name==name }.uri
                try {
                    val exported=ctx.readTags(copy)
                    check(exported.cover!!.data.contentEquals(bytes))
                    check(exported.text["LYRICS"]==result.text["LYRICS"] && exported.text["TITLE"]=="雨声")
                    check("REPLAYGAIN_TRACK_GAIN" !in exported.text)
                    report.putString("wavMetadata","PASS lyrics, title, original artwork, no double gain")
                } finally { resolver.delete(copy,null,null) }
                if(options?.getString("keepDemo")=="true"){
                    report.putString("demoUri",next.uri.toString())
                }
                "PASS real MediaStore write, replaygain, concurrent change guard, rename"
            }finally{
                if(!report.containsKey("demoUri"))resolver.delete(dest,null,null)
            }
        }
        record("gain"){
            val uri=Uri.fromFile(File(folder,"sample.wav"))
            val scan=scanAudio(ctx,uri)
            val lufs=checkNotNull(scan.levels.integrated)
            check(abs(scan.frames.toDouble()/scan.spec.rate-6.0)<0.25)
            val gain=scan.levels.protectedGain(3.0,true)
            check(gain==3.0)
            val (_,out)=exportAudio(ctx,uri,scan,gain)
            val actual=checkNotNull(out.integrated)
            check(abs(actual-lufs-gain)<0.25 && db(out.truePeak)<=-1.0)
            "PASS "+lufs+" -> "+actual+" LUFS"
        }
        finish(if(failed)0 else -1,report)
    }
}
