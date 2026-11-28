package com.voicebook.reader.tts

import org.junit.Assert.assertTrue
import org.junit.Test

class UnigramTokenizerTest {

    @Test
    fun encode_segmentsWithMetaspaceAndByteFallback() {
        val json = """
            {
              "model": {
                "type": "Unigram",
                "unk_id": 0,
                "vocab": [
                  ["<unk>", 0.0],
                  ["\u2581Hello", -1.0],
                  ["\u2581world", -1.0],
                  ["!", -1.0],
                  ["<0x21>", -5.0]
                ]
              }
            }
        """.trimIndent()

        val tok = UnigramTokenizer(json)
        val ids = tok.encode("Hello world!")
        assertTrue(ids.contentEquals(longArrayOf(1L, 2L, 3L)))
    }
}
