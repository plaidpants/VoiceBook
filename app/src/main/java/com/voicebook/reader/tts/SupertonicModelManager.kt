package com.voicebook.reader.tts

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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

data class SupertonicModelFiles(
    val rootDir: File,
    val durationPredictorPath: String,
    val textEncoderPath: String,
    val vectorEstimatorPath: String,
    val vocoderPath: String,
    val ttsJsonPath: String,
    val unicodeIndexerPath: String,
    val voiceStylePath: String
)

sealed interface SupertonicInstallState {
    data object NotInstalled : SupertonicInstallState
    data class Downloading(val progress: Float, val statusText: String) : SupertonicInstallState
    data class Installed(val files: SupertonicModelFiles) : SupertonicInstallState
    data class Error(val message: String) : SupertonicInstallState
}

class SupertonicModelManager(private val context: Context) {

    companion object {
        const val DOWNLOAD_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2"
    }

    private val modelRoot = File(context.filesDir, "supertonic-model")
    private val stagingRoot = File(context.filesDir, "supertonic-model-staging")

    private val _state = MutableStateFlow(detectInitialState())
    val state: StateFlow<SupertonicInstallState> = _state.asStateFlow()

    private fun detectInitialState(): SupertonicInstallState {
        return runCatching {
            if (stagingRoot.exists()) {
                stagingRoot.deleteRecursively()
            }
            val files = findInstalledModelFiles()
            if (files != null) SupertonicInstallState.Installed(files) else SupertonicInstallState.NotInstalled
        }.getOrDefault(SupertonicInstallState.NotInstalled)
    }

    fun findInstalledModelFiles(): SupertonicModelFiles? {
        if (!modelRoot.exists()) return null
        return runCatching {
            val allFiles = modelRoot.walkTopDown().filter { it.isFile }.toList()
            val durationPredictor = allFiles.firstOrNull {
                it.name.startsWith("duration_predictor") && it.name.endsWith(".onnx")
            } ?: return null
            val textEncoder = allFiles.firstOrNull {
                it.name.startsWith("text_encoder") && it.name.endsWith(".onnx")
            } ?: return null
            val vectorEstimator = allFiles.firstOrNull {
                it.name.startsWith("vector_estimator") && it.name.endsWith(".onnx")
            } ?: return null
            val vocoder = allFiles.firstOrNull {
                it.name.startsWith("vocoder") && it.name.endsWith(".onnx")
            } ?: return null
            val ttsJson = allFiles.firstOrNull { it.name == "tts.json" } ?: return null
            val unicodeIndexer = allFiles.firstOrNull { it.name == "unicode_indexer.bin" } ?: return null
            val voiceStyle = allFiles.firstOrNull {
                it.name == "voice.bin" || it.name.endsWith("voice_style.bin") || it.name == "voices.bin"
            } ?: return null

            SupertonicModelFiles(
                rootDir = durationPredictor.parentFile ?: modelRoot,
                durationPredictorPath = durationPredictor.absolutePath,
                textEncoderPath = textEncoder.absolutePath,
                vectorEstimatorPath = vectorEstimator.absolutePath,
                vocoderPath = vocoder.absolutePath,
                ttsJsonPath = ttsJson.absolutePath,
                unicodeIndexerPath = unicodeIndexer.absolutePath,
                voiceStylePath = voiceStyle.absolutePath
            )
        }.getOrNull()
    }

    suspend fun downloadAndInstall() = withContext(Dispatchers.IO) {
        val tempArchive = File(context.cacheDir, "supertonic-3-tts.tar.bz2")
        try {
            _state.value = SupertonicInstallState.Downloading(0.02f, "Connecting to GitHub Releases...")
            val connection = (URL(DOWNLOAD_URL).openConnection() as HttpURLConnection).apply {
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
                        _state.value = SupertonicInstallState.Downloading(
                            progress = pct * 0.75f,
                            statusText = "Downloading Supertonic-3 AI: ${mbDone}MB / ${mbTotal}MB"
                        )
                    }
                }
            }

            _state.value = SupertonicInstallState.Downloading(0.80f, "Extracting Supertonic-3 AI model...")
            tempArchive.inputStream().use { fis ->
                extractTarBz2(fis)
            }

            val installed = findInstalledModelFiles()
                ?: throw IllegalStateException("Archive extracted, but Supertonic ONNX files were not found.")

            _state.value = SupertonicInstallState.Installed(installed)
        } catch (ce: CancellationException) {
            _state.value = detectInitialState()
            throw ce
        } catch (t: Throwable) {
            _state.value = SupertonicInstallState.Error(t.message ?: "Supertonic installation failed")
        } finally {
            tempArchive.delete()
        }
    }

    suspend fun importArchiveFromUri(uri: Uri) = withContext(Dispatchers.IO) {
        try {
            _state.value = SupertonicInstallState.Downloading(0.25f, "Importing Supertonic archive...")
            context.contentResolver.openInputStream(uri)?.use { input ->
                extractTarBz2(input)
            } ?: throw IllegalStateException("Unable to read selected archive.")

            val installed = findInstalledModelFiles()
                ?: throw IllegalStateException("Selected archive does not contain Supertonic ONNX files.")

            _state.value = SupertonicInstallState.Installed(installed)
        } catch (t: Throwable) {
            _state.value = SupertonicInstallState.Error(t.message ?: "Archive import failed")
        }
    }

    suspend fun deleteInstalledModel() = withContext(Dispatchers.IO) {
        modelRoot.deleteRecursively()
        _state.value = SupertonicInstallState.NotInstalled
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
