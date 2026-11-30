package com.voicebook.reader.tts

import com.voicebook.reader.model.ReaderPreferences
import com.voicebook.reader.model.TtsEngineType
import com.voicebook.reader.parser.DialogueAnalyzer
import com.voicebook.reader.parser.DialogueAnalyzer.Gender
import kotlin.math.floor

/**
 * Character voices for the engines with a fixed voice list (Supertonic, Phonon 31M, Phonon 40M).
 * (Kokoro and Android System TTS have their own, older code in [VoiceCasting].)
 *
 * A voice is a string key: the engine's own voice id ("7" for Supertonic, a voice code for Phonon),
 * optionally followed by a variant: "~d" a little deeper, "~l" a little lighter. Variants are the
 * same voice pitched by about 8% (which also shifts its timbre, like a bigger or smaller person),
 * so a small voice list still gives every character in a big cast a voice of their own.
 */
object CastVoices {

    enum class Variant(val suffix: String, val pitch: Float, val label: String) {
        NONE("", 1f, ""),
        DEEPER("~d", 0.92f, "deeper"),
        LIGHTER("~l", 1.08f, "lighter")
    }

    data class Voice(val key: String, val name: String, val gender: String, val detail: String)

    data class Entry(
        val name: String,
        val gender: Gender,
        val lines: Int,
        val key: String,
        val label: String,
        val isOverride: Boolean
    )

    fun supports(engine: TtsEngineType) = engine == TtsEngineType.SUPERTONIC_AI ||
        engine == TtsEngineType.PHONON_31M || engine == TtsEngineType.PHONON_40M ||
        engine == TtsEngineType.KITTEN_TTS || engine == TtsEngineType.PIPER_LIBRITTS

    /** Prefs key: both Phonon engines share one voice list, so they share cast choices too. */
    fun engineKey(engine: TtsEngineType) = when (engine) {
        TtsEngineType.PHONON_31M, TtsEngineType.PHONON_40M -> "phonon"
        else -> engine.name.lowercase()
    }

    fun split(key: String): Pair<String, Variant> {
        val v = Variant.entries.firstOrNull { it != Variant.NONE && key.endsWith(it.suffix) } ?: Variant.NONE
        return key.removeSuffix(v.suffix) to v
    }

    /** The engine's own voices (no variants), best first. */
    fun baseVoices(engine: TtsEngineType): List<Voice> = when (engine) {
        TtsEngineType.SUPERTONIC_AI -> SupertonicVoices.allVoices.map {
            Voice(it.speakerId.toString(), it.name, it.gender, it.style)
        }
        TtsEngineType.PHONON_31M, TtsEngineType.PHONON_40M -> PhononVoices.allVoices.map {
            Voice(it.code, it.name, if (it.gender == "Neutral") "Neutral" else it.gender, "${it.accent} · ${it.style}")
        }
        TtsEngineType.KITTEN_TTS -> KittenVoices.allVoices.map { Voice(it.speakerId.toString(), it.name, it.gender, "KittenTTS voice") }
        TtsEngineType.PIPER_LIBRITTS -> PiperVoices.allVoices.map { Voice(it.speakerId.toString(), it.name, it.gender, it.detail) }
        else -> emptyList()
    }

    /** Every choice: the engine's voices, then each one deeper and lighter. */
    fun allVoices(engine: TtsEngineType): List<Voice> {
        val base = baseVoices(engine)
        if (engine == TtsEngineType.PIPER_LIBRITTS) return base      // 904 voices: variants aren't needed
        return base + Variant.entries.filter { it != Variant.NONE }.flatMap { v ->
            base.map { Voice(it.key + v.suffix, "${it.name}, ${v.label}", it.gender, it.detail) }
        }
    }

    fun label(engine: TtsEngineType, key: String): String {
        val (base, v) = split(key)
        val name = baseVoices(engine).firstOrNull { it.key == base }?.name ?: base
        return if (v == Variant.NONE) name else "$name, ${v.label}"
    }

    fun narratorKey(engine: TtsEngineType, prefs: ReaderPreferences): String = when (engine) {
        TtsEngineType.SUPERTONIC_AI -> prefs.supertonicSpeakerId.toString()
        TtsEngineType.KITTEN_TTS -> prefs.kittenSpeakerId.toString()
        TtsEngineType.PIPER_LIBRITTS -> prefs.piperSpeakerId.toString()
        else -> prefs.phononVoiceCode
    }

    private fun defaultDialogue(engine: TtsEngineType, prefs: ReaderPreferences, kind: String): String = when (engine) {
        TtsEngineType.SUPERTONIC_AI -> when (kind) { "male" -> "6"; "female" -> "1"; else -> "3" }
        TtsEngineType.KITTEN_TTS -> when (kind) { "male" -> "0"; "female" -> "3"; else -> "5" }
        TtsEngineType.PIPER_LIBRITTS -> PiperVoices.allVoices.first {
            it.gender == when (kind) { "male" -> "Male"; "female" -> "Female"; else -> "Neutral" } && it.speakerId != prefs.piperSpeakerId
        }.speakerId.toString()
        else -> when (kind) { "male" -> "LMDIYE0Oa377Qh6Z"; "female" -> "NbpkqMVS3CJeq2j8"; else -> "default" }
    }

    /** Voice for dialogue whose speaker isn't known ("male" / "female" / "other"). */
    fun dialogueVoice(engine: TtsEngineType, prefs: ReaderPreferences, kind: String): String =
        prefs.engineDialogueVoices[engineKey(engine)]?.get(kind) ?: defaultDialogue(engine, prefs, kind)

    private fun overrides(engine: TtsEngineType, prefs: ReaderPreferences, bookId: String) =
        prefs.engineCastOverrides[engineKey(engine)]?.get(bookId).orEmpty()

    /** The shipped voices a key is made from (a Supertonic blend is made of two). */
    private fun parts(engine: TtsEngineType, base: String): List<String> {
        val id = base.toIntOrNull()
        if (engine != TtsEngineType.SUPERTONIC_AI || id == null || id < SupertonicVoices.BASE_COUNT) return listOf(base)
        val pair = SupertonicVoices.blendPairs.getOrNull(id - SupertonicVoices.BASE_COUNT) ?: return listOf(base)
        return listOf(pair.first.toString(), pair.second.toString())
    }

    /**
     * Automatic casting pool for one gender, most distinct first: the engine's own voices, then
     * blends (Supertonic), then deeper / lighter variants. Anything sounding like the narrator or the
     * unknown-speaker voices (the same voice, a variant of it, a blend containing it) comes last.
     */
    private fun pool(engine: TtsEngineType, prefs: ReaderPreferences, gender: Gender, seed: Int): List<String> {
        val narratorBase = narratorKey(engine, prefs)
        val reservedBases = setOf("male", "female", "other").map { split(dialogueVoice(engine, prefs, it)).first }.toSet()
        fun fits(v: Voice) = when (gender) {
            Gender.MALE -> v.gender == "Male"
            Gender.FEMALE -> v.gender == "Female"
            Gender.UNKNOWN -> true
        }
        fun tier(v: Voice): Int {
            val (base, variant) = split(v.key)
            val made = parts(engine, base)
            val isBlend = made.size > 1
            val nearNarrator = narratorBase in made
            val nearReserved = made.any { it in reservedBases }
            return (if (nearNarrator) 100 else 0) + (if (nearReserved) 3 else 0) + variant.ordinal * 4 + (if (isBlend) 2 else 0)
        }
        // "Recast" shuffles within each tier, so the cleanest voices are still used first.
        val order = VoiceCasting.shuffledBy(allVoices(engine).filter { fits(it) }, seed, gender.ordinal)
        return order.withIndex().sortedWith(compareBy({ tier(it.value) }, { it.index })).map { it.value.key }
    }

    /** name -> voice key for every character in [plan]. Each character gets a voice nobody else has, while any are left. */
    fun castMap(plan: DialogueAnalyzer.Plan, engine: TtsEngineType, prefs: ReaderPreferences, bookId: String): Map<String, String> {
        val chosen = overrides(engine, prefs, bookId)
        val seed = prefs.castSeeds[bookId] ?: 0
        val pools = Gender.entries.associateWith { pool(engine, prefs, it, seed) }
        val used = HashSet<String>(chosen.values)
        val next = HashMap<Gender, Int>()
        val out = HashMap<String, String>()
        for (c in plan.characters) {
            out[c.name] = chosen[c.name] ?: run {
                val p = pools.getValue(c.gender)
                val pick = p.firstOrNull { it !in used } ?: run {
                    val i = next[c.gender] ?: 0
                    next[c.gender] = i + 1
                    p.getOrNull(i % p.size.coerceAtLeast(1))
                } ?: dialogueVoice(engine, prefs, "other")
                used += pick
                pick
            }
        }
        return out
    }

    fun cast(plan: DialogueAnalyzer.Plan, engine: TtsEngineType, prefs: ReaderPreferences, bookId: String): List<Entry> {
        val map = castMap(plan, engine, prefs, bookId)
        val chosen = overrides(engine, prefs, bookId)
        return plan.characters.take(VoiceCasting.MAX_CAST_SHOWN).map {
            val key = map[it.name] ?: dialogueVoice(engine, prefs, "other")
            Entry(it.name, it.gender, it.lines, key, label(engine, key), it.name in chosen)
        }
    }

    /** Voice key for one piece of a sentence. */
    fun voiceFor(seg: DialogueAnalyzer.Segment, engine: TtsEngineType, prefs: ReaderPreferences, cast: Map<String, String>): String {
        if (!seg.dialogue || seg.speaker == DialogueAnalyzer.NARRATOR) return narratorKey(engine, prefs)
        seg.speaker?.let { who -> cast[who]?.let { return it } }
        return dialogueVoice(engine, prefs, when (seg.gender) {
            Gender.MALE -> "male"
            Gender.FEMALE -> "female"
            Gender.UNKNOWN -> "other"
        })
    }

    /**
     * Shifts pitch (and timbre) by [factor] by resampling: > 1 higher, < 1 deeper. The result is
     * 1/factor as long; engines with their own speed control compensate by speaking at speed/factor.
     */
    fun pitchShift(samples: FloatArray, factor: Float): FloatArray {
        if (factor == 1f || samples.size < 4) return samples
        val outLen = (samples.size / factor).toInt()
        val out = FloatArray(outLen)
        val last = samples.size - 1
        for (i in 0 until outLen) {
            val pos = i * factor
            val k = floor(pos).toInt()
            val t = pos - k
            val p0 = samples[(k - 1).coerceIn(0, last)]
            val p1 = samples[k.coerceIn(0, last)]
            val p2 = samples[(k + 1).coerceIn(0, last)]
            val p3 = samples[(k + 2).coerceIn(0, last)]
            // Catmull-Rom
            out[i] = 0.5f * (2f * p1 + (-p0 + p2) * t + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t * t + (-p0 + 3f * p1 - 3f * p2 + p3) * t * t * t)
        }
        return out
    }
}
