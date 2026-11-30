package com.voicebook.reader.tts

import java.io.File
import java.text.Normalizer

/**
 * SentencePiece (unigram) tokenizer reading a `spiece.model` file directly — here the T5 one that
 * Stable Audio Open Small's text encoder uses. Parses just the pieces from the protobuf
 * (ModelProto.pieces: piece / score / type), normalizes like T5 (NFKC, collapsed spaces, "▁"
 * word marks) and segments with Viterbi. Appends </s> (id 1) like the reference app.
 */
class SpieceTokenizer(bytes: ByteArray) {

    private val ids = HashMap<String, Int>()
    private val scores = HashMap<String, Float>()
    private var maxLen = 1
    private var unkId = 2
    private var minScore = 0f

    init {
        var index = 0
        val r = Reader(bytes, 0, bytes.size)
        while (r.more()) {
            val (field, wire) = r.tag()
            if (field == 1 && wire == 2) {
                val (start, end) = r.lengthDelimited()
                parsePiece(Reader(bytes, start, end), index++)
            } else r.skip(wire)
        }
        require(ids.isNotEmpty()) { "spiece.model contains no pieces" }
        minScore = scores.values.minOrNull() ?: 0f
    }

    private fun parsePiece(r: Reader, index: Int) {
        var piece = ""
        var score = 0f
        var type = 1        // NORMAL
        while (r.more()) {
            val (field, wire) = r.tag()
            when {
                field == 1 && wire == 2 -> { val (s, e) = r.lengthDelimited(); piece = String(r.buf, s, e - s, Charsets.UTF_8) }
                field == 2 && wire == 5 -> score = Float.fromBits(r.fixed32())
                field == 3 && wire == 0 -> type = r.varint().toInt()
                else -> r.skip(wire)
            }
        }
        when (type) {
            2 -> unkId = index                                    // UNKNOWN
            1, 4 -> {                                             // NORMAL, USER_DEFINED
                ids[piece] = index
                scores[piece] = score
                if (piece.length > maxLen) maxLen = piece.length
            }
            else -> Unit                                          // CONTROL, UNUSED, BYTE
        }
    }

    fun encode(text: String): IntArray {
        val norm = Normalizer.normalize(text, Normalizer.Form.NFKC).trim().replace(Regex("\\s+"), " ")
        if (norm.isEmpty()) return intArrayOf(EOS)
        val s = "▁" + norm.replace(' ', '▁')
        val n = s.length
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(n + 1)
        val piece = IntArray(n + 1) { -1 }
        best[0] = 0f
        val unkPenalty = minScore - 10f
        for (i in 0 until n) {
            if (best[i] == Float.NEGATIVE_INFINITY) continue
            var matched = false
            for (len in 1..minOf(maxLen, n - i)) {
                val sub = s.substring(i, i + len)
                val id = ids[sub] ?: continue
                matched = true
                val cand = best[i] + (scores[sub] ?: 0f)
                if (cand > best[i + len]) { best[i + len] = cand; from[i + len] = i; piece[i + len] = id }
            }
            if (!matched || best[i + 1] == Float.NEGATIVE_INFINITY) {
                val cand = best[i] + unkPenalty
                if (cand > best[i + 1]) { best[i + 1] = cand; from[i + 1] = i; piece[i + 1] = unkId }
            }
        }
        val out = ArrayList<Int>()
        var pos = n
        while (pos > 0) { out.add(piece[pos]); pos = from[pos] }
        out.reverse()
        // consecutive unknowns collapse into one, as SentencePiece does
        val merged = ArrayList<Int>()
        for (id in out) if (!(id == unkId && merged.lastOrNull() == unkId)) merged.add(id)
        merged.add(EOS)
        return merged.toIntArray()
    }

    private class Reader(val buf: ByteArray, var pos: Int, val end: Int) {
        fun more() = pos < end
        fun varint(): Long {
            var shift = 0; var result = 0L
            while (true) {
                val b = buf[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }
        fun tag(): Pair<Int, Int> { val t = varint().toInt(); return (t ushr 3) to (t and 7) }
        fun fixed32(): Int {
            val v = (buf[pos].toInt() and 0xFF) or ((buf[pos + 1].toInt() and 0xFF) shl 8) or
                ((buf[pos + 2].toInt() and 0xFF) shl 16) or ((buf[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4; return v
        }
        fun lengthDelimited(): Pair<Int, Int> { val len = varint().toInt(); val s = pos; pos += len; return s to pos }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> { val len = varint().toInt(); pos += len }
                5 -> pos += 4
                else -> throw IllegalStateException("unsupported protobuf wire type $wire")
            }
        }
    }

    companion object {
        const val EOS = 1
        fun fromFile(file: File) = SpieceTokenizer(file.readBytes())
    }
}
