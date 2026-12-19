package io.github.qiu9011.ciyu

import android.content.*
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

data class Track(
    val uri: Uri,val name:String,val title:String="",val artist:String="",val album:String="",
    val folder:String="",val duration:Long=0,val modified:Long=0,val added:Long=0,val size:Long=0,
    val albumId:Long=0
) {
    val base get()=name.substringBeforeLast('.')
    val ext get()=name.substringAfterLast('.').lowercase()
    val display get()=title.ifBlank {base}
    val duplicateKey get()=normalizedKey(title,artist,duration)
}
private val audioTypes=setOf("mp3","flac","m4a","aac","ogg","oga","opus","wav","ape","mp4","wma","alac")
fun Context.mediaTracks():List<Track> {
    val uri=MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val projection=arrayOf("_id","_display_name","title","artist","album","relative_path","duration","date_modified","date_added","_size","album_id")
    val result=mutableListOf<Track>()
    contentResolver.query(uri,projection,"is_pending=0 AND is_trashed=0",null,null)?.use { c ->
        while(c.moveToNext()){
            fun s(i:Int)=c.getString(i).orEmpty().takeUnless{it=="<unknown>"}.orEmpty()
            result+=Track(ContentUris.withAppendedId(uri,c.getLong(0)),s(1),s(2),s(3),s(4),s(5),c.getLong(6),c.getLong(7),c.getLong(8),c.getLong(9),c.getLong(10))
        }
    }
    return result
}
fun Context.openTrack(uri:Uri):Track{
    val f=DocumentFile.fromSingleUri(this,uri)
    val name=f?.name?:uri.lastPathSegment.orEmpty()
    val m=runCatching{readTags(uri,false)}.getOrNull()
    return Track(uri,name,m?.text?.get("TITLE").orEmpty(),m?.text?.get("ARTIST").orEmpty(),
        m?.text?.get("ALBUM").orEmpty(),"手动选择",m?.duration?:0,(f?.lastModified()?:0)/1000,
        System.currentTimeMillis()/1000,f?.length()?:0)
}
suspend fun Context.treeTracks(uri: Uri): List<Track> {
    val tree = DocumentFile.fromTreeUri(this, uri) ?: error("无法读取目录")
    val files = mutableListOf<Track>()
    val queue = ArrayDeque<Pair<String, String>>()
    queue.add(DocumentsContract.getDocumentId(tree.uri) to (tree.name.orEmpty() + "/"))
    val seen = hashSetOf<String>()
    val added = System.currentTimeMillis() / 1000
    val columns = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        DocumentsContract.Document.COLUMN_SIZE
    )
    while (queue.isNotEmpty()) {
        coroutineContext.ensureActive()
        val (id, path) = queue.removeFirst()
        if (!seen.add(id)) continue
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, id)
        contentResolver.query(children, columns, null, null, null)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val typeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val modifiedColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            val sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            while (cursor.moveToNext()) {
                coroutineContext.ensureActive()
                val childId = cursor.getString(idColumn) ?: continue
                val name = cursor.getString(nameColumn) ?: continue
                if (cursor.getString(typeColumn) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    queue.add(childId to (path + name + "/"))
                } else if (name.substringAfterLast('.').lowercase(Locale.ROOT) in audioTypes) {
                    files += Track(
                        DocumentsContract.buildDocumentUriUsingTree(uri, childId), name,
                        folder = path, modified = if (modifiedColumn >= 0) cursor.getLong(modifiedColumn) / 1000 else 0,
                        added = added, size = if (sizeColumn >= 0) cursor.getLong(sizeColumn) else 0
                    )
                }
            }
        }
    }
    return files
}
internal data class RenameDestination(val directory: String, val name: String)

@Suppress("DEPRECATION")
internal fun Context.checkRenameDestination(track: Track, name: String): RenameDestination {
    require(name.substringAfterLast('.', "") == track.name.substringAfterLast('.', "") &&
        name.substringBeforeLast('.').isNotBlank() && !name.startsWith('.') &&
        name.none { it.code < 32 || it in "/\\:*?\"<>|" }) { "无效文件名或扩展名" }
    require(!track.name.equals(name, ignoreCase = true)) { "暂不支持只修改字母大小写" }
    val uri = track.uri
    val target = name.lowercase(Locale.ROOT)
    if (uri.authority == MediaStore.AUTHORITY) {
        val directory = contentResolver.query(
            uri, arrayOf("_display_name", "relative_path", "volume_name", "_data"), null, null, null,
        )?.use { cursor ->
            check(cursor.moveToFirst() && cursor.getString(0) == track.name && cursor.getString(1) == track.folder) {
                "文件已移动或更名，请刷新曲库"
            }
            val volume = cursor.getString(2) ?: error("无法确认文件所在存储卷")
            val physicalParent = cursor.getString(3)?.let { File(it).parentFile }
            // Include visible, unindexed files when Android grants directory access.
            check(physicalParent?.list()?.none { it.equals(name, ignoreCase = true) } != false) {
                "同名文件已存在"
            }
            volume
        } ?: error("无法确认文件所在目录")
        val collision = contentResolver.query(
            MediaStore.Files.getContentUri(directory), arrayOf("_id"),
            "relative_path=? AND _display_name=? COLLATE NOCASE", arrayOf(track.folder, name), null,
        )?.use { it.moveToFirst() }
        check(collision != null) { "无法确认文件名是否可用" }
        check(!collision) { "同名文件已存在" }
        return RenameDestination("media/$directory/${track.folder}", target)
    }
    require(DocumentsContract.isTreeUri(uri) && DocumentsContract.isDocumentUri(this, uri)) {
        "请通过授权文件夹导入歌曲，以检查同名文件"
    }
    contentResolver.query(
        uri, arrayOf(OpenableColumns.DISPLAY_NAME, DocumentsContract.Document.COLUMN_FLAGS), null, null, null,
    )
        ?.use { cursor ->
            check(cursor.moveToFirst() && cursor.getString(0) == track.name) { "文件已移动或更名，请重新导入" }
            check(cursor.getInt(1) and DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0) {
                "该文件来源不支持重命名"
            }
        } ?: error("无法确认源文件")
    val parent = DocumentsContract.findDocumentPath(contentResolver, uri)?.path?.dropLast(1)?.lastOrNull()
        ?: error("无法确认文件所在目录")
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, parent)
    val collision = contentResolver.query(children, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
            while (cursor.moveToNext()) if (name.equals(cursor.getString(0), ignoreCase = true)) return@use true
            false
        } ?: error("无法确认文件名是否可用")
    check(!collision) { "同名文件已存在" }
    return RenameDestination("${uri.authority}/$parent", target)
}

fun Context.renameTrack(track: Track, name: String): Track {
    if (name == track.name) return track
    checkRenameDestination(track, name)
    val next = if (track.uri.authority == MediaStore.AUTHORITY) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }
        check(contentResolver.update(track.uri, values, null, null) == 1) { "重命名失败" }
        track.uri
    } else {
        DocumentsContract.renameDocument(contentResolver, track.uri, name) ?: error("重命名失败")
    }
    val actualName = contentResolver.query(next, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?: error("无法读取重命名后的文件名，请刷新曲库")
    return track.copy(uri = next, name = actualName)
}
