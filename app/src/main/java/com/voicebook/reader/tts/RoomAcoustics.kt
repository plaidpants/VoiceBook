package com.voicebook.reader.tts

import com.voicebook.reader.parser.Space

/**
 * Puts the voice "in the room": a reverb that matches the scene's space (a small room, a great
 * hall, a cathedral, a cave). Outdoors and unknown spaces stay dry.
 *
 * Streaming and stateful: call [process] for each piece of speech in playback order, so the
 * reverb's tail carries on naturally into the next sentence. When the space changes, the old room
 * stops receiving sound and rings out while the new one fades in — no abrupt switch.
 */
class RoomAcoustics {

    private class Params(
        val size: Float,        // room size (comb lengths)
        val feedback: Float,    // decay time
        val damp: Float,        // high-frequency absorption (0 bright .. 1 dark)
        val wet: Float,         // reverb level at strength 0.5
        val predelayMs: Float,
        val early: Float,       // early reflections level
        val echoMs: Float = 0f, // discrete echo (caves)
        val echoFeedback: Float = 0f
    )

    private fun paramsFor(space: Space): Params? = when (space) {
        Space.OUTDOORS -> null
        Space.TINY -> Params(size = 0.28f, feedback = 0.42f, damp = 0.55f, wet = 0.16f, predelayMs = 1f, early = 0.9f)
        Space.ROOM -> Params(size = 0.55f, feedback = 0.58f, damp = 0.5f, wet = 0.14f, predelayMs = 4f, early = 0.6f)
        Space.HALL -> Params(size = 1.25f, feedback = 0.76f, damp = 0.35f, wet = 0.20f, predelayMs = 14f, early = 0.45f)
        Space.THEATER -> Params(size = 1.55f, feedback = 0.80f, damp = 0.45f, wet = 0.20f, predelayMs = 22f, early = 0.4f)
        Space.CHURCH -> Params(size = 2.4f, feedback = 0.86f, damp = 0.3f, wet = 0.26f, predelayMs = 30f, early = 0.3f)
        Space.CAVE -> Params(size = 2.0f, feedback = 0.85f, damp = 0.55f, wet = 0.24f, predelayMs = 18f, early = 0.35f, echoMs = 170f, echoFeedback = 0.28f)
    }

    private inner class Room(val space: Space, val p: Params, val rate: Int) {
        val reverb = Reverb(rate, p.size, p.feedback, p.damp)
        val hp = OnePole(rate, 160f)
        val maxDelay = ((p.predelayMs + 40f * p.size + 5f) * rate / 1000).toInt() + 2
        val pre = FloatArray(maxDelay)
        var preIdx = 0
        val taps = floatArrayOf(7f, 13f, 19f, 27f).map { ((p.predelayMs + it * p.size) * rate / 1000).toInt().coerceIn(1, maxDelay - 1) }
        val tapGain = floatArrayOf(0.5f, 0.38f, 0.3f, 0.22f)
        val preTap = (p.predelayMs * rate / 1000).toInt().coerceIn(0, maxDelay - 1)
        val echo = if (p.echoMs > 0f) FloatArray((p.echoMs * rate / 1000).toInt().coerceAtLeast(1)) else null
        var echoIdx = 0
        var gain = 0f                // input gain, ramps 0..1
        var silentFor = 0            // samples since it last received input

        fun next(x: Float, wetScale: Float): Float {
            val inp = hp.hp(x) * gain
            pre[preIdx] = inp
            fun at(d: Int) = pre[(preIdx - d + maxDelay) % maxDelay]
            var er = 0f
            for (k in taps.indices) er += at(taps[k]) * tapGain[k]
            var send = at(preTap)
            echo?.let { e ->
                val delayed = e[echoIdx]
                e[echoIdx] = send + delayed * p.echoFeedback
                echoIdx = (echoIdx + 1) % e.size
                send += delayed * 0.6f
            }
            preIdx = (preIdx + 1) % maxDelay
            val tail = reverb.left(send)
            return (tail + er * p.early) * p.wet * wetScale
        }
    }

    private val rooms = ArrayList<Room>()
    private var rate = 0

    @Synchronized fun reset() { rooms.clear() }

    /**
     * @param space the current scene's space, or null for none (dry; any old room rings out)
     * @param strength 0..1, 0.5 = the normal amount
     */
    @Synchronized fun process(samples: FloatArray, sampleRate: Int, space: Space?, strength: Float): FloatArray {
        if (sampleRate != rate) { rooms.clear(); rate = sampleRate }
        val p = space?.let { paramsFor(it) }
        if (p != null && rooms.none { it.space == space }) rooms += Room(space, p, sampleRate)
        if (rooms.isEmpty()) return samples

        val out = samples.copyOf()
        val wetScale = (strength.coerceIn(0f, 1f) * 2f)
        val ramp = 1f / (0.6f * sampleRate)            // 0.6 s fades between rooms
        for (room in rooms) {
            val target = if (room.space == space) 1f else 0f
            for (i in out.indices) {
                room.gain = if (room.gain < target) minOf(target, room.gain + ramp) else maxOf(target, room.gain - ramp)
                out[i] += room.next(samples[i], wetScale)
            }
            room.silentFor = if (target == 0f && room.gain == 0f) room.silentFor + samples.size else 0
        }
        // a room nobody is in any more, rung out for ~5 s, can go
        rooms.removeAll { it.space != space && it.silentFor > 5 * sampleRate }
        for (i in out.indices) {
            val x = out[i]
            if (x > 0.95f) out[i] = 0.95f + 0.05f * kotlin.math.tanh((x - 0.95f) * 20f)
            else if (x < -0.95f) out[i] = -0.95f - 0.05f * kotlin.math.tanh((-x - 0.95f) * 20f)
        }
        return out
    }
}
