package com.voicebook.reader.tts

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

enum class KokoroModelVariant(
    val id: String,
    val label: String,
    val description: String,
    val downloadUrl: String,
    val approxSizeLabel: String
) {
    ENGLISH_COMPACT(
        id = "kokoro-en-v0_19",
        label = "Kokoro-82M English (Compact)",
        description = "Fast on-device English expressive voices (~300 MB unpacked)",
        // Note: the INT8 builds (kokoro-int8-*) produce garbled speech on ARM phones with this
        // sherpa-onnx/onnxruntime build even though they work on x86, so stay on the FP32 models.
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-en-v0_19.tar.bz2",
        approxSizeLabel = "~304 MB download"
    ),
    MULTI_LANG(
        id = "kokoro-multi-lang-v1_0",
        label = "Kokoro-82M Multi-Language (53 Voices)",
        description = "Full 53-voice pack: US/UK English, Spanish, French, Italian, Japanese, Mandarin",
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-multi-lang-v1_0.tar.bz2",
        approxSizeLabel = "~333 MB download"
    )
}

data class KokoroModelFiles(
    val rootDir: File,
    val modelPath: String,
    val voicesPath: String,
    val tokensPath: String,
    val dataDirPath: String,
    val lexiconPath: String
)

sealed interface ModelInstallState {
    data object NotInstalled : ModelInstallState
    data class Downloading(val progress: Float, val statusText: String) : ModelInstallState
    data class Installed(val files: KokoroModelFiles) : ModelInstallState
    data class Error(val message: String) : ModelInstallState
}

class KokoroModelManager(private val context: Context) {

    private val modelRoot = File(context.filesDir, "kokoro-model")
    private val stagingRoot = File(context.filesDir, "kokoro-model-staging")

    private val _state = MutableStateFlow<ModelInstallState>(detectInitialState())
    val state: StateFlow<ModelInstallState> = _state.asStateFlow()

    private var activeJob: Job? = null

    private fun detectInitialState(): ModelInstallState {
        return runCatching {
            if (stagingRoot.exists()) {
                stagingRoot.deleteRecursively()
            }
            val files = findInstalledModelFiles()
            if (files != null) ModelInstallState.Installed(files) else ModelInstallState.NotInstalled
        }.getOrDefault(ModelInstallState.NotInstalled)
    }

    fun refresh() {
        if (_state.value !is ModelInstallState.Downloading) {
            _state.value = detectInitialState()
        }
    }

    fun findInstalledModelFiles(): KokoroModelFiles? {
        if (!modelRoot.exists()) return null
        return runCatching {
            val allFiles = modelRoot.walkTopDown().toList()
            val modelFile = allFiles.firstOrNull {
                it.isFile && (it.name == "model.int8.onnx" || it.name == "model.onnx")
            } ?: allFiles.firstOrNull {
                it.isFile && it.name.endsWith(".onnx", ignoreCase = true)
            } ?: return null
            val baseDir = modelFile.parentFile ?: return null
            val voicesFile = File(baseDir, "voices.bin").takeIf { it.exists() }
                ?: allFiles.firstOrNull { it.isFile && it.name == "voices.bin" }
                ?: return null
            val tokensFile = File(baseDir, "tokens.txt").takeIf { it.exists() }
                ?: allFiles.firstOrNull { it.isFile && it.name == "tokens.txt" }
                ?: return null
            val dataDir = File(baseDir, "espeak-ng-data").takeIf { it.exists() && it.isDirectory }
                ?: allFiles.firstOrNull { it.isDirectory && it.name == "espeak-ng-data" }
            val lexiconFile = listOf("lexicon-us-en.txt", "lexicon-gb-en.txt", "lexicon.txt")
                .map { File(baseDir, it) }
                .firstOrNull { it.exists() }

            KokoroModelFiles(
                rootDir = baseDir,
                modelPath = modelFile.absolutePath,
                voicesPath = voicesFile.absolutePath,
                tokensPath = tokensFile.absolutePath,
                dataDirPath = dataDir?.absolutePath.orEmpty(),
                lexiconPath = lexiconFile?.absolutePath.orEmpty()
            )
        }.getOrNull()
    }

    suspend fun downloadAndInstall(variant: KokoroModelVariant) = withContext(Dispatchers.IO) {
        val tempArchive = File(context.cacheDir, "${variant.id}.tar.bz2")
        try {
            _state.value = ModelInstallState.Downloading(0.02f, "Connecting to GitHub Releases...")
            val url = URL(variant.downloadUrl)
            val connection = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 30_000
            }
            connection.connect()
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Download failed (HTTP ${connection.responseCode})")
            }

            val totalBytes = connection.contentLengthLong.coerceAtLeast(1L)
            var downloaded = 0L

            connection.inputStream.use { input ->
                tempArchive.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val pct = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        val mbDone = downloaded / (1024 * 1024)
                        val mbTotal = totalBytes / (1024 * 1024)
                        _state.value = ModelInstallState.Downloading(
                            progress = pct * 0.75f,
                            statusText = "Downloading ${variant.label}: ${mbDone}MB / ${mbTotal}MB"
                        )
                    }
                }
            }

            _state.value = ModelInstallState.Downloading(0.80f, "Extracting AI voice model...")
            tempArchive.inputStream().use { fis ->
                extractTarBz2(fis)
            }

            val installed = findInstalledModelFiles()
                ?: throw IllegalStateException("Archive extracted, but model.onnx / voices.bin were not found.")

            _state.value = ModelInstallState.Installed(installed)
        } catch (ce: CancellationException) {
            _state.value = detectInitialState()
            throw ce
        } catch (t: Throwable) {
            _state.value = ModelInstallState.Error(t.message ?: "Model installation failed")
        } finally {
            tempArchive.delete()
        }
    }

    suspend fun importArchiveFromUri(uri: Uri) = withContext(Dispatchers.IO) {
        try {
            _state.value = ModelInstallState.Downloading(0.25f, "Importing Kokoro model archive...")
            context.contentResolver.openInputStream(uri)?.use { input ->
                extractTarBz2(input)
            } ?: throw IllegalStateException("Unable to read selected archive.")

            val installed = findInstalledModelFiles()
                ?: throw IllegalStateException("Selected archive does not contain Kokoro model.onnx + voices.bin.")

            _state.value = ModelInstallState.Installed(installed)
        } catch (t: Throwable) {
            _state.value = ModelInstallState.Error(t.message ?: "Archive import failed")
        }
    }

    suspend fun deleteInstalledModel() = withContext(Dispatchers.IO) {
        modelRoot.deleteRecursively()
        _state.value = ModelInstallState.NotInstalled
    }

    private fun extractTarBz2(rawInput: InputStream) {
        if (stagingRoot.exists()) {
            stagingRoot.deleteRecursively()
        }
        stagingRoot.mkdirs()

        val canonicalStaging = stagingRoot.canonicalPath
        BufferedInputStream(rawInput, 64 * 1024).use { bis ->
            BZip2CompressorInputStream(bis).use { bzIn ->
                TarArchiveInputStream(bzIn).use { tarIn ->
                    var entry = tarIn.nextEntry
                    while (entry != null) {
                        val outFile = File(stagingRoot, entry.name)
                        if (!outFile.canonicalPath.startsWith(canonicalStaging)) {
                            throw SecurityException("Blocked path traversal entry: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { out ->
                                tarIn.copyTo(out)
                            }
                        }
                        entry = tarIn.nextEntry
                    }
                }
            }
        }

        if (modelRoot.exists()) {
            modelRoot.deleteRecursively()
        }
        if (!stagingRoot.renameTo(modelRoot)) {
            stagingRoot.copyRecursively(modelRoot, overwrite = true)
            stagingRoot.deleteRecursively()
        }
    }
}
