package com.voicebook.reader.tts

import android.system.Os
import com.voicebook.reader.tts.ptts.PhononTTS

/**
 * Phonon 40m through Gradium's native runtime. One call at a time (the caller holds the shared
 * TTS mutex). Audio is 24 kHz mono float.
 */
class Phonon40mEngine(files: Phonon40mModelFiles) {

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val THREADS = 4
    }

    private val tts: PhononTTS
    private val voices: Set<String>
    private var currentVoice: String? = null

    init {
        // The runtime's thread pool reads this once, before the first load.
        runCatching { Os.setenv("RAYON_NUM_THREADS", THREADS.toString(), false) }
        tts = PhononTTS(files.rootDir.absolutePath, "en")
        voices = tts.voices.toSet()
    }

    fun selectVoice(code: String) {
        val name = when {
            code in voices -> code
            "default" in voices -> "default"
            else -> voices.firstOrNull()
        } ?: return
        if (name != currentVoice) {
            tts.setVoice(name)
            currentVoice = name
        }
    }

    fun synthesize(text: String): FloatArray {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return FloatArray(0)
        val parts = ArrayList<FloatArray>()
        tts.speak(trimmed) { pcm -> parts.add(pcm); true }
        val out = FloatArray(parts.sumOf { it.size })
        var off = 0
        for (p in parts) { p.copyInto(out, off); off += p.size }
        return out
    }

    fun release() {
        runCatching { tts.close() }
    }
}
