package com.voicebook.reader.parser

import com.voicebook.reader.model.BookFormat
import com.voicebook.reader.model.BookPage
import com.voicebook.reader.model.Chapter
import com.voicebook.reader.model.Paragraph
import com.voicebook.reader.model.ParsedBook
import com.voicebook.reader.model.Sentence

data class RawChapter(
    val title: String,
    val paragraphs: List<String>
)

object TextSegmenter {

    private const val TARGET_CHARS_PER_PAGE = 1400

    private val abbreviations = setOf(
        "mr.", "mrs.", "ms.", "dr.", "prof.", "sr.", "jr.", "st.",
        "rev.", "gen.", "col.", "lt.", "capt.", "sgt.", "etc.", "vs.",
        "e.g.", "i.e.", "u.s.", "u.k.", "no.", "vol.", "ch.", "p.", "pp."
    )

    fun splitIntoSentences(text: String): List<String> {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return emptyList()

        val result = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < cleaned.length) {
            val ch = cleaned[i]
            current.append(ch)

            if (ch == '.' || ch == '!' || ch == '?') {
                // Consume trailing punctuation or closing quotes/brackets
                while (i + 1 < cleaned.length && cleaned[i + 1] in setOf('.', '!', '?', '"', '\'', '”', '’', ')', ']')) {
                    i++
                    current.append(cleaned[i])
                }

                val candidate = current.toString().trim()
                val nextNonWsIdx = (i + 1 until cleaned.length).firstOrNull { !cleaned[it].isWhitespace() }
                val nextIsBoundary = i + 1 >= cleaned.length || cleaned[i + 1].isWhitespace()
                val continuesWithLowercase = nextNonWsIdx != null && cleaned[nextNonWsIdx].isLowerCase()
                val lastWord = candidate.substringAfterLast(' ').lowercase()
                    .trimEnd('"', '\'', '”', '’', ')', ']')

                val isAbbreviation = ch == '.' && (
                    lastWord in abbreviations ||
                        lastWord.matches(Regex("([a-z]\\.)+"))
                    )

                if (nextIsBoundary && !isAbbreviation && !continuesWithLowercase && candidate.isNotEmpty()) {
                    result.add(candidate)
                    current.clear()
                }
            }
            i++
        }

        val remainder = current.toString().trim()
        if (remainder.isNotEmpty()) {
            result.add(remainder)
        }
        return result
    }

    fun buildParsedBook(
        id: String,
        title: String,
        author: String,
        format: BookFormat,
        rawChapters: List<RawChapter>
    ): ParsedBook {
        val chapters = mutableListOf<Chapter>()
        val pages = mutableListOf<BookPage>()
        val allSentences = mutableListOf<Sentence>()

        var nextSentenceIndex = 0
        var nextParagraphIndex = 0
        var nextPageIndex = 0

        for ((chapterIdx, rawChapter) in rawChapters.withIndex()) {
            val chapterParagraphs = rawChapter.paragraphs
                .map { it.trim() }
                .filter { it.isNotEmpty() }

            if (chapterParagraphs.isEmpty()) continue

            val chapterStartPage = nextPageIndex
            val chapterStartSentence = nextSentenceIndex
            chapters.add(
                Chapter(
                    index = chapters.size,
                    title = rawChapter.title.ifBlank { "Chapter ${chapters.size + 1}" },
                    startPage = chapterStartPage,
                    startSentenceIndex = chapterStartSentence
                )
            )
            val resolvedChapterIndex = chapters.lastIndex

            var pageParagraphs = mutableListOf<Paragraph>()
            var currentPageChars = 0

            fun flushPage() {
                if (pageParagraphs.isNotEmpty()) {
                    pages.add(
                        BookPage(
                            pageIndex = nextPageIndex,
                            chapterIndex = resolvedChapterIndex,
                            chapterTitle = chapters[resolvedChapterIndex].title,
                            paragraphs = pageParagraphs.toList()
                        )
                    )
                    nextPageIndex++
                    pageParagraphs = mutableListOf()
                    currentPageChars = 0
                }
            }

            for (paraText in chapterParagraphs) {
                val sentenceStrings = splitIntoSentences(paraText)
                if (sentenceStrings.isEmpty()) continue

                if (currentPageChars > 0 && currentPageChars + paraText.length > TARGET_CHARS_PER_PAGE) {
                    flushPage()
                }

                val targetPageIdx = nextPageIndex
                val paraSentences = sentenceStrings.map { sText ->
                    val s = Sentence(
                        index = nextSentenceIndex++,
                        text = sText,
                        paragraphIndex = nextParagraphIndex,
                        pageIndex = targetPageIdx,
                        chapterIndex = resolvedChapterIndex
                    )
                    allSentences.add(s)
                    s
                }

                pageParagraphs.add(
                    Paragraph(
                        index = nextParagraphIndex++,
                        chapterIndex = resolvedChapterIndex,
                        pageIndex = targetPageIdx,
                        sentences = paraSentences
                    )
                )
                currentPageChars += paraText.length
            }
            flushPage()
        }

        if (pages.isEmpty()) {
            val fallbackSentence = Sentence(
                index = 0,
                text = "(This book appears to have no readable text.)",
                paragraphIndex = 0,
                pageIndex = 0,
                chapterIndex = 0
            )
            allSentences.add(fallbackSentence)
            chapters.add(Chapter(0, title, 0, 0))
            pages.add(
                BookPage(
                    pageIndex = 0,
                    chapterIndex = 0,
                    chapterTitle = title,
                    paragraphs = listOf(Paragraph(0, 0, 0, listOf(fallbackSentence)))
                )
            )
        }

        return ParsedBook(
            id = id,
            title = title,
            author = author,
            format = format,
            chapters = chapters,
            pages = pages,
            allSentences = allSentences
        )
    }
}
