package io.github.qiu9011.ciyu.lyrics

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import io.github.qiu9011.ciyu.Diagnostics
import kotlinx.coroutines.delay

/** Owned by one song screen, never serialized. */
class LyricSession {
    internal var selected by mutableIntStateOf(0)
    internal var whole by mutableStateOf(false)
    internal var resume = 0L
    internal var edit by mutableStateOf<LyricEdit?>(null)
    internal val editing get() = edit != null
    internal var song: String? = null
    internal var previous: String? = null
    internal var baseline by mutableStateOf("")
    internal val undo = ArrayDeque<String>()
    internal var canUndo by mutableStateOf(false)
    internal fun bind(uri: String, lyrics: String): Boolean {
        if (song == uri && previous == lyrics) return false
        val replacing = song != null
        clearUndo()
        edit = null
        song = uri
        baseline = lyrics
        previous = lyrics
        resume = 0L
        selected = 0
        whole = false
        return replacing
    }
    internal fun clearUndo() {
        undo.clear()
        canUndo = false
    }
    internal fun push(text: String) {
        undo.addLast(text)
        while (undo.size > 50 || undo.sumOf { it.length } > 2_000_000) undo.removeFirst()
        canUndo = undo.isNotEmpty()
    }
}

internal class LyricPlayer(context: Context) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val audioFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes).setOnAudioFocusChangeListener { if (it < 0) pause() }.build()
    private val player = MediaPlayer()
    var ready by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var duration by mutableLongStateOf(0)
        private set
    var position by mutableLongStateOf(0)
        private set
    var failure by mutableStateOf<String?>(null)
    var slow by mutableStateOf(false)
        private set
    private var pendingSeek = false
    private var released = false

    fun open(context: Context, uri: Uri, resume: () -> Long) {
        try {
            player.setAudioAttributes(attributes)
            player.setOnPreparedListener {
                if (!released) {
                    duration = it.duration.toLong().coerceAtLeast(0L)
                    ready = true
                    val target = resume()
                    if (target in 1 until duration) seek(target)
                }
            }
            player.setOnSeekCompleteListener { pendingSeek = false }
            player.setOnErrorListener { _, code, extra ->
                fail(IllegalStateException("MediaPlayer $code / $extra"))
                true
            }
            player.setOnCompletionListener {
                playing = false
                position = duration
                manager.abandonAudioFocusRequest(audioFocus)
            }
            player.setDataSource(context, uri)
            player.prepareAsync()
        } catch (e: Exception) { fail(e) }
    }

    private fun fail(e: Exception) {
        if (released) return
        ready = false
        playing = false
        failure = "无法试听，仍可手动编辑歌词"
        manager.abandonAudioFocusRequest(audioFocus)
        Diagnostics.report("歌词试听", e)
    }

    fun seek(ms: Long) {
        if (!ready) return
        try {
            position = ms.coerceIn(0, duration)
            pendingSeek = true
            player.seekTo(position, MediaPlayer.SEEK_CLOSEST)
        } catch (e: Exception) { fail(e) }
    }

    fun now(): Long {
        if (ready && !pendingSeek) try {
            position = player.currentPosition.toLong().coerceIn(0, duration)
        } catch (e: Exception) { fail(e) }
        return position
    }

    fun pause() {
        if (!ready || !playing) return
        try {
            player.pause()
            playing = false
            now()
            manager.abandonAudioFocusRequest(audioFocus)
        } catch (e: Exception) { fail(e) }
    }

    fun toggle() {
        if (!ready) return
        if (playing) return pause()
        try {
            if (manager.requestAudioFocus(audioFocus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                failure = "暂时无法获得音频焦点，请稍后重试"
                return
            }
            failure = null
            if (position >= duration) seek(0)
            player.start()
            playing = true
        } catch (e: Exception) { fail(e) }
    }

    fun speed() {
        if (!ready) return
        try {
            player.playbackParams = player.playbackParams.setSpeed(if (slow) 1f else 0.75f)
            if (!playing) player.pause()
            slow = !slow
        } catch (e: Exception) {
            failure = "当前解码器不支持变速"
            Diagnostics.report("歌词变速", e)
        }
    }

    fun close() {
        released = true
        manager.abandonAudioFocusRequest(audioFocus)
        player.release()
    }
}

@Composable
internal fun rememberLyricPlayer(uri: Uri, session: LyricSession): LyricPlayer {
    val context = LocalContext.current
    val player = remember(uri, context, session) { LyricPlayer(context) }
    DisposableEffect(player, session) {
        val owner = generateSequence(context) { ctx ->
            if (ctx is Activity) null else (ctx as? ContextWrapper)?.baseContext
        }.filterIsInstance<LifecycleOwner>().firstOrNull()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player.pause()
        }
        owner?.lifecycle?.addObserver(observer)
        player.open(context.applicationContext, uri) { session.resume.takeIf { session.song == uri.toString() } ?: 0 }
        onDispose {
            owner?.lifecycle?.removeObserver(observer)
            if (player.ready && session.song == uri.toString()) session.resume = player.now()
            player.close()
        }
    }
    LaunchedEffect(player, player.playing) {
        while (player.playing) {
            player.now()
            delay(70)
        }
    }
    return player
}
