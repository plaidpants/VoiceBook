package com.voicebook.reader.tts

import android.content.Context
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
import java.net.HttpURLConnection
import java.net.URL

/** Models for the newer sherpa-onnx engines (KittenTTS, Piper, Pocket TTS), one folder each. */
enum class ExtraModel(
    val title: String,
    val archive: String,
    val approxMb: Int,
    val license: String,
    /** Where to download it, if not from sherpa-onnx's releases. */
    private val customUrl: String? = null
) {
    KITTEN_NANO("KittenTTS nano", "kitten-nano-en-v0_8-fp32", 63, "Apache 2.0"),
    // sherpa-onnx's mini is int8 (dynamically quantized) and sounds grainy; this is the same model
    // turned back into fp32 (tools/dequant.py), hosted on this project's GitHub releases.
    KITTEN_MINI("KittenTTS mini", "kitten-mini-en-v0_8-fp32", 70, "Apache 2.0",
        "https://github.com/plaidpants/VoiceBook/releases/download/models/kitten-mini-en-v0_8-fp32.tar.bz2"),
    PIPER_LIBRITTS("Piper LibriTTS-R (904 voices)", "vits-piper-en_US-libritts_r-medium", 82, "MIT model, CC BY 4.0 voices"),
    POCKET("Pocket TTS (int8)", "sherpa-onnx-pocket-tts-int8-2026-01-26", 98, "CC BY 4.0");

    val url get() = customUrl ?: "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$archive.tar.bz2"

    /** Where the download comes from, e.g. "github.com/plaidpants/VoiceBook". */
    val source: String get() = Regex("https://(github\\.com/[^/]+/[^/]+)/").find(url)?.groupValues?.get(1) ?: url.substringAfter("//").substringBefore("/")

    /** "fp32" / "int8" when the archive name says, else null. */
    val precision: String? get() = when { "fp32" in archive -> "fp32"; "int8" in archive -> "int8"; else -> null }

    companion object {
        /** The precision of an installed model, from its .onnx file names ("fp32", "int8" or null). */
        fun installedPrecision(dir: File): String? {
            val names = dir.listFiles()?.map { it.name }.orEmpty().filter { it.endsWith(".onnx") }
            return when {
                names.any { "int8" in it } -> "int8"
                names.any { "fp32" in it } -> "fp32"
                else -> null
            }
        }
    }
}

sealed interface ExtraInstallState {
    data object NotInstalled : ExtraInstallState
    data class Downloading(val progress: Float, val statusText: String) : ExtraInstallState
    data class Installed(val dir: File) : ExtraInstallState
    data class Error(val message: String) : ExtraInstallState
}

/** Download / extract / find / delete for one [ExtraModel]. */
class ExtraModelManager(private val context: Context, val model: ExtraModel) {
    private val root = File(context.filesDir, "extra-${model.name.lowercase()}")
    private val staging = File(context.filesDir, "extra-${model.name.lowercase()}-staging")

    private val _state = MutableStateFlow(detect())
    val state: StateFlow<ExtraInstallState> = _state.asStateFlow()

    private fun detect(): ExtraInstallState = runCatching {
        if (staging.exists()) staging.deleteRecursively()
        installedDir()?.let { ExtraInstallState.Installed(it) } ?: ExtraInstallState.NotInstalled
    }.getOrDefault(ExtraInstallState.NotInstalled)

    /** The extracted model folder (the one holding tokens.txt / vocab.json), or null. */
    fun installedDir(): File? {
        if (!root.exists()) return null
        return root.walkTopDown().maxDepth(3)
            .firstOrNull { it.isFile && (it.name == "tokens.txt" || it.name == "vocab.json") }
            ?.parentFile
    }

    /** First file in the model folder whose name matches. */
    fun file(predicate: (String) -> Boolean): String? =
        installedDir()?.listFiles()?.firstOrNull { it.isFile && predicate(it.name) }?.absolutePath

    fun dir(name: String): String? = installedDir()?.let { File(it, name) }?.takeIf { it.isDirectory }?.absolutePath

    suspend fun downloadAndInstall() = withContext(Dispatchers.IO) {
        val temp = File(context.cacheDir, "${model.archive}.tar.bz2")
        try {
            _state.value = ExtraInstallState.Downloading(0.02f, "Connecting to ${model.source}...")
            val connection = (URL(model.url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 30_000
            }
            connection.connect()
            if (connection.responseCode !in 200..299) throw IllegalStateException("Download failed (HTTP ${connection.responseCode})")
            val total = connection.contentLengthLong.coerceAtLeast(1L)
            var done = 0L
            connection.inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        done += read
                        _state.value = ExtraInstallState.Downloading(
                            (done.toFloat() / total).coerceIn(0f, 1f) * 0.8f,
                            "Downloading ${model.title}${model.precision?.let { " ($it)" } ?: ""} from ${model.source}: ${done / (1024 * 1024)}MB / ${total / (1024 * 1024)}MB"
                        )
                    }
                }
            }
            _state.value = ExtraInstallState.Downloading(0.85f, "Extracting ${model.title}...")
            temp.inputStream().use { extract(it) }
            val dir = installedDir() ?: throw IllegalStateException("Archive extracted, but the model files were not found.")
            _state.value = ExtraInstallState.Installed(dir)
        } catch (ce: CancellationException) {
            _state.value = detect()
            throw ce
        } catch (t: Throwable) {
            _state.value = ExtraInstallState.Error(t.message ?: "${model.title} installation failed")
        } finally {
            temp.delete()
        }
    }

    /** Installs from a .tar.bz2 the user picked (e.g. the float32 KittenTTS mini, or offline installs). */
    suspend fun importArchive(uri: android.net.Uri) = withContext(Dispatchers.IO) {
        try {
            _state.value = ExtraInstallState.Downloading(0.3f, "Importing ${model.title}...")
            context.contentResolver.openInputStream(uri)?.use { extract(it) }
                ?: throw IllegalStateException("Unable to read the selected file.")
            val dir = installedDir() ?: throw IllegalStateException("That archive doesn't contain a ${model.title} model.")
            _state.value = ExtraInstallState.Installed(dir)
        } catch (t: Throwable) {
            _state.value = ExtraInstallState.Error(t.message ?: "Import failed")
        }
    }

    suspend fun delete() = withContext(Dispatchers.IO) {
        root.deleteRecursively()
        _state.value = ExtraInstallState.NotInstalled
    }

    private fun extract(input: java.io.InputStream) {
        if (staging.exists()) staging.deleteRecursively()
        staging.mkdirs()
        val canonical = staging.canonicalPath
        BufferedInputStream(input, 64 * 1024).use { bis ->
            BZip2CompressorInputStream(bis).use { bz ->
                TarArchiveInputStream(bz).use { tar ->
                    var entry = tar.nextEntry
                    while (entry != null) {
                        val out = File(staging, entry.name)
                        if (!out.canonicalPath.startsWith(canonical)) throw SecurityException("Blocked path traversal entry: ${entry.name}")
                        if (entry.isDirectory) out.mkdirs() else {
                            out.parentFile?.mkdirs()
                            out.outputStream().use { tar.copyTo(it) }
                        }
                        entry = tar.nextEntry
                    }
                }
            }
        }
        if (root.exists()) root.deleteRecursively()
        if (!staging.renameTo(root)) {
            staging.copyRecursively(root, overwrite = true)
            staging.deleteRecursively()
        }
    }
}
