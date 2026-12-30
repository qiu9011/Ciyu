package io.github.qiu9011.ciyu

import java.util.Locale

val fields = linkedMapOf(
    "TITLE" to "标题", "ARTIST" to "艺术家", "ALBUMARTIST" to "专辑艺术家",
    "ALBUM" to "专辑", "DATE" to "日期", "LANGUAGE" to "语言", "GENRE" to "流派",
    "TRACKNUMBER" to "曲序", "DISCNUMBER" to "碟号", "COMPOSER" to "作曲",
    "LYRICIST" to "作词", "COMMENT" to "备注", "QQMUSIC_ID" to "QQ 音乐曲目 ID",
    "NETEASE_ID" to "网易云曲目 ID"
)
// Android ICU requires escaping the closing brace as well as the opening one.
private val renameField = Regex("""\{([A-Za-z][A-Za-z0-9_]*)\}""")

fun fileName(template: String, values: Map<String,String>, original: String): String {
    val body = renameField.replace(template) {
        val key=it.groupValues[1].uppercase(Locale.ROOT)
        values[key]?.takeIf(String::isNotBlank) ?: error("缺少 " + (fields[key] ?: key))
    }.map { if(it.code<32 || it in "/\\:*?\"<>|") '_' else it }.joinToString("").trim(' ','.')
    require(body.isNotBlank() && !body.contains('{') && !body.contains('}')) { "无效文件名" }
    val name = body+"."+original.substringAfterLast('.')
    require(name.toByteArray().size<=245) { "文件名过长" }
    return name
}
fun missingTags(current:Map<String,String>, candidate:Map<String,String>) =
    candidate.filter { (k,v) -> (k=="LYRICS" || (k in fields && !k.endsWith("_ID"))) &&
        current[k].isNullOrBlank() && v.isNotBlank() }

fun formatTime(ms:Long) = "%02d:%02d".format(Locale.ROOT,ms/60000,ms/1000%60)
fun normalizedKey(title:String,artist:String,ms:Long):String? {
    if(title.isBlank() || artist.isBlank() || artist=="<unknown>" || ms<=0) return null
    return (title.trim()+"|"+artist.trim()+"|"+ms/1000).lowercase(Locale.ROOT)
}
