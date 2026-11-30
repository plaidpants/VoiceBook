package com.voicebook.reader.parser

import com.voicebook.reader.parser.DialogueAnalyzer.Gender
import com.voicebook.reader.parser.DialogueAnalyzer.InputSentence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogueAnalyzerTest {

    private fun plan(vararg paragraphs: List<String>) =
        DialogueAnalyzer.analyze(paragraphs.flatMapIndexed { p, sentences -> sentences.map { InputSentence(it, p) } })

    private fun speakers(plan: DialogueAnalyzer.Plan) =
        plan.segments.flatten().filter { it.dialogue }.map { it.speaker }

    @Test
    fun separatesNarrationFromDialogue() {
        val p = plan(listOf("“I don't think so,” Anna said, glancing at the door.", "“Not tonight.”"))
        val segs = p.segments.flatten()
        assertTrue(segs[0].dialogue)
        assertFalse(segs[1].dialogue)
        assertTrue(segs[2].dialogue)
        assertEquals(listOf("Anna", "Anna"), speakers(p))
    }

    @Test
    fun speechTagsAndTurnTaking() {
        val p = plan(
            listOf("Tom met Anna in the hall. Anna smiled at Tom."),
            listOf("“Hello,” said Tom."),
            listOf("“Hello yourself,” Anna replied."),
            listOf("“Are you coming?”"),
            listOf("“In a minute.”")
        )
        assertEquals(listOf("Tom", "Anna", "Tom", "Anna"), speakers(p))
    }

    @Test
    fun pronounsUseTheConversationPartner() {
        val p = plan(
            listOf("Tom and Anna sat down. Tom looked at Anna, and she looked back at him."),
            listOf("“Well?” said Tom."),
            listOf("“Well what?” she asked.")
        )
        assertEquals(listOf("Tom", "Anna"), speakers(p))
        assertEquals(Gender.FEMALE, p.characters.first { it.name == "Anna" }.gender)
    }

    @Test
    fun singleQuoteBooksAndApostrophes() {
        val lines = (1..12).map { listOf("'It's mine,' said the Hatter. 'Don't touch it.'") }
        val p = plan(listOf("The Hatter and Alice sat at the table with the Hatter."), *lines.toTypedArray())
        val segs = p.segments.flatten()
        assertTrue(segs.any { it.dialogue && it.text.startsWith("'It's mine") && it.speaker == "Hatter" })
        assertTrue(segs.any { !it.dialogue && it.text.contains("said the Hatter") })
    }

    @Test
    fun titlesGiveGender() {
        val p = plan(
            listOf("Mrs. Weston and Mr. Knightley talked with Mrs. Weston."),
            listOf("“Indeed,” said Mrs. Weston."),
            listOf("“Just so,” said Mr. Knightley.")
        )
        assertEquals(Gender.FEMALE, p.characters.first { it.name == "Mrs. Weston" }.gender)
        assertEquals(Gender.MALE, p.characters.first { it.name == "Mr. Knightley" }.gender)
    }
}
