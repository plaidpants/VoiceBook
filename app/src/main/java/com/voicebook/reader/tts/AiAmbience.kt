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

    companion object {
        /** Sounds the user added from their own audio files are stored under "My sound: <name>". */
        const val USER_PREFIX = "My sound: "
        fun isUserSound(prompt: String) = prompt.startsWith(USER_PREFIX)
        const val MAX_TAKES = 3
    }

    /**
     * How long new sounds are: 1 take ≈ 8 s of loop, 2 ≈ 17 s, 3 ≈ 25 s (each take is a separate ~50 s
     * generation, joined with crossfades, so a longer loop repeats less often). Sounds made at another
     * length still play until the new one is made.
     */
    @Volatile var takes = 1

    private fun keyFor(prompt: String, takes: Int): String =
        MessageDigest.getInstance("SHA-1").digest((if (takes <= 1 || isUserSound(prompt)) "v1|$prompt" else "v1|$takes|$prompt").toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun key(prompt: String): String = keyFor(prompt, takes)

    private fun file(prompt: String) = File(dir, key(prompt) + ".loop")

    /** Made at the current length (or a user sound). */
    fun isReady(prompt: String) = file(prompt).isFile

    /** Made at any length: something to play now. */
    fun hasAny(prompt: String) = (MAX_TAKES downTo 1).any { File(dir, keyFor(prompt, it) + ".loop").isFile }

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
        if (isUserSound(prompt)) return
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
        // the current length first, else the longest one made
        val keys = (listOf(takes) + (MAX_TAKES downTo 1).filter { it != takes }).map { keyFor(prompt, it) }.distinct()
        for (k in keys) {
            memory[k]?.let { return it }
            val f = File(dir, "$k.loop")
            if (!f.isFile) continue
            runCatching { AmbienceClips.decode(f.readBytes()) }.getOrNull()?.let { memory[k] = it; return it }
        }
        return null
    }

    /**
     * Adds one of the user's own audio files as a sound (looped, levelled; at most a minute is kept).
     * Returns its name for choosing it ("My sound: <name>"), or throws with a reason.
     */
    fun addUserSound(context: Context, uri: android.net.Uri, name: String): String {
        val audio = AudioFileDecoder.decode(context, uri, maxSeconds = 60f)
        if (audio.left.size < audio.sampleRate) throw IllegalStateException("That sound is shorter than a second")
        val loop = AmbienceClips.makeLoop(audio.left, audio.right, audio.sampleRate, 24_000)
        var prompt = USER_PREFIX + name
        var n = 2
        while (file(prompt).isFile) { prompt = USER_PREFIX + "$name ($n)"; n++ }
        val tmp = File(dir, key(prompt) + ".tmp")
        tmp.writeBytes(AmbienceClips.encode(loop))
        tmp.renameTo(file(prompt))
        synchronized(this) { memory[key(prompt)] = loop }
        rememberPrompt(prompt)
        _version.value = _version.value + 1
        return prompt
    }

    /** Tell listeners to look again (e.g. after the sound length changed). */
    fun bumpVersion() { _version.value = _version.value + 1 }

    /** The user's own sounds, by name. */
    fun userSounds(): List<String> = storedPrompts().filter { isUserSound(it) }.sorted()

    fun deleteUserSound(prompt: String) {
        if (!isUserSound(prompt)) return
        synchronized(this) { memory.remove(key(prompt)) }
        file(prompt).delete()
        _version.value = _version.value + 1
    }

    /**
     * Ask for clips. [urgent] ones (the scene playing now and the next ones) go to the front.
     * [busyReading]: fewer threads while speech is being synthesized.
     */
    @Synchronized
    fun request(prompts: List<String>, urgent: Boolean, busyReading: Boolean) {
        threads = if (busyReading) 2 else 4
        val wanted = prompts.distinct().filter { !isUserSound(it) && !isReady(it) && it != _status.value.working }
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
                val n = takes.coerceIn(1, MAX_TAKES)
                val parts = ArrayList<StableAudioGenerator.Audio>()
                for (t in 0 until n) {
                    val part = gen.generate(
                        prompt, seconds = 10f, seed = seedFor(prompt) + t * 104_729L,
                        shouldStop = { cancelCurrent },
                        onProgress = { p -> _status.value = _status.value.copy(clipProgress = (t + p) / n) }
                    ) ?: break
                    parts += part
                }
                val audio = parts.firstOrNull()?.takeIf { parts.size == n }
                if (audio != null) {
                    val loop = AmbienceClips.makeLoop(parts.map { it.left to it.right }, audio.sampleRate, 24_000)
                    val tmp = File(this.dir, "${key(prompt)}.tmp")
                    tmp.writeBytes(AmbienceClips.encode(loop))
                    tmp.renameTo(file(prompt))
                    synchronized(this) { memory[key(prompt)] = loop }
                    rememberPrompt(prompt)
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

    // What each stored sound was made from (file names are hashes), so they can be offered by name.
    private val indexFile = File(dir, "prompts.tsv")
    private val index: MutableMap<String, String> = runCatching {
        indexFile.readLines().mapNotNull { l -> l.split('\t', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap().toMutableMap()
    }.getOrDefault(mutableMapOf())

    /** Note what [prompt]'s sound is called (cheap if already known). */
    fun rememberPrompt(prompt: String) {
        val k = key(prompt)
        synchronized(index) {
            if (index[k] == prompt) return
            index[k] = prompt
            runCatching { indexFile.appendText("$k\t$prompt\n") }
        }
    }

    /** Every stored sound whose description is known (made by any book). */
    fun storedPrompts(): List<String> = synchronized(index) { index.entries.toList() }
        .filter { (k, _) -> File(dir, "$k.loop").isFile }.map { it.value }.distinct()

    /** How many sounds are stored (all books share them). */
    fun cacheCount(): Int = dir.listFiles()?.count { it.name.endsWith(".loop") } ?: 0

    /** Space used by generated clips, in MB. */
    fun cacheMb(): Int = ((dir.listFiles()?.sumOf { it.length() } ?: 0L) / (1024 * 1024)).toInt()

    fun clearCache() {
        cancelAll()
        synchronized(this) { memory.clear() }
        // keeps the user's own sounds (they can't be made again)
        val keep = synchronized(index) { index.filter { isUserSound(it.value) }.keys }.map { "$it.loop" }.toSet()
        dir.listFiles()?.forEach { if (it != variantsFile && it != indexFile && it.name !in keep) it.delete() }
        _version.value = _version.value + 1
    }

    fun release() {
        cancelAll()
        scope.launch { generator?.close(); generator = null }
        thread.shutdown()
    }
}
