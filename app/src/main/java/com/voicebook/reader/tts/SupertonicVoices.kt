package com.voicebook.reader.tts

data class SupertonicVoice(
    val speakerId: Int,
    val code: String,
    val name: String,
    val gender: String,
    val style: String
)

object SupertonicVoices {
    /** Voices shipped with the model; the rest are blends the app makes (see [SupertonicModelManager]). */
    const val BASE_COUNT = 10

    private val shipped: List<SupertonicVoice> = listOf(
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

    /**
     * Every same-gender pair of shipped voices, averaged: 10 female + 10 male blends, speaker ids
     * 10..29, in this order (the voice file is built in the same order).
     */
    val blendPairs: List<Pair<Int, Int>> = run {
        fun pairs(ids: List<Int>) = ids.flatMapIndexed { i, a -> ids.drop(i + 1).map { b -> a to b } }
        pairs((0..4).toList()) + pairs((5..9).toList())
    }

    private fun short(v: SupertonicVoice) = v.name.substringAfter("(").substringBefore(")")

    private val blends: List<SupertonicVoice> = blendPairs.mapIndexed { i, (a, b) ->
        val va = shipped[a]; val vb = shipped[b]
        SupertonicVoice(BASE_COUNT + i, "${va.code}+${vb.code}", "${short(va)} + ${short(vb)} blend", va.gender, "Mix of ${short(va)} and ${short(vb)}")
    }

    val allVoices: List<SupertonicVoice> = shipped + blends

    fun findBySpeakerId(speakerId: Int): SupertonicVoice {
        return allVoices.firstOrNull { it.speakerId == speakerId } ?: allVoices.first()
    }
}
