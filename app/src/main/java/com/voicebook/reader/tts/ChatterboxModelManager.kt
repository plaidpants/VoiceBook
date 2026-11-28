package com.voicebook.reader.tts

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class ChatterboxModelFiles(
    val rootDir: File,
    val tokenizerPath: String,
    val embedTokensPath: String,
    val languageModelPath: String,
    val speechEncoderPath: String,
    val conditionalDecoderPath: String,
    val defaultVoicePath: String
)

sealed interface ChatterboxInstallState {
    data object NotInstalled : ChatterboxInstallState
    data class Downloading(val progress: Float, val statusText: String) : ChatterboxInstallState
    data class Installed(val files: ChatterboxModelFiles) : ChatterboxInstallState
    data class Error(val message: String) : ChatterboxInstallState
}

/**
 * Downloads the community ONNX conversion of Resemble AI's Chatterbox Nano
 * (KitsuMate mirror of owensong/chatterbox-nano-ONNX, which also ships default_voice.wav).
 * Pinned to a fixed revision so the graph layout can't change underneath the app.
 */
class ChatterboxModelManager(private val context: Context) {

    companion object {
        private const val REVISION = "ea0149ce2ea3a222cd83458bf54c3dfb793e781f"
        private const val BASE_URL = "https://huggingface.co/KitsuMate/chatterbox-nano-onnx/resolve/$REVISION"
        // Small files first so a bad connection fails fast.
        private val REQUIRED_REL_PATHS = listOf(
            "tokenizer.json",
            "default_voice.wav",
            "onnx/embed_tokens_fp16.onnx",
            "onnx/language_model_q4f16.onnx",
            "onnx/speech_encoder_q4f16.onnx",
            "onnx/conditional_decoder_q4.onnx",
            "onnx/embed_tokens_fp16.onnx_data",
            "onnx/language_model_q4f16.onnx_data",
            "onnx/speech_encoder_q4f16.onnx_data",
            "onnx/conditional_decoder_q4.onnx_data"
        )
        private const val APPROX_TOTAL_BYTES = 570L * 1024 * 1024
    }

    private val modelRoot = File(context.filesDir, "chatterbox-nano-onnx")
    private val stagingRoot = File(context.filesDir, "chatterbox-nano-onnx-staging")

    private val _state = MutableStateFlow(detectInitialState())
    val state: StateFlow<ChatterboxInstallState> = _state.asStateFlow()

    private fun detectInitialState(): ChatterboxInstallState {
        return runCatching {
            if (stagingRoot.exists()) stagingRoot.deleteRecursively()
            val files = findInstalledModelFiles()
            if (files != null) ChatterboxInstallState.Installed(files) else ChatterboxInstallState.NotInstalled
        }.getOrDefault(ChatterboxInstallState.NotInstalled)
    }

    fun findInstalledModelFiles(): ChatterboxModelFiles? {
        if (!modelRoot.exists()) return null
        for (rel in REQUIRED_REL_PATHS) {
            val f = File(modelRoot, rel)
            if (!f.exists() || f.length() == 0L) return null
        }
        fun p(rel: String) = File(modelRoot, rel).absolutePath
        return ChatterboxModelFiles(
            rootDir = modelRoot,
            tokenizerPath = p("tokenizer.json"),
            embedTokensPath = p("onnx/embed_tokens_fp16.onnx"),
            languageModelPath = p("onnx/language_model_q4f16.onnx"),
            speechEncoderPath = p("onnx/speech_encoder_q4f16.onnx"),
            conditionalDecoderPath = p("onnx/conditional_decoder_q4.onnx"),
            defaultVoicePath = p("default_voice.wav")
        )
    }

    suspend fun downloadAndInstall() = withContext(Dispatchers.IO) {
        try {
            val free = StatFs(context.filesDir.absolutePath).availableBytes
            if (free < APPROX_TOTAL_BYTES + 200L * 1024 * 1024) {
                throw IllegalStateException(
                    "Not enough free space: Chatterbox Nano needs about 600 MB (${free / (1024 * 1024)} MB free)."
                )
            }
            if (stagingRoot.exists()) stagingRoot.deleteRecursively()
            stagingRoot.mkdirs()

            var doneBefore = 0L
            val totalFiles = REQUIRED_REL_PATHS.size
            REQUIRED_REL_PATHS.forEachIndexed { index, relPath ->
                val dest = File(stagingRoot, relPath)
                downloadFile("$BASE_URL/$relPath", dest) { done, total ->
                    val overall = ((doneBefore + done).toFloat() / APPROX_TOTAL_BYTES).coerceIn(0f, 0.99f)
                    _state.value = ChatterboxInstallState.Downloading(
                        progress = overall,
                        statusText = "Downloading (${index + 1}/$totalFiles) ${relPath.substringAfterLast('/')}: " +
                            "${done / (1024 * 1024)}MB/${total / (1024 * 1024)}MB"
                    )
                }
                doneBefore += dest.length()
            }

            if (modelRoot.exists()) modelRoot.deleteRecursively()
            if (!stagingRoot.renameTo(modelRoot)) {
                stagingRoot.copyRecursively(modelRoot, overwrite = true)
                stagingRoot.deleteRecursively()
            }
            val installed = findInstalledModelFiles()
                ?: throw IllegalStateException("Chatterbox Nano download incomplete.")
            _state.value = ChatterboxInstallState.Installed(installed)
        } catch (ce: CancellationException) {
            stagingRoot.deleteRecursively()
            _state.value = detectInitialState()
            throw ce
        } catch (t: Throwable) {
            stagingRoot.deleteRecursively()
            _state.value = ChatterboxInstallState.Error(t.message ?: "Chatterbox Nano installation failed")
        }
    }

    private fun downloadFile(urlString: String, dest: File, onProgress: (Long, Long) -> Unit) {
        dest.parentFile?.mkdirs()
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 60_000
        }
        conn.connect()
        if (conn.responseCode !in 200..299) {
            throw IllegalStateException("Failed downloading ${dest.name} (HTTP ${conn.responseCode})")
        }
        val totalBytes = conn.contentLengthLong.coerceAtLeast(1L)
        var downloaded = 0L
        var lastReport = 0L
        conn.inputStream.use { input ->
            dest.outputStream().use { output ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    downloaded += read
                    if (downloaded - lastReport > 512 * 1024) {
                        lastReport = downloaded
                        onProgress(downloaded, totalBytes)
                    }
                }
            }
        }
        if (conn.contentLengthLong > 0 && downloaded != conn.contentLengthLong) {
            throw IllegalStateException("Download of ${dest.name} was cut off; please try again.")
        }
    }

    suspend fun deleteInstalledModel() = withContext(Dispatchers.IO) {
        modelRoot.deleteRecursively()
        _state.value = ChatterboxInstallState.NotInstalled
    }
}
