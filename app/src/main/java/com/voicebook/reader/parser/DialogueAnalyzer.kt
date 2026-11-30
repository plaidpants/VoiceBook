package com.voicebook.reader.parser

/**
 * Splits narration from dialogue and guesses who speaks each line, using rules only (no AI).
 *
 * 1. Quotes: finds the book's dialogue marks (double "…"/“…”, or single ‘…’ with apostrophes told
 *    apart), tracking quotes that span sentences and the "new paragraph re-opens the quote"
 *    convention for long speeches.
 * 2. Speaker: one speaker per paragraph (the usual convention). Taken from speech tags next to the
 *    quote ("said Harry", "she asked", "Harry said:"), else an action beat that opens the paragraph
 *    ("Harry frowned. “…”"), else turn-taking in a two-person exchange (A, B, A, B…).
 * 3. Gender: titles (Mr/Mrs…), common first names, and he/she pronouns used near the name across
 *    the whole book. "he said"/"she said" resolve to the last character of that gender mentioned.
 *
 * Pure Kotlin (no Android) so it can be unit-tested on a desktop JVM.
 */
object DialogueAnalyzer {

    enum class Gender { MALE, FEMALE, UNKNOWN }

    data class InputSentence(val text: String, val paragraphIndex: Int)

    /** A piece of one sentence. [speaker] is null for narration; for dialogue it may be null (unknown). */
    data class Segment(val text: String, val dialogue: Boolean, val speaker: String?, val gender: Gender)

    data class Character(val name: String, val gender: Gender, val lines: Int)

    class Plan(
        /** One entry per input sentence, in order. */
        val segments: List<List<Segment>>,
        /** Characters with at least one attributed line, most lines first. */
        val characters: List<Character>
    ) {
        val dialogueSentenceCount: Int get() = segments.count { s -> s.any { it.dialogue } }
    }

    /** First-person narrators ("I said") speak in the narrator's voice. */
    const val NARRATOR = "Narrator"

    // ---------------------------------------------------------------------------------------

    private val SPEECH_VERBS = (
        "said says say asked asks replied replies answered answers cried cries shouted shouts whispered whispers " +
            "muttered mutters murmured murmurs exclaimed exclaims called calls added adds continued continues " +
            "began begins repeated repeats returned returns observed observes remarked remarks protested " +
            "insisted insists interrupted interrupts demanded demands inquired enquired inquires sighed sighs " +
            "laughed laughs yelled yells screamed screams snapped snaps growled growls hissed hisses admitted " +
            "agreed agrees explained explains declared declares told rejoined retorted pleaded pleads urged " +
            "suggested suggests stammered stammers groaned groans grumbled grumbles moaned moans sobbed " +
            "chuckled giggled grinned smiled nodded shrugged gasped breathed roared bellowed barked " +
            "mumbled persisted ventured responded responds warned conceded concluded announced wondered " +
            "joked teased scoffed sneered spluttered faltered quavered thundered wailed went"
        ).split(' ').toSet()

    private val MALE_TITLES = setOf("mr", "sir", "lord", "king", "prince", "father", "uncle", "brother", "duke", "baron", "count", "master", "monsieur", "herr", "señor", "senor")
    private val FEMALE_TITLES = setOf("mrs", "miss", "ms", "lady", "queen", "princess", "mother", "aunt", "sister", "duchess", "baroness", "countess", "madame", "mme", "mademoiselle", "frau", "señora", "senora", "dame")
    private val NEUTRAL_TITLES = setOf("dr", "doctor", "captain", "professor", "prof", "colonel", "major", "general", "sergeant", "officer", "inspector", "detective", "judge", "reverend", "rev")

    private val MALE_NAMES = (
        "james john robert michael william david richard joseph thomas charles christopher daniel matthew anthony mark " +
            "donald steven paul andrew joshua kenneth kevin brian george timothy ronald edward jason jeffrey ryan jacob " +
            "gary nicholas eric jonathan stephen larry justin scott brandon benjamin samuel gregory alexander frank patrick " +
            "raymond jack dennis jerry tyler aaron jose adam henry nathan douglas zachary peter kyle walter ethan jeremy " +
            "harold keith christian roger noah gerald carl terry sean austin arthur lawrence jesse dylan bryan joe jordan " +
            "billy bruce albert willie gabriel logan alan juan wayne roy ralph randy eugene vincent russell elijah louis " +
            "bobby philip johnny harry ron fred frederick hugh oliver edmund edgar alfred harvey frank herbert leonard " +
            "tom tim bill bob dick ned ted sam ben max leo luke liam mason lucas owen caleb isaac hunter connor evan " +
            "jake dan dave mike steve rick nick tony alex chris pat matt will"
        ).split(' ').toSet()
    private val FEMALE_NAMES = (
        "mary patricia jennifer linda elizabeth barbara susan jessica sarah karen nancy lisa betty margaret sandra " +
            "ashley kimberly emily donna michelle dorothy carol amanda melissa deborah stephanie rebecca sharon laura " +
            "cynthia kathleen amy shirley angela helen anna brenda pamela nicole emma samantha katherine christine debra " +
            "rachel catherine carolyn janet ruth maria heather diane virginia julie joyce victoria olivia kelly christina " +
            "lauren joan evelyn judith megan cheryl andrea hannah martha jacqueline frances gloria ann teresa kathryn sara " +
            "janice jean alice madison doris abigail julia judy grace denise amber marilyn beverly danielle theresa sophia " +
            "marie diana brittany natalie isabella charlotte rose alexis kayla jane harriet hermione ginny lily lucy " +
            "beth meg jo amy elinor marianne fanny anne eliza lizzy kitty lydia jenny molly sally polly kate katie " +
            "ella ava mia chloe zoe ellie claire clara eleanor edith agnes florence ada mabel ethel hazel ivy iris"
        ).split(' ').toSet()

    private val NOT_NAMES = setOf(
        "The", "A", "An", "It", "Its", "This", "That", "These", "Those", "There", "Then", "Than", "But", "And", "Or",
        "So", "If", "When", "What", "Where", "Why", "Who", "Whom", "How", "Which", "While", "Yes", "No", "Oh", "Ah",
        "Well", "Now", "Here", "Not", "Nor", "Yet", "As", "At", "By", "For", "From", "In", "On", "Of", "To", "With",
        "He", "She", "His", "Her", "Him", "They", "Them", "Their", "We", "Us", "Our", "You", "Your", "I", "My", "Me",
        "One", "Some", "All", "Every", "Each", "Both", "After", "Before", "Again", "Still", "Just", "Only", "Even",
        "Perhaps", "Indeed", "Very", "Mrs", "Mr", "Miss", "Sir", "Lady", "Lord", "God", "Heaven", "Good", "Dear",
        "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday", "January", "February", "March",
        "April", "May", "June", "July", "August", "September", "October", "November", "December", "Chapter", "Do",
        "Did", "Does", "Is", "Was", "Are", "Were", "Be", "Have", "Had", "Has", "Will", "Would", "Can", "Could",
        "Shall", "Should", "Must", "Let", "Come", "Go", "Look", "See", "Please", "Thank", "Thanks", "Hello", "Goodbye",
        "Nobody", "Everybody", "Somebody", "Anybody", "Nothing", "Everything", "Something", "Anything", "Never",
        "Always", "Sometimes", "Such", "Many", "Much", "More", "Most", "Little", "Few", "Other", "Another", "Same"
    )

    private const val NAME_RE = "(?:(?:Mr|Mrs|Ms|Miss|Dr|Sir|Lady|Lord|Captain|Professor|Prof|Colonel|Major|Aunt|Uncle|Mother|Father|Madame|Monsieur|Inspector|Detective|King|Queen|Prince|Princess)\\.? )?[A-Z][a-z]+(?:[ -][A-Z][a-z]+)?"
    private val PRONOUN_RE = "(?:he|she|He|She|I)"
    private val VERB_RE = "([a-z]+)"
    private val DESCRIPTOR_RE = "(?:the|a|an|his|her|their|my) (?:[a-z]+ ){0,2}(man|woman|boy|girl|lady|gentleman|fellow|lad|lass|king|queen|father|mother|uncle|aunt|brother|sister|son|daughter|husband|wife|old man|old woman|stranger|child|voice|other)"

    // after a quote: `, said Harry` / `said he` / `, Harry said` / `she asked softly` / `the old man said`
    private val AFTER_VERB_THE_NAME = Regex("^\\W*$VERB_RE the ([A-Z][a-z]+(?: [A-Z][a-z]+)?)\\b")
    private val AFTER_THE_NAME_VERB = Regex("^\\W*[Tt]he ([A-Z][a-z]+(?: [A-Z][a-z]+)?)(?: [a-z]+ly)? $VERB_RE\\b")
    private val AFTER_VERB_FIRST = Regex("^\\W*$VERB_RE (?:$PRONOUN_RE|($NAME_RE))\\b")
    private val AFTER_SUBJECT_FIRST = Regex("^\\W*(${PRONOUN_RE}|$NAME_RE)(?: [a-z]+ly)? $VERB_RE\\b")
    private val AFTER_VERB_DESCRIPTOR = Regex("^\\W*$VERB_RE $DESCRIPTOR_RE\\b", RegexOption.IGNORE_CASE)
    private val AFTER_DESCRIPTOR = Regex("^\\W*$DESCRIPTOR_RE(?: [a-z]+ly)? $VERB_RE\\b", RegexOption.IGNORE_CASE)
    // before a quote: `Harry said:` / `She asked, `
    private val BEFORE_SUBJECT_VERB = Regex("(${PRONOUN_RE}|$NAME_RE)(?: [a-z]+ly)? $VERB_RE(?: [a-z]+ly)?\\W*$")
    // an action beat opening the paragraph: `Harry frowned.` / `Mrs. Weston looked up`
    private val ACTION_BEAT = Regex("^\\W*($NAME_RE) (?:[a-z]+ly )?[a-z]+")

    private data class Para(
        val sentenceIdx: IntRange,
        val pieces: MutableList<Pair<Int, Segment>>,   // (sentence index, segment)
        var speaker: String? = null,
        var pronoun: Gender? = null,                    // "he/she said" before resolution
        var descriptorGender: Gender? = null,
        var hasDialogue: Boolean = false,
        var continuesPrevious: Boolean = false,
        var attributed: Boolean = false
    )

    /** Capitalised words seen in the middle of a sentence somewhere in the book (likely proper nouns). */
    private var midCaps: Set<String> = emptySet()

    @Synchronized
    fun analyze(sentences: List<InputSentence>): Plan {
        if (sentences.isEmpty()) return Plan(emptyList(), emptyList())
        val single = usesSingleQuotes(sentences)
        midCaps = collectMidSentenceCaps(sentences)

        // ---- 1. split into paragraphs and narration/dialogue pieces --------------------------
        val paras = ArrayList<Para>()
        var i = 0
        var prevEndedInQuote = false
        while (i < sentences.size) {
            val p = sentences[i].paragraphIndex
            var j = i
            while (j + 1 < sentences.size && sentences[j + 1].paragraphIndex == p) j++
            val para = Para(i..j, ArrayList())
            var inQuote = false
            for (k in i..j) {
                val (segs, endState) = splitQuotes(sentences[k].text, inQuote, single)
                inQuote = endState
                segs.forEach { para.pieces.add(k to it) }
            }
            para.hasDialogue = para.pieces.any { it.second.dialogue }
            // Long speech convention: the previous paragraph left a quote open and this one re-opens it.
            val firstText = para.pieces.firstOrNull()?.second
            para.continuesPrevious = prevEndedInQuote && firstText?.dialogue == true
            prevEndedInQuote = inQuote
            paras.add(para)
            i = j + 1
        }

        // ---- 2. speech tags and action beats ---------------------------------------------------
        val genderVotes = HashMap<String, IntArray>()  // name -> [male, female]
        val mentionOrder = ArrayList<Pair<Int, String>>() // (para index, name) subject mentions
        for ((pi, para) in paras.withIndex()) {
            if (!para.hasDialogue) {
                ACTION_BEAT.find(para.pieces.joinToString(" ") { it.second.text })?.let { m ->
                    cleanName(m.groupValues[1])?.let { mentionOrder.add(pi to it) }
                }
                collectPronounVotes(para, genderVotes)
                continue
            }
            val ps = para.pieces.map { it.second }
            for ((idx, seg) in ps.withIndex()) {
                if (seg.dialogue || para.attributed) continue
                val before = ps.getOrNull(idx - 1)?.dialogue == true
                val after = ps.getOrNull(idx + 1)?.dialogue == true
                if (before) tryAfterQuote(seg.text, para)
                if (!para.attributed && after) tryBeforeQuote(seg.text, para)
            }
            if (!para.attributed && ps.first().dialogue.not()) {
                ACTION_BEAT.find(ps.first().text)?.let { m ->
                    cleanName(m.groupValues[1])?.let { para.speaker = it; para.attributed = true }
                }
            }
            para.speaker?.let { mentionOrder.add(pi to it) }
            collectPronounVotes(para, genderVotes)
        }

        // ---- 3. merge name variants ("Knightley" -> "Mr. Knightley") ---------------------------
        val allNames = paras.mapNotNull { it.speaker }.filter { it != NARRATOR }.toSet()
        val canonical = canonicalMap(allNames)
        fun canon(n: String?) = n?.let { canonical[it] ?: it }
        paras.forEach { it.speaker = canon(it.speaker) }
        val mergedVotes = HashMap<String, IntArray>()
        genderVotes.forEach { (n, v) ->
            val c = canon(n) ?: n
            val acc = mergedVotes.getOrPut(c) { IntArray(2) }
            acc[0] += v[0]; acc[1] += v[1]
        }
        val gender = HashMap<String, Gender>()
        for (n in paras.mapNotNull { it.speaker }.toSet()) gender[n] = genderOf(n, mergedVotes[n])

        // ---- 4. resolve "he said"/"she said", continuation and turn-taking ---------------------
        val recentByGender = HashMap<Gender, String>()
        val mentionsByPara = mentionOrder.groupBy({ it.first }, { canon(it.second)!! })
        // Every known character mentioned in narration, in order (for "he"/"she" = last one mentioned).
        // Characters mentioned in narration but not yet tagged as speakers: common first names.
        for (w in midCaps) {
            val lw = w.lowercase()
            if (w !in gender && w !in NOT_NAMES && canonical[w] == null) {
                val g = genderOf(w, mergedVotes[w])
                if (g != Gender.UNKNOWN && (lw in MALE_NAMES || lw in FEMALE_NAMES)) gender[w] = g
            }
        }
        val known = gender.keys.filter { it != NARRATOR && gender[it] != Gender.UNKNOWN }
        val variants = HashMap<String, String>() // surface form -> canonical
        for (n in known) {
            variants[n] = n
            n.split(' ').map { it.trimEnd('.') }.filter { !isTitle(it) && it in midCaps }.forEach { w ->
                if (known.count { k -> k.split(' ').any { it.trimEnd('.') == w } } == 1) variants.putIfAbsent(w, n)
            }
        }
        val mentionRe = if (variants.isEmpty()) null else Regex("\\b(" + variants.keys.sortedByDescending { it.length }
            .joinToString("|") { Regex.escape(it) } + ")\\b")
        fun noteMentions(text: String) {
            mentionRe?.findAll(text)?.forEach { m ->
                val n = variants[m.value] ?: return@forEach
                gender[n]?.takeIf { it != Gender.UNKNOWN }?.let { recentByGender[it] = n }
            }
        }
        var last: String? = null      // speaker of the previous dialogue paragraph
        var beforeLast: String? = null
        var lastDialoguePara = -10
        for ((pi, para) in paras.withIndex()) {
            mentionsByPara[pi]?.forEach { n -> gender[n]?.takeIf { it != Gender.UNKNOWN }?.let { recentByGender[it] = n } }
            if (!para.hasDialogue) {
                noteMentions(para.pieces.joinToString(" ") { it.second.text })
                continue
            }
            // Narration before the first quote in this paragraph counts as "already mentioned".
            para.pieces.takeWhile { !it.second.dialogue }.forEach { noteMentions(it.second.text) }
            // A conversation is broken by a long stretch without dialogue.
            if (pi - lastDialoguePara > 3) { last = null; beforeLast = null }
            if (para.speaker == null && para.pronoun != null) {
                val g = para.pronoun!!
                // In a two-person exchange "he"/"she" is the partner of that gender, if exactly one fits.
                val partners = listOfNotNull(last, beforeLast).distinct().filter { gender[it] == g }
                para.speaker = partners.singleOrNull() ?: recentByGender[g]
                if (para.speaker == null) para.descriptorGender = para.pronoun
            }
            if (para.speaker == null && para.descriptorGender == null) {
                para.speaker = when {
                    para.continuesPrevious -> last
                    beforeLast != null && beforeLast != last -> beforeLast  // A, B, A, B …
                    else -> null
                }
            }
            para.speaker?.let { s -> gender[s]?.takeIf { it != Gender.UNKNOWN }?.let { recentByGender[it] = s } }
            if (para.speaker != last || para.continuesPrevious.not()) {
                beforeLast = last
                last = para.speaker
            }
            lastDialoguePara = pi
        }

        // ---- 5. build per-sentence segments ----------------------------------------------------
        val out = MutableList(sentences.size) { ArrayList<Segment>() }
        val lineCounts = HashMap<String, Int>()
        for (para in paras) {
            val spk = para.speaker
            val g = spk?.let { gender[it] } ?: para.descriptorGender ?: Gender.UNKNOWN
            var counted = false
            for ((si, seg) in para.pieces) {
                out[si].add(if (seg.dialogue) seg.copy(speaker = spk, gender = if (spk == NARRATOR) Gender.UNKNOWN else g) else seg)
                if (seg.dialogue && spk != null && spk != NARRATOR && !counted) {
                    lineCounts[spk] = (lineCounts[spk] ?: 0) + 1; counted = true
                }
            }
        }
        val characters = lineCounts.entries
            .sortedByDescending { it.value }
            .map { Character(it.key, gender[it.key] ?: Gender.UNKNOWN, it.value) }
        return Plan(out, characters)
    }

    // ---------------------------------------------------------------------------------------

    private fun tryAfterQuote(text: String, para: Para) {
        AFTER_VERB_THE_NAME.find(text)?.let { m ->
            if (m.groupValues[1] in SPEECH_VERBS) { assign(para, m.groupValues[2]); if (para.attributed) return }
        }
        AFTER_THE_NAME_VERB.find(text)?.let { m ->
            if (m.groupValues[2] in SPEECH_VERBS) { assign(para, m.groupValues[1]); if (para.attributed) return }
        }
        AFTER_VERB_FIRST.find(text)?.let { m ->
            if (m.groupValues[1] in SPEECH_VERBS) {
                val whole = m.value.trim().trimStart { !it.isLetter() }
                val who = whole.substringAfter(' ').trim()
                assign(para, who); return
            }
        }
        AFTER_SUBJECT_FIRST.find(text)?.let { m ->
            if (m.groupValues[2] in SPEECH_VERBS) { assign(para, m.groupValues[1]); return }
        }
        AFTER_VERB_DESCRIPTOR.find(text)?.let { m ->
            if (m.groupValues[1].lowercase() in SPEECH_VERBS) {
                para.descriptorGender = descriptorGender(m.groupValues[2]); para.attributed = true; return
            }
        }
        AFTER_DESCRIPTOR.find(text)?.let { m ->
            if (m.groupValues[2].lowercase() in SPEECH_VERBS) {
                para.descriptorGender = descriptorGender(m.groupValues[1]); para.attributed = true
            }
        }
    }

    private fun tryBeforeQuote(text: String, para: Para) {
        BEFORE_SUBJECT_VERB.find(text.trimEnd())?.let { m ->
            if (m.groupValues[2] in SPEECH_VERBS) assign(para, m.groupValues[1], strict = true)
        }
    }

    private fun assign(para: Para, who: String, strict: Boolean = false) {
        when (who) {
            "he", "He" -> { para.pronoun = Gender.MALE; para.attributed = true }
            "she", "She" -> { para.pronoun = Gender.FEMALE; para.attributed = true }
            "I" -> { para.speaker = NARRATOR; para.attributed = true }
            else -> cleanName(who, strict)?.let { para.speaker = it; para.attributed = true }
        }
    }

    private fun descriptorGender(noun: String): Gender = when (noun.lowercase().substringAfterLast(' ')) {
        "man", "boy", "gentleman", "fellow", "lad", "king", "father", "uncle", "brother", "son", "husband" -> Gender.MALE
        "woman", "girl", "lady", "lass", "queen", "mother", "aunt", "sister", "daughter", "wife" -> Gender.FEMALE
        else -> Gender.UNKNOWN
    }

    private val ABBREVIATED_TITLES = setOf("mr", "mrs", "ms", "dr", "prof", "rev", "st", "mme", "capt", "col", "gen", "lt", "sgt")
    private val LEADING_FILLER = setOf("Poor", "Dear", "Good", "Kind", "Brave", "Silly", "Foolish", "Old", "Young", "Little", "Big")

    private fun isTitle(word: String): Boolean {
        val t = word.trimEnd('.').lowercase()
        return t in MALE_TITLES || t in FEMALE_TITLES || t in NEUTRAL_TITLES || t in ABBREVIATED_TITLES
    }

    private fun cleanName(raw: String, strict: Boolean = true): String? {
        var parts = raw.trim().split(Regex("[ ]+")).filter { it.isNotEmpty() }
        // Drop leading words that aren't part of the name: "So Alice", "Poor Harriet", "The King".
        while (parts.size > 1 && (parts[0] in NOT_NAMES || parts[0] in LEADING_FILLER) && !isTitle(parts[0])) {
            parts = parts.drop(1)
        }
        if (parts.isEmpty()) return null
        if (parts.size == 1 && parts[0].trimEnd('.') in NOT_NAMES) return null
        val core = parts.filter { !isTitle(it) }
        // A real name shows up capitalised mid-sentence somewhere; sentence-start words don't.
        if (core.isEmpty() && parts.size == 1) {
            // a bare title like "King"/"Doctor" used as a name: accept
        } else if (strict && core.none { it in midCaps }) return null
        // One spelling per title: "Mr Knightley" / "Mr. Knightley" -> "Mr. Knightley", "Father. Brown" -> "Father Brown".
        val fixed = parts.mapIndexed { i, w ->
            val bare = w.trimEnd('.')
            if (i == 0 && parts.size > 1 && isTitle(w)) {
                if (bare.lowercase() in ABBREVIATED_TITLES) "$bare." else bare
            } else w
        }
        return fixed.joinToString(" ")
    }

    private fun collectMidSentenceCaps(sentences: List<InputSentence>): Set<String> {
        val set = HashSet<String>()
        for (s in sentences) {
            val words = s.text.split(Regex("\\s+"))
            for (i in 1 until words.size) {
                val prev = words[i - 1]
                if (prev.isEmpty()) continue
                val prevBare = prev.trimEnd('"', '”', '\'', '’')
                val afterTitle = isTitle(prev)
                // A word after . ! ? : or an opening quote may start a sentence; after ," it doesn't.
                if (!afterTitle && (prevBare.isEmpty() || prevBare.last() in ".!?:" || prev.last() in "“‘—")) continue
                val w = words[i].trim { !it.isLetter() }
                if (w.length > 1 && w[0].isUpperCase() && w.drop(1).all { it.isLowerCase() || it == '-' }) set.add(w)
            }
        }
        return set
    }

    private val PRONOUN_VOTE = Regex("($NAME_RE)[^.!?;A-Z]*?\\b(he|his|him|she|her|hers)\\b")

    private fun collectPronounVotes(para: Para, votes: HashMap<String, IntArray>) {
        // "Harry … he/his" (no other name in between) votes Harry male; same for she/her.
        val narration = para.pieces.filter { !it.second.dialogue }.joinToString(" ") { it.second.text }
        for (m in PRONOUN_VOTE.findAll(narration)) {
            val name = cleanName(m.groupValues[1]) ?: continue
            val male = m.groupValues[2] in setOf("he", "his", "him")
            votes.getOrPut(name) { IntArray(2) }[if (male) 0 else 1]++
        }
    }

    private fun genderOf(name: String, votes: IntArray?): Gender {
        val first = name.substringBefore(' ').trimEnd('.').lowercase()
        if (first in MALE_TITLES) return Gender.MALE
        if (first in FEMALE_TITLES) return Gender.FEMALE
        val given = (if (first in NEUTRAL_TITLES) name.split(' ').getOrNull(1) else name.substringBefore(' '))?.lowercase()
        if (votes != null && votes[0] + votes[1] >= 2) {
            if (votes[0] >= votes[1] * 2) return Gender.MALE
            if (votes[1] >= votes[0] * 2) return Gender.FEMALE
        }
        if (given in MALE_NAMES) return Gender.MALE
        if (given in FEMALE_NAMES) return Gender.FEMALE
        if (votes != null && votes[0] != votes[1]) return if (votes[0] > votes[1]) Gender.MALE else Gender.FEMALE
        return Gender.UNKNOWN
    }

    /** Single-word names map to the one longer name containing them ("Knightley" -> "Mr. Knightley"). */
    private fun canonicalMap(names: Set<String>): Map<String, String> {
        val map = HashMap<String, String>()
        fun words(n: String) = n.split(' ').map { it.trimEnd('.') }.filter { !isTitle(it) }.toSet()
        for (n in names) {
            val w = words(n)
            if (w.isEmpty()) continue
            val hits = names.filter { m -> m != n && m.length > n.length && words(m).containsAll(w) }
            // Only merge when unambiguous ("John Knightley" fits both Mr. and Mrs. John Knightley: keep).
            val target = hits.singleOrNull() ?: hits.maxByOrNull { it.length }?.takeIf { best -> hits.all { words(best).containsAll(words(it)) } }
            // Don't merge "Mr. X" into "Mrs. X"; a title on only one side is fine ("Father Brown" ~ "Reverend Brown").
            val gn = genderTitle(n)
            val gt = target?.let { genderTitle(it) }
            if (target != null && (gn == null || gt == null || gn == gt)) map[n] = target
        }
        // follow chains (a -> b -> c)
        for (k in map.keys.toList()) { var v = map[k]!!; var guard = 0; while (map[v] != null && guard++ < 5) v = map[v]!!; map[k] = v }
        return map
    }

    private fun genderTitle(name: String): Gender? {
        val t = name.substringBefore(' ').trimEnd('.').lowercase()
        return when { t in MALE_TITLES -> Gender.MALE; t in FEMALE_TITLES -> Gender.FEMALE; else -> null }
    }

    // ---- quotes ----------------------------------------------------------------------------

    private fun usesSingleQuotes(sentences: List<InputSentence>): Boolean {
        var dbl = 0
        var sgl = 0
        for (s in sentences.take(4000)) {
            val t = s.text
            for (k in t.indices) {
                val c = t[k]
                if (c == '"' || c == '“') dbl++
                if ((c == '\'' || c == '‘') && isOpeningSingle(t, k)) sgl++
            }
        }
        return sgl > dbl * 2 && sgl > 10
    }

    private fun isOpeningSingle(t: String, k: Int): Boolean {
        val prev = t.getOrNull(k - 1)
        val next = t.getOrNull(k + 1) ?: return false
        return (prev == null || prev.isWhitespace() || prev in "([—–-") && !next.isWhitespace()
    }

    private fun isClosingSingle(t: String, k: Int): Boolean {
        val prev = t.getOrNull(k - 1) ?: return false
        val next = t.getOrNull(k + 1)
        if (prev.isLetter() && next != null && next.isLetter()) return false // don't, it's
        return !prev.isWhitespace() && (next == null || next.isWhitespace() || next in ".,;:!?—–-)")
    }

    /** Splits [text] into narration/dialogue pieces; returns them and whether a quote is still open. */
    private fun splitQuotes(text: String, startInQuote: Boolean, single: Boolean): Pair<List<Segment>, Boolean> {
        val segs = ArrayList<Segment>()
        val sb = StringBuilder()
        var inQuote = startInQuote
        fun flush() {
            val s = sb.toString()
            if (s.isNotBlank()) segs.add(Segment(s.trim(), inQuote, null, Gender.UNKNOWN))
            sb.setLength(0)
        }
        var k = 0
        while (k < text.length) {
            val c = text[k]
            val opens: Boolean
            val closes: Boolean
            if (single) {
                opens = !inQuote && (c == '‘' || (c == '\'' && isOpeningSingle(text, k)))
                closes = inQuote && (c == '’' || c == '\'') && isClosingSingle(text, k)
            } else {
                opens = !inQuote && (c == '“' || (c == '"' && (k == 0 || text[k - 1].isWhitespace() || text[k - 1] in "([—–-")))
                closes = inQuote && (c == '”' || c == '"')
            }
            when {
                opens -> { flush(); inQuote = true; sb.append(c) }
                closes -> {
                    sb.append(c)
                    // keep trailing punctuation right after the close with the quote
                    while (k + 1 < text.length && text[k + 1] in ",.;:!?") { k++; sb.append(text[k]) }
                    flush(); inQuote = false
                }
                else -> sb.append(c)
            }
            k++
        }
        flush()
        return segs to inQuote
    }
}
