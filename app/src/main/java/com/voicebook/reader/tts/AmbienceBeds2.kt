package com.voicebook.reader.tts

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/*
 * The second set of generated ambiences: thunderstorm, river, forest, cave and tavern crowd.
 * Same rules as AmbienceSynth.kt: plain Kotlin, interleaved stereo, about -20 dBFS.
 */

private const val TWO_PI = (2.0 * PI).toFloat()

/** Small Schroeder reverb (4 combs + 2 allpasses per channel) for rooms and caves. */
internal class Reverb(sr: Int, size: Float, private val feedback: Float, damp: Float) {
    private class Line(n: Int) { val b = FloatArray(n.coerceAtLeast(1)); var i = 0 }
    private val combMs = floatArrayOf(29.7f, 37.1f, 41.1f, 43.7f)
    private val apMs = floatArrayOf(5.0f, 1.7f)
    private val combL = combMs.map { Line((it * size * sr / 1000).toInt()) }
    private val combR = combMs.map { Line(((it + 1.3f) * size * sr / 1000).toInt()) }
    private val apL = apMs.map { Line((it * sr / 1000).toInt()) }
    private val apR = apMs.map { Line(((it + 0.4f) * sr / 1000).toInt()) }
    private val lpStateL = FloatArray(4); private val lpStateR = FloatArray(4)
    private val d = damp

    private fun run(x: Float, combs: List<Line>, aps: List<Line>, lp: FloatArray): Float {
        var acc = 0f
        for ((k, c) in combs.withIndex()) {
            val y = c.b[c.i]
            lp[k] = y * (1f - d) + lp[k] * d
            c.b[c.i] = x + lp[k] * feedback
            c.i = (c.i + 1) % c.b.size
            acc += y
        }
        var y = acc * 0.25f
        for (a in aps) {
            val bv = a.b[a.i]
            val o = -y + bv
            a.b[a.i] = y + bv * 0.5f
            a.i = (a.i + 1) % a.b.size
            y = o
        }
        return y
    }

    fun left(x: Float) = run(x, combL, apL, lpStateL)
    fun right(x: Float) = run(x, combR, apR, lpStateR)
}

/** Heavy rain, gusts and rolling thunder every 15–45 s. */
internal class StormBed(sr: Int, seed: Long) : AmbienceBed(sr) {
    private val rng = Rng(seed xor 0x5EEDL)
    private val rain = RainBed(sr, seed, heavy = 1.5f)
    private val wind = WindBed(sr, seed + 7)
    private val rainBuf = FloatArray(4096); private val windBuf = FloatArray(4096)

    private val rumbleL = Brown(rng); private val rumbleR = Brown(rng)
    private val lpL = OnePole(sr, 300f); private val lpR = OnePole(sr, 300f)
    private val crackHp = OnePole(sr, 900f)
    private val wobble = Wander(sr, 4f, rng)
    private var untilNext = (sr * rng.range(4f, 12f)).toInt()
    private var t = -1f            // seconds into the current thunder, <0 = none
    private var attack = 0.2f; private var tau = 2f; private var amp = 1f; private var crack = 0f; private var pan = 0.5f
    private var tick = 0

    override fun render(buf: FloatArray, frames: Int) {
        val n = frames * 2
        val rb = if (n <= rainBuf.size) rainBuf else FloatArray(n)
        val wb = if (n <= windBuf.size) windBuf else FloatArray(n)
        rain.render(rb, frames); wind.render(wb, frames)
        for (i in 0 until frames) {
            if (t < 0f && --untilNext <= 0) {
                t = 0f
                val near = rng.uni() < 0.3f
                attack = if (near) rng.range(0.02f, 0.08f) else rng.range(0.3f, 0.9f)
                tau = rng.range(1.5f, 3.2f)
                amp = if (near) rng.range(0.8f, 1f) else rng.range(0.35f, 0.75f)
                crack = if (near) 0.6f else 0f
                pan = rng.range(0.25f, 0.75f)
                untilNext = (sr * rng.range(15f, 45f)).toInt()
            }
            var th = 0f
            var thCrack = 0f
            if (t >= 0f) {
                val env = if (t < attack) t / attack else exp(-(t - attack) / tau)
                val mod = 0.45f + 0.55f * wobble.next()
                if (tick++ % 64 == 0) {
                    val cut = 120f + 700f * exp(-t / 0.8f)
                    lpL.set(cut); lpR.set(cut * 1.1f)
                }
                th = env * mod * amp
                if (crack > 0f && t < 0.35f) thCrack = crackHp.hp(rng.white()) * crack * exp(-t / 0.08f) * amp
                t += 1f / sr
                if (t > attack + tau * 5f) t = -1f
            }
            val l = lpL.lp(rumbleL.next()) * th * 5f + thCrack
            val r = lpR.lp(rumbleR.next()) * th * 5f + thCrack
            buf[2 * i] = rb[2 * i] * 0.85f + wb[2 * i] * 0.35f + l * (1.2f - pan)
            buf[2 * i + 1] = rb[2 * i + 1] * 0.85f + wb[2 * i + 1] * 0.35f + r * (0.2f + pan)
        }
        for (i in 0 until n) buf[i] *= GAIN_STORM
    }
}

/** A babbling stream: many small bubbles over a soft rush of water. */
internal class RiverBed(sr: Int, seed: Long) : AmbienceBed(sr) {
    private val rng = Rng(seed)
    private val pinkL = Pink(rng); private val pinkR = Pink(rng)
    private val bpL = Svf(sr); private val bpR = Svf(sr)
    private val flowL = Wander(sr, 2.5f, rng); private val flowR = Wander(sr, 2.2f, rng)
    private val busy = Wander(sr, 0.15f, rng, 0.6f)

    private class Bubble { var env = 0f; var decay = 0f; var phase = 0f; var f = 0f; var rise = 0f; var amp = 0f; var pan = 0.5f }
    private val bubbles = Array(40) { Bubble() }
    private var tick = 0

    override fun render(buf: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            val fl = flowL.next(); val fr = flowR.next()
            if (tick++ % 32 == 0) {
                bpL.set(700f + 900f * fl, 0.9f)
                bpR.set(700f + 900f * fr, 0.9f)
            }
            var l = bpL.bp(pinkL.next()) * (0.55f + 0.35f * fl)
            var r = bpR.bp(pinkR.next()) * (0.55f + 0.35f * fr)
            val rate = 60f + 90f * busy.next()
            if (rng.uni() < rate / sr) {
                val b = bubbles.minByOrNull { it.env } ?: bubbles[0]
                b.env = 1f
                b.f = rng.range(350f, 1300f).let { it * (if (rng.uni() < 0.2f) 1.8f else 1f) }
                b.rise = rng.range(1.5f, 4f)          // octaves-ish per second of rise
                b.decay = exp(-1f / (sr * rng.range(0.008f, 0.03f)))
                b.amp = rng.uni().let { it * it } * 0.5f + 0.05f
                b.pan = rng.uni()
                b.phase = 0f
            }
            for (b in bubbles) {
                if (b.env < 1e-4f) continue
                b.f *= 1f + b.rise / sr
                b.phase += TWO_PI * b.f / sr
                if (b.phase > TWO_PI) b.phase -= TWO_PI
                val s = sin(b.phase) * b.env * b.amp
                b.env *= b.decay
                l += s * (1f - b.pan); r += s * b.pan
            }
            buf[2 * i] = l * GAIN_RIVER; buf[2 * i + 1] = r * GAIN_RIVER
        }
    }
}

/** Daytime woods: leaves stirring in a light breeze and a few birds singing at different distances. */
internal class ForestBed(sr: Int, seed: Long) : AmbienceBed(sr) {
    private val rng = Rng(seed)
    private val leavesL = Pink(rng); private val leavesR = Pink(rng)
    private val leafHpL = OnePole(sr, 1200f); private val leafHpR = OnePole(sr, 1200f)
    private val leafLpL = OnePole(sr, 6000f); private val leafLpR = OnePole(sr, 6000f)
    private val breeze = Wander(sr, 0.12f, rng, 0.4f)
    private val rustle = Wander(sr, 6f, rng)
    private val airL = Brown(rng); private val airR = Brown(rng)
    private val airHpL = OnePole(sr, 100f); private val airHpR = OnePole(sr, 100f)

    /** One bird: a phrase of notes (sweeps, trills) repeated with pauses. */
    private inner class Bird(val pan: Float, val level: Float, distance: Float) {
        val lp = OnePole(sr, 9000f - 5000f * distance)
        val base = rng.range(2200f, 4800f)
        val noteCount = 2 + (rng.uni() * 6).toInt()
        val notes = Array(noteCount) {
            floatArrayOf(
                base * rng.range(0.8f, 1.3f),          // start freq
                base * rng.range(0.7f, 1.5f),          // end freq
                rng.range(0.04f, 0.18f),               // duration s
                if (rng.uni() < 0.35f) rng.range(18f, 40f) else 0f, // trill rate
                rng.range(0.02f, 0.07f)                // gap after
            )
        }
        var phase = 0f; var trillPh = 0f
        var note = -1; var t = 0f
        var rest = rng.range(0.5f, 6f)
        fun next(): Float {
            val dt = 1f / sr
            if (note < 0) {
                rest -= dt
                if (rest <= 0f) { note = 0; t = 0f }
                return 0f
            }
            val nd = notes[note]
            val dur = nd[2]
            if (t >= dur + nd[4]) {
                t = 0f; note++
                if (note >= noteCount) {
                    note = -1
                    rest = rng.range(2f, 9f)
                }
                return 0f
            }
            t += dt
            if (t > dur) return 0f
            val x = t / dur
            var f = nd[0] + (nd[1] - nd[0]) * x
            if (nd[3] > 0f) { trillPh += TWO_PI * nd[3] / sr; f *= 1f + 0.08f * sin(trillPh) }
            phase += TWO_PI * f / sr
            if (phase > TWO_PI) phase -= TWO_PI
            val env = sin(PI.toFloat() * x).let { it * it }
            return lp.lp(sin(phase) * env * level)
        }
    }

    private val birds = listOf(
        Bird(0.3f, 0.28f, 0.2f), Bird(0.75f, 0.2f, 0.4f), Bird(0.55f, 0.12f, 0.7f), Bird(0.1f, 0.08f, 0.9f)
    )

    override fun render(buf: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            val bz = breeze.next()
            val rs = 0.5f + 0.5f * rustle.next()
            val lg = (0.08f + 0.35f * bz * bz) * rs
            var l = leafLpL.lp(leafHpL.hp(leavesL.next())) * lg + airHpL.hp(airL.next()) * 0.08f
            var r = leafLpR.lp(leafHpR.hp(leavesR.next())) * lg + airHpR.hp(airR.next()) * 0.08f
            for (b in birds) { val s = b.next(); l += s * (1f - b.pan); r += s * b.pan }
            buf[2 * i] = l * GAIN_FOREST; buf[2 * i + 1] = r * GAIN_FOREST
        }
    }
}

/** A cave: slow echoing drips over a low, still hum of air. */
internal class CaveBed(sr: Int, seed: Long) : AmbienceBed(sr) {
    private val rng = Rng(seed)
    private val verb = Reverb(sr, 2.2f, 0.84f, 0.35f)
    private val airL = Brown(rng); private val airR = Brown(rng)
    private val airLp = OnePole(sr, 220f); private val airLpR = OnePole(sr, 220f)
    private val airHp = OnePole(sr, 50f); private val airHpR = OnePole(sr, 50f)

    private class Drip { var env = 0f; var decay = 0f; var f = 0f; var rise = 0f; var phase = 0f; var amp = 0f; var pan = 0.5f }
    private val drips = Array(6) { Drip() }

    override fun render(buf: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            if (rng.uni() < 0.9f / sr) {
                val d = drips.minByOrNull { it.env } ?: drips[0]
                d.env = 1f
                d.f = rng.range(900f, 2600f)
                d.rise = rng.range(2f, 6f)
                d.decay = exp(-1f / (sr * rng.range(0.025f, 0.07f)))
                d.amp = rng.range(0.25f, 0.8f)
                d.pan = rng.range(0.15f, 0.85f)
                d.phase = 0f
            }
            var dl = 0f; var dr = 0f
            for (d in drips) {
                if (d.env < 1e-4f) continue
                d.f *= 1f + d.rise / sr
                d.phase += TWO_PI * d.f / sr
                if (d.phase > TWO_PI) d.phase -= TWO_PI
                val s = sin(d.phase) * d.env * d.amp
                d.env *= d.decay
                dl += s * (1f - d.pan); dr += s * d.pan
            }
            val l = dl * 0.5f + verb.left(dl + dr) * 0.9f + airHp.hp(airLp.lp(airL.next())) * 0.5f
            val r = dr * 0.5f + verb.right(dl + dr) * 0.9f + airHpR.hp(airLpR.lp(airR.next())) * 0.5f
            buf[2 * i] = l * GAIN_CAVE; buf[2 * i + 1] = r * GAIN_CAVE
        }
    }
}

/**
 * A busy room (tavern, inn, ballroom): a murmur of voices that never forms words — buzzy sources
 * through vowel-like formants, syllable by syllable — plus the odd laugh-like swell, clink and thump,
 * all in a small reverberant room.
 */
internal class CrowdBed(sr: Int, seed: Long) : AmbienceBed(sr) {
    private val rng = Rng(seed)
    private val room = Reverb(sr, 1.0f, 0.72f, 0.5f)
    private val murmurLp = OnePole(sr, 2200f); private val murmurLpR = OnePole(sr, 2200f)
    private val bedL = Pink(rng); private val bedR = Pink(rng)
    private val bedBpL = Svf(sr).apply { set(500f, 0.8f) }; private val bedBpR = Svf(sr).apply { set(520f, 0.8f) }

    // rough vowel formants (F1, F2)
    private val vowels = arrayOf(
        floatArrayOf(730f, 1090f), floatArrayOf(530f, 1840f), floatArrayOf(270f, 2290f),
        floatArrayOf(570f, 840f), floatArrayOf(300f, 870f), floatArrayOf(660f, 1720f), floatArrayOf(490f, 1350f)
    )

    private inner class Talker(val pan: Float, val level: Float) {
        val baseF0 = if (rng.uni() < 0.5f) rng.range(95f, 140f) else rng.range(170f, 240f)
        val intonation = Wander(sr, 1.5f, rng)
        val f1 = Svf(sr); val f2 = Svf(sr)
        var phase = 0f
        var syl = 0; var sylLen = 1; var env = 0f
        var talking = rng.uni() < 0.6f
        var stateLeft = (sr * rng.range(0.5f, 3f)).toInt()
        var curF1 = 500f; var curF2 = 1500f; var tgtF1 = 500f; var tgtF2 = 1500f
        var tick = 0
        fun next(): Float {
            if (--stateLeft <= 0) {
                talking = !talking
                stateLeft = (sr * (if (talking) rng.range(1.5f, 5f) else rng.range(0.6f, 3f))).toInt()
            }
            if (--syl <= 0) {
                sylLen = (sr * rng.range(0.11f, 0.24f)).toInt()
                syl = sylLen
                val v = vowels[(rng.uni() * vowels.size).toInt().coerceAtMost(vowels.size - 1)]
                val tract = if (baseF0 > 160f) 1.15f else 1f
                tgtF1 = v[0] * tract; tgtF2 = v[1] * tract
            }
            val x = 1f - syl.toFloat() / sylLen
            val sylEnv = if (talking) sin(PI.toFloat() * x).let { 0.25f + 0.75f * it } else 0f
            env += 0.002f * (sylEnv - env)
            curF1 += 0.004f * (tgtF1 - curF1); curF2 += 0.004f * (tgtF2 - curF2)
            if (tick++ % 32 == 0) { f1.set(curF1, 6f); f2.set(curF2, 8f) }
            if (env < 1e-3f) return 0f
            val f0 = baseF0 * (0.85f + 0.3f * intonation.next())
            phase += f0 / sr
            if (phase >= 1f) phase -= 1f
            val src = (2f * phase - 1f) + 0.3f * rng.white()   // buzzy source with breath
            return (f1.bp(src) + 0.6f * f2.bp(src)) * env * level
        }
    }

    private val talkers = List(10) { Talker(rng.range(0.1f, 0.9f), rng.range(0.05f, 0.14f)) }

    private class Clink { var env = 0f; var decay = 0f; var f = 0f; var ph1 = 0f; var ph2 = 0f; var amp = 0f; var pan = 0.5f; var thump = false }
    private val clinks = Array(4) { Clink() }
    private val thumpLp = OnePole(sr, 180f)

    override fun render(buf: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            var ml = 0f; var mr = 0f
            for (t in talkers) { val s = t.next(); ml += s * (1f - t.pan); mr += s * t.pan }
            ml = murmurLp.lp(ml); mr = murmurLpR.lp(mr)
            // distant babble: noise shaped like speech
            ml += bedBpL.bp(bedL.next()) * 0.18f; mr += bedBpR.bp(bedR.next()) * 0.18f

            if (rng.uni() < 0.25f / sr) {
                val c = clinks.minByOrNull { it.env } ?: clinks[0]
                c.thump = rng.uni() < 0.35f
                c.env = 1f
                c.f = if (c.thump) rng.range(70f, 120f) else rng.range(2400f, 3800f)
                c.decay = exp(-1f / (sr * (if (c.thump) 0.06f else rng.range(0.15f, 0.35f))))
                c.amp = if (c.thump) rng.range(0.3f, 0.5f) else rng.range(0.08f, 0.18f)
                c.pan = rng.range(0.15f, 0.85f)
            }
            for (c in clinks) {
                if (c.env < 1e-4f) continue
                c.ph1 += TWO_PI * c.f / sr; if (c.ph1 > TWO_PI) c.ph1 -= TWO_PI
                c.ph2 += TWO_PI * c.f * 2.76f / sr; if (c.ph2 > TWO_PI) c.ph2 -= TWO_PI
                val s = if (c.thump) thumpLp.lp(sin(c.ph1) + 0.5f * rng.white()) * c.env * c.amp * 2f
                        else (sin(c.ph1) + 0.4f * sin(c.ph2)) * c.env * c.amp
                c.env *= c.decay
                ml += s * (1f - c.pan); mr += s * c.pan
            }
            val l = ml * 0.7f + room.left(ml + mr) * 0.6f
            val r = mr * 0.7f + room.right(ml + mr) * 0.6f
            buf[2 * i] = l * GAIN_CROWD; buf[2 * i + 1] = r * GAIN_CROWD
        }
    }
}

// Loudness trims, measured off-device (see the harness) so every bed sits at about -20 dBFS.
private const val GAIN_STORM = 0.78f
private const val GAIN_RIVER = 0.62f
private const val GAIN_FOREST = 2.3f    // birdsong is tonal: kept a little lower
private const val GAIN_CAVE = 1.2f
private const val GAIN_CROWD = 0.61f
