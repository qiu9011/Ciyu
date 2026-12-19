package io.github.qiu9011.ciyu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.kyant.taglib.TagLib
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.util.concurrent.ConcurrentHashMap

internal object LibraryIndex {
    data class Version(val uri: String, val modified: Long, val size: Long, val revision: Int)
    data class Tags(val lyrics: Boolean, val cover: Boolean)
    data class Artwork(val image: ImageBitmap?, val tags: Tags?)
    private data class Thumbnail(val image: ImageBitmap?, val bytes: Int)
    enum class Duplicate(val label: String) {
        Possible("可疑同曲"), Identical("相同文件")
    }

    private val tagsCache = LruCache<Version, Tags>(12_000)
    private val thumbnailCache = object : LruCache<Version, Thumbnail>(8 * 1024 * 1024) {
        override fun sizeOf(key: Version, value: Thumbnail): Int = value.bytes
    }
    private val hashCache = LruCache<Version, String>(2_000)
    private val artworkDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val artworkLocks = Array(32) { Mutex() }
    private val revisions = ConcurrentHashMap<String, Int>()
    @Volatile private var refreshRevision = 0
    private val invalidations = mutableIntStateOf(0)
    val revision get() = invalidations.intValue

    fun invalidate(uris: Collection<Uri>) {
        if (uris.isEmpty()) return
        val next = revision + 1
        uris.forEach { revisions[it.toString()] = next }
        invalidations.intValue = next
    }

    fun invalidateAll() {
        val next = revision + 1
        refreshRevision = next
        revisions.clear()
        invalidations.intValue = next
    }

    fun version(track: Track): Version {
        val uri = track.uri.toString()
        return Version(uri, track.modified, track.size, maxOf(revisions[uri] ?: 0, refreshRevision))
    }

    fun cachedArtwork(key: Version): Artwork =
        Artwork(thumbnailCache.get(key)?.image, tagsCache.get(key))

    suspend fun tags(context: Context, tracks: Sequence<Track>): Map<String, Tags> =
        withContext(artworkDispatcher) {
            buildMap {
                for (track in tracks) {
                    ensureActive()
                    val version = version(track)
                    val tags = tagsCache.get(version) ?: lockFor(version).withLock {
                        tagsCache.get(version) ?: load(context, track.uri, version, false)
                    }
                    if (tags != null) put(version.uri, tags)
                }
            }
        }

    suspend fun artwork(context: Context, uri: Uri, version: Version): Artwork {
        val cached = cachedArtwork(version)
        if (cached.tags != null && (cached.tags.cover == false || thumbnailCache.get(version) != null)) {
            return cached
        }
        return withContext(artworkDispatcher) {
            lockFor(version).withLock {
                val tags = tagsCache.get(version)
                if (tags == null || (tags.cover && thumbnailCache.get(version) == null)) {
                    load(context, uri, version, true)
                }
                cachedArtwork(version)
            }
        }
    }

    private fun lockFor(version: Version): Mutex =
        artworkLocks[(version.hashCode() and Int.MAX_VALUE) % artworkLocks.size]

    private fun load(context: Context, uri: Uri, key: Version, forThumbnail: Boolean): Tags? {
        return libraryAttempt {
            // TagLib owns the detached descriptor. The library needs no audio properties here.
            val fd = context.contentResolver.openFileDescriptor(uri, "r")?.detachFd()
                ?: return@libraryAttempt null
            val metadata = TagLib.getMetadata(fd, true) ?: return@libraryAttempt null
            val picture = (metadata.pictures.firstOrNull { it.pictureType == "Front Cover" }
                ?: metadata.pictures.firstOrNull())?.data?.takeIf { it.isNotEmpty() }
            val lyrics = metadata.propertyMap.any { (field, values) ->
                field in lyricsFields && values.any(String::isNotBlank)
            }
            Tags(lyrics, picture != null).also {
                if (forThumbnail && picture != null) {
                    val bitmap = decode(picture)
                    thumbnailCache.put(key, Thumbnail(bitmap?.asImageBitmap(), bitmap?.allocationByteCount ?: 256))
                }
                tagsCache.put(key, it)
            }
        }
    }

    suspend fun possibleDuplicates(tracks: List<Track>): Map<String, Duplicate> =
        withContext(Dispatchers.Default) {
            val firstByKey = HashMap<String, Track>()
            buildMap {
                for (track in tracks) {
                    coroutineContext.ensureActive()
                    val key = track.duplicateKey ?: continue
                    val first = firstByKey.putIfAbsent(key, track) ?: continue
                    put(first.uri.toString(), Duplicate.Possible)
                    put(track.uri.toString(), Duplicate.Possible)
                }
            }
        }

    suspend fun identicalFiles(context: Context, tracks: List<Track>): Map<String, Duplicate> =
        withContext(Dispatchers.IO) {
            val result = mutableMapOf<String, Duplicate>()
            val candidates = tracks.filter { it.size > 0 }.groupBy { it.size }.values
            for (group in candidates) {
                if (group.size < 2) continue
                val hashes = mutableMapOf<String, MutableList<Track>>()
                for (track in group) {
                    coroutineContext.ensureActive()
                    val key = version(track)
                    val hash = hashCache.get(key) ?: libraryAttempt {
                        context.fileHash(track.uri).toHexString()
                    }?.also { hashCache.put(key, it) }
                    if (hash != null) hashes.getOrPut(hash, ::mutableListOf).add(track)
                }
                hashes.values.filter { it.size > 1 }.forEach { matches ->
                    matches.forEach { result[it.uri.toString()] = Duplicate.Identical }
                }
            }
            result
        }

    private fun decode(data: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        if (options.outWidth !in 1..20000 || options.outHeight !in 1..20000) return null
        options.inJustDecodeBounds = false
        options.inPreferredConfig = Bitmap.Config.RGB_565
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 240) {
            options.inSampleSize *= 2
        }
        return BitmapFactory.decodeByteArray(data, 0, data.size, options)
    }

    private val lyricsFields = setOf("LYRICS", "UNSYNCEDLYRICS", "SYNCEDLYRICS")
}

private inline fun <T> libraryAttempt(action: () -> T): T? = try {
    action()
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    null
}
