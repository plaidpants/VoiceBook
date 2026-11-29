package com.voicebook.reader.tts

data class ChatterboxVoice(
    val code: String,
    val name: String,
    val gender: String,
    val accent: String,
    val style: String
)

/**
 * Chatterbox clones whatever reference clip it is given. "default" is the clip shipped with the
 * model; the others are ~6-8 s clips rendered offline with Kokoro-82M (Apache 2.0) at 1.1x speed,
 * bundled in assets/chatterbox_voices/<code>.wav. Brisker, shorter references tend to give
 * brisker output, which means fewer speech tokens (less work) per sentence.
 */
object ChatterboxVoices {
    const val DEFAULT_CODE = "default"

    val allVoices: List<ChatterboxVoice> = listOf(
        ChatterboxVoice(DEFAULT_CODE, "Default", "Female", "American", "Chatterbox's own reference voice"),
        ChatterboxVoice("af_heart", "Heart", "Female", "American", "Warm & expressive"),
        ChatterboxVoice("af_bella", "Bella", "Female", "American", "Clear & bright"),
        ChatterboxVoice("af_sarah", "Sarah", "Female", "American", "Calm & natural"),
        ChatterboxVoice("af_nicole", "Nicole", "Female", "American", "Soft & slow"),
        ChatterboxVoice("am_michael", "Michael", "Male", "American", "Warm narrator"),
        ChatterboxVoice("am_adam", "Adam", "Male", "American", "Deep & steady"),
        ChatterboxVoice("am_puck", "Puck", "Male", "American", "Lively & quick"),
        ChatterboxVoice("bf_emma", "Emma", "Female", "British", "Crisp & classic"),
        ChatterboxVoice("bm_george", "George", "Male", "British", "Classic & mature"),
        ChatterboxVoice("bm_fable", "Fable", "Male", "British", "Storyteller")
    )

    /** Display name for a built-in or custom (cloned) voice code. */
    fun nameFor(code: String): String =
        if (CustomVoiceLibrary.isCustom(code)) CustomVoiceLibrary.displayName(code) else findByCode(code).name

    fun findByCode(code: String): ChatterboxVoice =
        allVoices.firstOrNull { it.code == code } ?: allVoices.first()
}
