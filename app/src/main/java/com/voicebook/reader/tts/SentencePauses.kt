package com.voicebook.reader.tts

/**
 * Adds pauses between sentences. Several sentences are often spoken in one synthesis call, and
 * where one ends inside that audio is only estimated (by its share of the characters), so each
 * pause goes into the quietest moment near the estimate — the natural breath between sentences —
 * with a short fade either side so the cut can't click.
 */
object SentencePauses {

    /**
     * @param marks estimated sample where each later sentence starts (size = sentences - 1)
     * @param pauseSamples pause to add after each sentence: size = sentences (the last one goes at the end)
     * @return the new audio and where each later sentence now starts (after its pause)
     */
    fun insert(audio: FloatArray, sampleRate: Int, marks: IntArray, pauseSamples: IntArray): Pair<FloatArray, IntArray> {
        if (pauseSamples.none { it > 0 }) return audio to marks
        val frame = (sampleRate / 100).coerceAtLeast(1)                 // 10 ms
        val window = minOf(sampleRate / 2, (audio.size * 0.12).toInt()).coerceAtLeast(frame * 3)
        // the quietest 30 ms near each estimate, kept in order
        val cuts = IntArray(marks.size)
        var floor = 0
        for (k in marks.indices) {
            val lo = maxOf(floor, marks[k] - window)
            val hi = minOf(audio.size - frame * 3, marks[k] + window)
            var best = marks[k].coerceIn(lo, maxOf(lo, hi))
            var bestEnergy = Double.MAX_VALUE
            var p = lo
            while (p <= hi) {
                var e = 0.0
                for (i in p until p + frame * 3) e += audio[i] * audio[i]
                // a slight preference for the estimate, so equal silences pick the nearer one
                e *= 1.0 + 0.3 * kotlin.math.abs(p + frame * 1.5 - marks[k]) / window
                if (e < bestEnergy) { bestEnergy = e; best = p + frame * 3 / 2 }
                p += frame
            }
            cuts[k] = best.coerceIn(floor, audio.size)
            floor = cuts[k]
        }
        val inner = pauseSamples.take(marks.size).map { it.coerceAtLeast(0) }
        val tail = if (pauseSamples.size > marks.size) pauseSamples.last().coerceAtLeast(0) else 0
        val out = FloatArray(audio.size + inner.sum() + tail)
        val newMarks = IntArray(marks.size)
        val fade = (sampleRate * 0.005f).toInt().coerceAtLeast(1)       // 5 ms
        var src = 0
        var dst = 0
        for (k in marks.indices) {
            val cut = maxOf(cuts[k], src)
            val n = cut - src
            System.arraycopy(audio, src, out, dst, n)
            if (inner[k] > 0) {
                for (i in 0 until minOf(fade, n)) out[dst + n - 1 - i] *= i.toFloat() / fade   // fade out
            }
            dst += n + inner[k]                       // the pause itself is zeros
            newMarks[k] = dst
            src = cut
            if (inner[k] > 0) {
                val m = minOf(fade, audio.size - cut)
                for (i in 0 until m) out[dst + i] = audio[cut + i] * (i.toFloat() / fade)   // fade in
                dst += m
                src = cut + m
            }
        }
        System.arraycopy(audio, src, out, dst, audio.size - src)
        // the tail pause is already zeros at the end of [out]
        return out to newMarks
    }
}
