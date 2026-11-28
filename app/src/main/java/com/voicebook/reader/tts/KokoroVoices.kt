package com.voicebook.reader.tts

data class KokoroVoice(
    val speakerId: Int,
    val code: String,
    val name: String,
    val gender: String,
    val accent: String,
    val style: String
)

object KokoroVoices {
    val allVoices: List<KokoroVoice> = listOf(
        // American English - Female
        KokoroVoice(3, "af_heart", "Heart", "Female", "American", "Warm & expressive (Flagship)"),
        KokoroVoice(2, "af_bella", "Bella", "Female", "American", "Clear & expressive"),
        KokoroVoice(7, "af_nova", "Nova", "Female", "American", "Bright & modern"),
        KokoroVoice(9, "af_sarah", "Sarah", "Female", "American", "Calm & natural"),
        KokoroVoice(6, "af_nicole", "Nicole", "Female", "American", "Soft & intimate"),
        KokoroVoice(10, "af_sky", "Sky", "Female", "American", "Light & youthful"),
        KokoroVoice(0, "af_alloy", "Alloy", "Female", "American", "Balanced & steady"),
        KokoroVoice(1, "af_aoede", "Aoede", "Female", "American", "Poetic & smooth"),
        KokoroVoice(4, "af_jessica", "Jessica", "Female", "American", "Crisp & articulate"),
        KokoroVoice(5, "af_kore", "Kore", "Female", "American", "Rich & resonant"),
        KokoroVoice(8, "af_river", "River", "Female", "American", "Gentle & flowing"),

        // American English - Male
        KokoroVoice(11, "am_adam", "Adam", "Male", "American", "Deep & authoritative"),
        KokoroVoice(16, "am_michael", "Michael", "Male", "American", "Warm & narrative"),
        KokoroVoice(15, "am_liam", "Liam", "Male", "American", "Young & conversational"),
        KokoroVoice(17, "am_onyx", "Onyx", "Male", "American", "Rich baritone"),
        KokoroVoice(12, "am_echo", "Echo", "Male", "American", "Smooth & measured"),
        KokoroVoice(13, "am_eric", "Eric", "Male", "American", "Clear & grounded"),
        KokoroVoice(14, "am_fenrir", "Fenrir", "Male", "American", "Bold & dramatic"),
        KokoroVoice(18, "am_puck", "Puck", "Male", "American", "Lively & spirited"),
        KokoroVoice(19, "am_santa", "Santa", "Male", "American", "Older & jolly"),

        // British English - Female
        KokoroVoice(21, "bf_emma", "Emma", "Female", "British", "Crisp & classic"),
        KokoroVoice(20, "bf_alice", "Alice", "Female", "British", "Warm & refined"),
        KokoroVoice(22, "bf_isabella", "Isabella", "Female", "British", "Elegant & poised"),
        KokoroVoice(23, "bf_lily", "Lily", "Female", "British", "Soft & melodic"),

        // British English - Male
        KokoroVoice(26, "bm_george", "George", "Male", "British", "Classic & mature"),
        KokoroVoice(24, "bm_daniel", "Daniel", "Male", "British", "Clear & scholarly"),
        KokoroVoice(25, "bm_fable", "Fable", "Male", "British", "Storyteller tone"),
        KokoroVoice(27, "bm_lewis", "Lewis", "Male", "British", "Steady & composed"),

        // Other Languages
        KokoroVoice(28, "ef_dora", "Dora", "Female", "Spanish", "Expressive Spanish"),
        KokoroVoice(29, "em_alex", "Alex", "Male", "Spanish", "Natural Spanish"),
        KokoroVoice(30, "ff_siwis", "Siwis", "Female", "French", "Melodic French"),
        KokoroVoice(35, "if_sara", "Sara", "Female", "Italian", "Warm Italian"),
        KokoroVoice(36, "im_nicola", "Nicola", "Male", "Italian", "Clear Italian"),
        KokoroVoice(37, "jf_alpha", "Alpha", "Female", "Japanese", "Natural Japanese"),
        KokoroVoice(41, "jm_kumo", "Kumo", "Male", "Japanese", "Calm Japanese"),
        KokoroVoice(42, "pf_dora", "Dora (PT)", "Female", "Portuguese", "Brazilian Portuguese"),
        KokoroVoice(43, "pm_alex", "Alex (PT)", "Male", "Portuguese", "Brazilian Portuguese"),
        KokoroVoice(45, "zf_xiaobei", "Xiaobei", "Female", "Mandarin", "Expressive Mandarin"),
        KokoroVoice(50, "zm_yunxi", "Yunxi", "Male", "Mandarin", "Narrative Mandarin")
    )

    fun findBySpeakerId(speakerId: Int): KokoroVoice {
        return allVoices.firstOrNull { it.speakerId == speakerId } ?: allVoices.first()
    }
}
