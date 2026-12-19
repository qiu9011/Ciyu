package io.github.qiu9011.ciyu.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class MeterTest {
    private fun sine(rate: Int, channels: Int = 1, level: Double = 0.1): Levels {
        val block = FloatArray(rate * channels) { t ->
            (level * sin(2.0 * PI * 1000.0 * (t/channels) / rate)).toFloat()
        }
        val meter = Meter(rate, channels)
        repeat(3) { meter.add(block) }
        return meter.finish()
    }

    @Test fun sineMatchesEbuReference() {
        // ffmpeg -f lavfi -i "aevalsrc=0.1*sin(2*PI*1000*t):s=48000:d=3" -af ebur128=peak=true -f null -
        val mono = sine(48000)
        assertEquals(-23.0, mono.integrated!!, 0.06)
        assertEquals(-20.0, db(mono.samplePeak), 0.01)
        assertEquals(-20.0, db(mono.truePeak), 0.05)
        assertEquals(27, mono.blocks.size)
        assertEquals(-23.0, sine(44100).integrated!!, 0.1)
        assertEquals(3.0103, sine(48000, 2).integrated!! - mono.integrated, 0.001)
    }

    @Test fun quietAndShortFilesAreNotAmplified() {
        val m = Meter(48000, 1)
        m.add(FloatArray(144000))
        assertNull(m.finish().integrated)
        assertNull(sine(44100, level = 0.00001).integrated)
        val short = Meter(48000, 2)
        short.add(FloatArray(10000) { 0.1f })
        assertNull(short.finish().integrated)
    }

    @Test fun intersamplePeaksLimitGain() {
        val m = Meter(48000, 1)
        m.add(FloatArray(48000) { (0.8 * sin(it * PI/2 + PI/4)).toFloat() })
        val measured = m.finish()
        assertTrue(measured.truePeak >= 0.79)
        assertTrue(measured.samplePeak <= 0.57)
        assertTrue(measured.protectedGain(5.0, true) < measured.protectedGain(5.0, false))
        assertTrue(db(measured.truePeak) + measured.protectedGain(5.0, true) <= -1.0)
    }

    @Test fun albumUsesGatedEnergyNotMeanDecibels() {
        val song = sine(48000)
        val quiet = sine(48000, level = 0.005)
        val album = Levels.album(listOf(song, quiet))
        assertEquals(song.integrated!!, album.integrated!!, 0.001)
        assertEquals(song.truePeak, album.truePeak, 0.0)
        val tags = album.tags(2.0, false, album = true)
        assertEquals("+2.00 dB", tags["REPLAYGAIN_ALBUM_GAIN"])
        assertEquals("0.10000000", tags["REPLAYGAIN_ALBUM_PEAK"])
        assertFalse(tags.containsKey("REPLAYGAIN_TRACK_GAIN"))
    }

    @Test fun waveHeaderDescribesStereoPcm16() {
        val h = ByteBuffer.wrap(wavHeader(AudioSpec(44100, 2), 44100)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44, h.capacity())
        assertEquals(44100*4 + 36, h.getInt(4))
        assertEquals(2, h.getShort(22).toInt())
        assertEquals(44100, h.getInt(24))
        assertEquals(16, h.getShort(34).toInt())
        assertEquals(44100*4, h.getInt(40))
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectTooLargeWav() {
        wavHeader(AudioSpec(96000, 2), 1_100_000_000)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectUnsupportedChannels() {
        Meter(48000, 6)
    }
}
