package io.github.qiu9011.ciyu.audio

import java.util.Locale
import kotlin.math.*

internal fun db(amplitude: Double): Double = 20.0 * log10(amplitude)
internal fun amplitude(decibels: Double): Double = 10.0.pow(decibels / 20.0)

internal class Levels(
    val samplePeak: Double,
    val truePeak: Double,
    val blocks: DoubleArray,
) {
    val integrated: Double? = run {
        // BS.1770, absolute gate at −70 LUFS followed by the relative −10 LU gate.
        val threshold = 10.0.pow((-70.0 + 0.691) / 10.0)
        fun average(gate: Double): Double {
            var sum = 0.0
            var n = 0
            for (e in blocks) if (e > gate) {
                sum += e
                n++
            }
            return if (n == 0) 0.0 else sum / n
        }
        val gated = average(max(threshold, average(threshold) * 0.1))
        if (gated > 0) -0.691 + 10 * log10(gated) else null
    }

    fun peak(truePeakMode: Boolean) = if (truePeakMode) truePeak else samplePeak

    fun protectedGain(requested: Double, truePeakMode: Boolean): Double {
        require(requested.isFinite() && integrated != null) { "静音或有效片段不足 400 ms" }
        // Always round the ceiling down. The guard covers PCM16 rounding on export.
        val limit = floor((-1.01 - db(peak(truePeakMode))) * 100.0) / 100
        return min(limit, round(requested * 100.0) / 100)
    }

    fun tags(gain: Double, truePeakMode: Boolean, album: Boolean = false): Map<String, String> {
        val prefix = if (album) "REPLAYGAIN_ALBUM_" else "REPLAYGAIN_TRACK_"
        return mapOf(
            prefix + "GAIN" to String.format(Locale.US, "%+.2f dB", gain),
            prefix + "PEAK" to String.format(Locale.US, "%.8f", peak(truePeakMode)),
        )
    }

    companion object {
        fun album(tracks: Collection<Levels>): Levels {
            require(tracks.isNotEmpty())
            val all = DoubleArray(tracks.sumOf { it.blocks.size })
            var cursor = 0
            for (track in tracks) {
                track.blocks.copyInto(all, cursor)
                cursor += track.blocks.size
            }
            return Levels(tracks.maxOf { it.samplePeak }, tracks.maxOf { it.truePeak }, all)
        }
    }
}

// K weighting: high shelf followed by the RLB high pass, bilinear transformed
// for the actual sample rate. Coefficients as used in libebur128.
private class Filter(rate: Int, shelf: Boolean) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double
    private var d1 = 0.0
    private var d2 = 0.0
    init {
        val k = tan(PI * (if (shelf) 1681.974450955533 else 38.13547087602444) / rate)
        val q = if (shelf) 0.7071752369554196 else 0.5003270373238773
        val d = 1 + k/q + k*k
        a1 = 2 * (k*k - 1) / d
        a2 = (1 - k/q + k*k) / d
        val vh = amplitude(3.999843853973347)
        val vb = vh.pow(0.4996667741545416)
        b0 = if (shelf) (vh + vb*k/q + k*k) / d else 1.0
        b1 = if (shelf) 2*(k*k - vh) / d else -2.0
        b2 = if (shelf) (vh - vb*k/q + k*k) / d else 1.0
    }

    fun process(v: Double): Double {
        val y = b0*v + d1
        d1 = b1*v - a1*y + d2
        d2 = b2*v - a2*y
        return y
    }
}

// Three fractional phases plus the actual samples form a 4x peak estimate.
// Duplicate the ring for a contiguous inner loop without allocations.
private class Peak {
    private val samples = DoubleArray(32)
    private var index = 0
    var maxAbs = 0.0
    fun add(value: Double) {
        index = (index - 1) and 15
        samples[index] = value
        samples[index + 16] = value
        var p1 = 0.0
        var p2 = 0.0
        var p3 = 0.0
        for (j in 0 until 16) {
            val sample = samples[index + j]
            p1 += sample * quarter[j]
            p2 += sample * half[j]
            p3 += sample * quarter[15-j]
        }
        maxAbs = max(maxAbs, max(abs(p1), max(abs(p2), abs(p3))))
    }
    private companion object {
        fun coefficients(phase: Double): DoubleArray {
            val h = DoubleArray(16) {
                val t = it - 7.0 - phase
                sin(PI*t)/(PI*t) * (0.5 + 0.5*cos(PI*t/8))
            }
            val sum = h.sum()
            for (i in h.indices) h[i] /= sum
            return h
        }
        val quarter = coefficients(0.25)
        val half = coefficients(0.5)
    }
}

/** Mono/stereo, interleaved samples in nominal ±1. */
internal class Meter(val rate: Int, val channels: Int) {
    init {
        require(rate in 8000..384000 && channels in 1..2) { "目前支持单声道和立体声" }
    }
    private val highs = Array(channels) { Filter(rate, true) }
    private val lows = Array(channels) { Filter(rate, false) }
    private val peaks = Array(channels) { Peak() }
    private var maxSample = 0.0
    private val energies = DoubleArray(4)
    private val counts = IntArray(4)
    private var slots = 0
    private var frames = 0L
    private var endFrame = (rate + 5L) / 10
    private val windows = ArrayList<Double>()

    fun add(pcm: FloatArray, count: Int = pcm.size) {
        require(count in 0..pcm.size && count % channels == 0)
        var i = 0
        while (i < count) {
            val slot = slots and 3
            for (c in 0 until channels) {
                val x = pcm[i++].toDouble()
                require(x.isFinite()) { "音频包含无效样本" }
                maxSample = max(maxSample, abs(x))
                peaks[c].add(x)
                val y = lows[c].process(highs[c].process(x))
                energies[slot] += y * y
            }
            counts[slot]++
            frames++
            if (frames == endFrame) {
                slots++
                if (slots >= 4) windows.add(energies.sum() / counts.sum())
                energies[slots and 3] = 0.0
                counts[slots and 3] = 0
                endFrame = ((slots + 1L) * rate + 5L) / 10
            }
        }
    }

    fun finish(): Levels {
        for (p in peaks) repeat(16) { p.add(0.0) }
        return Levels(maxSample, max(maxSample, peaks.maxOf { it.maxAbs }), windows.toDoubleArray())
    }
}
