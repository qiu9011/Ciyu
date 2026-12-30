package io.github.qiu9011.ciyu

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.qiu9011.ciyu.search.CatalogDns
import kotlinx.coroutines.*
import java.io.File

/** Single-track editor for external players. Each launch owns its result. */
class SongDetailActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val uri = intent.data ?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
        if (intent.action !in setOf(Intent.ACTION_EDIT, Intent.ACTION_VIEW, "com.lonx.lyrico.action.EDIT_TAG")
            || uri == null || uri.scheme !in setOf("content", "file") || uri.authority == packageName
            || intent.type?.let { !it.startsWith("audio/") && it != "application/ogg" } == true) {
            tell("请从播放器打开一首本地歌曲")
            finish()
            return
        }
        enableEdgeToEdge()
        Diagnostics.initialize(applicationContext)
        CatalogDns.init(applicationContext)
        setContent { Ciyu { ExternalSong(uri) } }
    }

    // Legacy file links can only address indexed, shared audio. Never open arbitrary paths.
    private fun audioUri(original: Uri): Uri {
        if (original.scheme == "content") return original
        require(intent.action == Intent.ACTION_VIEW && original.authority.isNullOrEmpty())
        val path = File(requireNotNull(original.path)).canonicalPath
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        return contentResolver.query(collection, arrayOf("_id"), "_data=?", arrayOf(path), null)!!.use {
            require(it.moveToFirst())
            android.content.ContentUris.withAppendedId(collection, it.getLong(0))
        }
    }

    @Composable private fun ExternalSong(original: Uri) {
        var track by remember { mutableStateOf<Track?>(null) }
        var failed by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) attempt++ else failed = true
        }
        LaunchedEffect(attempt) {
            failed = false
            try {
                track = withContext(Dispatchers.IO) {
                    val uri = audioUri(original)
                    require(!uri.authority.isNullOrBlank())
                    if (uri.authority != "media") {
                        require(checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED)
                    }
                    contentResolver.openFileDescriptor(uri, "r")!!.use {
                        Os.lseek(it.fileDescriptor, 0, OsConstants.SEEK_SET)
                    }
                    val item = openTrack(uri)
                    require(item.ext in setOf("mp3","m4a","flac","aac","ogg","opus","oga","wav","ape","wma"))
                    require(item.duration > 0 || readTags(uri, false).duration > 0)
                    item
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (attempt == 0 && (original.authority == "media" || original.scheme == "file")
                    && !Environment.isExternalStorageManager() && checkSelfPermission(audioPermission) != PackageManager.PERMISSION_GRANTED)
                    permission.launch(audioPermission)
                else failed = true
            }
        }
        val song = track
        if (song != null) {
            Editor(song, listOf(song), { finish() }, { changed ->
                LibraryIndex.invalidate(changed.map { it.uri })
                setResult(RESULT_OK, Intent().setData(original))
                finish()
            })
        } else if (failed) {
            CiyuDialog(onDismissRequest = { finish() }, title = { Text("无法打开歌曲") },
                text = { Text("请确认这是支持编辑的本地音频，并允许播放器共享文件。媒体库歌曲需要音频读取权限。") },
                confirmButton = { TextButton({ attempt++ }) { Text("重试") } },
                dismissButton = { TextButton({ finish() }) { Text("返回播放器") } })
        } else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}
