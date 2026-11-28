package com.voicebook.reader.tts

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.exp
import kotlin.random.Random

/**
 * Chatterbox Nano (Resemble AI, 110M) via the community four-graph ONNX conversion.
 * Mirrors the reference `run_onnx.py` shipped with owensong/chatterbox-nano-ONNX:
 *
 *  1. speech_encoder(audio_values[1, n] @24 kHz) -> audio_features [1,A,768], audio_tokens [1,T],
 *     speaker_embeddings [1,192], speaker_features [1,F,80]. Run once per voice and cached to disk.
 *  2. embed_tokens(input_ids) -> inputs_embeds (fp32). The graph treats the LAST id as a speech
 *     token (an <|endoftext|> there becomes start-of-speech), so the prompt is
 *     text ids + <|endoftext|> + <|endoftext|>, and each decode step passes just the new speech token.
 *  3. language_model(inputs_embeds, attention_mask, position_ids, past_key_values.* fp16)
 *     -> logits [1,s,6563] (fp32) + present.* (fp16). Sampled until STOP (6562).
 *  4. conditional_decoder(prompt tokens + generated + 3x silence, speaker_*) -> waveform @24 kHz.
 */
class ChatterboxEngine(private val files: ChatterboxModelFiles) {

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val START_SPEECH = 6561
        private const val STOP_SPEECH = 6562
        private const val SILENCE_TOKEN = 4299L
        private const val EOT = 50256
        private const val HIDDEN = 768
        private const val TEMPERATURE = 0.8
        private const val TOP_K = 1000
        private const val TOP_P = 0.95
        private const val REPETITION_PENALTY = 1.2f
        private const val MAX_CHUNK_CHARS = 220
        private const val COND_MAGIC = 0x43424E31 // "CBN1"
    }

    private class VoiceConditioning(
        val audioFeatures: FloatArray, val audioFeatureFrames: Int,
        val audioTokens: LongArray,
        val speakerEmbeddings: FloatArray,
        val speakerFeatures: FloatArray, val speakerFeatureFrames: Int
    )

    private val env = OrtEnvironment.getEnvironment()
    private val tokenizer = Gpt2BpeTokenizer.fromFile(File(files.tokenizerPath))
    private val embedSession: OrtSession
    private val lmSession: OrtSession
    private val decoderSession: OrtSession
    private val kvInputNames: List<String>
    private val sessionOptions: OrtSession.SessionOptions
    private lateinit var conditioning: VoiceConditioning
    private var currentVoiceKey: String? = null

    /** KV cache of the LM after reading the voice prompt; computed once and reused for every sentence. */
    private var voicePrefix: OrtSession.Result? = null
    private var voicePrefixLen = 0

    init {
        val opts = OrtSession.SessionOptions().apply {
            // Not ALL_OPT: on ARM that level rewrites convolution/pooling ops into an internal
            // NHWC layout, and the speech encoder's opset-19 AveragePool has no NHWC kernel
            // ("Failed to find kernel for com.ms.internal.nhwc.AveragePool(19)").
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.EXTENDED_OPT)
            setIntraOpNumThreads(4)
        }
        embedSession = env.createSession(files.embedTokensPath, opts)
        lmSession = env.createSession(files.languageModelPath, opts)
        decoderSession = env.createSession(files.conditionalDecoderPath, opts)
        kvInputNames = lmSession.inputNames.filter { it.startsWith("past_key_values.") }
        sessionOptions = opts
        selectVoice(ChatterboxVoices.DEFAULT_CODE, File(files.defaultVoicePath))
    }

    /**
     * Switches the reference voice. The speech encoder runs once per voice (its result is cached
     * next to the model as voice_<code>.cond); after that, switching only rebuilds the LM prefix.
     */
    fun selectVoice(code: String, wavFile: File) {
        val key = "$code|${wavFile.absolutePath}|${wavFile.length()}"
        if (key == currentVoiceKey) return
        conditioning = loadOrComputeConditioning(sessionOptions, code, wavFile)
        runCatching { voicePrefix?.close() }
        voicePrefix = null
        buildVoicePrefix()
        currentVoiceKey = key
    }

    private fun buildVoicePrefix() {
        val cond = conditioning
        val a = cond.audioFeatureFrames
        val emptyKv = kvInputNames.associateWith { emptyKvTensor(it) }
        val embT = OnnxTensor.createTensor(env, FloatBuffer.wrap(cond.audioFeatures), longArrayOf(1L, a.toLong(), HIDDEN.toLong()))
        val maskT = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(a) { 1L }), longArrayOf(1L, a.toLong()))
        val posT = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(a) { it.toLong() }), longArrayOf(1L, a.toLong()))
        try {
            val inputs = HashMap<String, OnnxTensor>(emptyKv)
            inputs["inputs_embeds"] = embT
            inputs["attention_mask"] = maskT
            inputs["position_ids"] = posT
            voicePrefix = lmSession.run(inputs)
            voicePrefixLen = a
        } finally {
            embT.close(); maskT.close(); posT.close()
            emptyKv.values.forEach { runCatching { it.close() } }
        }
    }

    private fun emptyKvTensor(name: String): OnnxTensor {
        val heads = (lmSession.inputInfo[name]!!.info as ai.onnxruntime.TensorInfo).shape.getOrNull(1)?.takeIf { it > 0 } ?: 12L
        return OnnxTensor.createTensor(env, ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder()), longArrayOf(1L, heads, 0L, 64L), OnnxJavaType.FLOAT16)
    }

    fun synthesize(sentence: String): FloatArray {
        val parts = splitIntoChunks(sentence).map { synthesizeChunk(it) }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return FloatArray(0)
        if (parts.size == 1) return parts[0]
        val out = FloatArray(parts.sumOf { it.size })
        var off = 0
        for (p in parts) { p.copyInto(out, off); off += p.size }
        return out
    }

    private fun synthesizeChunk(raw: String): FloatArray {
        val text = puncNorm(raw)
        if (text.isEmpty()) return FloatArray(0)
        val textIds = tokenizer.encode(text)
        if (textIds.isEmpty()) return FloatArray(0)
        val promptIds = LongArray(textIds.size + 2) { i -> if (i < textIds.size) textIds[i].toLong() else EOT.toLong() }
        val maxNewTokens = (40 + textIds.size * 12).coerceAtMost(1000)

        val cond = conditioning
        val generated = ArrayList<Int>(maxNewTokens + 1).apply { add(START_SPEECH) }
        var prevResult: OrtSession.Result? = null
        val prefix = voicePrefix ?: throw IllegalStateException("Chatterbox voice prefix not ready")

        try {
            // ---- prefill: the voice prompt is already in the cached prefix, so only the
            // text + start-of-speech embeddings are run here.
            val textEmbeds = embed(promptIds)
            val textLen = textEmbeds.size / HIDDEN

            var embeds = textEmbeds
            var newLen = textLen
            var totalLen = voicePrefixLen + textLen
            var nextPos = voicePrefixLen.toLong()
            for (step in 0 until maxNewTokens) {
                val embT = OnnxTensor.createTensor(env, FloatBuffer.wrap(embeds), longArrayOf(1L, newLen.toLong(), HIDDEN.toLong()))
                val maskT = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(totalLen) { 1L }), longArrayOf(1L, totalLen.toLong()))
                val posT = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(newLen) { nextPos + it }), longArrayOf(1L, newLen.toLong()))
                val inputs = HashMap<String, OnnxTensor>(3 + kvInputNames.size)
                inputs["inputs_embeds"] = embT
                inputs["attention_mask"] = maskT
                inputs["position_ids"] = posT
                val prev = prevResult
                for (name in kvInputNames) {
                    val source = prev ?: prefix
                    inputs[name] = source.get(name.replace("past_key_values.", "present.")).get() as OnnxTensor
                }
                val result = try {
                    lmSession.run(inputs)
                } finally {
                    embT.close(); maskT.close(); posT.close()
                }
                prev?.close()
                prevResult = result

                val logitsT = result.get("logits").get() as OnnxTensor
                val vocab = logitsT.info.shape[2].toInt()
                val fb = logitsT.floatBuffer
                val last = FloatArray(vocab)
                fb.position((newLen - 1) * vocab)
                fb.get(last)

                val token = sample(last, generated)
                generated.add(token)
                if (token == STOP_SPEECH) break

                nextPos += newLen
                embeds = embed(longArrayOf(token.toLong()))
                newLen = 1
                totalLen += 1
            }
        } finally {
            prevResult?.close()
        }

        val speech = generated.drop(1).filter { it < START_SPEECH }
        if (speech.isEmpty()) return FloatArray(0)
        val tokens = LongArray(cond.audioTokens.size + speech.size + 3)
        cond.audioTokens.copyInto(tokens, 0)
        for (i in speech.indices) tokens[cond.audioTokens.size + i] = speech[i].toLong()
        for (i in 0 until 3) tokens[tokens.size - 3 + i] = SILENCE_TOKEN

        val tokT = OnnxTensor.createTensor(env, LongBuffer.wrap(tokens), longArrayOf(1L, tokens.size.toLong()))
        val spkT = OnnxTensor.createTensor(env, FloatBuffer.wrap(cond.speakerEmbeddings), longArrayOf(1L, cond.speakerEmbeddings.size.toLong()))
        val featT = OnnxTensor.createTensor(env, FloatBuffer.wrap(cond.speakerFeatures), longArrayOf(1L, cond.speakerFeatureFrames.toLong(), 80L))
        return try {
            decoderSession.run(mapOf("speech_tokens" to tokT, "speaker_embeddings" to spkT, "speaker_features" to featT)).use { out ->
                val fb = (out.get("waveform").get() as OnnxTensor).floatBuffer
                FloatArray(fb.remaining()).also { fb.get(it) }
            }
        } finally {
            tokT.close(); spkT.close(); featT.close()
        }
    }

    private fun embed(ids: LongArray): FloatArray {
        val t = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1L, ids.size.toLong()))
        return try {
            embedSession.run(mapOf("input_ids" to t)).use { out ->
                val fb = (out.get("inputs_embeds").get() as OnnxTensor).floatBuffer
                FloatArray(fb.remaining()).also { fb.get(it) }
            }
        } finally {
            t.close()
        }
    }

    /** Repetition penalty + temperature + top-k + top-p sampling, as in run_onnx.py. */
    private fun sample(logits: FloatArray, generated: List<Int>): Int {
        for (id in generated.toHashSet()) {
            if (id in logits.indices) {
                val v = logits[id]
                logits[id] = if (v < 0) v * REPETITION_PENALTY else v / REPETITION_PENALTY
            }
        }
        val n = logits.size
        // Pack (sortable float bits, index) into longs and sort primitively (descending by score).
        val packed = LongArray(n) { i ->
            val bits = java.lang.Float.floatToRawIntBits(logits[i])
            val key = if (bits < 0) bits xor 0x7FFFFFFF else bits  // signed-int order == float order
            (key.toLong() shl 32) or i.toLong()
        }
        packed.sort()
        val order = IntArray(n) { (packed[n - 1 - it] and 0xFFFFFFFFL).toInt() }
        val k = minOf(TOP_K, n)
        val maxScore = logits[order[0]] / TEMPERATURE
        val probs = DoubleArray(k) { exp(logits[order[it]] / TEMPERATURE - maxScore) }
        var sum = probs.sum()
        for (i in 0 until k) probs[i] /= sum
        var cumulative = 0.0
        for (i in 0 until k) {
            val p = probs[i]
            if (cumulative >= TOP_P) probs[i] = 0.0
            cumulative += p
        }
        sum = probs.sum()
        var r = Random.nextDouble() * sum
        for (i in 0 until k) {
            r -= probs[i]
            if (r <= 0) return order[i]
        }
        return order[0]
    }

    /** Port of Chatterbox's punc_norm(). */
    private fun puncNorm(input: String): String {
        var text = input.trim()
        if (text.isEmpty()) return ""
        if (text[0].isLowerCase()) text = text[0].uppercaseChar() + text.substring(1)
        text = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        val replacements = listOf(
            "..." to ", ", "…" to ", ", ":" to ",", " - " to ", ", ";" to ", ",
            "—" to "-", "–" to "-", " ," to ",", "“" to "\"", "”" to "\"", "‘" to "'", "’" to "'"
        )
        for ((a, b) in replacements) text = text.replace(a, b)
        text = text.trimEnd(' ')
        if (text.isEmpty()) return ""
        if (text.last() !in setOf('.', '!', '?', '-', ',')) text += "."
        return text
    }

    private fun splitIntoChunks(sentence: String): List<String> {
        val trimmed = sentence.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.length <= MAX_CHUNK_CHARS) return listOf(trimmed)
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() { if (current.isNotBlank()) chunks.add(current.toString().trim()); current.clear() }
        for (clause in trimmed.split(Regex("(?<=[,;:])\\s+"))) {
            val words = if (clause.length > MAX_CHUNK_CHARS) clause.split(Regex("\\s+")) else listOf(clause)
            for (w in words) {
                if (current.length + w.length + 1 > MAX_CHUNK_CHARS) flush()
                if (current.isNotEmpty()) current.append(' ')
                current.append(w)
            }
        }
        flush()
        return chunks
    }

    // ---------------- voice conditioning ----------------

    private fun loadOrComputeConditioning(opts: OrtSession.SessionOptions, code: String, wavFile: File): VoiceConditioning {
        val safe = code.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val cacheFile = File(files.rootDir, "voice_${safe}_${wavFile.length()}.cond")
        runCatching { if (cacheFile.exists()) return readConditioning(cacheFile) }
        val audio = readWav24kMono(wavFile)
        // The encoder (~176 MB) is only needed once per voice, so it is opened, used and closed.
        val cond = env.createSession(files.speechEncoderPath, opts).use { enc ->
            val t = OnnxTensor.createTensor(env, FloatBuffer.wrap(audio), longArrayOf(1L, audio.size.toLong()))
            try {
                enc.run(mapOf("audio_values" to t)).use { out ->
                    val af = out.get("audio_features").get() as OnnxTensor
                    val at = out.get("audio_tokens").get() as OnnxTensor
                    val se = out.get("speaker_embeddings").get() as OnnxTensor
                    val sf = out.get("speaker_features").get() as OnnxTensor
                    VoiceConditioning(
                        audioFeatures = floats(af), audioFeatureFrames = af.info.shape[1].toInt(),
                        audioTokens = longs(at),
                        speakerEmbeddings = floats(se),
                        speakerFeatures = floats(sf), speakerFeatureFrames = sf.info.shape[1].toInt()
                    )
                }
            } finally {
                t.close()
            }
        }
        runCatching { writeConditioning(cacheFile, cond) }
        return cond
    }

    private fun floats(t: OnnxTensor): FloatArray { val b = t.floatBuffer; return FloatArray(b.remaining()).also { b.get(it) } }
    private fun longs(t: OnnxTensor): LongArray { val b = t.longBuffer; return LongArray(b.remaining()).also { b.get(it) } }

    private fun writeConditioning(file: File, c: VoiceConditioning) {
        DataOutputStream(file.outputStream().buffered()).use { o ->
            o.writeInt(COND_MAGIC)
            o.writeInt(c.audioFeatureFrames); o.writeInt(c.audioFeatures.size); c.audioFeatures.forEach { o.writeFloat(it) }
            o.writeInt(c.audioTokens.size); c.audioTokens.forEach { o.writeLong(it) }
            o.writeInt(c.speakerEmbeddings.size); c.speakerEmbeddings.forEach { o.writeFloat(it) }
            o.writeInt(c.speakerFeatureFrames); o.writeInt(c.speakerFeatures.size); c.speakerFeatures.forEach { o.writeFloat(it) }
        }
    }

    private fun readConditioning(file: File): VoiceConditioning {
        DataInputStream(file.inputStream().buffered()).use { i ->
            require(i.readInt() == COND_MAGIC) { "bad voice cache" }
            val afFrames = i.readInt(); val af = FloatArray(i.readInt()) { i.readFloat() }
            val at = LongArray(i.readInt()) { i.readLong() }
            val se = FloatArray(i.readInt()) { i.readFloat() }
            val sfFrames = i.readInt(); val sf = FloatArray(i.readInt()) { i.readFloat() }
            return VoiceConditioning(af, afFrames, at, se, sf, sfFrames)
        }
    }

    /** Minimal WAV reader (PCM16 / PCM32 / float32, any channel count), resampled to 24 kHz mono. */
    private fun readWav24kMono(file: File): FloatArray {
        val bytes = file.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size > 12 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") { "Voice file is not a WAV" }
        var pos = 12
        var format = 0; var channels = 1; var rate = SAMPLE_RATE; var bits = 16
        var dataOff = -1; var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = bb.getInt(pos + 4)
            if (id == "fmt ") {
                format = bb.getShort(pos + 8).toInt() and 0xFFFF
                channels = bb.getShort(pos + 10).toInt()
                rate = bb.getInt(pos + 12)
                bits = bb.getShort(pos + 22).toInt()
                if (format == 0xFFFE && size >= 26) format = bb.getShort(pos + 32).toInt() and 0xFFFF
            } else if (id == "data") {
                dataOff = pos + 8
                dataLen = minOf(size, bytes.size - dataOff)
                break
            }
            pos += 8 + size + (size and 1)
        }
        require(dataOff > 0) { "WAV has no data chunk" }
        val bytesPerSample = bits / 8
        val frames = dataLen / (bytesPerSample * channels)
        val mono = FloatArray(frames)
        for (f in 0 until frames) {
            var acc = 0f
            for (c in 0 until channels) {
                val off = dataOff + (f * channels + c) * bytesPerSample
                acc += when {
                    format == 3 && bits == 32 -> bb.getFloat(off)
                    bits == 16 -> bb.getShort(off) / 32768f
                    bits == 32 -> bb.getInt(off) / 2147483648f
                    bits == 24 -> (((bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8) or (bytes[off + 2].toInt() shl 16)) / 8388608f)
                    else -> throw IllegalArgumentException("Unsupported WAV format ($format, $bits-bit)")
                }
            }
            mono[f] = acc / channels
        }
        if (rate == SAMPLE_RATE) return mono
        val outLen = (mono.size.toLong() * SAMPLE_RATE / rate).toInt()
        return FloatArray(outLen) { i ->
            val src = i.toDouble() * rate / SAMPLE_RATE
            val i0 = src.toInt().coerceAtMost(mono.size - 1)
            val i1 = (i0 + 1).coerceAtMost(mono.size - 1)
            val frac = (src - i0).toFloat()
            mono[i0] * (1 - frac) + mono[i1] * frac
        }
    }

    fun release() {
        runCatching { voicePrefix?.close() }
        voicePrefix = null
        runCatching { embedSession.close() }
        runCatching { lmSession.close() }
        runCatching { decoderSession.close() }
    }
}
