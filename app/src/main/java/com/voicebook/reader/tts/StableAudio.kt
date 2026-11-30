package com.voicebook.reader.tts

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp

/**
 * Stable Audio Open Small (Stability AI, 341M) as published ready for phones in the model repo's
 * `tflite-arm-path` folder: a T5 text conditioner, the DiT and the autoencoder's decoder. Gated
 * on Hugging Face (accept the Stability AI Community License), so it downloads with the user's
 * token. ~1.1 GB.
 */
class StableAudioModelManager(private val context: Context) {
    companion object {
        const val TERMS_URL = "https://huggingface.co/stabilityai/stable-audio-open-small"
        private const val BASE = "https://huggingface.co/stabilityai/stable-audio-open-small/resolve/main/tflite-arm-path"
        val FILES = listOf("spiece.model", "conditioners_float32.tflite", "dit_model.tflite", "autoencoder_model.tflite")
    }

    private val root = File(context.filesDir, "stable-audio-small")
    private val _state = MutableStateFlow(detect())
    val state: StateFlow<ExtraInstallState> = _state.asStateFlow()

    private fun detect(): ExtraInstallState = installedDir()?.let { ExtraInstallState.Installed(it) } ?: ExtraInstallState.NotInstalled

    fun installedDir(): File? = root.takeIf { r -> FILES.all { File(r, it).isFile && File(r, "$it.done").exists() } }

    /** Downloads what's missing; files finished in an earlier attempt are kept (it's a big download). */
    suspend fun downloadAndInstall(hfToken: String) = withContext(Dispatchers.IO) {
        val token = hfToken.trim()
        try {
            require(token.isNotEmpty()) { "Paste a Hugging Face access token first." }
            root.mkdirs()
            FILES.forEachIndexed { i, name ->
                val dest = File(root, name)
                val done = File(root, "$name.done")
                if (dest.isFile && done.exists()) return@forEachIndexed
                done.delete()
                download("$BASE/$name", dest, token) { got, size ->
                    val frac = if (size > 0) got.toFloat() / size else 0f
                    _state.value = ExtraInstallState.Downloading(
                        (i + frac) / FILES.size,
                        "Downloading Stable Audio (${i + 1}/${FILES.size}) $name: ${got / (1024 * 1024)}MB / ${size / (1024 * 1024)}MB"
                    )
                }
                done.writeText("ok")
            }
            _state.value = detect()
        } catch (ce: CancellationException) {
            _state.value = detect()
            throw ce
        } catch (t: Throwable) {
            _state.value = ExtraInstallState.Error(t.message ?: "Stable Audio download failed")
        }
    }

    private fun download(url: String, dest: File, token: String, onProgress: (Long, Long) -> Unit) {
        val tmp = File(dest.parentFile, dest.name + ".part")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $token")
        }
        conn.connect()
        when (val code = conn.responseCode) {
            in 200..299 -> Unit
            401 -> throw IllegalStateException("Hugging Face rejected the token (HTTP 401). Check that it was pasted correctly.")
            403 -> throw IllegalStateException("Access denied (HTTP 403). Open $TERMS_URL while logged in, fill in the access form, then try again.")
            else -> throw IllegalStateException("Failed downloading ${dest.name} (HTTP $code)")
        }
        val total = conn.contentLengthLong
        var got = 0L
        conn.inputStream.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    got += n
                    onProgress(got, total)
                }
            }
        }
        if (total > 0 && got != total) throw IllegalStateException("Download of ${dest.name} was cut off; please try again.")
        if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
    }

    /**
     * Installs from files the user picked (e.g. downloaded on a PC and copied to the phone). Files
     * are matched by name; any not picked can be added in a later import.
     */
    suspend fun importFiles(uris: List<android.net.Uri>) = withContext(Dispatchers.IO) {
        try {
            root.mkdirs()
            var matched = 0
            uris.forEachIndexed { i, uri ->
                val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: return@forEachIndexed
                if (name !in FILES) return@forEachIndexed
                matched++
                _state.value = ExtraInstallState.Downloading(i.toFloat() / uris.size, "Copying $name...")
                val dest = File(root, name)
                val tmp = File(root, "$name.part")
                File(root, "$name.done").delete()
                context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it, 256 * 1024) } }
                    ?: throw IllegalStateException("Couldn't read $name")
                if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
                File(root, "$name.done").writeText("ok")
            }
            val missing = FILES.filter { !(File(root, it).isFile && File(root, "$it.done").exists()) }
            _state.value = when {
                matched == 0 -> ExtraInstallState.Error("None of the picked files is one of: ${FILES.joinToString()}")
                missing.isNotEmpty() -> ExtraInstallState.Error("Still missing: ${missing.joinToString()}")
                else -> detect()
            }
        } catch (t: Throwable) {
            _state.value = ExtraInstallState.Error(t.message ?: "Import failed")
        }
    }

    suspend fun delete() = withContext(Dispatchers.IO) {
        root.deleteRecursively()
        _state.value = ExtraInstallState.NotInstalled
    }
}

/**
 * The generation pipeline, after Arm's audiogen example (Apache 2.0): T5 conditioning once, then
 * [steps] DiT steps with the "ping-pong" sampler from noise, then the decoder. Output: 44.1 kHz
 * stereo. Not thread-safe; one generation at a time.
 */
class StableAudioGenerator(dir: File, threads: Int) : Closeable {
    private val options = Interpreter.Options().setNumThreads(threads)
    private val tokenizer = SpieceTokenizer.fromFile(File(dir, "spiece.model"))
    private val t5 = Interpreter(File(dir, "conditioners_float32.tflite"), options)
    private val dit = Interpreter(File(dir, "dit_model.tflite"), options)
    private val decoder = Interpreter(File(dir, "autoencoder_model.tflite"), options)

    class Audio(val left: FloatArray, val right: FloatArray, val sampleRate: Int)

    private fun buffer(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

    /** @param shouldStop checked between steps; returning true abandons the clip (returns null) */
    /**
     * @param onProgress 0..1 for this clip. Weighted by measured time: the text encoder is quick,
     *   the 8 denoising steps take ~40%, the decoder (one long call, no progress inside) the rest.
     */
    fun generate(
        prompt: String, seconds: Float, seed: Long, steps: Int = 8,
        shouldStop: () -> Boolean = { false }, onProgress: (Float) -> Unit = {}
    ): Audio? {
        // ---- T5 conditioning: token ids, attention mask, requested length ----
        val idsT = t5.getInputTensor(0)
        val maskT = t5.getInputTensor(1)
        val lenT = t5.getInputTensor(2)
        val ids = tokenizer.encode(prompt)
        val maxTokens = idsT.numElements()
        val usable = if (ids.size <= maxTokens) ids else ids.copyOf(maxTokens).also { it[maxTokens - 1] = SpieceTokenizer.EOS }
        fun intTensor(t: org.tensorflow.lite.Tensor, fill: (Int) -> Long): ByteBuffer {
            val b = buffer(t.numBytes())
            for (i in 0 until t.numElements()) {
                val v = fill(i)
                if (t.dataType() == DataType.INT64) b.putLong(v) else b.putInt(v.toInt())
            }
            b.rewind(); return b
        }
        val idsBuf = intTensor(idsT) { if (it < usable.size) usable[it].toLong() else 0L }
        val maskBuf = intTensor(maskT) { if (it < usable.size) 1L else 0L }
        val lenBuf = buffer(lenT.numBytes()).apply { putFloat(seconds); while (hasRemaining()) putFloat(0f); rewind() }
        val crossOut = buffer(t5.getOutputTensor(0).numBytes())
        val globalOut = buffer(t5.getOutputTensor(2).numBytes())
        val t5Outputs = HashMap<Int, Any>()
        for (i in 0 until t5.outputTensorCount) {
            t5Outputs[i] = when (i) { 0 -> crossOut; 2 -> globalOut; else -> buffer(t5.getOutputTensor(i).numBytes()) }
        }
        t5.runForMultipleInputsOutputs(arrayOf(idsBuf, maskBuf, lenBuf), t5Outputs)
        onProgress(0.02f)
        if (shouldStop()) return null

        // ---- DiT: x (latent), t (sigma), cross-attention, global conditioning ----
        val xT = dit.getInputTensor(0)
        val n = xT.numElements()
        require(dit.getInputTensor(2).numBytes() == crossOut.capacity() && dit.getInputTensor(3).numBytes() == globalOut.capacity()) {
            "Unexpected Stable Audio model layout"
        }
        val rng = java.util.Random(seed)
        val x = FloatArray(n) { rng.nextGaussian().toFloat() }
        val sigmas = sigmaSchedule(steps)
        val xBuf = buffer(xT.numBytes())
        val tBuf = buffer(dit.getInputTensor(1).numBytes())
        val outBuf = buffer(dit.getOutputTensor(0).numBytes())
        val out = FloatArray(n)
        for (step in 0 until steps) {
            if (shouldStop()) return null
            val cur = sigmas[step]
            val next = sigmas[step + 1]
            xBuf.rewind(); xBuf.asFloatBuffer().put(x)
            tBuf.rewind(); while (tBuf.hasRemaining()) tBuf.putFloat(cur); tBuf.rewind()
            crossOut.rewind(); globalOut.rewind(); outBuf.rewind()
            dit.runForMultipleInputsOutputs(arrayOf(xBuf, tBuf, crossOut, globalOut), mapOf(0 to outBuf))
            outBuf.rewind(); outBuf.asFloatBuffer().get(out)
            // ping-pong sampler: denoise, then re-noise to the next level
            val noise = java.util.Random(seed + step + 4564)
            for (i in 0 until n) {
                val denoised = x[i] - cur * out[i]
                x[i] = (1f - next) * denoised + next * noise.nextGaussian().toFloat()
            }
            onProgress(0.02f + 0.40f * (step + 1) / steps)
        }

        // ---- decode to audio: [1, 2, samples], left then right ----
        val decIn = buffer(decoder.getInputTensor(0).numBytes())
        decIn.asFloatBuffer().put(x)
        val decOutT = decoder.getOutputTensor(0)
        val decOut = buffer(decOutT.numBytes())
        decoder.run(decIn, decOut)
        onProgress(1f)
        decOut.rewind()
        val all = FloatArray(decOutT.numElements()).also { decOut.asFloatBuffer().get(it) }
        val per = all.size / 2
        val keep = minOf(per, (seconds * 44_100).toInt())
        return Audio(all.copyOfRange(0, keep), all.copyOfRange(per, per + keep), 44_100)
    }

    /** Same schedule as the reference: log-SNR from -6 to 2, through a sigmoid; 1 first, 0 last. */
    private fun sigmaSchedule(steps: Int): FloatArray {
        val s = FloatArray(steps + 1)
        val start = -6f; val end = 2f
        val step = (end - start) / steps
        for (i in s.indices) s[i] = start + step * i
        for (i in s.indices) s[i] = 1f / (1f + exp(s[i]))
        s[0] = 1f
        s[steps] = 0f
        return s
    }

    override fun close() {
        runCatching { t5.close() }
        runCatching { dit.close() }
        runCatching { decoder.close() }
    }
}
