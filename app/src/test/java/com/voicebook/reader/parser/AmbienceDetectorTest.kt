package com.voicebook.reader.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AmbienceDetectorTest {
    private fun run(vararg lines: String, chapter: (Int) -> Int = { 0 }) =
        AmbienceDetector.analyze(lines.mapIndexed { i, t -> AmbienceDetector.InputSentence(t, chapter(i)) })

    @Test fun rainNeedsTwoClues() {
        val r = run("It was raining, and puddles had gathered in the lane.", "She walked on.", "She knocked.")
        assertEquals(Ambience.RAIN, r.at(0))
        assertEquals(Ambience.RAIN, r.at(2))
    }

    @Test fun oneClueStaysSilent() {
        val r = run("It was raining.", "She walked on.", "She knocked at the door.")
        assertNull(r.at(2))
    }

    @Test fun figurativeIgnored() {
        val r = run("A rain of arrows fell.", "A storm of applause followed.", "A sea of faces looked up.")
        r.perSentence.forEach { assertNull(it) }
    }

    @Test fun stopCueEnds() {
        val r = run("The rain lashed the windows and the puddles grew.", "They waited.", "At last the rain stopped.", "They went out.")
        assertEquals(Ambience.RAIN, r.at(1))
        assertNull(r.at(3))
    }

    @Test fun chapterBreakResets() {
        val r = run("Thunder rolled and lightning split the sky.", "They ran.", "Morning in the city.", chapter = { if (it < 2) 0 else 1 })
        assertEquals(Ambience.STORM, r.at(1))
        assertNull(r.at(2))
    }

    @Test fun riverAndTavern() {
        assertEquals(Ambience.RIVER, run("The brook babbled over the stones.", "He sat by the bank.").at(1))
        assertEquals(Ambience.CROWD, run("The tavern was crowded and noisy.", "The landlord brought ale and the hubbub grew.", "He sat.").at(2))
    }
}
