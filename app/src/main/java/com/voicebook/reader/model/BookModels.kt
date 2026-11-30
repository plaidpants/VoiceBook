package com.voicebook.reader.model

import kotlinx.serialization.Serializable

enum class BookFormat {
    EPUB,
    DOCX,
    TXT
}

data class Sentence(
    val index: Int,
    val text: String,
    val paragraphIndex: Int,
    val pageIndex: Int,
    val chapterIndex: Int
)

data class Paragraph(
    val index: Int,
    val chapterIndex: Int,
    val pageIndex: Int,
    val sentences: List<Sentence>
)

data class Chapter(
    val index: Int,
    val title: String,
    val startPage: Int,
    val startSentenceIndex: Int
)

data class BookPage(
    val pageIndex: Int,
    val chapterIndex: Int,
    val chapterTitle: String,
    val paragraphs: List<Paragraph>
)

data class ParsedBook(
    val id: String,
    val title: String,
    val author: String,
    val format: BookFormat,
    val chapters: List<Chapter>,
    val pages: List<BookPage>,
    val allSentences: List<Sentence>
) {
    val totalPages: Int get() = pages.size
    val totalSentences: Int get() = allSentences.size
}

@Serializable
data class Bookmark(
    val id: String,
    val pageIndex: Int,
    val sentenceIndex: Int,
    val snippet: String,
    val createdAt: Long
)

@Serializable
data class RecentBook(
    val id: String,
    val uriString: String,
    val title: String,
    val author: String,
    val format: String,
    val lastPageIndex: Int = 0,
    val lastSentenceIndex: Int = 0,
    val totalPages: Int = 1,
    val totalSentences: Int = 0,
    val lastOpenedAt: Long = 0L,
    val bookmarks: List<Bookmark> = emptyList()
)

@Serializable
enum class ReaderTheme(val label: String) {
    PAPER("Paper"),
    SEPIA("Sepia"),
    DARK("Dark"),
    MIDNIGHT("Midnight")
}

@Serializable
enum class ReaderFont(val label: String) {
    SERIF("Serif"),
    SANS("Sans-Serif"),
    MONO("Monospace")
}

@Serializable
enum class TtsEngineType(val label: String) {
    KOKORO_AI("Kokoro AI (Expressive)"),
    SUPERTONIC_AI("Supertonic AI (Zero-Skip)"),
    PHONON_31M("Phonon 31M (Natural)"),
    PHONON_40M("Phonon 40M (Best quality)"),
    CHATTERBOX_NANO("Chatterbox Nano (Expressive)"),
    KITTEN_TTS("KittenTTS (Light & fast)"),
    PIPER_LIBRITTS("Piper LibriTTS (904 voices)"),
    POCKET_TTS("Pocket TTS (Voice cloning)"),
    SYSTEM_TTS("Android System TTS")
}

@Serializable
data class ReaderPreferences(
    val engineType: TtsEngineType = TtsEngineType.KOKORO_AI,
    val kokoroSpeakerId: Int = 3,
    val supertonicSpeakerId: Int = 0,
    val phononVoiceCode: String = "default",
    val chatterboxVoiceCode: String = "default",
    /** KittenTTS model size: "nano" (fast) or "mini" (fuller, about Kokoro's speed). */
    val kittenModel: String = "nano",
    val kittenSpeakerId: Int = 1,
    val piperSpeakerId: Int = 0,
    /** Pocket TTS clones a voice sample: the same voice list as Chatterbox (built-in + your folder). */
    val pocketVoiceCode: String = "default",
    /** SAF tree URI of a folder of voice samples for Chatterbox voice cloning. */
    val chatterboxVoiceFolderUri: String? = null,
    /** Kokoro: speak dialogue in character voices (narrator = kokoroSpeakerId). */
    val characterVoices: Boolean = false,
    /** Voices for dialogue whose speaker is unknown (by gender). Defaults: Michael, Sarah, Alloy. */
    val dialogueMaleSid: Int = 16,
    val dialogueFemaleSid: Int = 9,
    val dialogueOtherSid: Int = 0,
    /** Per-book voice choices: bookId -> character name -> Kokoro speaker id. */
    val castOverrides: Map<String, Map<String, Int>> = emptyMap(),
    /** Android System TTS character voices: default voice names for unknown speakers (null = narrator voice). */
    val systemDialogueMaleVoice: String? = null,
    val systemDialogueFemaleVoice: String? = null,
    val systemDialogueOtherVoice: String? = null,
    /** Per-book System TTS voice choices: bookId -> character name -> voice name. */
    val systemCastOverrides: Map<String, Map<String, String>> = emptyMap(),
    /**
     * Character voices for Supertonic and Phonon (see CastVoices): engine key -> "male"/"female"/"other"
     * -> voice key, for dialogue whose speaker isn't known.
     */
    val engineDialogueVoices: Map<String, Map<String, String>> = emptyMap(),
    /** bookId -> shuffle seed for automatic casting ("Recast"); 0 / absent = the standard cast. */
    val castSeeds: Map<String, Int> = emptyMap(),
    /** engine key -> bookId -> character name -> voice key. */
    val engineCastOverrides: Map<String, Map<String, Map<String, String>>> = emptyMap(),
    val systemVoiceName: String? = null,
    /** Quiet background sound chosen from the scene (see AmbienceDetector). */
    val ambienceEnabled: Boolean = false,
    /** 0..1, mapped to -36..-12 dB under the narration. */
    val ambienceVolume: Float = 0.5f,
    /** Use AI-generated (Stable Audio) loops when that model is installed; generated beds otherwise. */
    val aiAmbience: Boolean = true,
    /** Let a small on-phone language model find settings the word rules miss (needs its model). */
    val smartScenes: Boolean = true,
    /** AI sound length in takes of ~10 s each (1-3): longer loops repeat less often but take longer to make. */
    val aiSoundTakes: Int = 1,
    /** Background sounds chosen by hand, per book id: "firstSentence-lastSentence|choice" (see ReaderViewModel.SoundOverride). */
    val ambienceOverrides: Map<String, List<String>> = emptyMap(),
    /** Reverb on the voice that matches the scene's space (room, hall, church, cave...). */
    val roomAcoustics: Boolean = false,
    /** 0..1, 0.5 = normal. */
    val roomAcousticsStrength: Float = 0.5f,
    val speechSpeed: Float = 1.0f,
    /** Extra pause after each sentence, per engine (TtsEngineType name -> ms at 1x; paragraphs get more). */
    val sentencePauseMs: Map<String, Int> = emptyMap(),
    val volume: Float = 1.0f,
    val fontSizeSp: Float = 19f,
    val lineHeightMultiplier: Float = 1.55f,
    val theme: ReaderTheme = ReaderTheme.SEPIA,
    val font: ReaderFont = ReaderFont.SERIF
)
