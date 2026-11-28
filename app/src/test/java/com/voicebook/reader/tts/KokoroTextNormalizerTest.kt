package com.voicebook.reader.tts

import org.junit.Assert.assertEquals
import org.junit.Test

class KokoroTextNormalizerTest {

    @Test
    fun normalize_splitsCamelCaseAndExpandsNumbers() {
        val normalizer = KokoroTextNormalizer()
        val result = normalizer.normalize(
            "It is recommended that you close all other applications before using ALI DiscVIEW 2."
        )
        assertEquals(
            "It is recommended that you close all other applications before using ALI Disc VIEW two.",
            result
        )
    }

    @Test
    fun numberToWords_handlesLargeAndSmallNumbers() {
        assertEquals("zero", KokoroTextNormalizer.numberToWords(0))
        assertEquals("forty two", KokoroTextNormalizer.numberToWords(42))
        assertEquals("one thousand nine hundred sixty nine", KokoroTextNormalizer.numberToWords(1969))
    }
}
