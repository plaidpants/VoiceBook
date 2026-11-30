package com.voicebook.reader.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextChaptersTest {
    private val body = "It was a long and winding road through the hills, and the travellers walked it slowly, talking of home and of the sea. ".repeat(4).trim()

    @Test fun headings() {
        listOf("Chapter 1", "CHAPTER XII. The Storm", "Part Two", "Part 2: The Return", "BOOK III", "Chapter Twenty-One",
            "Prologue", "Epilogue: Ten Years Later", "XIV", "IV.", "12", "Chapter the First", "PART ONE", "Chapter 7 The Hunt")
            .forEach { assertTrue(it, TextChapters.isHeading(it)) }
        listOf("I", "Chapter one was the best part of the book, he said.", "Part of the reason was money.", "Book",
            "The chapter 3 ends here", "I went home.", "", "Part two of the plan was simple, and nobody liked it.")
            .forEach { assertFalse(it, TextChapters.isHeading(it)) }
    }

    @Test fun splitsAtHeadings() {
        val paras = listOf("My Book", "by Someone", body, "Chapter 1", "The Beginning", body, body, "Chapter 2", body, "Chapter 3", body)
        val ch = TextChapters.split(paras, "My Book")
        assertEquals(listOf("My Book", "Chapter 1: The Beginning", "Chapter 2", "Chapter 3"), ch.map { it.title })
        assertEquals(paras, ch.flatMap { it.paragraphs })
    }

    @Test fun tableOfContentsStaysInFrontMatter() {
        val toc = listOf("Contents", "Chapter 1", "Chapter 2", "Chapter 3")
        val paras = listOf("My Book", body) + toc + listOf("Chapter 1", body, "Chapter 2", body, "Chapter 3", body)
        val ch = TextChapters.split(paras, "My Book")
        assertEquals(listOf("My Book", "Chapter 1", "Chapter 2", "Chapter 3"), ch.map { it.title })
        assertEquals(listOf("Chapter 1", body), ch[1].paragraphs)
        assertEquals(paras, ch.flatMap { it.paragraphs })
    }

    @Test fun partsAndChapters() {
        val paras = listOf("Part One", "Chapter 1", body, "Chapter 2", body, "Part Two", "Chapter 3", body)
        val ch = TextChapters.split(paras, "X")
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3"), ch.map { it.title })
        assertEquals(paras, ch.flatMap { it.paragraphs })
    }

    @Test fun noHeadingsMeansOneChapter() {
        val paras = listOf(body, body, "* * *", body)
        assertEquals(1, TextChapters.split(paras, "X").size)
        assertTrue(TextChapters.isSceneBreak("* * *"))
        assertTrue(TextChapters.isSceneBreak("#"))
        assertFalse(TextChapters.isSceneBreak("Yes."))
    }
}
