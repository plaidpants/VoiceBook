package com.voicebook.reader.tts

/** KittenTTS v0.8 voices (sherpa-onnx speaker ids; names as in KittenTTS). */
data class KittenVoice(val speakerId: Int, val name: String, val gender: String)

object KittenVoices {
    val allVoices = listOf(
        KittenVoice(0, "Jasper", "Male"),
        KittenVoice(1, "Bella", "Female"),
        KittenVoice(2, "Bruno", "Male"),
        KittenVoice(3, "Luna", "Female"),
        KittenVoice(4, "Hugo", "Male"),
        KittenVoice(5, "Rosie", "Female"),
        KittenVoice(6, "Leo", "Male"),
        KittenVoice(7, "Kiki", "Female")
    )

    fun find(speakerId: Int): KittenVoice = allVoices.firstOrNull { it.speakerId == speakerId } ?: allVoices[1]
}
