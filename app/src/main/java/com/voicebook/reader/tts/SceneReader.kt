package com.voicebook.reader.tts

import kotlin.math.ln

/**
 * The AI "scene reader": a small language model reads a sample of each chapter and says where it
 * takes place and what you'd hear there, for background sounds the word rules don't know
 * (a factory floor, a ship's forge, the Thames embankment...).
 *
 * It doesn't read the whole book. For each chapter it builds a word cloud (words this chapter uses
 * far more than the rest of the book, names removed), then reads only the chapter's opening and the
 * narration paragraphs that use those words, with the word cloud as a hint. One short question per
 * chapter. Plain Kotlin: the model is passed in as [generate], so this can be tested off-device.
 */
object SceneReader {

    class Chapter(val index: Int, val firstSentence: Int, val lastSentence: Int, val paragraphs: List<String>)

    /** What the model said about one chapter; [prompt] is the sound prompt, or null for none. */
    data class Pick(val chapter: Int, val place: String, val noisy: Boolean, val sounds: List<String>, val prompt: String?)

    private val STOP = (
        "the and that with have this from they were their there what when which would could should about into than " +
        "them then these those been being said will your more some like only over such very well upon also just even " +
        "made make much must here time come came went know think little great good long down back before after never " +
        "first again away still while where through though shall might most other every something nothing himself herself " +
        "itself myself yourself thing things went upon once eyes face hand hands head yes sir mrs miss thou thee thy ye"
        ).split(" ").toSet()

    private val WORD = Regex("[a-z]+")
    private val CAP_WORD = Regex("\\b([A-Z][a-z]+)\\b")

    private fun words(text: String) = WORD.findAll(text.lowercase()).map { it.value }

    /** Words written with a capital almost every time are names: they say nothing about the setting. */
    private fun names(text: String): Set<String> {
        val caps = HashMap<String, Int>()
        CAP_WORD.findAll(text).forEach { caps.merge(it.groupValues[1].lowercase(), 1, Int::plus) }
        val all = HashMap<String, Int>()
        words(text).forEach { all.merge(it, 1, Int::plus) }
        return caps.filter { (w, n) -> n > 0.6 * (all[w] ?: 0) }.keys
    }

    /** The chapter's distinctive words (TF-IDF against the book's other chapters). */
    fun wordCloud(chapter: String, bookDocFreq: Map<String, Int>, chapters: Int, k: Int = 12): List<String> {
        val skip = names(chapter)
        val tf = HashMap<String, Int>()
        words(chapter).filter { it.length > 3 && it !in STOP && it !in skip }.forEach { tf.merge(it, 1, Int::plus) }
        val total = tf.values.sum().coerceAtLeast(1)
        return tf.filter { it.value >= 3 }
            .map { (w, n) -> w to (n.toDouble() / total) * ln((chapters + 1.0) / (1 + (bookDocFreq[w] ?: 0))) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(k).map { it.first }
    }

    fun docFreq(chapters: List<String>): Map<String, Int> {
        val df = HashMap<String, Int>()
        chapters.forEach { c -> words(c).toSet().forEach { df.merge(it, 1, Int::plus) } }
        return df
    }

    private val DIALOGUE = Regex("[\"“][^\"”]*[\"”]?")

    /** The chapter's opening, then the narration paragraphs that use the most cloud words. */
    fun passages(paragraphs: List<String>, cloud: List<String>, k: Int = 3, maxChars: Int = 600): List<String> {
        val usable = paragraphs.map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.length > 120 }
        if (usable.isEmpty()) return emptyList()
        val picked = ArrayList<String>()
        picked += usable.first()
        val patterns = cloud.map { Regex("\\b" + Regex.escape(it) + "\\b") }
        usable.drop(1)
            .filter { p -> p.count { it == '"' || it == '“' || it == '”' } < 2 }      // mostly narration
            .sortedByDescending { p -> val n = DIALOGUE.replace(p, " ").lowercase(); patterns.count { it.containsMatchIn(n) } }
            .take(k - 1).forEach { picked += it }
        return picked.map { if (it.length > maxChars) it.substring(0, maxChars) else it }
    }

    private const val SYSTEM =
        "You choose quiet background ambience for audiobook chapters. You are given the chapter's most frequent words and a few " +
        "passages. Answer three questions about where the action physically happens right now:\n" +
        "PLACE: the kind of place in 1-4 plain words, without names (e.g. inn, ship deck, factory floor, city street), or 'unclear'\n" +
        "NOISY: yes if that place has a steady audible background (weather, water, crowd, machines, animals, work), otherwise no\n" +
        "SOUNDS: up to 3 short phrases, each a noise and what makes it, e.g. 'pots clanking', 'crowd murmuring', 'waves breaking', " +
        "'wind howling', 'machines humming'. Use the frequent words where they fit. Write 'none' if NOISY is no.\n" +
        "Ignore metaphors, memories and things only mentioned. Answer with exactly those three lines."

    /** Qwen3 chat format, with thinking switched off (an empty think block) — it's quicker and was as good here. */
    fun prompt(cloud: List<String>, passages: List<String>): String {
        val user = "Frequent words in this chapter: " + cloud.joinToString(", ") +
            "\n\nPassages:\n" + passages.joinToString("\n\n") + "\n\nAnswer the three lines. /no_think"
        return "<|im_start|>system\n$SYSTEM<|im_end|>\n<|im_start|>user\n$user<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
    }

    private val UNCLEAR = setOf("unclear", "unknown", "none", "n/a", "various", "")

    /**
     * A phrase only counts as a sound if it names one: small models sometimes answer with sights
     * ("sunset light", "river reflecting"), which make no sense as an audio prompt.
     */
    private val SOUND_WORDS = (
        "clank clanking clang clanging clatter clattering clink clinking chink rattle rattling bang banging knock knocking " +
        "hum humming buzz buzzing whir whirring drone droning roar roaring rumble rumbling thunder thundering " +
        "howl howling whistle whistling whoosh rustle rustling creak creaking groan groaning squeak squeaking " +
        "crackle crackling pop popping hiss hissing sizzle sizzling bubble bubbling boil boiling splash splashing drip dripping " +
        "trickle trickling gurgle gurgling lap lapping crash crashing breaking pound pounding thud thudding tick ticking " +
        "ring ringing chime chiming toll tolling bell bells horn horns siren sirens engine engines machine machines machinery " +
        "murmur murmuring chatter chattering talk talking voices voice calling shouting laughing laughter cheering singing song " +
        "music clapping applause footsteps steps marching hooves clopping galloping traffic cars carriages wheels train trains " +
        "birds birdsong chirp chirping tweeting cawing cooing crickets frogs croaking barking dogs howling neighing bleating lowing " +
        "wind gusts breeze rain downpour waves surf tide water river stream waterfall fire flames storm gale hail snowfall " +
        "typing typewriters printing hammering hammer sawing drilling chopping digging striking scraping grinding ticking clock " +
        "kettle pots dishes cutlery glasses crowd bustle hubbub din noise noises echo echoing silence quiet").split(" ").toSet()

    private val SIGHT_WORDS = ("reflecting reflection reflections light lights lit glow glowing gleaming shining shadow shadows " +
        "sunset sunrise colour color colours colors bright dark darkness view smell smells scent").split(" ").toSet()

    private fun isSound(phrase: String): Boolean {
        val w = WORD.findAll(phrase.lowercase()).map { it.value }.toList()
        return w.any { it in SOUND_WORDS } && w.none { it in SIGHT_WORDS }
    }

    fun parse(chapter: Int, answer: String): Pick {
        fun field(name: String) = Regex("(?im)^\\s*$name\\s*:\\s*(.+)$").find(answer)?.groupValues?.get(1)?.trim().orEmpty()
        val place = field("PLACE").trim('.', ' ', '"').take(60)
        val noisy = field("NOISY").lowercase().startsWith("y")
        val sounds = field("SOUNDS").split(',', ';')
            .map { it.trim().trim('.', '"').lowercase() }
            .filter { it.isNotEmpty() && it != "none" && it.length <= 40 && isSound(it) }
            .take(3)
        val placeOk = place.lowercase() !in UNCLEAR
        val prompt = if (noisy && placeOk && sounds.isNotEmpty())
            "${place.replaceFirstChar { it.uppercase() }}, ${sounds.joinToString(", ")}, field recording, ambience" else null
        return Pick(chapter, place, noisy, sounds, prompt)
    }

    /**
     * Keeps the number of different sounds per book manageable: the same place (ignoring "the"/"a"
     * and case) shares one prompt, and only the [max] places covering the most chapters keep theirs.
     */
    fun limit(picks: List<Pick>, max: Int = 12): List<Pick> {
        fun key(p: Pick) = p.place.lowercase().removePrefix("the ").removePrefix("a ").removePrefix("an ").trim()
        val withPrompt = picks.filter { it.prompt != null }
        val firstPromptFor = withPrompt.groupBy { key(it) }.mapValues { it.value.first().prompt }
        val keep = withPrompt.groupingBy { key(it) }.eachCount().entries.sortedByDescending { it.value }.take(max).map { it.key }.toSet()
        return picks.map { p -> if (p.prompt == null) p else if (key(p) in keep) p.copy(prompt = firstPromptFor[key(p)]) else p.copy(prompt = null) }
    }

    /**
     * Reads the chapters (skipping those in [skip], e.g. already covered by the word rules), calling
     * [onPick] after each so results can be kept and shown as they come.
     */
    fun read(
        chapters: List<Chapter>,
        skip: Set<Int>,
        generate: (String) -> String,
        isCancelled: () -> Boolean = { false },
        onPick: (done: Int, total: Int, pick: Pick?) -> Unit
    ) {
        val texts = chapters.map { it.paragraphs.joinToString("\n\n") }
        val df = docFreq(texts)
        val todo = chapters.filter { it.index !in skip && it.paragraphs.sumOf { p -> p.length } > 1500 }
        todo.forEachIndexed { i, ch ->
            if (isCancelled()) return
            val cloud = wordCloud(texts[chapters.indexOf(ch)], df, chapters.size)
            val ps = passages(ch.paragraphs, cloud)
            val pick = if (ps.isEmpty()) null else parse(ch.index, generate(prompt(cloud, ps)))
            onPick(i + 1, todo.size, pick)
        }
    }
}
