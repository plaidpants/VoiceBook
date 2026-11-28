package com.voicebook.reader.tts

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Pure Kotlin Unigram SentencePiece tokenizer reading Hugging Face `tokenizer.json`,
 * with Metaspace (`▁`) normalization and `<0xXX>` UTF-8 byte fallback.
 */
class UnigramTokenizer(tokenizerJsonText: String) {

    private val pieceToId: Map<String, Int>
    private val pieceScores: Map<String, Double>
    private val unkId: Int

    init {
        val root = Json.parseToJsonElement(tokenizerJsonText).jsonObject
        val model = root["model"]?.jsonObject
            ?: throw IllegalArgumentException("Invalid tokenizer.json: missing model")
        unkId = model["unk_id"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0

        val vocabArr = model["vocab"]?.jsonArray
            ?: throw IllegalArgumentException("Invalid tokenizer.json: missing vocab")

        val ids = HashMap<String, Int>(vocabArr.size)
        val scores = HashMap<String, Double>(vocabArr.size)
        vocabArr.forEachIndexed { idx, el ->
            val pair = el.jsonArray
            val piece = pair[0].jsonPrimitive.content
            val score = pair[1].jsonPrimitive.double
            ids[piece] = idx
            scores[piece] = score
        }
        pieceToId = ids
        pieceScores = scores
    }

    fun encode(text: String): LongArray {
        val cleaned = text.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return LongArray(0)

        // Metaspace: prepend '▁' and replace spaces with '▁'
        val normalized = "\u2581" + cleaned.replace(' ', '\u2581')
        val pieces = viterbiSegment(normalized)
        val result = ArrayList<Long>(pieces.size)

        for (piece in pieces) {
            val id = pieceToId[piece]
            if (id != null) {
                result.add(id.toLong())
            } else {
                val bytes = piece.toByteArray(StandardCharsets.UTF_8)
                for (b in bytes) {
                    val byteToken = "<0x%02X>".format(b.toInt() and 0xFF)
                    result.add((pieceToId[byteToken] ?: unkId).toLong())
                }
            }
        }
        return result.toLongArray()
    }

    private fun viterbiSegment(input: String): List<String> {
        val n = input.length
        val bestScore = DoubleArray(n + 1) { Double.NEGATIVE_INFINITY }
        val bestLen = IntArray(n + 1) { 1 }
        bestScore[0] = 0.0

        for (i in 0 until n) {
            if (bestScore[i].isInfinite()) continue
            val maxSubLen = minOf(16, n - i)
            var matched = false
            for (len in 1..maxSubLen) {
                val sub = input.substring(i, i + len)
                val score = pieceScores[sub]
                if (score != null) {
                    matched = true
                    val cand = bestScore[i] + score
                    if (cand > bestScore[i + len]) {
                        bestScore[i + len] = cand
                        bestLen[i + len] = len
                    }
                }
            }
            if (!matched) {
                // Unknown single char fallback
                val cand = bestScore[i] - 20.0
                if (cand > bestScore[i + 1]) {
                    bestScore[i + 1] = cand
                    bestLen[i + 1] = 1
                }
            }
        }

        val out = ArrayList<String>()
        var pos = n
        while (pos > 0) {
            val len = bestLen[pos]
            out.add(input.substring(pos - len, pos))
            pos -= len
        }
        out.reverse()
        return out
    }

    companion object {
        fun fromFile(file: File): UnigramTokenizer {
            return UnigramTokenizer(file.readText(StandardCharsets.UTF_8))
        }
    }
}
