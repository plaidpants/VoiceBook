package com.voicebook.reader.tts

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Byte-level BPE tokenizer (GPT-2 style) reading a Hugging Face `tokenizer.json`.
 * Handles added/special tokens (e.g. Chatterbox's `[laugh]`, `[sigh]`) by splitting them out
 * before the regular pre-tokenizer runs, the same way the `tokenizers` library does.
 */
class Gpt2BpeTokenizer(tokenizerJsonText: String) {

    private val vocab: Map<String, Int>
    private val mergeRanks: Map<String, Int>
    private val addedTokens: Map<String, Int>
    private val addedPattern: Regex?
    private val byteEncoder: Array<String> = buildByteEncoder()
    private val cache = HashMap<String, IntArray>()

    init {
        val root = Json.parseToJsonElement(tokenizerJsonText).jsonObject
        val model = root["model"]?.jsonObject ?: throw IllegalArgumentException("tokenizer.json: missing model")

        val v = HashMap<String, Int>(60_000)
        for ((k, value) in model["vocab"]!!.jsonObject) v[k] = value.jsonPrimitive.int
        vocab = v

        val ranks = HashMap<String, Int>(60_000)
        model["merges"]!!.jsonArray.forEachIndexed { rank, el ->
            val (a, b) = if (el is JsonArray) {
                el[0].jsonPrimitive.content to el[1].jsonPrimitive.content
            } else {
                val s = (el as JsonPrimitive).content
                val sp = s.indexOf(' ')
                s.substring(0, sp) to s.substring(sp + 1)
            }
            ranks["$a\u0000$b"] = rank
        }
        mergeRanks = ranks

        val added = LinkedHashMap<String, Int>()
        root["added_tokens"]?.jsonArray?.forEach { el ->
            val o = el.jsonObject
            added[o["content"]!!.jsonPrimitive.content] = o["id"]!!.jsonPrimitive.int
        }
        addedTokens = added
        addedPattern = if (added.isEmpty()) null else Regex(
            added.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        )
    }

    /** Encodes text (no special tokens added; callers append what the model expects). */
    fun encode(text: String): IntArray {
        val out = ArrayList<Int>()
        var last = 0
        val pattern = addedPattern
        if (pattern != null) {
            for (m in pattern.findAll(text)) {
                if (m.range.first > last) encodeOrdinary(text.substring(last, m.range.first), out)
                out.add(addedTokens.getValue(m.value))
                last = m.range.last + 1
            }
        }
        if (last < text.length) encodeOrdinary(text.substring(last), out)
        return out.toIntArray()
    }

    fun tokenId(token: String): Int? = addedTokens[token] ?: vocab[token]

    private fun encodeOrdinary(text: String, out: MutableList<Int>) {
        for (m in PRE_TOKENIZE.findAll(text)) {
            val bytes = m.value.toByteArray(StandardCharsets.UTF_8)
            val sb = StringBuilder(bytes.size)
            for (b in bytes) sb.append(byteEncoder[b.toInt() and 0xFF])
            val word = sb.toString()
            val ids = cache.getOrPut(word) { bpe(word) }
            for (id in ids) out.add(id)
        }
    }

    private fun bpe(word: String): IntArray {
        vocab[word]?.let { return intArrayOf(it) }
        // Split into "characters" of the byte-level alphabet (all are single BMP chars).
        val parts = ArrayList<String>(word.length)
        for (ch in word) parts.add(ch.toString())

        while (parts.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestIdx = -1
            for (i in 0 until parts.size - 1) {
                val r = mergeRanks["${parts[i]}\u0000${parts[i + 1]}"] ?: continue
                if (r < bestRank) {
                    bestRank = r
                    bestIdx = i
                }
            }
            if (bestIdx < 0) break
            val a = parts[bestIdx]
            val b = parts[bestIdx + 1]
            // Merge every occurrence of the best pair, left to right.
            val merged = ArrayList<String>(parts.size)
            var i = 0
            while (i < parts.size) {
                if (i < parts.size - 1 && parts[i] == a && parts[i + 1] == b) {
                    merged.add(a + b)
                    i += 2
                } else {
                    merged.add(parts[i])
                    i += 1
                }
            }
            parts.clear()
            parts.addAll(merged)
        }
        return IntArray(parts.size) { vocab[parts[it]] ?: 0 }
    }

    companion object {
        // The GPT-2 pre-tokenizer regex (ByteLevel use_regex=true).
        private val PRE_TOKENIZE = Regex(
            "'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+"
        )

        private fun buildByteEncoder(): Array<String> {
            val bs = ArrayList<Int>()
            for (i in '!'.code..'~'.code) bs.add(i)
            for (i in '¡'.code..'¬'.code) bs.add(i)
            for (i in '®'.code..'ÿ'.code) bs.add(i)
            val cs = ArrayList<Int>(bs)
            var n = 0
            for (b in 0 until 256) {
                if (b !in bs) {
                    bs.add(b)
                    cs.add(256 + n)
                    n++
                }
            }
            val table = Array(256) { "" }
            for (i in bs.indices) table[bs[i]] = cs[i].toChar().toString()
            return table
        }

        fun fromFile(file: File): Gpt2BpeTokenizer =
            Gpt2BpeTokenizer(file.readText(StandardCharsets.UTF_8))
    }
}
