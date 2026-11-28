package com.voicebook.reader.parser

import com.voicebook.reader.model.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSegmenterTest {

    @Test
    fun splitIntoSentences_handlesAbbreviationsAndQuotes() {
        val input = "Dr. Smith went to Washington, U.S.A. yesterday. \"Wait!\" she said. Is that true?"
        val sentences = TextSegmenter.splitIntoSentences(input)
        assertEquals(3, sentences.size)
        assertEquals("Dr. Smith went to Washington, U.S.A. yesterday.", sentences[0])
        assertEquals("\"Wait!\" she said.", sentences[1])
        assertEquals("Is that true?", sentences[2])
    }

    @Test
    fun buildParsedBook_paginatesAndIndexesAllSentences() {
        val longParagraph = List(30) { "This is sentence number $it in a long chapter." }.joinToString(" ")
        val book = TextSegmenter.buildParsedBook(
            id = "test-1",
            title = "Sample Book",
            author = "Tester",
            format = BookFormat.TXT,
            rawChapters = listOf(
                RawChapter("Chapter One", listOf(longParagraph, longParagraph))
            )
        )
        assertTrue(book.totalPages >= 2)
        assertEquals(60, book.totalSentences)
        assertEquals(0, book.allSentences.first().index)
        assertEquals(59, book.allSentences.last().index)
    }

    @Test
    fun epubHtmlExtraction_stripsScriptsAndPreservesParagraphs() {
        val html = """
            <html><head><title>Ignored</title><style>body{}</style></head>
            <body>
            <h1>Chapter I</h1>
            <p>First &ldquo;quoted&rdquo; paragraph.</p>
            <script>alert('x');</script>
            <p>Second&mdash;paragraph.</p>
            </body></html>
        """.trimIndent()
        val (heading, paragraphs) = EpubParser.extractTextFromHtml(html)
        assertEquals("Chapter I", heading)
        assertEquals(3, paragraphs.size)
        assertEquals("First \u201Cquoted\u201D paragraph.", paragraphs[1])
        assertEquals("Second\u2014paragraph.", paragraphs[2])
    }
}
