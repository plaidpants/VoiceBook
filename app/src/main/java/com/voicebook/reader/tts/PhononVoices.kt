package com.voicebook.reader.tts

data class PhononVoice(
    val code: String,
    val name: String,
    val gender: String,
    val accent: String,
    val style: String
)

object PhononVoices {
    val allVoices: List<PhononVoice> = listOf(
        PhononVoice("default", "Default", "Neutral", "Standard", "Phonon default voice"),
        PhononVoice("NbpkqMVS3CJeq2j8", "Zoey", "Female", "American", "Playful & upbeat"),
        PhononVoice("NIWIOv5vTi5eRMj8", "Juniper", "Female", "American", "Cheerful & resonant"),
        PhononVoice("vjFyp2BcCyTlUmYb", "Everly", "Female", "American", "Soft & relaxed"),
        PhononVoice("4SZHfMpw-p46Ywgs", "Harper", "Female", "American", "Modern & friendly"),
        PhononVoice("bXwrkHhURL1VFJdG", "Hadley", "Female", "American", "Even-toned & crisp"),
        PhononVoice("nGzMHMPAWGaJFHOo", "Delia", "Female", "American", "Low & grounded"),
        PhononVoice("LMDIYE0Oa377Qh6Z", "Easton", "Male", "American", "Punchy & crisp"),
        PhononVoice("40QrMVgAxFiUnP9f", "Micah", "Male", "American", "Buoyant & energetic"),
        PhononVoice("0zLApsZfVLLNaEGl", "Trevor", "Male", "American", "Warm resonant mid-low"),
        PhononVoice("_6Aslh2DxfmnRLmP", "Russell", "Male", "American", "Encouraging & clear"),
        PhononVoice("qIxlZ7Ei8KvWlyQH", "Preston", "Male", "American", "Focused & steady"),
        PhononVoice("d9XCyhjo4JhkHF1d", "Miles", "Male", "American", "Resonant & dynamic"),
        PhononVoice("6PWnV0Nq4wu7RVBT", "Maeve", "Female", "British", "Attentive & warm"),
        PhononVoice("GgfEkEJtxZR7gnpy", "Freya", "Female", "British", "Bright & youthful"),
        PhononVoice("uem82D50GRv2Dwma", "Pippa", "Female", "British", "Confident & upbeat"),
        PhononVoice("X6NceqF285Gr04gb", "Alfie", "Male", "British", "Punchy & articulate")
    )

    fun findByCode(code: String): PhononVoice {
        return allVoices.firstOrNull { it.code == code } ?: allVoices.first()
    }
}
