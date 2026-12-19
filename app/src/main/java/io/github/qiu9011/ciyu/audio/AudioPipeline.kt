package io.github.qiu9011.ciyu.audio

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import io.github.qiu9011.ciyu.copyWavMetadata
import io.github.qiu9011.ciyu.fileHash
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal data class AudioSpec(val rate: Int, val channels: Int) {
    init {
        require(channels in 1..2 && rate in 8000..384000) { "仅支持单声道或立体声音乐" }
    }
}

internal data class Scan(val spec: AudioSpec, val levels: Levels, val frames: Long)

private fun MediaFormat.value(key: String, fallback: Int) =
    if (containsKey(key)) getInteger(key) else fallback

/** Streams interleaved frames to the consumer. False stops decoding (preview). */
private suspend fun decode(
    context: Context,
    uri: Uri,
    consume: (AudioSpec, FloatArray, Int) -> Boolean,
) {
    val job = currentCoroutineContext()
    val extractor = MediaExtractor()
    var pcm = FloatArray(8192)
    var spec: AudioSpec? = null
    var encoding = AudioFormat.ENCODING_PCM_16BIT
    fun format(f: MediaFormat) {
        val now = AudioSpec(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        check(spec == null || spec == now) { "音频中途改变了采样率或声道" }
        spec = now
        encoding = f.value(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
    }
    fun deliver(buffer: ByteBuffer): Boolean {
        val info = checkNotNull(spec)
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        val width = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_8BIT -> 1
            else -> error("不支持的 PCM 采样类型")
        }
        check(buffer.remaining() % (width * info.channels) == 0) { "音频帧不完整" }
        val n = buffer.remaining() / width
        if (pcm.size < n) pcm = FloatArray(n)
        when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> for (i in 0 until n) pcm[i] = buffer.short / 32768f
            AudioFormat.ENCODING_PCM_FLOAT -> buffer.asFloatBuffer().get(pcm, 0, n)
            AudioFormat.ENCODING_PCM_8BIT -> for (i in 0 until n) pcm[i] = ((buffer.get().toInt() and 255) - 128) / 128f
            AudioFormat.ENCODING_PCM_32BIT -> for (i in 0 until n) pcm[i] = buffer.int / 2147483648f
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> for (i in 0 until n) {
                val low = buffer.short.toInt() and 65535
                pcm[i] = ((buffer.get().toInt() shl 16) or low) / 8388608f
            }
        }
        return n == 0 || consume(info, pcm, n)
    }
    try {
        extractor.setDataSource(context, uri, null)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: error("找不到可解码的音轨")
        val input = extractor.getTrackFormat(track)
        val mime = checkNotNull(input.getString(MediaFormat.KEY_MIME))
        extractor.selectTrack(track)
        if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
            format(input)
            val buffer = ByteBuffer.allocateDirect(input.value(MediaFormat.KEY_MAX_INPUT_SIZE, 65536).coerceIn(65536, 2_097_152))
            while (true) {
                job.ensureActive()
                buffer.clear()
                val n = extractor.readSampleData(buffer, 0)
                if (n < 0) break
                buffer.position(0).limit(n)
                if (!deliver(buffer) || !extractor.advance()) break
            }
            return
        }
        val codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(input, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var fed = false
            var lastProgress = System.nanoTime()
            while (true) {
                job.ensureActive()
                check(System.nanoTime() - lastProgress < 20_000_000_000L) { "解码超时" }
                if (!fed) {
                    val index = codec.dequeueInputBuffer(2000)
                    if (index >= 0) {
                        val b = checkNotNull(codec.getInputBuffer(index))
                        val n = extractor.readSampleData(b, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fed = true
                        } else {
                            codec.queueInputBuffer(index, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, if (fed) 10000 else 1000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format(codec.outputFormat)
                if (index < 0) continue
                try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        if (spec == null) format(codec.outputFormat)
                        val b = checkNotNull(codec.getOutputBuffer(index))
                        b.position(info.offset).limit(info.offset + info.size)
                        if (!deliver(b)) break
                        lastProgress = System.nanoTime()
                    }
                } finally {
                    codec.releaseOutputBuffer(index, false)
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } finally {
            codec.release()
        }
    } finally {
        extractor.release()
    }
}

internal suspend fun scanAudio(context: Context, uri: Uri): Scan {
    var meter: Meter? = null
    var samples = 0L
    decode(context, uri) { info, pcm, n ->
        val m = meter ?: Meter(info.rate, info.channels).also { meter = it }
        m.add(pcm, n)
        samples += n
        true
    }
    val m = checkNotNull(meter) { "没有可测量的音频数据" }
    return Scan(AudioSpec(m.rate, m.channels), m.finish(), samples / m.channels)
}

// Blocking IO belongs on Dispatchers.IO. Generated PCM stays off the main thread.
internal suspend fun preview(context: Context, uri: Uri, gain: () -> Double) {
    var output: AudioTrack? = null
    var rendered = 0L
    val job = currentCoroutineContext()
    try {
        decode(context, uri) { spec, samples, n ->
            val player = output ?: run {
                val mask = if (spec.channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
                val size = AudioTrack.getMinBufferSize(spec.rate, mask, AudioFormat.ENCODING_PCM_FLOAT)
                require(size > 0) { "设备不支持此格式的试听" }
                AudioTrack.Builder()
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(spec.rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(mask).build())
                    .setBufferSizeInBytes(size * 2).build().also { output = it; it.play() }
            }
            val factor = amplitude(gain()).toFloat()
            val count = minOf(n.toLong(), (spec.rate * 20L - rendered) * spec.channels).toInt()
            for (i in 0 until count) samples[i] = (samples[i] * factor).coerceIn(-1f, 1f)
            var sent = 0
            while (sent < count) {
                job.ensureActive()
                val wrote = player.write(samples, sent, count - sent, AudioTrack.WRITE_BLOCKING)
                check(wrote > 0) { "试听设备无法写入" }
                sent += wrote
            }
            rendered += count / spec.channels
            rendered < spec.rate * 20L
        }
        val player = output ?: error("没有可试听的数据")
        val deadline = System.nanoTime() + 1_000_000_000L
        while (player.playbackHeadPosition < rendered && System.nanoTime() < deadline) {
            kotlinx.coroutines.delay(20)
        }
    } finally {
        output?.release()
    }
}

internal fun wavHeader(spec: AudioSpec, frames: Long): ByteArray {
    val stride = spec.channels * 2
    require(frames in 1..(0xffffffffL - 36) / stride) { "输出超过 WAV 大小限制" }
    val length = (frames * stride).toInt()
    return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(length + 36); put("WAVEfmt ".toByteArray())
        putInt(16); putShort(1); putShort(spec.channels.toShort()); putInt(spec.rate)
        putInt(spec.rate * stride); putShort(stride.toShort()); putShort(16)
        put("data".toByteArray()); putInt(length)
    }.array()
}

/** Publish only a complete, re-measured WAV. Never reopen the original for writing. */
internal suspend fun exportAudio(
    context: Context, uri: Uri, analysis: Scan, gain: Double,
    includeTags: Boolean = true, expectedDigest: ByteArray? = null,
): Pair<String, Levels> {
    val spec = analysis.spec
    val header = wavHeader(spec, analysis.frames)
    val factor = amplitude(gain)
    val resolver = context.contentResolver
    val name = "调响_${System.currentTimeMillis()}.wav"
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/词屿/")
        put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val dest = checkNotNull(resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)) { "无法创建输出文件" }
    var published = false
    try {
        var frames = 0L
        var bytes = ByteArray(16384)
        checkNotNull(resolver.openOutputStream(dest)).buffered(131072).use { out ->
            out.write(header)
            decode(context, uri) { fmt, pcm, n ->
                check(spec == fmt) { "音频已变化，请重新测量" }
                if (bytes.size < n*2) bytes = ByteArray(n*2)
                for (i in 0 until n) {
                    val value = (pcm[i] * factor * 32768).roundToInt()
                    check(value in -32768..32767) { "输出出现削波，请降低增益" }
                    bytes[i*2] = value.toByte()
                    bytes[i*2+1] = (value shr 8).toByte()
                }
                out.write(bytes, 0, n*2)
                frames += n / spec.channels
                true
            }
        }
        check(frames == analysis.frames) { "文件长度已改变，请重新测量" }
        currentCoroutineContext().ensureActive()
        if (includeTags) context.copyWavMetadata(uri, dest)
        check(expectedDigest == null || context.fileHash(uri).contentEquals(expectedDigest)) {
            "文件已更改，请重新测量"
        }
        val verified = scanAudio(context, dest)
        check(verified.frames == frames && verified.spec == spec) { "WAV 音频长度校验失败" }
        check(db(verified.levels.truePeak) <= -1.0) { "输出真峰值过高，请降低增益" }
        currentCoroutineContext().ensureActive()
        val update = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        check(resolver.update(dest, update, null, null) > 0) { "媒体库提交失败" }
        published = true
        return name to verified.levels
    } finally {
        if (!published) runCatching { resolver.delete(dest, null, null) }
            .onFailure { Log.w("Ciyu", "Temporary output cleanup failed") }
    }
}
