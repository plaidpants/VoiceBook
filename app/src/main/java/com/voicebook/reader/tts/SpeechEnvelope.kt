package com.voicebook.reader.tts

import android.media.AudioTrack
import kotlin.math.sqrt

/**
 * How loud the speech is at the moment it reaches the speaker, so the ambience can duck under
 * words and rise in the pauses. The speech writer records the loudness of each 10 ms block it
 * queues (by frame position); the ambience thread looks up the block the speech track is
 * playing right now, which accounts for the speech track's buffer automatically.
 *
 * Only engines that play through [StreamPlayer] feed this; Android System TTS plays itself.
 */
object SpeechEnvelope {
    private const val SLOTS = 8192                      // ~80 s of 10 ms blocks
    private val levels = FloatArray(SLOTS)
    private val stamps = LongArray(SLOTS) { -1L }
    @Volatile private var track: AudioTrack? = null
    @Volatile private var blockFrames = 240

    /** Call before writing [count] samples starting at [offset] as frames [startFrame].. of [track]. */
    fun onWrite(track: AudioTrack, sampleRate: Int, startFrame: Long, data: FloatArray, offset: Int, count: Int) {
        val bf = (sampleRate / 100).coerceAtLeast(1)
        if (this.track !== track) {
            stamps.fill(-1L)
            blockFrames = bf
            this.track = track
        }
        var frame = startFrame
        var i = offset
        val end = offset + count
        while (i < end) {
            val block = frame / bf
            val n = minOf(end - i, (bf - (frame % bf)).toInt())
            var sum = 0.0
            for (k in i until i + n) sum += data[k] * data[k]
            val rms = sqrt(sum / n).toFloat()
            val slot = (block % SLOTS).toInt()
            if (stamps[slot] != block) { stamps[slot] = block; levels[slot] = rms }
            else if (rms > levels[slot]) levels[slot] = rms
            i += n; frame += n
        }
    }

    /** RMS of the speech being heard now; 0 when nothing is playing. */
    fun level(): Float {
        val t = track ?: return 0f
        val head = runCatching {
            if (t.playState != AudioTrack.PLAYSTATE_PLAYING) return 0f
            t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        }.getOrElse { return 0f }
        val block = head / blockFrames
        val slot = (block % SLOTS).toInt()
        return if (stamps[slot] == block) levels[slot] else 0f
    }
}
