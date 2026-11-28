package com.voicebook.reader.tts

data class SupertonicVoice(
    val speakerId: Int,
    val code: String,
    val name: String,
    val gender: String,
    val style: String
)

object SupertonicVoices {
    val allVoices: List<SupertonicVoice> = listOf(
        SupertonicVoice(0, "F1", "Female 1 (Clara)", "Female", "Warm & natural narration"),
        SupertonicVoice(1, "F2", "Female 2 (Elena)", "Female", "Clear & expressive"),
        SupertonicVoice(2, "F3", "Female 3 (Maya)", "Female", "Bright & youthful"),
        SupertonicVoice(3, "F4", "Female 4 (Nora)", "Female", "Calm & steady"),
        SupertonicVoice(4, "F5", "Female 5 (Sofia)", "Female", "Soft & melodic"),
        SupertonicVoice(5, "M1", "Male 1 (Marcus)", "Male", "Deep & narrative"),
        SupertonicVoice(6, "M2", "Male 2 (David)", "Male", "Clear & conversational"),
        SupertonicVoice(7, "M3", "Male 3 (Julian)", "Male", "Rich & authoritative"),
        SupertonicVoice(8, "M4", "Male 4 (Leo)", "Male", "Energetic & crisp"),
        SupertonicVoice(9, "M5", "Male 5 (Arthur)", "Male", "Measured & classic")
    )

    fun findBySpeakerId(speakerId: Int): SupertonicVoice {
        return allVoices.firstOrNull { it.speakerId == speakerId } ?: allVoices.first()
    }
}
