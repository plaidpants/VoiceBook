package com.voicebook.reader.tts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.voicebook.reader.parser.Ambience

/**
 * Plays the background ambience on its own quiet AudioTrack, separate from the speech.
 * Changes of scene crossfade over a few seconds; pausing fades out and then stops the track,
 * so nothing runs while the book is silent.
 */
class AmbiencePlayer {
    private val sampleRate = 24000
    private val mixer = AmbienceMixer(sampleRate).apply { speechLevel = { SpeechEnvelope.level() } }
    private val lock = Any()
    private var thread: Thread? = null
    @Volatile private var released = false

    /**
     * @param ambience the scene's sound, or null for silence
     * @param audible false fades everything out (paused, disabled)
     * @param gain linear output gain (see [ambienceGainFor])
     */
    /** [fromStart]: play the clip from its beginning (auditioning: so the loop point comes where expected). */
    fun update(ambience: Ambience?, audible: Boolean, gain: Float, clip: Pair<String, AmbienceClips.Loop>? = null, fromStart: Boolean = false) {
        if (released) return
        if (clip != null) {
            // an AI-generated loop for this scene: crossfades in like any other sound
            val (key, loop) = clip
            mixer.setTarget((if (fromStart) "preview:" else "clip:") + key) { ClipBed(loop, mixer.sampleRateHz, fromStart) }
        } else {
            mixer.setTarget(ambience)
        }
        val playing = ambience != null || clip != null
        mixer.setMaster(if (audible && playing) gain else 0f)
        if (audible && playing) ensureRunning()
    }

    private fun ensureRunning() {
        synchronized(lock) {
            if (thread?.isAlive == true) return
            thread = Thread({ runLoop() }, "VoiceBook-ambience").apply { start() }
        }
    }

    private fun runLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val frames = 1024
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 2, frames * 2 * 4 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrElse {
            Log.w("Ambience", "Could not open audio track", it)
            synchronized(lock) { thread = null }
            return
        }
        val buf = FloatArray(frames * 2)
        var idleBlocks = 0
        try {
            track.play()
            while (!released) {
                mixer.render(buf, frames)
                track.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
                idleBlocks = if (mixer.isIdle) idleBlocks + 1 else 0
                // ~1 s of silence after a fade-out: stop until something is needed again
                if (idleBlocks > sampleRate / frames) {
                    synchronized(lock) {
                        if (mixer.isIdle) { thread = null; return }
                    }
                    idleBlocks = 0
                }
            }
        } catch (t: Throwable) {
            Log.w("Ambience", "Ambience playback stopped", t)
            synchronized(lock) { thread = null }
        } finally {
            runCatching { track.pause(); track.flush() }
            runCatching { track.release() }
        }
    }

    fun release() {
        released = true
        mixer.setMaster(0f)
    }
}
