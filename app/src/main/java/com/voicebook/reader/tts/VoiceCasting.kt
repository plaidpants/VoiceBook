package com.voicebook.reader.tts

import com.voicebook.reader.model.ReaderPreferences
import com.voicebook.reader.parser.DialogueAnalyzer
import com.voicebook.reader.parser.DialogueAnalyzer.Gender

/** One row of a book's cast: who speaks, how much, and the Kokoro voice they get. */
data class CastEntry(
    val name: String,
    val gender: Gender,
    val lines: Int,
    val speakerId: Int,
    val isOverride: Boolean
)

/**
 * Chooses a Kokoro voice for every speaker. Narration uses the narrator voice (the Kokoro voice
 * picked in settings). Named characters get distinct voices of their gender (most talkative first),
 * avoiding the narrator and the default dialogue voices; per-book overrides win. Lines with no known
 * speaker use the male / female / other dialogue voice.
 */
object VoiceCasting {
    const val MAX_CAST_SHOWN = 40

    private fun english(gender: String) = KokoroVoices.allVoices
        .filter { it.gender == gender && (it.accent == "American" || it.accent == "British") }
        .map { it.speakerId }

    fun englishVoices(): List<KokoroVoice> =
        KokoroVoices.allVoices.filter { it.accent == "American" || it.accent == "British" }

    /** name -> speaker id for every character in [plan]. */
    /** Same order every time for a seed; seed 0 keeps the list as it is. */
    fun <T> shuffledBy(list: List<T>, seed: Int, salt: Int = 0): List<T> =
        if (seed == 0) list else list.shuffled(java.util.Random(seed * 1_000_003L + salt))

    fun castMap(plan: DialogueAnalyzer.Plan, prefs: ReaderPreferences, bookId: String, maxSid: Int): Map<String, Int> {
        val overrides = prefs.castOverrides[bookId].orEmpty()
        val seed = prefs.castSeeds[bookId] ?: 0
        val reserved = setOf(prefs.kokoroSpeakerId, prefs.dialogueMaleSid, prefs.dialogueFemaleSid, prefs.dialogueOtherSid)
        fun pool(ids: List<Int>) = shuffledBy(ids.filter { it <= maxSid && it !in reserved }.ifEmpty { ids.filter { it <= maxSid } }, seed, ids.size)
        val male = pool(english("Male"))
        val female = pool(english("Female"))
        val mixed = pool(english("Male") + english("Female"))
        var m = 0; var f = 0; var u = 0
        val out = HashMap<String, Int>()
        for (c in plan.characters) {
            out[c.name] = overrides[c.name] ?: when (c.gender) {
                Gender.MALE -> male.getOrElse(m++ % male.size.coerceAtLeast(1)) { prefs.dialogueMaleSid }
                Gender.FEMALE -> female.getOrElse(f++ % female.size.coerceAtLeast(1)) { prefs.dialogueFemaleSid }
                Gender.UNKNOWN -> mixed.getOrElse(u++ % mixed.size.coerceAtLeast(1)) { prefs.dialogueOtherSid }
            }
        }
        return out
    }

    fun cast(plan: DialogueAnalyzer.Plan, prefs: ReaderPreferences, bookId: String, maxSid: Int = 52): List<CastEntry> {
        val map = castMap(plan, prefs, bookId, maxSid)
        val overrides = prefs.castOverrides[bookId].orEmpty()
        return plan.characters.take(MAX_CAST_SHOWN).map {
            CastEntry(it.name, it.gender, it.lines, map[it.name] ?: prefs.dialogueOtherSid, it.name in overrides)
        }
    }

    /** Voice for one piece of a sentence. */
    fun speakerIdFor(seg: DialogueAnalyzer.Segment, prefs: ReaderPreferences, cast: Map<String, Int>): Int {
        if (!seg.dialogue) return prefs.kokoroSpeakerId
        val who = seg.speaker
        if (who == DialogueAnalyzer.NARRATOR) return prefs.kokoroSpeakerId
        if (who != null) cast[who]?.let { return it }
        return when (seg.gender) {
            Gender.MALE -> prefs.dialogueMaleSid
            Gender.FEMALE -> prefs.dialogueFemaleSid
            Gender.UNKNOWN -> prefs.dialogueOtherSid
        }
    }

    // ---- Android System TTS ------------------------------------------------------------------

    /** A System TTS voice choice for one piece of text: voice name (null = narrator voice) and pitch. */
    data class SystemVoice(val voiceName: String?, val pitch: Float)

    /**
     * Android doesn't say which installed voices are male or female, so the reader picks a default
     * voice per gender once; each named character then gets that voice at its own slight pitch, so
     * characters sharing a voice still sound different. Per-book picks override both.
     */
    fun systemVoiceFor(
        seg: DialogueAnalyzer.Segment,
        prefs: ReaderPreferences,
        bookId: String,
        characterRank: Map<String, Int>
    ): SystemVoice {
        if (!seg.dialogue || seg.speaker == DialogueAnalyzer.NARRATOR) return SystemVoice(prefs.systemVoiceName, 1f)
        val who = seg.speaker
        if (who != null) {
            prefs.systemCastOverrides[bookId]?.get(who)?.let { return SystemVoice(it, 1f) }
        }
        val base = when (seg.gender) {
            Gender.MALE -> prefs.systemDialogueMaleVoice
            Gender.FEMALE -> prefs.systemDialogueFemaleVoice
            Gender.UNKNOWN -> prefs.systemDialogueOtherVoice
        } ?: prefs.systemVoiceName
        val shift = prefs.castSeeds[bookId] ?: 0
        val pitch = if (who == null) 1f else PITCHES[((characterRank[who] ?: 0) + shift).mod(PITCHES.size)]
        return SystemVoice(base, pitch)
    }

    /** Distinct-but-natural pitch steps; the most talkative character keeps the voice's own pitch. */
    private val PITCHES = floatArrayOf(1.0f, 0.9f, 1.1f, 0.84f, 1.16f, 0.95f, 1.05f)

    /** Rank of each character among those of the same gender (0 = most lines). */
    fun characterRanks(plan: DialogueAnalyzer.Plan): Map<String, Int> {
        val counters = HashMap<Gender, Int>()
        return plan.characters.associate { c ->
            val r = counters[c.gender] ?: 0
            counters[c.gender] = r + 1
            c.name to r
        }
    }

    data class SystemCastEntry(val name: String, val gender: Gender, val lines: Int, val voiceLabel: String, val isOverride: Boolean)

    fun systemCast(plan: DialogueAnalyzer.Plan, prefs: ReaderPreferences, bookId: String): List<SystemCastEntry> {
        val ranks = characterRanks(plan)
        return plan.characters.take(MAX_CAST_SHOWN).map { c ->
            val v = systemVoiceFor(DialogueAnalyzer.Segment("", true, c.name, c.gender), prefs, bookId, ranks)
            val isOverride = prefs.systemCastOverrides[bookId]?.containsKey(c.name) == true
            val label = (v.voiceName ?: "Narrator voice") + if (!isOverride && v.pitch != 1f) " · pitch ${"%.2f".format(v.pitch)}" else ""
            SystemCastEntry(c.name, c.gender, c.lines, label, isOverride)
        }
    }
}
