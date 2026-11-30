package com.voicebook.reader.tts

import android.content.Context
import android.os.Process
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/** llama.cpp through libvoicebook_llm.so (app/src/main/cpp). One generation at a time. */
class LlamaEngine private constructor(private var handle: Long) : Closeable {
    companion object {
        private val loaded = runCatching { System.loadLibrary("voicebook_llm") }.isSuccess

        /** False on 32-bit phones (llama.cpp isn't built for them) or if the library is missing. */
        val available: Boolean get() = loaded && runCatching { nativeAvailable() }.getOrDefault(false)

        fun load(path: String, threads: Int, contextTokens: Int): LlamaEngine {
            check(available) { "The AI scene reader isn't supported on this phone" }
            val h = nativeLoad(path, threads, contextTokens)
            if (h == 0L) throw IllegalStateException("Couldn't load the model: " + nativeLoadError())
            return LlamaEngine(h)
        }

        @JvmStatic private external fun nativeAvailable(): Boolean
        @JvmStatic private external fun nativeLoad(path: String, threads: Int, nCtx: Int): Long
        @JvmStatic private external fun nativeLoadError(): String
        @JvmStatic private external fun nativeGenerate(handle: Long, prompt: String, maxTokens: Int, temperature: Float): String?
        @JvmStatic private external fun nativeLastError(handle: Long): String
        @JvmStatic private external fun nativeCancel(handle: Long)
        @JvmStatic private external fun nativeFree(handle: Long)
    }

    @Synchronized
    fun generate(prompt: String, maxTokens: Int = 60, temperature: Float = 0.2f): String {
        check(handle != 0L) { "closed" }
        return nativeGenerate(handle, prompt, maxTokens, temperature) ?: throw IllegalStateException(nativeLastError(handle))
    }

    /** Stops a generation in progress (from another thread). */
    fun cancel() { if (handle != 0L) nativeCancel(handle) }

    @Synchronized
    override fun close() {
        if (handle != 0L) { nativeFree(handle); handle = 0L }
    }
}

/**
 * The scene reader's model: Qwen3 4B (Apache 2.0), 4-bit GGUF from ggml-org, ~2.5 GB. Not gated,
 * so no token is needed. Can also be imported (e.g. downloaded on a PC).
 */
class SceneModelManager(private val context: Context) {
    companion object {
        const val FILE = "Qwen3-4B-Q4_K_M.gguf"
        const val URL_ = "https://huggingface.co/ggml-org/Qwen3-4B-GGUF/resolve/main/$FILE"
        const val SIZE_MB = 2500
    }

    private val dir = File(context.filesDir, "scene-reader")
    private val model = File(dir, FILE)
    private val done = File(dir, "$FILE.done")

    private val _state = MutableStateFlow(detect())
    val state: StateFlow<ExtraInstallState> = _state.asStateFlow()

    private fun detect(): ExtraInstallState = if (model.isFile && done.exists()) ExtraInstallState.Installed(dir) else ExtraInstallState.NotInstalled

    fun modelFile(): File? = model.takeIf { it.isFile && done.exists() }

    /** Resumes a partial download (it's big). */
    suspend fun download() = withContext(Dispatchers.IO) {
        try {
            dir.mkdirs()
            val part = File(dir, "$FILE.part")
            val have = if (part.isFile) part.length() else 0L
            val conn = (URL(URL_).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 60_000
                if (have > 0) setRequestProperty("Range", "bytes=$have-")
            }
            conn.connect()
            val resumed = conn.responseCode == 206
            if (conn.responseCode !in 200..299) throw IllegalStateException("Download failed (HTTP ${conn.responseCode})")
            val total = (if (resumed) have else 0L) + conn.contentLengthLong.coerceAtLeast(0L)
            var got = if (resumed) have else 0L
            conn.inputStream.use { input ->
                java.io.FileOutputStream(part, resumed).use { out ->
                    val buf = ByteArray(256 * 1024)
                    var lastShown = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        got += n
                        if (got - lastShown > 4L * 1024 * 1024) {
                            lastShown = got
                            _state.value = ExtraInstallState.Downloading(
                                if (total > 0) got.toFloat() / total else 0f,
                                "Downloading the scene reader: ${got / (1024 * 1024)}MB / ${total / (1024 * 1024)}MB"
                            )
                        }
                    }
                }
            }
            if (total > 0 && got < total) throw IllegalStateException("The download was cut off; tap Download again to continue.")
            if (!part.renameTo(model)) { part.copyTo(model, overwrite = true); part.delete() }
            done.writeText("ok")
            _state.value = detect()
        } catch (ce: CancellationException) {
            _state.value = detect(); throw ce
        } catch (t: Throwable) {
            _state.value = ExtraInstallState.Error(t.message ?: "Download failed")
        }
    }

    suspend fun import(uri: android.net.Uri) = withContext(Dispatchers.IO) {
        try {
            dir.mkdirs()
            done.delete()
            _state.value = ExtraInstallState.Downloading(0.5f, "Copying the model...")
            val tmp = File(dir, "$FILE.part")
            context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it, 256 * 1024) } }
                ?: throw IllegalStateException("Couldn't read the file")
            val head = tmp.inputStream().use { s -> ByteArray(4).also { s.read(it) } }
            if (String(head) != "GGUF") { tmp.delete(); throw IllegalStateException("That isn't a GGUF model file") }
            if (!tmp.renameTo(model)) { tmp.copyTo(model, overwrite = true); tmp.delete() }
            done.writeText("ok")
            _state.value = detect()
        } catch (t: Throwable) {
            _state.value = ExtraInstallState.Error(t.message ?: "Import failed")
        }
    }

    suspend fun delete() = withContext(Dispatchers.IO) {
        dir.deleteRecursively()
        _state.value = ExtraInstallState.NotInstalled
    }
}

/**
 * Runs [SceneReader] over a book in the background (low priority, one book at a time) and keeps the
 * answers per book on disk, so each book is read once; an interrupted read carries on where it was.
 */
class SceneReaderService(context: Context, private val models: SceneModelManager) {

    data class Status(
        val bookId: String? = null,
        val running: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val found: List<String> = emptyList(),     // places found so far
        val finished: Boolean = false,
        val error: String? = null,
        val secondsPerChapter: Float? = null
    )

    private val dir = File(context.filesDir, "scene-reads").apply { mkdirs() }
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "VoiceBook-scene-reader")
    }
    private var job: Future<*>? = null
    /** One flag per read, so a read that's winding down can't be revived by the next one. */
    @Volatile private var cancelled = AtomicBoolean(true)
    @Volatile private var engine: LlamaEngine? = null

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    // v2: answers are per section (~3,000 words), not per chapter
    private fun file(bookId: String) = File(dir, bookId.hashCode().toUInt().toString(16) + ".v2.tsv")

    /** Answers saved for [bookId] so far (and whether the whole book has been read). */
    fun saved(bookId: String): Pair<List<SceneReader.Pick>, Boolean> {
        val f = file(bookId)
        if (!f.isFile) return emptyList<SceneReader.Pick>() to false
        val lines = f.readLines()
        val complete = lines.any { it == "#complete" }
        val picks = lines.filter { !it.startsWith("#") && it.isNotBlank() }.mapNotNull { line ->
            val c = line.split('\t')
            if (c.size < 5) null else SceneReader.Pick(
                c[0].toIntOrNull() ?: return@mapNotNull null, c[1], c[2] == "1",
                c[3].split('|').filter { it.isNotBlank() }, c[4].ifBlank { null }
            )
        }
        return picks to complete
    }

    /**
     * Reads [bookId] unless it's already been read. [onUpdate] gets all answers so far after each
     * chapter. [shouldWait] is checked between chapters (e.g. while a sound is being made).
     */
    fun start(
        bookId: String,
        chapters: List<SceneReader.Chapter>,
        skip: Set<Int>,
        shouldWait: () -> Boolean,
        onUpdate: (List<SceneReader.Pick>) -> Unit
    ) {
        if (_status.value.running && _status.value.bookId == bookId) return
        cancel()
        val stop = AtomicBoolean(false).also { cancelled = it }
        val (previous, complete) = saved(bookId)
        if (complete) {
            _status.value = Status(bookId = bookId, finished = true, found = previous.mapNotNull { p -> p.place.takeIf { p.prompt != null } }.distinct())
            onUpdate(previous)
            return
        }
        job = executor.submit {
            val picks = ArrayList(previous)
            val doneChapters = previous.map { it.chapter }.toMutableSet()
            val f = file(bookId)
            try {
                val modelFile = models.modelFile() ?: throw IllegalStateException("The scene reader model isn't downloaded")
                _status.value = Status(bookId = bookId, running = true, done = doneChapters.size)
                if (previous.isNotEmpty()) onUpdate(picks.toList())
                val eng = engine ?: LlamaEngine.load(modelFile.absolutePath, threads = 4, contextTokens = 4096).also { engine = it }
                var started = System.nanoTime()
                SceneReader.read(
                    chapters, skip + doneChapters,
                    generate = { prompt ->
                        while (shouldWait() && !stop.get()) Thread.sleep(1000)
                        started = System.nanoTime()
                        eng.generate(prompt)
                    },
                    isCancelled = { stop.get() }
                ) { done, total, pick ->
                    if (stop.get()) return@read   // an answer cut short by Cancel isn't kept
                    val secs = (System.nanoTime() - started) / 1e9f
                    if (pick != null) {
                        picks += pick
                        f.appendText("${pick.chapter}\t${pick.place.replace('\t', ' ')}\t${if (pick.noisy) 1 else 0}\t${pick.sounds.joinToString("|")}\t${pick.prompt ?: ""}\n")
                        onUpdate(picks.toList())
                    }
                    _status.value = _status.value.copy(
                        done = done, total = total, secondsPerChapter = secs,
                        found = picks.mapNotNull { p -> p.place.takeIf { p.prompt != null } }.distinct()
                    )
                }
                if (!stop.get()) {
                    f.appendText("#complete\n")
                    _status.value = _status.value.copy(running = false, finished = true)
                }
            } catch (t: Throwable) {
                Log.w("SceneReader", "Reading failed", t)
                _status.value = _status.value.copy(running = false, error = t.message ?: t::class.java.simpleName)
            } finally {
                // done with this book: give the ~3 GB back
                engine?.close(); engine = null
                if (stop.get()) _status.value = _status.value.copy(running = false)
            }
        }
    }

    fun cancel() {
        cancelled.set(true)
        engine?.cancel()
        job?.cancel(false)
        job = null
        if (_status.value.running) _status.value = _status.value.copy(running = false)
    }

    /** Forget what was read for [bookId] (to read it again). */
    fun forget(bookId: String) {
        cancel()
        file(bookId).delete()
        _status.value = Status()
    }

    fun release() {
        cancel()
        executor.shutdown()
    }
}
