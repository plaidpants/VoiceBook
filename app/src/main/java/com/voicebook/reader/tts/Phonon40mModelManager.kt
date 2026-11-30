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

data class Phonon40mModelFiles(val rootDir: File)

sealed interface Phonon40mInstallState {
    data object NotInstalled : Phonon40mInstallState
    data class Downloading(val progress: Float, val statusText: String) : Phonon40mInstallState
    data class Installed(val files: Phonon40mModelFiles) : Phonon40mInstallState
    data class Error(val message: String) : Phonon40mInstallState
}

/**
 * Phonon 40m (English) for Gradium's own runtime (libptts_ffi.so): config.json, tokenizer.json,
 * model.q8.gguf and default-voice.safetensors from the gated repo gradium/phonon-40m-en, plus the
 * catalog voices the app lists (gradium/phonon-voices, shared with Phonon 31m) under voices/.
 *
 * The repo is gated (CC BY-NC 4.0): the user accepts the terms on Hugging Face and supplies a read
 * token, used only for these downloads (once one works, HfToken remembers it on the phone for the next gated model).
 */
class Phonon40mModelManager(private val context: Context) {

    companion object {
        private const val MODEL_BASE = "https://huggingface.co/gradium/phonon-40m-en/resolve/main"
        private const val VOICES_BASE =
            "https://huggingface.co/gradium/phonon-voices/resolve/0ee17205f254b5abc43b266c8a0f215565c352f7"
        private val MODEL_FILES = listOf("config.json", "tokenizer.json", "default-voice.safetensors", "model.q8.gguf")
        const val TERMS_URL = "https://huggingface.co/gradium/phonon-40m-en"
    }

    private val modelRoot = File(context.filesDir, "phonon-40m")
    private val stagingRoot = File(context.filesDir, "phonon-40m-staging")

    private val _state = MutableStateFlow(detectInitialState())
    val state: StateFlow<Phonon40mInstallState> = _state.asStateFlow()

    private fun detectInitialState(): Phonon40mInstallState = runCatching {
        if (stagingRoot.exists()) stagingRoot.deleteRecursively()
        findInstalledModelFiles()?.let { Phonon40mInstallState.Installed(it) } ?: Phonon40mInstallState.NotInstalled
    }.getOrDefault(Phonon40mInstallState.NotInstalled)

    fun findInstalledModelFiles(): Phonon40mModelFiles? {
        if (!modelRoot.exists()) return null
        for (name in MODEL_FILES) {
            val f = File(modelRoot, name)
            if (!f.exists() || f.length() == 0L) return null
        }
        return Phonon40mModelFiles(modelRoot)
    }

    suspend fun downloadAndInstall(hfToken: String) = withContext(Dispatchers.IO) {
        val token = hfToken.trim()
        try {
            require(token.isNotEmpty()) { "Paste a Hugging Face access token first." }
            if (stagingRoot.exists()) stagingRoot.deleteRecursively()
            stagingRoot.mkdirs()

            val voiceCodes = PhononVoices.allVoices.map { it.code }.filter { it != "default" }
            val total = MODEL_FILES.size + voiceCodes.size
            var n = 0
            for (name in MODEL_FILES) {
                n++
                download("$MODEL_BASE/$name", File(stagingRoot, name), token) { done, size ->
                    report(n, total, name, done, size)
                }
            }
            val voicesDir = File(stagingRoot, "voices").apply { mkdirs() }
            for (code in voiceCodes) {
                n++
                // Catalog voices are optional: one that fails is skipped rather than failing the install.
                runCatching {
                    download("$VOICES_BASE/voices/$code.safetensors", File(voicesDir, "$code.safetensors"), null) { done, size ->
                        report(n, total, "voice $code", done, size)
                    }
                }.onFailure { File(voicesDir, "$code.safetensors").delete() }
            }

            if (modelRoot.exists()) modelRoot.deleteRecursively()
            if (!stagingRoot.renameTo(modelRoot)) {
                stagingRoot.copyRecursively(modelRoot, overwrite = true)
                stagingRoot.deleteRecursively()
            }
            val installed = findInstalledModelFiles() ?: throw IllegalStateException("Phonon 40m download incomplete.")
            _state.value = Phonon40mInstallState.Installed(installed)
        } catch (ce: CancellationException) {
            stagingRoot.deleteRecursively()
            _state.value = detectInitialState()
            throw ce
        } catch (t: Throwable) {
            stagingRoot.deleteRecursively()
            _state.value = Phonon40mInstallState.Error(t.message ?: "Phonon 40m installation failed")
        }
    }

    private fun report(n: Int, total: Int, what: String, done: Long, size: Long) {
        val frac = if (size > 0) (done.toFloat() / size).coerceIn(0f, 1f) else 0f
        _state.value = Phonon40mInstallState.Downloading(
            progress = ((n - 1) + frac) / total,
            statusText = "Downloading ($n/$total) $what: ${done / (1024 * 1024)}MB/${size / (1024 * 1024)}MB"
        )
    }

    private fun download(url: String, dest: File, token: String?, onProgress: (Long, Long) -> Unit) {
        dest.parentFile?.mkdirs()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 60_000
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
        }
        conn.connect()
        when (val code = conn.responseCode) {
            in 200..299 -> Unit
            401 -> throw IllegalStateException("Hugging Face rejected the token (HTTP 401). Check that it was pasted correctly.")
            403 -> throw IllegalStateException(
                "Access denied (HTTP 403). Open $TERMS_URL while logged in, accept the terms, then try again."
            )
            else -> throw IllegalStateException("Failed downloading ${dest.name} (HTTP $code)")
        }
        val totalBytes = conn.contentLengthLong
        var downloaded = 0L
        conn.inputStream.use { input ->
            dest.outputStream().use { output ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    downloaded += read
                    onProgress(downloaded, totalBytes)
                }
            }
        }
        if (totalBytes > 0 && downloaded != totalBytes) {
            throw IllegalStateException("Download of ${dest.name} was cut off; please try again.")
        }
    }

    suspend fun deleteInstalledModel() = withContext(Dispatchers.IO) {
        modelRoot.deleteRecursively()
        _state.value = Phonon40mInstallState.NotInstalled
    }
}
