package com.voicebook.reader.tts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.delay
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs

/**
 * One continuous audio stream for a whole playback session. Sentences are written back-to-back
 * into the same AudioTrack, so there is no per-sentence track setup / drain gap: as long as the
 * next sentence is synthesized in time, speech runs straight on.
 *
 * Carried in the playback coroutine's context (one player per session), so an old, cancelled
 * session can never write into a new session's track. The session's coroutine releases it.
 */
class StreamPlayer : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<StreamPlayer> {
        private const val SILENCE = 0.004f

        /** Trims silence at the ends, keeping a natural pause: [leadMs] before and [tailMs] after. */
        fun trimSilence(samples: FloatArray, sampleRate: Int, leadMs: Int = 40, tailMs: Int = 180): FloatArray {
            if (samples.isEmpty()) return samples
            val first = samples.indexOfFirst { abs(it) > SILENCE }
            if (first < 0) return samples
            val last = samples.indexOfLast { abs(it) > SILENCE }
            val start = (first - sampleRate * leadMs / 1000).coerceAtLeast(0)
            val end = (last + 1 + sampleRate * tailMs / 1000).coerceAtMost(samples.size)
            return if (start == 0 && end == samples.size) samples else samples.copyOfRange(start, end)
        }
    }

    @Volatile var track: AudioTrack? = null
        private set
    private var rate = 0
    private var minBufFrames = 0
    @Volatile var framesWritten = 0L
        private set
    @Volatile var interrupted = false
        private set

    /** The session's track for [sampleRate], created (and started) on first use. */
    fun obtain(sampleRate: Int): AudioTrack {
        track?.let { if (rate == sampleRate) return it }
        releaseTrack()
        // ~400 ms of headroom: enough that a busy CPU (synthesis running ahead on several cores)
        // can't starve the speaker mid-sentence, which is heard as crackle/static.
        val minBuf = maxOf(
            AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT) * 2,
            sampleRate * 4 * 400 / 1000
        )
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.play()
        track = t
        rate = sampleRate
        minBufFrames = minBuf / 4
        framesWritten = 0
        return t
    }

    fun addWritten(frames: Int) { framesWritten += frames }

    /** Stop now (pause/skip): mute, pause and drop queued audio. Unblocks a pending write. */
    fun interrupt() {
        interrupted = true
        track?.let { t -> runCatching { t.setVolume(0f); t.pause(); t.flush() } }
    }

    /** Natural end: let what's queued finish playing (bounded wait), unless interrupted meanwhile. */
    suspend fun drain(speed: Float) {
        val t = track ?: return
        if (interrupted) return
        runCatching { t.stop() }
        val deadline = System.currentTimeMillis() + 500 + (minBufFrames * 1000L / rate.coerceAtLeast(1) / speed).toLong() * 2
        while (!interrupted && System.currentTimeMillis() < deadline && t.playbackHeadPosition < framesWritten) {
            delay(15)
        }
    }

    fun release() = releaseTrack()

    private fun releaseTrack() {
        track?.let { t -> runCatching { t.pause(); t.flush(); t.release() } }
        track = null
    }
}
