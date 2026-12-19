package io.github.qiu9011.ciyu.search

import android.util.Xml
import io.github.qiu9011.ciyu.lyrics.displayTime
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import kotlin.math.roundToLong

private const val amllApi = "https://api.amll.dev/v1/lyrics"

internal suspend fun amllSearch(q: String, backup: Boolean):List<Song> {
    val parts = q.split(Regex("""\s+[-–—]\s+"""),limit=2).let {
        if (it.size==2) it else q.split(Regex("""\s+"""),limit=2)
    }
    val title=parts.last()
    val artist=parts.first().takeIf { parts.size==2 }.orEmpty()
    val address=when {
        !backup && artist.isNotBlank() -> url("$amllApi/search","musicName" to title,"artistName" to artist)
        !backup -> url("$amllApi/search","musicName" to q)
        else -> url("$amllApi/search","musicName" to title,"page" to "1","pageSize" to "30")
    }
    val rows=json(address).getJSONObject("data").rows("items")
    return rows.map { item ->
        fun names(key: String):List<String> {
            val arr = item.optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
        }
        Song(Provider.AMLL,item.str("id"),names("musicNames").firstOrNull() ?: item.str("musicName","title"),
            names("artistNames").joinToString(" / "),names("albumNames").firstOrNull().orEmpty(),0,
            altId=names("authorUsernames").joinToString(" / "))
    }.sortedByDescending { artist.isNotEmpty() && it.artist.contains(artist,true) }
}

internal suspend fun amllLyrics(song:Song):Lyrics {
    require(song.id.matches(Regex("[0-9]{1,20}")))
    val source=json(url("$amllApi/get","id" to song.id,"format" to "ttml")).obj("data").str("lyrics")
    return parseAmll(source)
}

internal fun ttmlMs(clock:String?):Long? {
    if(clock.isNullOrBlank()) return null
    val fields=clock.removeSuffix("s").split(':')
    if (fields.size !in 1..3) return null
    var seconds=0.0
    for(part in fields){
        val n=part.toDoubleOrNull()?:return null
        if(!n.isFinite() || n < 0) return null
        seconds=seconds*60+n
    }
    if (seconds>=86400) return null
    return (seconds*1000).roundToLong()
}

// Preserve the original word timings. Keep translation/romanization separate
// so that the editor can apply just the languages the user selects.
internal fun parseAmll(source:String):Lyrics {
    if(source.isEmpty() || source.contains("<!DOCTYPE",true)) throw RemoteIssue("歌词格式异常")
    val xml=Xml.newPullParser()
    xml.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
    xml.setInput(StringReader(source))
    val output=List(3) { mutableListOf<String>() }
    var buffers=List(3){StringBuilder()}
    var start:Long?=null
    var inside=false
    val roles=ArrayDeque<Int>()
    fun attr(key:String)=(0 until xml.attributeCount).firstOrNull{xml.getAttributeName(it)==key}?.let { xml.getAttributeValue(it) }
    while(xml.next()!=XmlPullParser.END_DOCUMENT) {
        when(xml.eventType) {
            XmlPullParser.START_TAG -> when {
                xml.name=="p" -> {
                    start=ttmlMs(attr("begin"))
                    inside=true
                    roles.clear()
                    buffers=List(3){StringBuilder()}
                }
                inside && xml.name=="span" -> {
                    val role=when(attr("role")){
                        "x-translation" -> 1
                        "x-roman","x-romanization" -> 2
                        "x-bg" -> -1
                        else -> roles.lastOrNull()?:0
                    }
                    roles.addLast(role)
                    val ms=ttmlMs(attr("begin"))
                    if(role==0 && ms!=null) {
                        if(start==null) start=ms
                        buffers[0].append("<").append(displayTime(ms)).append(">")
                    }
                }
            }
            XmlPullParser.TEXT -> if(inside) {
                val role=roles.lastOrNull()?:0
                if(role>=0) buffers[role].append(xml.text)
            }
            XmlPullParser.END_TAG -> if(inside) when(xml.name) {
                "span" -> roles.removeLastOrNull()
                "p" -> {
                    val prefix=start?.let { "["+displayTime(it)+"]" }.orEmpty()
                    for(i in buffers.indices) {
                        val text=buffers[i].toString().trim()
                        if(text.isNotEmpty()) output[i].add(prefix+text)
                    }
                    inside=false
                }
            }
        }
    }
    val tracks=output.map { it.joinToString("\n") }
    return Lyrics(tracks[0],tracks[1],tracks[2])
}
