package com.voicebook.reader.parser

/** A word or phrase that hints at a kind of scene. */
class SceneClue<K>(val kind: K, pattern: String, val weight: Double) {
    val key: String = pattern
    val regex = Regex("""\b(?:$pattern)\b""")
}

fun <K> sceneClues(kind: K, vararg pairs: Pair<String, Double>): List<SceneClue<K>> =
    pairs.map { (pattern, weight) -> SceneClue(kind, pattern, weight) }

/**
 * The shared rule engine behind [AmbienceDetector] and [SpaceDetector]: for every sentence, which
 * kind of scene (if any) it belongs to.
 *
 * Only narration should be passed in. A kind starts when several clues agree within a short
 * stretch, then holds until the chapter or a scene break ends, a stop cue appears, another kind
 * clearly takes over, or its clues haven't been seen for a long while. When in doubt: nothing.
 */
class SceneRules<K : Enum<K>>(
    private val kinds: List<K>,
    private val clues: List<SceneClue<K>>,
    private val figurative: List<Regex> = emptyList(),
    private val stops: Map<K, Regex> = emptyMap(),
    /** Clues that rule a kind out for a while (no summer crickets in a blizzard). */
    private val suppress: Map<K, Regex> = emptyMap(),
    private val startScore: Map<K, Double> = emptyMap(),
    private val defaultStartScore: Double = 3.0,
    private val hold: Map<K, Int> = emptyMap(),
    private val defaultHold: Int = 70,
    private val decay: Double = 0.90,
    private val minDistinct: Int = 2,
    private val clueWindow: Int = 14,
    private val takeoverRatio: Double = 1.6
) {
    data class Input(val narration: String, val chapterIndex: Int)
    /** [clues]: the words that pointed to this kind of scene, most frequent first (for AI sound prompts). */
    data class Scene<K>(val kind: K, val startSentence: Int, val endSentence: Int, val clues: List<String> = emptyList())
    class Result<K>(val perSentence: List<K?>, val scenes: List<Scene<K>>)

    fun analyze(sentences: List<Input>): Result<K> {
        val n = sentences.size
        val out = arrayOfNulls<Any>(n)
        val m = kinds.size
        val idx = kinds.withIndex().associate { it.value to it.index }
        val score = DoubleArray(m)
        val lastSeen = List(m) { HashMap<String, Int>() }
        val firstClueInRun = IntArray(m) { -1 }
        val suppressedUntil = IntArray(m) { -1 }
        var active = -1
        var activeStart = 0
        var lastActiveClue = 0
        val scenes = ArrayList<Scene<K>>()
        var prevChapter = Int.MIN_VALUE

        fun closeScene(endInclusive: Int) {
            if (active < 0) return
            if (endInclusive >= activeStart) {
                for (k in activeStart..endInclusive) out[k] = kinds[active]
                scenes += Scene(kinds[active], activeStart, endInclusive)
            }
            active = -1
        }

        fun forget(k: Int) { score[k] = 0.0; lastSeen[k].clear(); firstClueInRun[k] = -1 }

        for (i in 0 until n) {
            val s = sentences[i]
            val raw = s.narration.trim()
            if (s.chapterIndex != prevChapter || (raw.isNotEmpty() && SCENE_BREAK.matches(raw))) {
                closeScene(i - 1)
                for (k in 0 until m) forget(k)
                prevChapter = s.chapterIndex
            }
            for (k in 0 until m) score[k] *= decay

            var text = raw.lowercase().replace('’', '\'')
            if (text.isBlank()) continue
            figurative.forEach { text = it.replace(text, " ") }

            val counted = HashSet<SceneClue<K>>()
            for (c in clues) {
                if (!c.regex.containsMatchIn(text)) continue
                if (!counted.add(c)) continue           // a clue counts once per sentence
                val k = idx.getValue(c.kind)
                score[k] += c.weight
                lastSeen[k][c.key] = i
                if (firstClueInRun[k] < 0 || i - firstClueInRun[k] > clueWindow) firstClueInRun[k] = i
                if (k == active) lastActiveClue = i
            }
            for ((kind, re) in suppress) if (re.containsMatchIn(text)) {
                val k = idx.getValue(kind)
                suppressedUntil[k] = i + clueWindow
                score[k] = 0.0
            }

            if (active >= 0) {
                val a = kinds[active]
                val stopped = stops[a]?.containsMatchIn(text) == true ||
                    i - lastActiveClue > (hold[a] ?: defaultHold) ||
                    suppressedUntil[active] >= i
                if (stopped) {
                    val k = active
                    closeScene(i)
                    forget(k)
                }
            }

            var best = -1
            for (k in 0 until m) {
                if (suppressedUntil[k] >= i) continue
                if (score[k] < (startScore[kinds[k]] ?: defaultStartScore)) continue
                if (lastSeen[k].values.count { i - it <= clueWindow } < minDistinct) continue
                if (best < 0 || score[k] > score[best]) best = k
            }
            if (best >= 0) {
                if (active < 0) {
                    // start at the first clue of this run, so the effect arrives with the description
                    val from = firstClueInRun[best].takeIf { it >= 0 } ?: i
                    activeStart = maxOf(from, scenes.lastOrNull()?.endSentence?.plus(1) ?: 0)
                    active = best
                    lastActiveClue = i
                } else if (best != active && score[best] > takeoverRatio * score[active]) {
                    closeScene(i - 1)
                    active = best
                    activeStart = i
                    lastActiveClue = i
                }
            }
        }
        closeScene(n - 1)
        @Suppress("UNCHECKED_CAST")
        return Result(out.map { it as K? }, scenes.map { it.copy(clues = cluesIn(sentences, it)) })
    }

    /** The clue words found in a scene's narration, most frequent first. */
    private fun cluesIn(sentences: List<Input>, scene: Scene<K>): List<String> {
        val counts = LinkedHashMap<String, Int>()
        val mine = clues.filter { it.kind == scene.kind }
        for (i in scene.startSentence..scene.endSentence) {
            var text = sentences[i].narration.lowercase().replace('’', '\'')
            figurative.forEach { text = it.replace(text, " ") }
            for (c in mine) c.regex.findAll(text).forEach { m ->
                val w = m.value.trim()
                if (w.isNotEmpty()) counts[w] = (counts[w] ?: 0) + 1
            }
        }
        return counts.entries.sortedByDescending { it.value }.map { it.key }.take(6)
    }

    companion object {
        private val SCENE_BREAK = Regex("""^[\s*#~•·◇◆♦—–\-_=+.]+$""")
    }
}
