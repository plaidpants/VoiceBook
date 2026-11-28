package com.voicebook.reader.tts

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class PhononModelFiles(
    val rootDir: File,
    val tokenizerPath: String,
    val flowLmPath: String,
    val mimiDecoderPath: String
)

sealed interface PhononInstallState {
    data object NotInstalled : PhononInstallState
    data class Downloading(val progress: Float, val statusText: String) : PhononInstallState
    data class Installed(val files: PhononModelFiles) : PhononInstallState
    data class Error(val message: String) : PhononInstallState
}

class PhononModelManager(private val context: Context) {

    companion object {
        private const val BASE_URL = "https://huggingface.co/onnx-community/phonon-31m-en-ONNX/resolve/main"
        private val REQUIRED_REL_PATHS = listOf(
            "tokenizer.json",
            "onnx/model_int8.onnx",
            "onnx/model_int8.onnx_data",
            "onnx/mimi_decoder_int8.onnx",
            "onnx/mimi_decoder_int8.onnx_data",
            "voices/default.bin"
        )
    }

    private val modelRoot = File(context.filesDir, "phonon-31m")
    private val stagingRoot = File(context.filesDir, "phonon-31m-staging")
    private val legacyChatterboxRoot = File(context.filesDir, "chatterbox-nano")

    private val _state = MutableStateFlow(detectInitialState())
    val state: StateFlow<PhononInstallState> = _state.asStateFlow()

    private fun detectInitialState(): PhononInstallState {
        return runCatching {
            if (legacyChatterboxRoot.exists()) {
                legacyChatterboxRoot.deleteRecursively()
            }
            if (stagingRoot.exists()) {
                stagingRoot.deleteRecursively()
            }
            val files = findInstalledModelFiles()
            if (files != null) PhononInstallState.Installed(files) else PhononInstallState.NotInstalled
        }.getOrDefault(PhononInstallState.NotInstalled)
    }

    fun findInstalledModelFiles(): PhononModelFiles? {
        if (!modelRoot.exists()) return null
        return runCatching {
            for (rel in REQUIRED_REL_PATHS) {
                val f = File(modelRoot, rel)
                if (!f.exists() || f.length() == 0L) return null
            }
            PhononModelFiles(
                rootDir = modelRoot,
                tokenizerPath = File(modelRoot, "tokenizer.json").absolutePath,
                flowLmPath = File(modelRoot, "onnx/model_int8.onnx").absolutePath,
                mimiDecoderPath = File(modelRoot, "onnx/mimi_decoder_int8.onnx").absolutePath
            )
        }.getOrNull()
    }

    suspend fun ensureVoiceFile(voiceCode: String): File = withContext(Dispatchers.IO) {
        val safeCode = voiceCode.ifBlank { "default" }
        val voiceFile = File(modelRoot, "voices/$safeCode.bin")
        if (voiceFile.exists() && voiceFile.length() > 0L) return@withContext voiceFile

        voiceFile.parentFile?.mkdirs()
        val temp = File(modelRoot, "voices/$safeCode.bin.tmp")
        downloadFile("$BASE_URL/voices/$safeCode.bin", temp) { _, _ -> }
        if (!temp.renameTo(voiceFile)) {
            temp.copyTo(voiceFile, overwrite = true)
            temp.delete()
        }
        voiceFile
    }

    suspend fun downloadAndInstall() = withContext(Dispatchers.IO) {
        try {
            if (stagingRoot.exists()) stagingRoot.deleteRecursively()
            stagingRoot.mkdirs()

            val totalFiles = REQUIRED_REL_PATHS.size
            REQUIRED_REL_PATHS.forEachIndexed { index, relPath ->
                val dest = File(stagingRoot, relPath)
                downloadFile("$BASE_URL/$relPath", dest) { done, total ->
                    val frac = if (total > 0) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    val overall = (index + frac) / totalFiles.toFloat()
                    val mbDone = done / (1024 * 1024)
                    val mbTotal = total / (1024 * 1024)
                    _state.value = PhononInstallState.Downloading(
                        progress = overall,
                        statusText = "Downloading (${index + 1}/$totalFiles) ${relPath.substringAfterLast('/')}: ${mbDone}MB/${mbTotal}MB"
                    )
                }
            }

            if (modelRoot.exists()) modelRoot.deleteRecursively()
            if (!stagingRoot.renameTo(modelRoot)) {
                stagingRoot.copyRecursively(modelRoot, overwrite = true)
                stagingRoot.deleteRecursively()
            }

            val installed = findInstalledModelFiles()
                ?: throw IllegalStateException("Phonon 31M download incomplete.")
            _state.value = PhononInstallState.Installed(installed)
        } catch (ce: CancellationException) {
            stagingRoot.deleteRecursively()
            _state.value = detectInitialState()
            throw ce
        } catch (t: Throwable) {
            stagingRoot.deleteRecursively()
            _state.value = PhononInstallState.Error(t.message ?: "Phonon 31M installation failed")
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
        conn.inputStream.use { input ->
            dest.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    downloaded += read
                    onProgress(downloaded, totalBytes)
                }
            }
        }
    }

    suspend fun deleteInstalledModel() = withContext(Dispatchers.IO) {
        modelRoot.deleteRecursively()
        _state.value = PhononInstallState.NotInstalled
    }
}
