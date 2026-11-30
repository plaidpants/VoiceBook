package com.voicebook.reader.tts

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns a generated clip into a background loop: resampled to the ambience player's rate, levelled
 * to match the generated beds, and made seamless (its end crossfades into its beginning).
 * Plain Kotlin so it can be checked off-device.
 */
object AmbienceClips {

    /** Interleaved stereo at [rate], ready to loop. */
    class Loop(val samples: FloatArray, val rate: Int) {
        val frames get() = samples.size / 2
    }

    fun makeLoop(left: FloatArray, right: FloatArray, fromRate: Int, toRate: Int, crossfadeSec: Float = 1.5f): Loop {
        var l = resample(removeDc(left), fromRate, toRate)
        var r = resample(removeDc(right), fromRate, toRate)
        // skip the first ~0.15 s: generated clips often start with a little swell
        val skip = (toRate * 0.15f).toInt().coerceAtMost(l.size / 4)
        l = l.copyOfRange(skip, l.size); r = r.copyOfRange(skip, r.size)
        val xf = minOf((toRate * crossfadeSec).toInt(), l.size / 3)
        val len = l.size - xf
        val out = FloatArray(len * 2)
        for (i in 0 until len) {
            var a = l[i]; var b = r[i]
            if (i < xf) {
                // equal-power: the tail fades out while the head fades in
                val p = i.toFloat() / xf
                val gIn = sin(p * PI / 2).toFloat(); val gOut = cos(p * PI / 2).toFloat()
                a = a * gIn + l[len + i] * gOut
                b = b * gIn + r[len + i] * gOut
            }
            out[2 * i] = a; out[2 * i + 1] = b
        }
        // level to the generated beds (~0.1 RMS, see AmbienceSynth), keeping peaks sane
        var sum = 0.0; var peak = 0f
        for (v in out) { sum += v * v; if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v) }
        val rms = sqrt(sum / out.size).toFloat()
        if (rms > 1e-5f) {
            val g = minOf(0.1f / rms, 0.9f / peak.coerceAtLeast(1e-5f))
            for (i in out.indices) out[i] *= g
        }
        return Loop(out, toRate)
    }

    private fun removeDc(x: FloatArray): FloatArray {
        val out = FloatArray(x.size)
        var prevIn = 0f; var prevOut = 0f
        for (i in x.indices) {          // one-pole high-pass at ~20 Hz
            val y = x[i] - prevIn + 0.997f * prevOut
            prevIn = x[i]; prevOut = y; out[i] = y
        }
        return out
    }

    /** Windowed-sinc resampler (anti-aliased when going down). */
    fun resample(x: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to) return x
        val ratio = to.toDouble() / from
        val n = (x.size * ratio).toInt()
        val cutoff = minOf(1.0, ratio) * 0.92            // a little below the new Nyquist
        val half = 16                                    // taps each side (in input samples, scaled)
        val width = (half / minOf(1.0, ratio)).toInt()
        val out = FloatArray(n)
        for (i in 0 until n) {
            val center = i / ratio
            val c = center.toInt()
            var acc = 0.0; var wsum = 0.0
            for (k in c - width + 1..c + width) {
                if (k < 0 || k >= x.size) continue
                val d = (k - center) * cutoff
                val sinc = if (kotlin.math.abs(d) < 1e-9) 1.0 else sin(PI * d) / (PI * d)
                val w = 0.5 + 0.5 * cos(PI * (k - center) / width)   // Hann window
                val h = sinc * w
                acc += x[k] * h; wsum += h
            }
            out[i] = if (wsum != 0.0) (acc / wsum).toFloat() else 0f
        }
        return out
    }

    /** 16-bit storage (half the size; plenty for a background bed). */
    fun encode(loop: Loop): ByteArray {
        val b = java.nio.ByteBuffer.allocate(8 + loop.samples.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x564C4F50) // "VLOP"
        b.putInt(loop.rate)
        for (v in loop.samples) b.putShort((v.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        return b.array()
    }

    fun decode(bytes: ByteArray): Loop? {
        if (bytes.size < 8) return null
        val b = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        if (b.getInt() != 0x564C4F50) return null
        val rate = b.getInt()
        val s = FloatArray((bytes.size - 8) / 2) { b.getShort() / 32767f }
        return Loop(s, rate)
    }
}

/** Plays a generated loop as an ambience bed (starting somewhere random in it). */
class ClipBed(private val loop: AmbienceClips.Loop, sampleRate: Int, fromStart: Boolean = false) : AmbienceBed(sampleRate) {
    private var pos = if (fromStart) 0 else ((loop.frames * Math.random()).toInt()).coerceIn(0, maxOf(0, loop.frames - 1))
    override fun render(buf: FloatArray, frames: Int) {
        val s = loop.samples
        val total = loop.frames
        if (total == 0) { java.util.Arrays.fill(buf, 0, frames * 2, 0f); return }
        for (i in 0 until frames) {
            buf[2 * i] = s[2 * pos]
            buf[2 * i + 1] = s[2 * pos + 1]
            if (++pos >= total) pos = 0
        }
    }
}
