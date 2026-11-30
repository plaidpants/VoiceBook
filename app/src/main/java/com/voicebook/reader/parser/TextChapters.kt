package com.voicebook.reader.parser

/**
 * Finds chapters in a plain text book from heading lines written as ordinary text:
 * "Chapter 1", "CHAPTER XII. The Storm", "Part Two", "Book III", "Prologue", or a Roman numeral
 * on its own line. A table of contents (headings with nothing between them) is folded into the
 * front matter, so it doesn't turn into dozens of empty chapters. Plain Kotlin, tested off-device.
 */
object TextChapters {

    private const val NUMBER_WORDS = "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|" +
        "fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|" +
        "first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|eleventh|twelfth|last|final"
    private const val NUM = "(?:\\d{1,4}|[ivxlcdm]{1,8}|(?:the\\s+)?(?:$NUMBER_WORDS)(?:[- ](?:$NUMBER_WORDS))*)"
    private const val SEP = "[.:\\-–—)]?"

    /** "Chapter 1", "Part Two: The Return", "BOOK III." ... */
    private val NUMBERED = Regex(
        "^(?:chapter|chap\\.|part|book|section|volume|vol\\.|act|canto|episode)\\s+$NUM$SEP(?:\\s+(.{1,70}))?$",
        RegexOption.IGNORE_CASE
    )
    /** "Prologue", "Epilogue: Ten Years Later" ... */
    private val NAMED = Regex(
        "^(?:prologue|epilogue|preface|foreword|introduction|interlude|afterword|postscript)$SEP(?:\\s+(.{1,70}))?$",
        RegexOption.IGNORE_CASE
    )
    /** A Roman numeral (capitals) or a number alone on a line: "XII", "IV.", "12". Not a lone "I". */
    private val BARE = Regex("^(?:[IVXLCDM]{2,8}|[VXLCDM]|\\d{1,3})\\.?$")

    /** "I. The Absence of Mr Glass": a Roman numeral, a full stop and a capitalised title. */
    private val ROMAN_TITLED = Regex("^[IVXLCDM]{1,8}[.:]\\s+(\\p{Lu}.{0,70})$")

    /** A short line in capitals ("THE LITTLE YELLOW TULIP"): only used when a book has no other headings. */
    private fun isCapsTitle(p: String): Boolean {
        val letters = p.filter { it.isLetter() }
        return letters.length >= 4 && letters.none { it.isLowerCase() } && p.length <= 70 &&
            p.last() !in ".,;:" && p.split(' ').size <= 10 && !isSceneBreak(p)
    }

    fun isHeading(paragraph: String, capsTitles: Boolean = false, loneI: Boolean = false): Boolean {
        val p = paragraph.trim()
        if (p.isEmpty() || p.length > 90) return false
        if (BARE.matches(p)) return true
        if (loneI && (p == "I" || p == "I.")) return true
        if (capsTitles && isCapsTitle(p)) return true
        ROMAN_TITLED.matchEntire(p)?.let { m ->
            val title = m.groupValues[1].trim()
            return title.last() !in ".,;" && title.split(' ').size <= 10
        }
        val m = NUMBERED.matchEntire(p) ?: NAMED.matchEntire(p) ?: return false
        // the words after the number must read like a title, not carry on a sentence
        val rest = m.groupValues.getOrNull(1).orEmpty().trim()
        if (rest.isEmpty()) return true
        val first = rest.first()
        val sepBefore = p.substring(0, p.length - rest.length).trimEnd().lastOrNull()?.let { it in ".:-–—)" } == true
        return sepBefore || first.isUpperCase() && rest.last() !in ",;"
    }

    /** A short line after a heading that reads like its title ("The Beginning"), not a sentence. */
    private fun looksLikeSubtitle(p: String): Boolean {
        val t = p.trim()
        return t.length in 2..60 && !isHeading(t) && t.last() !in ".!?,;:\"”’'" && t.split(' ').size <= 9
    }

    /**
     * Splits [paragraphs] into chapters at heading lines. Returns one chapter titled [fallbackTitle]
     * when fewer than two real chapters are found. Headings stay in the text (they're read aloud).
     */
    fun split(paragraphs: List<String>, fallbackTitle: String, minBodyChars: Int = 300): List<RawChapter> {
        val found = split(paragraphs, fallbackTitle, minBodyChars, capsTitles = false)
        if (found.size > 1) return found
        // no "Chapter ..." style headings: try lines in capitals (collections of stories often use those)
        return split(paragraphs, fallbackTitle, minBodyChars, capsTitles = true)
    }

    private fun split(paragraphs: List<String>, fallbackTitle: String, minBodyChars: Int, capsTitles: Boolean): List<RawChapter> {
        // a lone "I" is a word, unless the book also numbers a "II" the same way
        val loneI = paragraphs.any { it.trim().trimEnd('.') == "II" }
        class Ch(var title: String, val paragraphs: MutableList<String>, var body: Int, val heading: Boolean)
        val chapters = ArrayList<Ch>()
        var current = Ch(fallbackTitle, ArrayList(), 0, heading = false)
        var i = 0
        while (i < paragraphs.size) {
            val p = paragraphs[i]
            if (isHeading(p, capsTitles, loneI)) {
                if (current.paragraphs.isNotEmpty()) chapters += current
                val ch = Ch(p.trim().trimEnd('.', ':'), mutableListOf(p), 0, heading = true)
                val next = paragraphs.getOrNull(i + 1)
                if (next != null && looksLikeSubtitle(next)) {
                    ch.title = "${ch.title}: ${next.trim()}"
                    ch.paragraphs += next
                    i++
                }
                current = ch
            } else {
                current.paragraphs += p
                current.body += p.length
            }
            i++
        }
        if (current.paragraphs.isNotEmpty()) chapters += current

        // Chapters with (almost) no text of their own: a heading-only one right before another
        // heading ("Part One" then "Chapter 1") joins the next one; any other (a table of contents)
        // folds into the chapter before it.
        val merged = ArrayList<Ch>()
        var carry: Ch? = null
        for ((idx, c) in chapters.withIndex()) {
            var ch = c
            carry?.let { pre -> ch = Ch(c.title, (pre.paragraphs + c.paragraphs).toMutableList(), pre.body + c.body, c.heading); carry = null }
            val next = chapters.getOrNull(idx + 1)
            val empty = ch.body < minBodyChars
            val before = chapters.getOrNull(idx - 1)
            if (empty && ch.heading && ch.paragraphs.size <= 2 && next != null && next.heading && next.body >= minBodyChars &&
                (before == null || before.body >= minBodyChars)) {
                carry = ch; continue
            }
            val prev = merged.lastOrNull()
            if (empty && prev != null) { prev.paragraphs += ch.paragraphs; prev.body += ch.body } else merged += ch
        }
        carry?.let { pre -> merged.lastOrNull()?.let { it.paragraphs += pre.paragraphs } ?: merged.add(pre) }

        if (merged.count { it.heading } < (if (capsTitles) 3 else 2)) return listOf(RawChapter(fallbackTitle, paragraphs))
        // a title line or two before the first heading: part of the first chapter, not a chapter of its own
        if (merged.size > 1 && !merged[0].heading && merged[0].body < minBodyChars) {
            val front = merged.removeAt(0)
            merged[0] = Ch(merged[0].title, (front.paragraphs + merged[0].paragraphs).toMutableList(), front.body + merged[0].body, true)
        }
        return merged.map { RawChapter(it.title, it.paragraphs) }
    }

    /** "* * *", "***", "#", "~", "• • •" ...: a scene break inside a chapter. */
    private val SCENE_BREAK = Regex("^[\\s*#~•·—\\-_=+]{1,20}$")
    fun isSceneBreak(paragraph: String): Boolean {
        val t = paragraph.trim()
        return t.isNotEmpty() && t.length <= 20 && SCENE_BREAK.matches(t)
    }
}
