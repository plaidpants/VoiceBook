package com.voicebook.reader.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpaceDetectorTest {
    private fun run(vararg lines: String) =
        SpaceDetector.analyze(lines.map { SceneRules.Input(it, 0) })

    @Test fun cathedral() {
        val r = run("They entered the cathedral.", "Light fell through the stained glass onto the pews.", "He waited.")
        assertEquals(Space.CHURCH, r.at(2))
    }

    @Test fun steppingOutEndsTheRoom() {
        val r = run("The great hall was vast and echoing.", "The ballroom glittered.", "Then she stepped out into the night.", "The stars were bright.")
        assertEquals(Space.HALL, r.at(1))
        assertNull(r.at(3))
    }

    @Test fun figurativeRoomIgnored() {
        val r = run("There was no room for doubt.", "He made room for her.", "She had room to think.")
        r.perSentence.forEach { assertNull(it) }
    }

    @Test fun theater() {
        val r = run("The theatre was packed.", "The curtain rose and the audience fell silent.", "A man walked on.")
        assertEquals(Space.THEATER, r.at(2))
    }
}
