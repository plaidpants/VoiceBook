package com.voicebook.reader.tts

import java.io.File

/**
 * Normalizes text before passing it to Sherpa-ONNX Kokoro TTS so that
 * numbers, CamelCase identifiers (e.g. "DiscVIEW"), hyphenated words,
 * and inflected/OOV words are pronounced instead of skipped.
 */
class KokoroTextNormalizer(lexiconPaths: List<String> = emptyList()) {

    private val knownWords: HashSet<String> = HashSet<String>(131072).apply {
        for (path in lexiconPaths) {
            val file = File(path)
            if (!file.exists()) continue
            runCatching {
                file.forEachLine { line ->
                    val spaceIdx = line.indexOfFirst { it == ' ' || it == '\t' }
                    if (spaceIdx > 0) {
                        add(line.substring(0, spaceIdx).lowercase())
                    }
                }
            }
        }
    }

    fun normalize(raw: String): String {
        if (raw.isBlank()) return raw

        var text = raw
            .replace('\u201C', '"')
            .replace('\u201D', '"')
            .replace('\u2018', '\'')
            .replace('\u2019', '\'')
            .replace("\u2014", ", ")
            .replace("\u2013", " ")
            .replace("\u2026", "...")
            .replace("%", " percent")
            .replace("&", " and ")

        // Replace currency like $42 or $12.50
        text = Regex("\\$(\\d+)(?:\\.(\\d{1,2}))?").replace(text) { m ->
            val dollars = m.groupValues[1].toLongOrNull() ?: 0L
            val cents = m.groupValues[2].toIntOrNull()
            if (cents != null && cents > 0) {
                "${numberToWords(dollars)} dollars and ${numberToWords(cents.toLong())} cents"
            } else {
                "${numberToWords(dollars)} dollars"
            }
        }

        // Replace standalone integers
        text = Regex("\\b\\d{1,9}\\b").replace(text) { m ->
            val num = m.value.toLongOrNull() ?: return@replace m.value
            numberToWords(num)
        }

        // Split hyphenated words when the full hyphenated form isn't in lexicon
        text = Regex("\\b([A-Za-z]+)-([A-Za-z]+)\\b").replace(text) { m ->
            if (knownWords.isNotEmpty() && m.value.lowercase() in knownWords) {
                m.value
            } else {
                "${m.groupValues[1]} ${m.groupValues[2]}"
            }
        }

        // Split CamelCase words (e.g. DiscVIEW -> Disc VIEW, eBook -> e Book) if not in lexicon
        text = Regex("\\b[A-Za-z]{3,}\\b").replace(text) { m ->
            val word = m.value
            if (knownWords.isNotEmpty() && word.lowercase() in knownWords) {
                word
            } else {
                val split = splitCamelCase(word)
                if (split != word) split else word
            }
        }

        return text.replace(Regex("\\s+"), " ").trim()
    }

    private fun splitCamelCase(word: String): String {
        return word
            .replace(Regex("([a-z])([A-Z])"), "$1 $2")
            .replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2")
    }

    companion object {
        private val ones = arrayOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
            "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
            "seventeen", "eighteen", "nineteen"
        )
        private val tens = arrayOf(
            "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"
        )

        fun numberToWords(n: Long): String {
            if (n == 0L) return "zero"
            if (n < 0L) return "minus ${numberToWords(-n)}"
            val parts = mutableListOf<String>()
            var rem = n
            if (rem >= 1_000_000_000L) {
                parts.add("${numberToWords(rem / 1_000_000_000L)} billion")
                rem %= 1_000_000_000L
            }
            if (rem >= 1_000_000L) {
                parts.add("${numberToWords(rem / 1_000_000L)} million")
                rem %= 1_000_000L
            }
            if (rem >= 1_000L) {
                parts.add("${numberToWords(rem / 1_000L)} thousand")
                rem %= 1_000L
            }
            if (rem >= 100L) {
                parts.add("${ones[(rem / 100L).toInt()]} hundred")
                rem %= 100L
            }
            if (rem >= 20L) {
                val t = tens[(rem / 10L).toInt()]
                val o = (rem % 10L).toInt()
                parts.add(if (o > 0) "$t ${ones[o]}" else t)
            } else if (rem > 0L) {
                parts.add(ones[rem.toInt()])
            }
            return parts.joinToString(" ")
        }
    }
}
