package com.voicebook.reader.tts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.Normalizer
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * ONNX Runtime inference for `onnx-community/phonon-31m-en-ONNX`
 * (`onnx/model_int8.onnx` + `onnx/mimi_decoder_int8.onnx`).
 *
 * The I/O contract below was read directly from the published ONNX graphs:
 *
 * model_int8.onnx
 *   in : input_ids [1, L] int64            -> TEXT token ids only (no special tokens)
 *        audio_prompt_latents [1, V, 512]  -> voice, FRAME-major (the .bin files are
 *                                             stored channel-major [512, V] and must be transposed)
 *        attention_mask [1, past + new]    -> all ones
 *        position_ids [1, new]             -> past .. past+new-1, where new = V + L + 8
 *        past_key_values.audio_latents [1, P, 32]  (normalised latents generated so far)
 *        noise [1, 8, 32]                  -> N(0,1) * sqrt(temperature)
 *        past_key_values.{0..5}.{key,value} [1, 8, S, 64]
 *   out: audio_latents [1, P+8, 32]        -> ALL frames so far, de-normalised (ready for mimi)
 *        present.audio_latents [1, P+8, 32]
 *        eos_logits [1, 8]                 -> one per newly generated frame
 *        present.{0..5}.{key,value}
 *
 * Each call internally generates 8 frames. The graph itself prepends the voice and
 * appends the BOS latent, so callers pass the voice + text on the first call and
 * empty input_ids / audio_prompt_latents on later calls.
 *
 * mimi_decoder_int8.onnx
 *   in : audio_latents [1, F, 32], num_frames [1]
 *   out: audio_values [1, 1, samples], audio_lengths [1]
 */
class PhononEngine(private val files: PhononModelFiles) {

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val VOICE_DIM = 512
        private const val LATENT_DIM = 32
        private const val FRAMES_PER_CALL = 8
        private const val FRAME_RATE = 12.5
        private const val EOS_THRESHOLD = 4.0f
        private const val TEMPERATURE = 0.3
        private const val FRAMES_AFTER_EOS = 1
        private const val FRAMES_AFTER_EOS_SHORT = 3
        private const val SHORT_TEXT_MAX_WORDS = 4
        private const val MAX_CHUNK_CHARS = 160
    }

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val tokenizer: UnigramTokenizer = UnigramTokenizer.fromFile(File(files.tokenizerPath))

    private val flowSession: OrtSession
    private val mimiSession: OrtSession

    private var cachedVoicePath: String? = null
    private var cachedVoiceFrames: FloatArray? = null
    private var cachedVoiceFrameCount: Int = 0
    private val voiceCache = object : LinkedHashMap<String, Pair<FloatArray, Int>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<FloatArray, Int>>?) = size > 10
    }

    init {
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(2)
        }
        flowSession = env.createSession(files.flowLmPath, opts)
        mimiSession = env.createSession(files.mimiDecoderPath, opts)
    }

    fun synthesize(sentence: String, voiceFile: File): FloatArray {
        val chunks = splitIntoChunks(sentence)
        if (chunks.isEmpty()) return FloatArray(0)

        val pcmParts = ArrayList<FloatArray>(chunks.size)
        var totalSamples = 0
        for (chunk in chunks) {
            val part = synthesizeChunk(chunk, voiceFile)
            if (part.isNotEmpty()) {
                pcmParts.add(part)
                totalSamples += part.size
            }
        }
        if (totalSamples == 0) return FloatArray(0)
        val combined = FloatArray(totalSamples)
        var offset = 0
        for (p in pcmParts) {
            p.copyInto(combined, offset)
            offset += p.size
        }
        return combined
    }

    /** Loads a voice .bin (channel-major [512, frames]) and transposes it to frame-major [frames, 512]. */
    private fun loadVoiceFrames(voiceFile: File): Pair<FloatArray, Int> {
        val path = voiceFile.absolutePath
        val cached = cachedVoiceFrames
        if (cached != null && cachedVoicePath == path) return cached to cachedVoiceFrameCount
        // character voices switch back and forth: keep the last few voices ready
        voiceCache[path]?.let { (frames, count) ->
            cachedVoiceFrames = frames; cachedVoiceFrameCount = count; cachedVoicePath = path
            return frames to count
        }

        val bytes = voiceFile.readBytes()
        val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val raw = FloatArray(fb.remaining())
        fb.get(raw)
        require(raw.size % VOICE_DIM == 0) { "Voice file has unexpected size (${bytes.size} bytes)" }
        val frames = raw.size / VOICE_DIM
        val transposed = FloatArray(raw.size)
        for (c in 0 until VOICE_DIM) {
            val src = c * frames
            for (t in 0 until frames) {
                transposed[t * VOICE_DIM + c] = raw[src + t]
            }
        }
        cachedVoiceFrames = transposed
        cachedVoiceFrameCount = frames
        cachedVoicePath = path
        voiceCache[path] = transposed to frames
        return transposed to frames
    }

    private fun synthesizeChunk(rawText: String, voiceFile: File): FloatArray {
        val text = normalizeText(rawText)
        if (text.isEmpty()) return FloatArray(0)

        val textIds = tokenizer.encode(text)
        if (textIds.isEmpty()) return FloatArray(0)

        val (voice, voiceFrames) = loadVoiceFrames(voiceFile)
        val wordCount = text.split(' ').count { it.isNotBlank() }
        val framesAfterEos = if (wordCount <= SHORT_TEXT_MAX_WORDS) FRAMES_AFTER_EOS_SHORT else FRAMES_AFTER_EOS
        val maxFrames = ceil((textIds.size / 3.0 + 2.0) * FRAME_RATE).toInt()
        val maxCalls = ceil(maxFrames / FRAMES_PER_CALL.toDouble()).toInt().coerceAtLeast(1)
        val noiseStd = sqrt(TEMPERATURE).toFloat()

        val kvCache = createEmptyFlowCache()
        var pastLatents = floatTensor(FloatArray(0), longArrayOf(1L, 0L, LATENT_DIM.toLong()))
        var pastSeqLen = 0L
        var framesGenerated = 0
        var keepFrames = -1          // set once EOS countdown finishes
        var eosFrame = -1
        var finalLatents: FloatArray? = null

        try {
            for (call in 0 until maxCalls) {
                val first = call == 0
                val idsArr = if (first) textIds else LongArray(0)
                val vFrames = if (first) voiceFrames else 0
                val newLen = vFrames + idsArr.size + FRAMES_PER_CALL
                val totalLen = pastSeqLen + newLen

                val idTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(idsArr), longArrayOf(1L, idsArr.size.toLong()))
                val promptTensor = if (first) {
                    floatTensor(voice, longArrayOf(1L, voiceFrames.toLong(), VOICE_DIM.toLong()))
                } else {
                    floatTensor(FloatArray(0), longArrayOf(1L, 0L, VOICE_DIM.toLong()))
                }
                val maskTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(totalLen.toInt()) { 1L }), longArrayOf(1L, totalLen))
                val posTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(newLen) { pastSeqLen + it }), longArrayOf(1L, newLen.toLong()))
                val noiseTensor = floatTensor(
                    FloatArray(FRAMES_PER_CALL * LATENT_DIM) { (randn() * noiseStd).toFloat() },
                    longArrayOf(1L, FRAMES_PER_CALL.toLong(), LATENT_DIM.toLong())
                )

                val inputs = HashMap<String, OnnxTensor>(6 + kvCache.size)
                inputs["input_ids"] = idTensor
                inputs["audio_prompt_latents"] = promptTensor
                inputs["attention_mask"] = maskTensor
                inputs["position_ids"] = posTensor
                inputs["past_key_values.audio_latents"] = pastLatents
                inputs["noise"] = noiseTensor
                inputs.putAll(kvCache)

                try {
                    flowSession.run(inputs).use { out ->
                        val eos = extractFloats(out.get("eos_logits").get() as OnnxTensor)
                        finalLatents = extractFloats(out.get("audio_latents").get() as OnnxTensor)

                        for (f in 0 until FRAMES_PER_CALL) {
                            val frameIdx = framesGenerated + f
                            if (eosFrame < 0 && f < eos.size && eos[f] > EOS_THRESHOLD) {
                                eosFrame = frameIdx
                            }
                            if (eosFrame >= 0 && frameIdx >= eosFrame + framesAfterEos) {
                                keepFrames = frameIdx + 1
                                break
                            }
                        }
                        framesGenerated += FRAMES_PER_CALL

                        if (keepFrames < 0) {
                            // Carry state forward to the next call.
                            val newPast = cloneFloatTensor(out.get("present.audio_latents").get() as OnnxTensor)
                            pastLatents.close()
                            pastLatents = newPast
                            for ((name, value) in out) {
                                if (name.startsWith("present.") && name != "present.audio_latents") {
                                    val pastName = "past_key_values." + name.removePrefix("present.")
                                    if (kvCache.containsKey(pastName)) {
                                        kvCache[pastName]?.close()
                                        kvCache[pastName] = cloneFloatTensor(value as OnnxTensor)
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    idTensor.close()
                    promptTensor.close()
                    maskTensor.close()
                    posTensor.close()
                    noiseTensor.close()
                }
                pastSeqLen = totalLen
                if (keepFrames >= 0) break
            }
        } finally {
            runCatching { pastLatents.close() }
            kvCache.values.forEach { runCatching { it.close() } }
        }

        val latents = finalLatents ?: return FloatArray(0)
        val available = latents.size / LATENT_DIM
        val frames = (if (keepFrames > 0) keepFrames else available).coerceAtMost(available)
        if (frames <= 0) return FloatArray(0)

        val latTensor = floatTensor(latents.copyOfRange(0, frames * LATENT_DIM), longArrayOf(1L, frames.toLong(), LATENT_DIM.toLong()))
        val numFramesTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(frames.toLong())), longArrayOf(1L))
        return try {
            mimiSession.run(mapOf("audio_latents" to latTensor, "num_frames" to numFramesTensor)).use { out ->
                val audio = extractFloats(out.get("audio_values").get() as OnnxTensor)
                val len = runCatching {
                    (out.get("audio_lengths").get() as OnnxTensor).longBuffer.get(0).toInt()
                }.getOrDefault(audio.size)
                if (len in 1 until audio.size) audio.copyOfRange(0, len) else audio
            }
        } finally {
            latTensor.close()
            numFramesTensor.close()
        }
    }

    /** Mirrors the main parts of the tokenizer.json normalizer (the Kotlin tokenizer does not run it). */
    private fun normalizeText(raw: String): String {
        var t = raw
            .replace(Regex("[«»‹›“”„‟″‶❝❞＂]"), "\"")
            .replace(Regex("[‘’‚‛′‵❛❜＇ʼʻʹ´`]"), "'")
            .replace(Regex("[‐‑‒―]"), "-")
            .replace(Regex("[–—*\\[\\]{}•‣◦·→←↑↓]+"), " ")
            .replace("…", ".")
            .replace(Regex("[;()]"), ", ")
        // Fold accents (é -> e) the way the tokenizer's normalizer does.
        t = Normalizer.normalize(t, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        t = t.replace(Regex("\\s+([.,])"), "$1")
            .replace(Regex(",+\\s*(?=[.,])"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('"')
            .trim()
        if (t.isEmpty()) return t
        t = t[0].uppercaseChar() + t.substring(1)
        if (t.last().isLetterOrDigit()) t += "."
        return t
    }

    private fun createEmptyFlowCache(): MutableMap<String, OnnxTensor> {
        val map = LinkedHashMap<String, OnnxTensor>()
        for ((name, nodeInfo) in flowSession.inputInfo) {
            if (name.startsWith("past_key_values.") && name != "past_key_values.audio_latents") {
                val info = nodeInfo.info as TensorInfo
                val shape = LongArray(info.shape.size) { i ->
                    when {
                        i == 0 -> 1L
                        info.shape[i] > 0 -> info.shape[i]
                        else -> 0L
                    }
                }
                map[name] = floatTensor(FloatArray(0), shape)
            }
        }
        return map
    }

    private fun cloneFloatTensor(tensor: OnnxTensor): OnnxTensor {
        val shape = tensor.info.shape.clone()
        return floatTensor(extractFloats(tensor), shape)
    }

    private fun extractFloats(tensor: OnnxTensor): FloatArray {
        val fb = tensor.floatBuffer
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    private fun floatTensor(data: FloatArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    private fun randn(): Double {
        val u1 = (1.0 - Random.nextDouble()).coerceAtLeast(1e-12)
        val u2 = Random.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * Math.PI * u2)
    }

    private fun splitIntoChunks(sentence: String): List<String> {
        val trimmed = sentence.trim()
        if (trimmed.length <= MAX_CHUNK_CHARS) return if (trimmed.isEmpty()) emptyList() else listOf(trimmed)
        // Prefer splitting at clause punctuation, then fall back to word boundaries.
        val clauses = trimmed.split(Regex("(?<=[,;:])\\s+"))
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() { if (current.isNotBlank()) chunks.add(current.toString().trim()); current.clear() }
        for (clause in clauses) {
            if (clause.length > MAX_CHUNK_CHARS) {
                flush()
                for (w in clause.split(Regex("\\s+"))) {
                    if (current.length + w.length + 1 > MAX_CHUNK_CHARS) flush()
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(w)
                }
                flush()
                continue
            }
            if (current.length + clause.length + 1 > MAX_CHUNK_CHARS) flush()
            if (current.isNotEmpty()) current.append(' ')
            current.append(clause)
        }
        flush()
        return chunks
    }

    fun release() {
        runCatching { flowSession.close() }
        runCatching { mimiSession.close() }
    }
}
