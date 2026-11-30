package com.voicebook.reader.tts

import android.content.Context
import android.os.Process
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Generates background loops with Stable Audio Open Small, one prompt at a time, in the
 * background, and keeps them on disk (≈1 MB each) so a scene is only ever generated once.
 *
 * Generation runs on a low-priority thread (its worker threads inherit that), so speech keeps
 * the CPU it needs; the model is unloaded after a minute without work to give its ~1 GB back.
 */
class AiAmbience(context: Context, private val models: StableAudioModelManager) {

    data class Status(
        val working: String? = null,        // prompt being generated
        val queued: Int = 0,
        val clipProgress: Float = 0f,       // 0..1 of the clip being made
        val batchDone: Int = 0,             // clips finished since the queue was last empty
        val batchTotal: Int = 0,            // ... out of this many asked for
        val lastError: String? = null,
        val lastSeconds: Float? = null      // how long the last clip took
    )

    private val dir = File(context.filesDir, "ai-ambience").apply { mkdirs() }
    private val thread = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "VoiceBook-audiogen")
    }
    private val scope = CoroutineScope(SupervisorJob() + thread.asCoroutineDispatcher())

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Bumped whenever a clip is ready, so the UI / player can look again. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    private val queue = ArrayDeque<String>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job? = null
    private var generator: StableAudioGenerator? = null
    @Volatile private var threads = 2
    @Volatile private var cancelCurrent = false

    private val memory = object : LinkedHashMap<String, AmbienceClips.Loop>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AmbienceClips.Loop>?) = size > 6
    }

    private fun key(prompt: String): String =
        MessageDigest.getInstance("SHA-1").digest("v1|$prompt".toByteArray()).joinToString("") { "%02x".format(it) }

    private fun file(prompt: String) = File(dir, key(prompt) + ".loop")

    fun isReady(prompt: String) = file(prompt).isFile

    // How many times each sound has been remade: changes its seed, so a remake sounds different.
    private val variantsFile = File(dir, "variants.txt")
    private val variants: MutableMap<String, Int> = runCatching {
        variantsFile.readLines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to (it[1].toIntOrNull() ?: 0) } }.toMap().toMutableMap()
    }.getOrDefault(mutableMapOf())

    private fun seedFor(prompt: String): Long {
        val v = synchronized(variants) { variants[key(prompt)] ?: 0 }
        return AmbiencePrompts.seedFor(prompt) + v * 7919L
    }

    /** Throw away the made sound for [prompt] and make a new one (with a new seed) next. */
    fun remake(prompt: String, busyReading: Boolean) {
        synchronized(variants) {
            variants[key(prompt)] = (variants[key(prompt)] ?: 0) + 1
            runCatching { variantsFile.writeText(variants.entries.joinToString("") { "${it.key}\t${it.value}\n" }) }
        }
        synchronized(this) { memory.remove(key(prompt)) }
        file(prompt).delete()
        _version.value = _version.value + 1
        request(listOf(prompt), urgent = true, busyReading = busyReading)
    }

    /** The loop for [prompt] if it has been generated. Cheap when cached in memory. */
    @Synchronized
    fun loop(prompt: String): AmbienceClips.Loop? {
        val k = key(prompt)
        memory[k]?.let { return it }
        val f = File(dir, "$k.loop")
        if (!f.isFile) return null
        return runCatching { AmbienceClips.decode(f.readBytes()) }.getOrNull()?.also { memory[k] = it }
    }

    /**
     * Ask for clips. [urgent] ones (the scene playing now and the next ones) go to the front.
     * [busyReading]: fewer threads while speech is being synthesized.
     */
    @Synchronized
    fun request(prompts: List<String>, urgent: Boolean, busyReading: Boolean) {
        threads = if (busyReading) 2 else 4
        val wanted = prompts.distinct().filter { !isReady(it) && it != _status.value.working }
        if (wanted.isEmpty()) return
        val added = wanted.count { it !in queue }
        if (urgent) {
            wanted.reversed().forEach { p -> queue.remove(p); queue.addFirst(p) }
        } else {
            wanted.forEach { p -> if (p !in queue) queue.addLast(p) }
        }
        _status.value = _status.value.copy(queued = queue.size, batchTotal = _status.value.batchTotal + added)
        wake.trySend(Unit)
        if (worker == null) worker = scope.launch { work() }
    }

    /** Drop everything waiting (and abandon the clip in progress). */
    @Synchronized
    fun cancelAll() {
        queue.clear()
        cancelCurrent = true
        _status.value = _status.value.copy(queued = 0, batchDone = 0, batchTotal = 0, clipProgress = 0f)
    }

    private suspend fun work() {
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val prompt = synchronized(this) { queue.removeFirstOrNull() }
            if (prompt == null) {
                // the batch is over: the next request starts counting from 1 again
                _status.value = _status.value.copy(batchDone = 0, batchTotal = 0, clipProgress = 0f)
                // nothing to do: keep the model a minute in case more comes, then free its memory
                withTimeoutOrNull(60_000) { wake.receive() }
                // decided under the lock, so a request arriving now starts a new worker
                val exit = synchronized(this) { if (queue.isEmpty()) { worker = null; true } else false }
                if (exit) {
                    generator?.close(); generator = null
                    return
                }
                continue
            }
            if (isReady(prompt)) { _status.value = _status.value.let { it.copy(batchDone = it.batchDone + 1) }; continue }
            cancelCurrent = false
            _status.value = _status.value.copy(working = prompt, queued = synchronized(this) { queue.size })
            val t0 = System.nanoTime()
            try {
                val dir = models.installedDir() ?: throw IllegalStateException("Stable Audio isn't downloaded")
                val gen = generator ?: StableAudioGenerator(dir, threads).also { generator = it }
                _status.value = _status.value.copy(clipProgress = 0f)
                val audio = gen.generate(
                    prompt, seconds = 10f, seed = seedFor(prompt),
                    shouldStop = { cancelCurrent },
                    onProgress = { p -> _status.value = _status.value.copy(clipProgress = p) }
                )
                if (audio != null) {
                    val loop = AmbienceClips.makeLoop(audio.left, audio.right, audio.sampleRate, 24_000)
                    val tmp = File(this.dir, "${key(prompt)}.tmp")
                    tmp.writeBytes(AmbienceClips.encode(loop))
                    tmp.renameTo(file(prompt))
                    synchronized(this) { memory[key(prompt)] = loop }
                    _version.value = _version.value + 1
                    _status.value = _status.value.copy(lastError = null, lastSeconds = (System.nanoTime() - t0) / 1e9f)
                }
            } catch (t: Throwable) {
                Log.w("AiAmbience", "Generation failed", t)
                _status.value = _status.value.copy(lastError = t.message ?: t::class.java.simpleName)
                generator?.close(); generator = null
                delay(2_000)
            } finally {
                _status.value = _status.value.let {
                    it.copy(working = null, queued = synchronized(this) { queue.size }, clipProgress = 0f,
                        batchDone = if (it.batchTotal > 0) (it.batchDone + 1).coerceAtMost(it.batchTotal) else 0)
                }
            }
        }
    }

    /** Space used by generated clips, in MB. */
    fun cacheMb(): Int = ((dir.listFiles()?.sumOf { it.length() } ?: 0L) / (1024 * 1024)).toInt()

    fun clearCache() {
        cancelAll()
        synchronized(this) { memory.clear() }
        dir.listFiles()?.forEach { if (it != variantsFile) it.delete() }
        _version.value = _version.value + 1
    }

    fun release() {
        cancelAll()
        scope.launch { generator?.close(); generator = null }
        thread.shutdown()
    }
}
