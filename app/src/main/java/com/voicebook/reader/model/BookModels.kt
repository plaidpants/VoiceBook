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
    SYSTEM_TTS("Android System TTS")
}

@Serializable
data class ReaderPreferences(
    val engineType: TtsEngineType = TtsEngineType.KOKORO_AI,
    val kokoroSpeakerId: Int = 3,
    val supertonicSpeakerId: Int = 0,
    val phononVoiceCode: String = "default",
    val chatterboxVoiceCode: String = "default",
    /** SAF tree URI of a folder of voice samples for Chatterbox voice cloning. */
    val chatterboxVoiceFolderUri: String? = null,
    val systemVoiceName: String? = null,
    val speechSpeed: Float = 1.0f,
    val volume: Float = 1.0f,
    val fontSizeSp: Float = 19f,
    val lineHeightMultiplier: Float = 1.55f,
    val theme: ReaderTheme = ReaderTheme.SEPIA,
    val font: ReaderFont = ReaderFont.SERIF
)
