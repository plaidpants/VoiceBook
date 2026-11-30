package com.voicebook.reader.tts

import com.voicebook.reader.parser.Ambience
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Procedurally generated ambience beds (no recordings): shaped noise, filters and little event
 * generators. Everything here is plain Kotlin so it can be rendered and checked off-device.
 *
 * Output is interleaved stereo float at [sampleRate], each bed normalised to roughly the same
 * loudness (~ -20 dBFS RMS) before the mixer's gain.
 */

internal class Rng(seed: Long) {
    private var s = if (seed == 0L) 0x9E3779B97F4A7C15uL.toLong() else seed
    fun next(): Long { var x = s; x = x xor (x shl 13); x = x xor (x ushr 7); x = x xor (x shl 17); s = x; return x }
    /** 0 until 1 */
    fun uni(): Float = (next() ushr 40).toFloat() / 16777216f
    /** -1 until 1 */
    fun white(): Float = uni() * 2f - 1f
    fun range(a: Float, b: Float) = a + (b - a) * uni()
}

internal class Pink(private val rng: Rng) {
    private var b0 = 0f; private var b1 = 0f; private var b2 = 0f
    fun next(): Float {
        val w = rng.white()
        b0 = 0.99765f * b0 + w * 0.0990460f
        b1 = 0.96300f * b1 + w * 0.2965164f
        b2 = 0.57000f * b2 + w * 1.0526913f
        return (b0 + b1 + b2 + w * 0.1848f) * 0.25f
    }
}

internal class Brown(private val rng: Rng) {
    private var b = 0f
    fun next(): Float { b = (b + 0.02f * rng.white()) / 1.02f; return b * 3.5f }
}

internal class OnePole(sr: Int, cutoff: Float) {
    private val sr = sr.toFloat()
    private var a = 0f
    var y = 0f
    init { set(cutoff) }
    fun set(cutoff: Float) { a = (1.0 - exp(-2.0 * PI * cutoff / sr)).toFloat() }
    fun lp(x: Float): Float { y += a * (x - y); return y }
    fun hp(x: Float): Float = x - lp(x)
}

/** Chamberlin state-variable filter; fine below ~sr/6. */
internal class Svf(private val sr: Int) {
    private var low = 0f; private var band = 0f
    private var f = 0.1f; private var q = 1f
    fun set(cutoff: Float, resonance: Float) {
        f = (2.0 * sin(PI * min(cutoff, sr / 6.5f) / sr)).toFloat()
        q = 1f / max(0.5f, resonance)
    }
    fun bp(x: Float): Float {
        low += f * band
        val high = x - low - q * band
        band += f * high
        return band
    }
    fun reset() { low = 0f; band = 0f }
}

/** A value in 0..1 that wanders smoothly, choosing a new target about [rateHz] times a second. */
internal class Wander(private val sr: Int, private val rateHz: Float, private val rng: Rng, start: Float = 0.5f) {
    var v = start
    private var target = start
    private var count = 0
    private val k = (1.0 - exp(-2.0 * PI * rateHz / sr)).toFloat()
    fun next(): Float {
        if (--count <= 0) {
            target = rng.uni()
            count = ((sr / rateHz) * (0.5f + rng.uni())).toInt().coerceAtLeast(1)
        }
        v += k * (target - v)
        return v
    }
}

abstract class AmbienceBed(protected val sr: Int) {
    /** Overwrites [frames] stereo frames of [buf]. */
    abstract fun render(buf: FloatArray, frames: Int)
}

internal class RainBed(sr: Int, seed: Long, private val heavy: Float = 1f) : AmbienceBed(sr) {
    private val rng = Rng(seed)
    private val lpL = OnePole(sr, 3800f); private val lpR = OnePole(sr, 3800f)
    private val hpL = OnePole(sr, 350f); private val hpR = OnePole(sr, 350f)
    private val roofL = Brown(rng); private val roofR = Brown(rng)
    private val intensity = Wander(sr, 0.08f, rng, 0.7f)

    private class Drop { var env = 0f; var decay = 0f; var amp = 0f; var pan = 0.5f; val f = FloatArray(1); }
    private val drops = Array(24) { Drop() }
    private val dropFilters = Array(24) { Svf(sr) }

    override fun render(buf: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            val inten = (0.75f + 0.25f * intensity.next()) * heavy
            // steady hiss of many distant drops
            var l = hpL.hp(lpL.lp(rng.white())) * 0.55f * inten
            var r = hpR.hp(lpR.lp(rng.white())) * 0.55f * inten
            // muffled patter on roofs
            l += roofL.next() * 0.12f; r += roofR.next() * 0.12f
            // individual nearby drops
            if (rng.uni() < 55f * inten / sr) {
                val idx = drops.indices.minByOrNull { drops[it].env } ?: 0
                val d = drops[idx]
                d.amp = rng.uni().let { it * it } * 0.9f
                d.env = 1f
                d.decay = exp(-1f / (sr * rng.range(0.002f, 0.007f)))
                d.pan = rng.uni()
                dropFilters[idx].reset()
                dropFilters[idx].set(rng.range(1800f, 3600f), 1.5f)
            }
            for (k in drops.indices) {
                val d = drops[k]
                if (d.env < 1e-4f) continue
                val s = dropFilters[k].bp(rng.white()) * d.env * d.amp
                d.env *= d.decay
                l += s * (1f - d.pan); r += s * d.pan
            }
            buf[2 * i] = l * GAIN_RAIN; buf[2 * i + 1] = r * GAIN_RAIN
        }
    }
}

internal class WindBed(sr: Int, seed: Long) : AmbienceBed(sr) {
    private val rng = Rng(seed)
    private val pinkL = Pink(rng); private val pinkR = Pink(rng)
    private val bpL = Svf(sr); private val bpR = Svf(sr)
    private val whistle = Svf(sr)
    private val rumbleL = Brown(rng); private val rumbleR = Brown(rng)
    private val pitchL = Wander(sr, 0.12f, rng); private val pitchR = Wander(sr, 0.1f, rng)
    private val gust = Wander(sr, 0.09f, rng, 0.4f)
    private val whistlePitch = Wander(sr, 0.05f, rng)
    private var tick = 0

    override fun render(buf: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            val g = gust.next()
            val gain = 0.3f + 0.7f * g * g
            val pl = pitchL.next(); val pr = pitchR.next(); val wp = whistlePitch.next()
            if (tick++ % 32 == 0) {
                bpL.set(220f + 650f * pl * (0.6f + 0.6f * g), 1.4f)
                bpR.set(220f + 650f * pr * (0.6f + 0.6f * g), 1.4f)
                whistle.set(700f + 700f * wp + 300f * g, 14f)
            }
            val wl = pinkL.next(); val wr = pinkR.next()
            var l = bpL.bp(wl) * 1.6f * gain + rumbleL.next() * 0.25f * gain
            var r = bpR.bp(wr) * 1.6f * gain + rumbleR.next() * 0.25f * gain
            val w = whistle.bp(wl + wr) * 0.35f * g * g * g
            l += w; r += w
            buf[2 * i] = l * GAIN_WIND; buf[2 * i + 1] = r * GAIN_WIND
        }
    }
}

private class SeaBed(sr: Int, seed: Long) : AmbienceBed(sr) {
    private val rng = Rng(seed)
    private val brownL = Brown(rng); private val brownR = Brown(rng)
    private val washL = OnePole(sr, 800f); private val washR = OnePole(sr, 800f)
    private val envR = OnePole(sr, 0.6f)
    private var t = 0f
    private var period = 9f
    private var rise = 3f
    private var peak = 0.8f
    private var tick = 0
    private var env = 0f

    override fun render(buf: FloatArray, frames: Int) {
        val dt = 1f / sr
        for (i in 0 until frames) {
            t += dt
            if (t >= period) {
                t = 0f
                period = rng.range(7f, 12f)
                rise = period * rng.range(0.28f, 0.4f)
                peak = rng.range(0.55f, 1f)
            }
            env = if (t < rise) {
                val x = sin(PI.toFloat() / 2f * t / rise); peak * x * x
            } else {
                peak * exp(-(t - rise) / (0.28f * period))
            }
            val e = 0.18f + env
            val er = 0.18f + envR.lp(env)
            if (tick++ % 32 == 0) {
                washL.set(350f + 2600f * env * env)
                washR.set(350f + 2600f * (er - 0.18f).coerceAtLeast(0f).let { it * it })
            }
            val l = brownL.next() * 0.45f * e + washL.lp(rng.white()) * 0.9f * e
            val r = brownR.next() * 0.45f * er + washR.lp(rng.white()) * 0.9f * er
            buf[2 * i] = l * GAIN_SEA; buf[2 * i + 1] = r * GAIN_SEA
        }
    }
}

private class FireBed(sr: Int, seed: Long) : AmbienceBed(sr) {
    private val rng = Rng(seed)
    private val roarL = Brown(rng); private val roarR = Brown(rng)
    private val roarLp = OnePole(sr, 500f); private val roarLpR = OnePole(sr, 500f)
    private val roarHp = OnePole(sr, 120f); private val roarHpR = OnePole(sr, 120f)
    private val hissL = Pink(rng); private val hissR = Pink(rng)
    private val hissLp = OnePole(sr, 2000f); private val hissLpR = OnePole(sr, 2000f)
    private val flicker = Wander(sr, 0.7f, rng, 0.6f)
    private val activity = Wander(sr, 0.25f, rng, 0.5f)

    private class Crack { var env = 0f; var decay = 0f; var amp = 0f; var pan = 0.5f; var burstLeft = 0; var gap = 0 }
    private val cracks = Array(16) { Crack() }
    private val filters = Array(16) { Svf(sr) }

    override fun render(buf: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            val fl = 0.7f + 0.3f * flicker.next()
            val act = activity.next()
            var l = roarHp.hp(roarLp.lp(roarL.next())) * 1.2f * fl + hissLp.lp(hissL.next()) * 0.15f * fl
            var r = roarHpR.hp(roarLpR.lp(roarR.next())) * 1.2f * fl + hissLpR.lp(hissR.next()) * 0.15f * fl
            // crackles arrive in little clusters; rate wanders between ~2 and ~14 per second
            val rate = 2f + 12f * act * act
            if (rng.uni() < rate / sr) {
                val idx = cracks.indices.minByOrNull { cracks[it].env } ?: 0
                val c = cracks[idx]
                val pop = rng.uni() < 0.08f
                c.amp = if (pop) rng.range(0.7f, 1f) else rng.uni().let { it * it } * 0.8f + 0.1f
                c.decay = exp(-1f / (sr * (if (pop) rng.range(0.004f, 0.008f) else rng.range(0.0006f, 0.0025f))))
                c.env = 1f
                c.pan = rng.range(0.2f, 0.8f)
                c.burstLeft = if (pop) 0 else (rng.uni() * 4).toInt()
                c.gap = (sr * rng.range(0.003f, 0.012f)).toInt()
                filters[idx].reset()
                filters[idx].set(if (pop) rng.range(700f, 1400f) else rng.range(1800f, 3600f), if (pop) 2f else 1.2f)
            }
            for (k in cracks.indices) {
                val c = cracks[k]
                if (c.env >= 1e-4f) {
                    val s = filters[k].bp(rng.white()) * c.env * c.amp * 3f
                    c.env *= c.decay
                    l += s * (1f - c.pan); r += s * c.pan
                } else if (c.burstLeft > 0 && --c.gap <= 0) {
                    c.burstLeft--
                    c.env = 1f
                    c.amp *= rng.range(0.4f, 0.9f)
                    c.gap = (sr * rng.range(0.003f, 0.012f)).toInt()
                }
            }
            buf[2 * i] = l * GAIN_FIRE; buf[2 * i + 1] = r * GAIN_FIRE
        }
    }
}

private class NightBed(sr: Int, seed: Long) : AmbienceBed(sr) {
    private val rng = Rng(seed)
    private val airL = Pink(rng); private val airR = Pink(rng)
    private val airLp = OnePole(sr, 600f); private val airLpR = OnePole(sr, 600f)
    private val airHp = OnePole(sr, 120f); private val airHpR = OnePole(sr, 120f)

    private inner class Cricket(val pan: Float, val amp: Float) {
        val freq = rng.range(4100f, 5000f)
        var phase = 0f
        val pulseLen = (sr * rng.range(0.012f, 0.018f)).toInt()
        val pulseGap = (sr * rng.range(0.008f, 0.014f)).toInt()
        val pulses = 3 + (rng.uni() * 3).toInt()
        val period = rng.range(0.55f, 0.95f)
        var t = (sr * rng.uni()).toInt()        // samples since this chirp started
        var restLeft = 0
        fun next(): Float {
            if (restLeft > 0) { restLeft--; return 0f }
            t++
            val chirpLen = pulses * (pulseLen + pulseGap)
            if (t >= (period * sr).toInt()) {
                t = 0
                if (rng.uni() < 0.06f) restLeft = (sr * rng.range(1.5f, 5f)).toInt()
            }
            if (t >= chirpLen) return 0f
            val inPulse = t % (pulseLen + pulseGap)
            if (inPulse >= pulseLen) return 0f
            val w = sin(PI.toFloat() * inPulse / pulseLen)
            phase += 2f * PI.toFloat() * freq / sr
            if (phase > 2f * PI.toFloat()) phase -= 2f * PI.toFloat()
            return sin(phase) * w * amp
        }
    }

    private val crickets = listOf(Cricket(0.25f, 0.30f), Cricket(0.75f, 0.22f), Cricket(0.5f, 0.12f), Cricket(0.1f, 0.08f))

    override fun render(buf: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            var l = airHp.hp(airLp.lp(airL.next())) * 0.35f
            var r = airHpR.hp(airLpR.lp(airR.next())) * 0.35f
            for (c in crickets) { val s = c.next(); l += s * (1f - c.pan); r += s * c.pan }
            buf[2 * i] = l * GAIN_NIGHT; buf[2 * i + 1] = r * GAIN_NIGHT
        }
    }
}

// Loudness trims, measured off-device so every bed sits at about the same level.
private const val GAIN_RAIN = 0.62f
private const val GAIN_WIND = 0.80f
private const val GAIN_SEA = 0.93f
private const val GAIN_FIRE = 1.07f
private const val GAIN_NIGHT = 1.19f   // crickets are tonal: kept a little lower

fun createAmbienceBed(kind: Ambience, sampleRate: Int, seed: Long = System.nanoTime()): AmbienceBed = when (kind) {
    Ambience.RAIN -> RainBed(sampleRate, seed)
    Ambience.WIND -> WindBed(sampleRate, seed)
    Ambience.SEA -> SeaBed(sampleRate, seed)
    Ambience.FIRE -> FireBed(sampleRate, seed)
    Ambience.NIGHT -> NightBed(sampleRate, seed)
    Ambience.STORM -> StormBed(sampleRate, seed)
    Ambience.RIVER -> RiverBed(sampleRate, seed)
    Ambience.FOREST -> ForestBed(sampleRate, seed)
    Ambience.CAVE -> CaveBed(sampleRate, seed)
    Ambience.CROWD -> CrowdBed(sampleRate, seed)
}

/**
 * Crossfades between beds and applies the master level. Setters may be called from any thread;
 * [render] runs on the audio thread.
 */
class AmbienceMixer(private val sampleRate: Int, private val crossfadeSec: Float = 4f, private val masterFadeSec: Float = 1.5f) {
    private class Voice(val key: String, val bed: AmbienceBed) { var pos = 0f; var fadingOut = false }

    /** What should be playing: a key (a sound type, or a generated clip) and how to make its bed. */
    private class Target(val key: String, val make: () -> AmbienceBed)
    @Volatile private var target: Target? = null
    @Volatile private var masterTarget = 0f
    private var master = 0f
    private val voices = ArrayList<Voice>()
    private var scratch = FloatArray(0)

    fun setTarget(kind: Ambience?) {
        target = kind?.let { k -> Target(k.name) { createAmbienceBed(k, sampleRate) } }
    }

    /** Play something other than a built-in sound type (e.g. an AI-generated loop), by key. */
    fun setTarget(key: String?, make: () -> AmbienceBed) {
        target = key?.let { Target(it, make) }
    }

    val sampleRateHz: Int get() = sampleRate

    /**
     * Loudness (RMS) of the speech playing right now, or null for no ducking. While words are
     * spoken the ambience dips by up to [duckDepth] and rises again in the pauses.
     */
    @Volatile var speechLevel: (() -> Float)? = null
    var duckDepth = 0.45f
    private var duck = 1f
    fun setMaster(gain: Float) { masterTarget = gain.coerceIn(0f, 1f) }

    /** True when nothing is audible and nothing is about to be. */
    val isIdle: Boolean get() = master <= 1e-5f && masterTarget <= 0f || (voices.isEmpty() && target == null)

    fun render(out: FloatArray, frames: Int) {
        if (scratch.size < frames * 2) scratch = FloatArray(frames * 2)
        java.util.Arrays.fill(out, 0, frames * 2, 0f)
        val want = target
        // Starting from silence: there's nothing to crossfade from. Drop whatever was set before
        // (it was never heard) and let the master fade bring the new sound in on its own.
        val fromSilence = master <= 1e-5f
        if (fromSilence) voices.removeAll { it.key != want?.key }
        for (v in voices) v.fadingOut = v.key != want?.key
        if (want != null && voices.none { it.key == want.key }) voices += Voice(want.key, want.make()).also { if (fromSilence) it.pos = 1f }

        val fadeStep = frames / (crossfadeSec * sampleRate)
        val m0 = master
        val mStep = 1f / (masterFadeSec * sampleRate)
        val mt = masterTarget
        val m1 = if (m0 < mt) min(mt, m0 + mStep * frames) else max(mt, m0 - mStep * frames)
        master = m1

        // ducking: fast down (~70 ms), slow back up (~350 ms)
        val level = speechLevel?.invoke() ?: 0f
        val duckTarget = 1f - duckDepth * min(1f, level / 0.04f)
        val d0 = duck
        duck += (duckTarget - duck) * (if (duckTarget < duck) 0.6f else 0.12f)
        val d1 = duck

        if (m0 <= 1e-5f && m1 <= 1e-5f) {
            // silent: don't spend CPU rendering, but let crossfades settle
            voices.forEach { it.pos = if (it.fadingOut) 0f else 1f }
            voices.removeAll { it.fadingOut }
            return
        }
        val it = voices.iterator()
        while (it.hasNext()) {
            val v = it.next()
            val p0 = v.pos
            val p1 = if (v.fadingOut) max(0f, p0 - fadeStep) else min(1f, p0 + fadeStep)
            v.pos = p1
            v.bed.render(scratch, frames)
            for (i in 0 until frames) {
                val f = i.toFloat() / frames
                val p = p0 + (p1 - p0) * f
                val g = sin(PI.toFloat() / 2f * p) * (m0 + (m1 - m0) * f) * (d0 + (d1 - d0) * f)
                out[2 * i] += scratch[2 * i] * g
                out[2 * i + 1] += scratch[2 * i + 1] * g
            }
            if (v.fadingOut && p1 <= 0f) it.remove()
        }
        for (i in 0 until frames * 2) {
            val x = out[i]
            if (abs(x) > 0.9f) out[i] = (if (x > 0) 1f else -1f) * (0.9f + 0.1f * (1f - exp(-(abs(x) - 0.9f) * 10f)))
        }
    }
}

/** User volume (0..1) to linear gain: -36 dB .. -12 dB relative to the beds' ~ -20 dBFS. */
fun ambienceGainFor(volume: Float): Float {
    val db = -36f + 24f * volume.coerceIn(0f, 1f)
    return Math.pow(10.0, db / 20.0).toFloat()
}

@Suppress("unused")
internal fun rms(buf: FloatArray, n: Int): Float { var s = 0.0; for (i in 0 until n) s += buf[i] * buf[i]; return sqrt(s / n).toFloat() }
