package io.github.qiu9011.ciyu

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.kyant.taglib.Metadata
import com.kyant.taglib.Picture
import com.kyant.taglib.TagLib
import java.io.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Tags(val raw: Metadata,val duration:Long) {
    val text=raw.propertyMap.mapValues{it.value.joinToString(" / ")}
    val cover=raw.pictures.firstOrNull{it.pictureType=="Front Cover"} ?: raw.pictures.firstOrNull()
}

// TagLib owns the detached descriptor. Reopen for each operation since the native stream seeks.
private fun Context.fd(uri:Uri,write:Boolean=false)=
    contentResolver.openFileDescriptor(uri,if(write)"rw" else "r")?.detachFd()?:error("无法打开文件")
fun Context.readTags(uri:Uri,pictures:Boolean=true):Tags {
    val m=TagLib.getMetadata(fd(uri),pictures)?:error("无法读取此格式的标签")
    return Tags(m,TagLib.getAudioProperties(fd(uri))?.length?.toLong()?:0)
}
fun Context.coverData(uri:Uri)=TagLib.getFrontCover(fd(uri))?.data

// The destination is a new, still unpublished WAV. Never copy the source's
// ReplayGain values since the gain has already been applied to the samples.
internal fun Context.copyWavMetadata(source: Uri, pending: Uri) {
    val tags = readTags(source)
    val keys = setOf("TITLE", "ARTIST", "ALBUM", "ALBUMARTIST", "DATE", "TRACKNUMBER",
        "DISCNUMBER", "COMPOSER", "GENRE", "LANGUAGE", "LYRICS", "COMMENT", "LYRICIST")
    val values = HashMap(tags.raw.propertyMap.filterKeys { it in keys })
    val art = tags.cover
    val retry = "复制标签或封面失败，可取消勾选后仅导出音频"
    if (values.isNotEmpty()) check(TagLib.savePropertyMap(fd(pending, true), values)) { retry }
    if (art != null) check(TagLib.savePictures(fd(pending, true), arrayOf(art))) { retry }
    val verified = readTags(pending)
    check(values.all { (k, v) -> verified.raw.propertyMap[k]?.contentEquals(v) == true }) { retry }
    if (art != null) check(verified.cover?.data?.contentEquals(art.data) == true) { retry }
}
fun imageType(data:ByteArray):String {
    val o=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(data,0,data.size,o)
    require(o.outWidth in 1..20000 && o.outHeight in 1..20000){"无效封面尺寸"}
    return o.outMimeType?:error("无法识别图片")
}
fun Context.readImage(uri:Uri):ByteArray {
    val limit=20*1024*1024
    val bytes=contentResolver.openInputStream(uri)!!.use { input ->
        val out=ByteArrayOutputStream()
        val buf=ByteArray(32768)
        while(true){val n=input.read(buf);if(n<0)break
            require(out.size()+n<=limit){"图片超过 20 MB"};out.write(buf,0,n)}
        out.toByteArray()
    }
    require(imageType(bytes) in setOf("image/jpeg","image/png")){"请选择 JPEG 或 PNG 图片"}
    return bytes
}
private fun InputStream.digest():ByteArray=use {
    val hash=MessageDigest.getInstance("SHA-256")
    val buf=ByteArray(128*1024)
    while(true){val n=read(buf);if(n<0)break;hash.update(buf,0,n)}
    hash.digest()
}
fun Context.fileHash(uri:Uri)=contentResolver.openInputStream(uri)!!.digest()

// Compare the compressed audio packets, excluding container metadata and embedded images.
private fun payload(file:File):ByteArray {
    val ex=MediaExtractor()
    try{
        ex.setDataSource(file.path)
        val tracks=(0 until ex.trackCount).filter{ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true}
        check(tracks.size==1){"无法校验音轨，保留原件"}
        ex.selectTrack(tracks.single())
        val digest=MessageDigest.getInstance("SHA-256")
        val bytes=ByteBuffer.allocate(1024*1024)
        var count=0
        // An AAC priming packet can have a negative timestamp in an MP4 edit list.
        while(ex.sampleTrackIndex>=0){
            check(ex.sampleSize<=bytes.capacity()){"音频分包过大"}
            bytes.clear()
            val n=ex.readSampleData(bytes,0)
            check(n>=0)
            bytes.position(0);bytes.limit(n);digest.update(bytes)
            count++
            if(!ex.advance())break
        }
        check(count>0){"空音轨"}
        return digest.digest()
    }finally{ex.release()}
}

private fun Context.replace(uri:Uri,file:File){
    // Some player providers support rw only. Truncate after a successful open and seek.
    val pfd=contentResolver.openFileDescriptor(uri,"rw")?:error("文件不可写")
    ParcelFileDescriptor.AutoCloseOutputStream(pfd).use{out ->
        out.channel.position(0)
        out.channel.truncate(0)
        file.inputStream().use{it.copyTo(out,128*1024)}
        out.flush()
        out.fd.sync()
    }
    check(fileHash(uri).contentEquals(file.inputStream().digest())){"写入后校验失败"}
}
private val commitLock=Mutex()
private fun Context.staging()=File(noBackupFilesDir,"pending").apply{mkdirs()}
private fun Context.recovery()=getSharedPreferences("pending",0)
private fun Context.cleanup(){
    staging().listFiles()?.filter{it.isFile}?.forEach{it.delete()}
    recovery().edit().clear().commit()
}
suspend fun Context.pendingFile():File?=commitLock.withLock{
    if(!recovery().contains("target")){cleanup();return@withLock null}
    staging().listFiles()?.firstOrNull{it.name.startsWith("original.")}
}
suspend fun Context.exportRecovery(destination:Uri)=commitLock.withLock{
    val backup=staging().listFiles()!!.first{it.name.startsWith("original.")}
    replace(destination,backup)
    cleanup()
}

suspend fun Context.writeTags(t:Track,expected:Tags,updates:Map<String,String>,cover:ByteArray?,remove:Boolean=false,destination:Uri?=null,expectedDigest:ByteArray?=null)=commitLock.withLock{
    check(!recovery().contains("target")){"请先导出上次中断的原文件"}
    require(t.ext in setOf("mp3","m4a","flac","aac","ogg","opus","oga","wav","ape","wma")){"该容器暂不支持安全写入"}
    check(staging().usableSpace>t.size*2+(cover?.size?:0)+8_388_608){"空间不足，无法安全保存"}
    val original=File(staging(),"original."+t.ext)
    val work=File(staging(),"edited."+t.ext)
    try{
        contentResolver.openInputStream(t.uri)!!.use{input->original.outputStream().use{input.copyTo(it,131072);it.fd.sync()}}
        val originalHash=original.inputStream().digest()
        check(expectedDigest==null||expectedDigest.contentEquals(originalHash)){"文件内容已变化，请重新打开"}
        val source=readTags(Uri.fromFile(original))
        check(source.text==expected.text&&source.raw.pictures.contentEquals(expected.raw.pictures)){"原文件已改变，请重新打开"}
        val changed=updates.filter{(k,v)->v!=source.text[k].orEmpty()}
        original.copyTo(work,overwrite=true)
        val out=Uri.fromFile(work)
        val map=HashMap(source.raw.propertyMap)
        changed.forEach{(k,v)->if(v.isBlank())map.remove(k)else map[k]=arrayOf(v)}
        if(changed.isNotEmpty())check(TagLib.savePropertyMap(fd(out,true),map)){"该格式未能写入标签"}
        val pictures=source.raw.pictures.toMutableList()
        if(cover!=null||remove){
            source.cover?.let{pictures.remove(it)}
            if(cover!=null)pictures.add(0,Picture(cover,"","Front Cover",imageType(cover)))
            check(TagLib.savePictures(fd(out,true),pictures.toTypedArray())){"该格式未能写入封面"}
            if(t.ext=="m4a"&&pictures.isEmpty()) removeEmptyArtworkBox(work)
        }
        val result=readTags(out)
        for((k,v)in map)check(result.raw.propertyMap[k]?.contentEquals(v)==true){"格式未能保留 "+(fields[k]?:k)+"，请取消此字段或另存"}
        for(k in changed.keys-map.keys)check(result.text[k].isNullOrEmpty()){"无法清空 "+(fields[k]?:k)}
        check(result.raw.pictures.size==pictures.size && pictures.all{pic->result.raw.pictures.any{it.data.contentEquals(pic.data)}}){"封面校验失败"}
        check(payload(original).contentEquals(payload(work))){"音轨校验失败，已停止写入"}
        check(fileHash(t.uri).contentEquals(originalHash)){"文件已被其他程序修改"}
        if(destination!=null){
            check(destination!=t.uri){"请为副本选择新文件"}
            replace(destination,work)
            return@withLock result
        }
        contentResolver.openFileDescriptor(t.uri,"rw")?.close()?:error("没有写权限")
        check(recovery().edit().putString("target",t.uri.toString()).commit())
        try{
            replace(t.uri,work)
            cleanup()
        }catch(e:Exception){
            try{replace(t.uri,original);cleanup()}catch(second:Exception){
                Diagnostics.report("回滚",second)
                error("写入中断，原件已暂存。请从设置导出")
            }
            throw e
        }
        result
    }finally{
        work.delete()
        if(!recovery().contains("target"))original.delete()
    }
}
