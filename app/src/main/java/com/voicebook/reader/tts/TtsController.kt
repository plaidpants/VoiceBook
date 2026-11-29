package com.voicebook.reader.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.voicebook.reader.model.ParsedBook
import com.voicebook.reader.model.ReaderPreferences
import com.voicebook.reader.model.TtsEngineType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

data class PlaybackUiState(
    val isPlaying: Boolean = false,
    val isSynthesizing: Boolean = false,
    val currentSentenceIndex: Int = 0,
    val currentPageIndex: Int = 0,
    val activeEngineLabel: String = "Ready",
    val errorMessage: String? = null
)

private const val AHEAD_BUFFER = 3

/**
 * How much text each engine gets per synthesis call. Bigger groups sound more connected but take
 * longer before the first audio, and a slow engine stalls longer if it falls behind.
 *
 * @param shortChars a sentence this short (or a group this short so far) may be grouped
 * @param maxChars upper bound for one call
 * @param softenInnerStops join grouped statements with ';' instead of '.' — for Kokoro, whose
 *   sherpa-onnx front end otherwise re-splits at every . ! ? and synthesizes each piece alone
 */
private data class GroupLimits(
    val shortChars: Int,
    val maxChars: Int,
    val maxSentences: Int,
    val softenInnerStops: Boolean = false
)

private fun groupLimitsFor(engine: TtsEngineType): GroupLimits = when (engine) {
    // Kokoro: long calls (300 chars) sounded staticky on device and fell behind, so keep them
    // small — the same budget it had when it sounded best.
    TtsEngineType.KOKORO_AI -> GroupLimits(shortChars = 60, maxChars = 160, maxSentences = 4, softenInnerStops = false)
    // Supertonic chunks long text itself and is fast; same budget as Kokoro.
    TtsEngineType.SUPERTONIC_AI -> GroupLimits(shortChars = 80, maxChars = 300, maxSentences = 5)
    // Phonon: the model card asks for at most ~50 tokens (~200 chars) per call.
    TtsEngineType.PHONON_31M -> GroupLimits(shortChars = 60, maxChars = 160, maxSentences = 4)
    TtsEngineType.PHONON_40M -> GroupLimits(shortChars = 60, maxChars = 180, maxSentences = 4)
    // Chatterbox is non-streaming and barely real-time on phones: keep calls small so
    // audio starts sooner and a stall is short.
    TtsEngineType.CHATTERBOX_NANO -> GroupLimits(shortChars = 50, maxChars = 140, maxSentences = 3)
    TtsEngineType.SYSTEM_TTS -> GroupLimits(shortChars = 0, maxChars = 0, maxSentences = 1)
}

class TtsController(
    private val context: Context,
    private val modelManager: KokoroModelManager,
    private val supertonicModelManager: SupertonicModelManager,
    private val phononModelManager: PhononModelManager,
    private val chatterboxModelManager: ChatterboxModelManager,
    private val phonon40mModelManager: Phonon40mModelManager,
    private val onProgressChanged: (pageIndex: Int, sentenceIndex: Int) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val kokoroMutex = Mutex()

    private val _playbackState = MutableStateFlow(PlaybackUiState())
    val playbackState: StateFlow<PlaybackUiState> = _playbackState.asStateFlow()

    private val _systemVoices = MutableStateFlow<List<Voice>>(emptyList())
    val systemVoices: StateFlow<List<Voice>> = _systemVoices.asStateFlow()

    private var kokoroTts: OfflineTts? = null
    private var loadedKokoroModelPath: String? = null
    private var kokoroNormalizer: KokoroTextNormalizer = KokoroTextNormalizer()

    private var supertonicTts: OfflineTts? = null
    private var loadedSupertonicModelPath: String? = null

    private var phononEngine: PhononEngine? = null
    private var loadedPhononRoot: String? = null

    private var phonon40mEngine: Phonon40mEngine? = null
    private var chatterboxEngine: ChatterboxEngine? = null
    private var loadedChatterboxRoot: String? = null

    private var systemTts: TextToSpeech? = null
    private var systemTtsReady = false
    private var pendingUtteranceSignal: CompletableDeferred<Unit>? = null

    private var currentBook: ParsedBook? = null
    private var currentPrefs: ReaderPreferences = ReaderPreferences()
    private var playbackJob: Job? = null
    private var activeAudioTrack: AudioTrack? = null

    init {
        initSystemTts()
        PlaybackRemote.handler = { command ->
            when (command) {
                PlaybackRemote.Command.PLAY_PAUSE -> togglePlayPause()
                PlaybackRemote.Command.PLAY -> if (!_playbackState.value.isPlaying) togglePlayPause()
                PlaybackRemote.Command.PAUSE -> if (_playbackState.value.isPlaying) pause()
                PlaybackRemote.Command.NEXT -> stepSentence(1)
                PlaybackRemote.Command.PREVIOUS -> stepSentence(-1)
            }
        }
        scope.launch {
            modelManager.state.collectLatest { state ->
                if (state is ModelInstallState.Installed) {
                    val msg = _playbackState.value.errorMessage
                    if (msg != null && msg.contains("Please wait", ignoreCase = true)) {
                        _playbackState.value = _playbackState.value.copy(errorMessage = null)
                    }
                }
            }
        }
        scope.launch {
            supertonicModelManager.state.collectLatest { state ->
                if (state is SupertonicInstallState.Installed) {
                    val msg = _playbackState.value.errorMessage
                    if (msg != null && msg.contains("Please wait", ignoreCase = true)) {
                        _playbackState.value = _playbackState.value.copy(errorMessage = null)
                    }
                }
            }
        }
        scope.launch {
            chatterboxModelManager.state.collectLatest { state ->
                if (state is ChatterboxInstallState.Installed) {
                    val msg = _playbackState.value.errorMessage
                    if (msg != null && msg.contains("Please wait", ignoreCase = true)) {
                        _playbackState.value = _playbackState.value.copy(errorMessage = null)
                    }
                }
            }
        }
        scope.launch {
            phononModelManager.state.collectLatest { state ->
                if (state is PhononInstallState.Installed) {
                    val msg = _playbackState.value.errorMessage
                    if (msg != null && msg.contains("Please wait", ignoreCase = true)) {
                        _playbackState.value = _playbackState.value.copy(errorMessage = null)
                    }
                }
            }
        }
    }

    private fun initSystemTts() {
        systemTts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                systemTtsReady = true
                systemTts?.language = Locale.getDefault()
                val voices = runCatching {
                    systemTts?.voices
                        ?.filter { !it.isNetworkConnectionRequired }
                        ?.sortedWith(compareBy({ it.locale.displayLanguage }, { it.name }))
                        .orEmpty()
                }.getOrDefault(emptyList())
                _systemVoices.value = voices
                systemTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        pendingUtteranceSignal?.complete(Unit)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        pendingUtteranceSignal?.complete(Unit)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        pendingUtteranceSignal?.complete(Unit)
                    }
                })
            }
        }
    }

    fun attachBook(book: ParsedBook, initialPageIndex: Int, initialSentenceIndex: Int) {
        stop()
        currentBook = book
        val safeSentence = initialSentenceIndex.coerceIn(0, (book.totalSentences - 1).coerceAtLeast(0))
        val safePage = book.allSentences.getOrNull(safeSentence)?.pageIndex
            ?: initialPageIndex.coerceIn(0, (book.totalPages - 1).coerceAtLeast(0))
        _playbackState.value = _playbackState.value.copy(
            currentSentenceIndex = safeSentence,
            currentPageIndex = safePage,
            errorMessage = null
        )
    }

    /** Set when the engine/voice changes mid-playback; the loops restart at the next sentence. */
    @Volatile private var restartPending = false

    private fun needsRestart(old: ReaderPreferences, new: ReaderPreferences): Boolean {
        if (old.engineType != new.engineType) return true
        return when (new.engineType) {
            // These two bake speed into the audio they pre-synthesize, so speed counts too.
            TtsEngineType.KOKORO_AI -> old.kokoroSpeakerId != new.kokoroSpeakerId || old.speechSpeed != new.speechSpeed
            TtsEngineType.SUPERTONIC_AI -> old.supertonicSpeakerId != new.supertonicSpeakerId || old.speechSpeed != new.speechSpeed
            TtsEngineType.PHONON_31M, TtsEngineType.PHONON_40M -> old.phononVoiceCode != new.phononVoiceCode
            TtsEngineType.CHATTERBOX_NANO -> old.chatterboxVoiceCode != new.chatterboxVoiceCode
            TtsEngineType.SYSTEM_TTS -> old.systemVoiceName != new.systemVoiceName
        }
    }

    /**
     * Called by every playback loop before it starts sentence [idx]. If the voice or engine changed,
     * hand over to a fresh playFrom(idx) (discarding audio pre-made with the old voice) and return true.
     */
    private fun consumeRestart(idx: Int): Boolean {
        if (!restartPending) return false
        restartPending = false
        scope.launch { playFrom(idx) }
        return true
    }

    fun updatePreferences(prefs: ReaderPreferences) {
        val old = currentPrefs
        currentPrefs = prefs
        if (_playbackState.value.isPlaying && needsRestart(old, prefs)) restartPending = true
        activeAudioTrack?.setVolume(prefs.volume.coerceIn(0f, 1f))
        // Speed changes take effect immediately on time-stretched engines, mid-sentence.
        activeAudioTrack?.let { if (activeTrackTimeStretch) applyTimeStretch(it, prefs.speechSpeed) }
        systemTts?.setSpeechRate(prefs.speechSpeed.coerceIn(0.5f, 2.0f))
    }

    fun setManualCursor(pageIndex: Int, sentenceIndex: Int? = null) {
        val book = currentBook ?: return
        val safePage = pageIndex.coerceIn(0, (book.totalPages - 1).coerceAtLeast(0))
        val resolvedSentence = sentenceIndex
            ?: book.pages.getOrNull(safePage)?.paragraphs?.firstOrNull()?.sentences?.firstOrNull()?.index
            ?: 0

        val wasPlaying = _playbackState.value.isPlaying
        if (!wasPlaying) pause() // when playing, playFrom() below stops the old audio itself
        _playbackState.value = _playbackState.value.copy(
            currentPageIndex = safePage,
            currentSentenceIndex = resolvedSentence,
            errorMessage = null
        )
        onProgressChanged(safePage, resolvedSentence)
        if (wasPlaying) {
            playFrom(resolvedSentence)
        }
    }

    fun togglePlayPause() {
        if (_playbackState.value.isPlaying) {
            pause()
        } else {
            playFrom(_playbackState.value.currentSentenceIndex)
        }
    }

    fun playFrom(sentenceIndex: Int) {
        val book = currentBook ?: return
        if (book.allSentences.isEmpty()) return
        val startIdx = sentenceIndex.coerceIn(0, book.allSentences.lastIndex)

        restartPending = false
        playbackJob?.cancel()
        stopAudioTrackAndSystemTts()

        val startSentence = book.allSentences[startIdx]
        _playbackState.value = _playbackState.value.copy(
            isPlaying = true,
            currentSentenceIndex = startIdx,
            currentPageIndex = startSentence.pageIndex,
            errorMessage = null
        )
        onProgressChanged(startSentence.pageIndex, startIdx)
        ReaderPlaybackService.start(context, book.title, startSentence.pageIndex + 1, book.totalPages)

        realtimeFactor = null
        val player = StreamPlayer()
        activePlayer = player
        playbackJob = scope.launch(player) {
          try {
            when (currentPrefs.engineType) {
                TtsEngineType.KOKORO_AI -> {
                    val installState = modelManager.state.value
                    if (modelManager.findInstalledModelFiles() != null) {
                        runNeuralTtsLoop(book, startIdx, isSupertonic = false)
                    } else {
                        _playbackState.value = _playbackState.value.copy(
                            activeEngineLabel = if (installState is ModelInstallState.Downloading) {
                                "System TTS (Kokoro AI is still installing — please wait)"
                            } else {
                                "System TTS (Kokoro AI not installed yet)"
                            },
                            errorMessage = if (installState is ModelInstallState.Downloading) {
                                "Please wait for the Kokoro AI voice model to finish downloading and installing. Using Android System TTS in the meantime."
                            } else {
                                null
                            }
                        )
                        runSystemTtsLoop(book, startIdx)
                    }
                }
                TtsEngineType.SUPERTONIC_AI -> {
                    val installState = supertonicModelManager.state.value
                    if (supertonicModelManager.findInstalledModelFiles() != null) {
                        runNeuralTtsLoop(book, startIdx, isSupertonic = true)
                    } else {
                        _playbackState.value = _playbackState.value.copy(
                            activeEngineLabel = if (installState is SupertonicInstallState.Downloading) {
                                "System TTS (Supertonic AI is still installing — please wait)"
                            } else {
                                "System TTS (Supertonic AI not installed yet)"
                            },
                            errorMessage = if (installState is SupertonicInstallState.Downloading) {
                                "Please wait for Supertonic AI to finish downloading and installing. Using Android System TTS in the meantime."
                            } else {
                                null
                            }
                        )
                        runSystemTtsLoop(book, startIdx)
                    }
                }
                TtsEngineType.PHONON_31M -> {
                    val installState = phononModelManager.state.value
                    if (phononModelManager.findInstalledModelFiles() != null) {
                        runPhononLoop(book, startIdx)
                    } else {
                        _playbackState.value = _playbackState.value.copy(
                            activeEngineLabel = if (installState is PhononInstallState.Downloading) {
                                "System TTS (Phonon 31M is still installing — please wait)"
                            } else {
                                "System TTS (Phonon 31M not installed yet)"
                            },
                            errorMessage = if (installState is PhononInstallState.Downloading) {
                                "Please wait for Phonon 31M to finish downloading. Using Android System TTS in the meantime."
                            } else {
                                null
                            }
                        )
                        runSystemTtsLoop(book, startIdx)
                    }
                }
                TtsEngineType.PHONON_40M -> {
                    if (phonon40mModelManager.findInstalledModelFiles() != null) {
                        runPhonon40mLoop(book, startIdx)
                    } else {
                        _playbackState.value = _playbackState.value.copy(
                            activeEngineLabel = "System TTS (Phonon 40M not installed yet)",
                            errorMessage = if (phonon40mModelManager.state.value is Phonon40mInstallState.Downloading) {
                                "Please wait for Phonon 40M to finish downloading. Using Android System TTS in the meantime."
                            } else {
                                null
                            }
                        )
                        runSystemTtsLoop(book, startIdx)
                    }
                }
                TtsEngineType.CHATTERBOX_NANO -> {
                    val installState = chatterboxModelManager.state.value
                    if (chatterboxModelManager.findInstalledModelFiles() != null) {
                        runChatterboxLoop(book, startIdx)
                    } else {
                        _playbackState.value = _playbackState.value.copy(
                            activeEngineLabel = if (installState is ChatterboxInstallState.Downloading) {
                                "System TTS (Chatterbox Nano is still installing — please wait)"
                            } else {
                                "System TTS (Chatterbox Nano not installed yet)"
                            },
                            errorMessage = if (installState is ChatterboxInstallState.Downloading) {
                                "Please wait for Chatterbox Nano to finish downloading. Using Android System TTS in the meantime."
                            } else {
                                null
                            }
                        )
                        runSystemTtsLoop(book, startIdx)
                    }
                }
                TtsEngineType.SYSTEM_TTS -> {
                    runSystemTtsLoop(book, startIdx)
                }
            }
          } finally {
            // Let the last sentence finish (natural end / engine switch), then free the track.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                player.drain(currentPrefs.speechSpeed.coerceIn(0.5f, 2.0f))
                player.release()
                if (activePlayer === player) activePlayer = null
            }
          }
        }
    }

    fun pause() {
        playbackJob?.cancel()
        playbackJob = null
        stopAudioTrackAndSystemTts()
        _playbackState.value = _playbackState.value.copy(
            isPlaying = false,
            isSynthesizing = false
        )
        ReaderPlaybackService.stop(context)
    }

    fun stop() {
        pause()
    }

    fun stepSentence(delta: Int) {
        val book = currentBook ?: return
        if (book.allSentences.isEmpty()) return
        val target = (_playbackState.value.currentSentenceIndex + delta).coerceIn(0, book.allSentences.lastIndex)
        val sentence = book.allSentences[target]
        setManualCursor(sentence.pageIndex, target)
    }

    private suspend fun ensureKokoroLoaded(): OfflineTts? {
        val files = modelManager.findInstalledModelFiles() ?: return null
        if (files.dataDirPath.isBlank()) {
            throw IllegalStateException("espeak-ng-data folder is missing from the Kokoro model")
        }
        return kokoroMutex.withLock {
            if (kokoroTts != null && loadedKokoroModelPath == files.modelPath) {
                return@withLock kokoroTts
            }
            withContext(Dispatchers.IO) {
                releaseHeavyEngines()
                kokoroTts?.release()
                val kokoroConfig = OfflineTtsKokoroModelConfig(
                    model = files.modelPath,
                    voices = files.voicesPath,
                    tokens = files.tokensPath,
                    // espeak-ng (dataDir) phonemizes every word, so nothing is skipped.
                    // Passing a lexicon makes sherpa-onnx drop any word missing from it.
                    dataDir = files.dataDirPath,
                    lexicon = "",
                    lang = "en-us",
                    dictDir = "",
                    lengthScale = 1.0f
                )
                val modelConfig = OfflineTtsModelConfig(
                    kokoro = kokoroConfig,
                    numThreads = 4,
                    debug = false,
                    provider = "cpu"
                )
                val ttsConfig = OfflineTtsConfig(model = modelConfig)
                val instance = OfflineTts(assetManager = null, config = ttsConfig)
                kokoroTts = instance
                loadedKokoroModelPath = files.modelPath
                kokoroNormalizer = KokoroTextNormalizer(
                    files.lexiconPath.split(',').filter { it.isNotBlank() }
                )
                instance
            }
        }
    }

    private suspend fun ensureSupertonicLoaded(): OfflineTts? {
        val files = supertonicModelManager.findInstalledModelFiles() ?: return null
        return kokoroMutex.withLock {
            if (supertonicTts != null && loadedSupertonicModelPath == files.durationPredictorPath) {
                return@withLock supertonicTts
            }
            withContext(Dispatchers.IO) {
                releaseHeavyEngines()
                supertonicTts?.release()
                val supertonicConfig = OfflineTtsSupertonicModelConfig(
                    durationPredictor = files.durationPredictorPath,
                    textEncoder = files.textEncoderPath,
                    vectorEstimator = files.vectorEstimatorPath,
                    vocoder = files.vocoderPath,
                    ttsJson = files.ttsJsonPath,
                    unicodeIndexer = files.unicodeIndexerPath,
                    voiceStyle = files.voiceStylePath
                )
                val modelConfig = OfflineTtsModelConfig(
                    supertonic = supertonicConfig,
                    numThreads = 4,
                    debug = false,
                    provider = "cpu"
                )
                val ttsConfig = OfflineTtsConfig(model = modelConfig)
                val instance = OfflineTts(assetManager = null, config = ttsConfig)
                supertonicTts = instance
                loadedSupertonicModelPath = files.durationPredictorPath
                instance
            }
        }
    }

    private suspend fun runNeuralTtsLoop(book: ParsedBook, startIdx: Int, isSupertonic: Boolean) {
        val engineTitle = if (isSupertonic) {
            "Supertonic AI (${SupertonicVoices.findBySpeakerId(currentPrefs.supertonicSpeakerId).name})"
        } else {
            "Kokoro-82M AI (${KokoroVoices.findBySpeakerId(currentPrefs.kokoroSpeakerId).name})"
        }
        _playbackState.value = _playbackState.value.copy(
            isSynthesizing = true,
            activeEngineLabel = engineTitle
        )

        val tts = runCatching {
            if (isSupertonic) ensureSupertonicLoaded() else ensureKokoroLoaded()
        }.getOrElse { err ->
            val stillInstalling = if (isSupertonic) {
                supertonicModelManager.state.value is SupertonicInstallState.Downloading
            } else {
                modelManager.state.value is ModelInstallState.Downloading
            }
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = if (stillInstalling) {
                    "Please wait for the AI voice model to finish downloading and installing before using it."
                } else {
                    "Could not load AI model (${err.message ?: "unknown error"}). Please re-download it in Voice Settings."
                }
            )
            ReaderPlaybackService.stop(context)
            return
        }

        if (tts == null) {
            runSystemTtsLoop(book, startIdx)
            return
        }

        runPipelinedLoop(
            book, startIdx, timeStretch = false,
            label = {
                if (isSupertonic) "Supertonic AI (${SupertonicVoices.findBySpeakerId(currentPrefs.supertonicSpeakerId).name})"
                else "Kokoro-82M AI (${KokoroVoices.findBySpeakerId(currentPrefs.kokoroSpeakerId).name})"
            }
        ) { text ->
            synthesizeSentence(tts, text, isSupertonic)?.let { Pcm(it.samples, it.sampleRate) }
        }
    }

    private suspend fun synthesizeSentence(tts: OfflineTts, text: String, isSupertonic: Boolean): GeneratedAudio? {
        return kokoroMutex.withLock {
            withContext(Dispatchers.Default) {
                val maxSid = (tts.numSpeakers() - 1).coerceAtLeast(0)
                val rawSid = if (isSupertonic) currentPrefs.supertonicSpeakerId else currentPrefs.kokoroSpeakerId
                val sid = rawSid.coerceIn(0, maxSid)
                val speed = currentPrefs.speechSpeed.coerceIn(0.5f, 2.0f)
                if (isSupertonic) {
                    tts.generate(text = text, sid = sid, speed = speed)
                } else {
                    // Kokoro has a ~510 phoneme limit per call; anything past it is silently
                    // cut off, so long sentences are spoken in pieces and stitched together.
                    val pieces = splitForKokoro(kokoroNormalizer.normalize(text))
                    if (pieces.size == 1) {
                        tts.generate(text = pieces[0], sid = sid, speed = speed)
                    } else {
                        val parts = pieces.map { tts.generate(text = it, sid = sid, speed = speed) }
                        val total = parts.sumOf { it.samples.size }
                        val merged = FloatArray(total)
                        var off = 0
                        for (part in parts) {
                            part.samples.copyInto(merged, off)
                            off += part.samples.size
                        }
                        GeneratedAudio(merged, parts.first().sampleRate)
                    }
                }
            }
        }
    }

    private fun splitForKokoro(text: String, maxChars: Int = 220): List<String> {
        val trimmed = text.trim()
        if (trimmed.length <= maxChars) return listOf(trimmed)
        val out = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.isNotBlank()) out.add(current.toString().trim())
            current.clear()
        }
        for (clause in trimmed.split(Regex("(?<=[,;:])\\s+"))) {
            val words = if (clause.length > maxChars) clause.split(Regex("\\s+")) else listOf(clause)
            for (w in words) {
                if (current.length + w.length + 1 > maxChars) flush()
                if (current.isNotEmpty()) current.append(' ')
                current.append(w)
            }
        }
        flush()
        return out.ifEmpty { listOf(trimmed) }
    }

    /** True while the playing track applies speed itself (engines without a native speed control). */
    @Volatile private var activeTrackTimeStretch = false

    private fun applyTimeStretch(track: AudioTrack, speed: Float) {
        runCatching {
            track.playbackParams = PlaybackParams()
                .allowDefaults()
                .setSpeed(speed.coerceIn(0.5f, 2.0f))
                .setPitch(1.0f) // change tempo only, keep the voice's pitch
        }
    }

    /**
     * Plays PCM. When [timeStretch] is true the speech-speed preference is applied here with
     * Android's pitch-preserving time-stretch, for engines whose models have no speed input
     * (Chatterbox, Phonon). Kokoro/Supertonic/System TTS apply speed during synthesis instead.
     */
    private suspend fun playFloatPcmBlocking(
        samples: FloatArray,
        sampleRate: Int,
        timeStretch: Boolean = false,
        sentenceLengths: IntArray? = null,
        onSentence: (Int) -> Unit = {}
    ) {
        val player = kotlin.coroutines.coroutineContext[StreamPlayer] ?: return
        val audio = StreamPlayer.trimSilence(samples, sampleRate)
        // Where each later sentence of a group starts, by its share of the characters.
        val marks: IntArray = if (sentenceLengths == null || sentenceLengths.size < 2) IntArray(0) else {
            val total = sentenceLengths.sum().toDouble()
            var acc = 0
            IntArray(sentenceLengths.size - 1) { k ->
                acc += sentenceLengths[k]
                (audio.size * (acc / total)).toInt()
            }
        }
        var nextMark = 0
        kotlinx.coroutines.withContext(audioDispatcher) {
            val track = player.obtain(sampleRate)
            activeAudioTrack = track
            activeTrackTimeStretch = timeStretch
            track.setVolume(currentPrefs.volume.coerceIn(0f, 1f))
            if (timeStretch) applyTimeStretch(track, currentPrefs.speechSpeed)
            // Written straight after the previous sentence into the same, still-playing track:
            // no setup or drain between sentences. Blocks only while the small buffer is full.
            var offset = 0
            val chunkSize = 2048
            while (isActive && !player.interrupted && offset < audio.size) {
                val count = minOf(chunkSize, audio.size - offset)
                val written = track.write(audio, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
                player.addWritten(written)
                while (nextMark < marks.size && offset >= marks[nextMark]) {
                    nextMark++
                    onSentence(nextMark)
                }
            }
        }
    }

    private suspend fun runSystemTtsLoop(book: ParsedBook, startIdx: Int) {
        val engine = systemTts
        if (!systemTtsReady || engine == null) {
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                errorMessage = "Android System TTS is not ready on this device."
            )
            ReaderPlaybackService.stop(context)
            return
        }

        val voiceName = currentPrefs.systemVoiceName
        if (voiceName != null) {
            _systemVoices.value.firstOrNull { it.name == voiceName }?.let { engine.voice = it }
        }
        engine.setSpeechRate(currentPrefs.speechSpeed.coerceIn(0.5f, 2.0f))

        var idx = startIdx
        while (scope.isActive && idx < book.allSentences.size) {
                if (idx != startIdx && consumeRestart(idx)) return
            val sentence = book.allSentences[idx]
            _playbackState.value = _playbackState.value.copy(
                currentSentenceIndex = idx,
                currentPageIndex = sentence.pageIndex,
                activeEngineLabel = "Android System TTS"
            )
            onProgressChanged(sentence.pageIndex, idx)
            ReaderPlaybackService.update(context, book.title, sentence.pageIndex + 1, book.totalPages)

            val signal = CompletableDeferred<Unit>()
            pendingUtteranceSignal = signal

            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, currentPrefs.volume.coerceIn(0f, 1f))
            }
            engine.speak(sentence.text, TextToSpeech.QUEUE_FLUSH, params, "s_$idx")
            signal.await()
            idx++
        }

        if (idx >= book.allSentences.size) {
            _playbackState.value = _playbackState.value.copy(isPlaying = false)
            ReaderPlaybackService.stop(context)
        }
    }

    /**
     * Audio is written from one dedicated thread at Android's audio priority, so the speaker is
     * fed on time even while synthesis keeps every other core busy.
     */
    private val audioDispatcher = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            r.run()
        }, "voicebook-audio")
    }.asCoroutineDispatcher()

    /** The current session's audio stream (see StreamPlayer). */
    @Volatile private var activePlayer: StreamPlayer? = null

    private fun stopAudioTrackAndSystemTts() {
        pendingUtteranceSignal?.cancel()
        pendingUtteranceSignal = null
        runCatching { systemTts?.stop() }
        // Mute + pause + flush (no click, unblocks the writer). The session coroutine releases
        // the track itself once it has stopped writing; releasing mid-write caused the skip glitch.
        activePlayer?.interrupt()
        activeAudioTrack = null
    }

    private suspend fun ensurePhononLoaded(): PhononEngine? {
        val files = phononModelManager.findInstalledModelFiles() ?: return null
        return kokoroMutex.withLock {
            if (phononEngine != null && loadedPhononRoot == files.rootDir.absolutePath) {
                return@withLock phononEngine
            }
            withContext(Dispatchers.IO) {
                phononEngine?.release()
                chatterboxEngine?.release()
                chatterboxEngine = null
                loadedChatterboxRoot = null
                val engine = PhononEngine(files)
                phononEngine = engine
                loadedPhononRoot = files.rootDir.absolutePath
                engine
            }
        }
    }

    private suspend fun runPhononLoop(book: ParsedBook, startIdx: Int) {
        val voiceName = PhononVoices.findByCode(currentPrefs.phononVoiceCode).name
        _playbackState.value = _playbackState.value.copy(
            isSynthesizing = true,
            activeEngineLabel = "Phonon 31M ($voiceName)"
        )

        val engine = runCatching { ensurePhononLoaded() }.getOrElse { err ->
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = "Could not load Phonon 31M (${err.message ?: "unknown error"})."
            )
            ReaderPlaybackService.stop(context)
            return
        }
        if (engine == null) {
            runSystemTtsLoop(book, startIdx)
            return
        }

        val voiceFile = runCatching {
            phononModelManager.ensureVoiceFile(currentPrefs.phononVoiceCode)
        }.getOrElse { err ->
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = "Could not load Phonon voice (${err.message ?: "unknown error"})."
            )
            ReaderPlaybackService.stop(context)
            return
        }

        runPipelinedLoop(
            book, startIdx, timeStretch = true,
            label = { "Phonon 31M (${PhononVoices.findByCode(currentPrefs.phononVoiceCode).name})" }
        ) { text ->
            kokoroMutex.withLock {
                withContext(Dispatchers.Default) { Pcm(engine.synthesize(text, voiceFile), PhononEngine.SAMPLE_RATE) }
            }
        }
    }

    /** Chatterbox (~600 MB) and Phonon 40M stay loaded otherwise; free them when switching away. */
    private fun releaseHeavyEngines() {
        chatterboxEngine?.release(); chatterboxEngine = null; loadedChatterboxRoot = null
        phonon40mEngine?.release(); phonon40mEngine = null
    }

    private suspend fun ensureChatterboxLoaded(): ChatterboxEngine? {
        val files = chatterboxModelManager.findInstalledModelFiles() ?: return null
        return kokoroMutex.withLock {
            if (chatterboxEngine != null && loadedChatterboxRoot == files.rootDir.absolutePath) {
                return@withLock chatterboxEngine
            }
            withContext(Dispatchers.IO) {
                chatterboxEngine?.release()
                chatterboxEngine = null
                // Chatterbox is large; free the other engines first to keep memory in check.
                phonon40mEngine?.release()
                phonon40mEngine = null
                phononEngine?.release()
                phononEngine = null
                loadedPhononRoot = null
                val engine = ChatterboxEngine(files)
                chatterboxEngine = engine
                loadedChatterboxRoot = files.rootDir.absolutePath
                engine
            }
        }
    }

    private suspend fun runPhonon40mLoop(book: ParsedBook, startIdx: Int) {
        val voice = PhononVoices.findByCode(currentPrefs.phononVoiceCode)
        val label = "Phonon 40M (${voice.name})"
        _playbackState.value = _playbackState.value.copy(isSynthesizing = true, activeEngineLabel = "$label — loading model…")
        val files = phonon40mModelManager.findInstalledModelFiles()
        if (files == null) {
            runSystemTtsLoop(book, startIdx)
            return
        }
        val engine = runCatching {
            kokoroMutex.withLock {
                withContext(Dispatchers.IO) {
                    val e = phonon40mEngine ?: run {
                        // Free the other large engines first.
                        chatterboxEngine?.release(); chatterboxEngine = null; loadedChatterboxRoot = null
                        Phonon40mEngine(files).also { phonon40mEngine = it }
                    }
                    e.selectVoice(voice.code)
                    e
                }
            }
        }.getOrElse { err ->
            if (err is kotlinx.coroutines.CancellationException) throw err
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = "Could not load Phonon 40M (${err.message ?: err::class.java.simpleName})."
            )
            ReaderPlaybackService.stop(context)
            return
        }
        runPipelinedLoop(book, startIdx, timeStretch = true, label = { label }) { text ->
            kokoroMutex.withLock {
                withContext(Dispatchers.Default) { Pcm(engine.synthesize(text), Phonon40mEngine.SAMPLE_RATE) }
            }
        }
    }

    private class Pcm(val samples: FloatArray, val sampleRate: Int)

    @Volatile private var realtimeFactor: Double? = null

    /** One synthesis call: sentences [first]..[last], spoken together. */
    private class SpeechUnit(val first: Int, val last: Int, val text: String, val lengths: IntArray)

    /**
     * Groups short sentences so they're synthesized in one call and sound connected ("No. Not yet.
     * Wait." read as a phrase rather than three isolated clips). Only consecutive sentences in the
     * same paragraph and page are grouped; a sentence joins if it or the group so far is short,
     * the total stays under the engine's maxChars, with at most maxSentences (see groupLimitsFor).
     */
    private fun buildUnit(book: ParsedBook, first: Int, limits: GroupLimits): SpeechUnit {
        val s0 = book.allSentences[first]
        var last = first
        var len = s0.text.trim().length
        while (last + 1 < book.allSentences.size && last - first + 1 < limits.maxSentences) {
            val next = book.allSentences[last + 1]
            if (next.paragraphIndex != s0.paragraphIndex || next.pageIndex != s0.pageIndex) break
            val nextLen = next.text.trim().length
            val short = nextLen <= limits.shortChars || len <= limits.shortChars
            if (!short || len + 1 + nextLen > limits.maxChars) break
            len += 1 + nextLen
            last++
        }
        val parts = (first..last).map { book.allSentences[it].text.trim() }
        val spoken = parts.mapIndexed { i, part ->
            // A plain full stop inside the group becomes ';' so Kokoro reads the group as one
            // phrase. Questions, exclamations, ellipses and quoted endings are left alone.
            if (limits.softenInnerStops && i < parts.lastIndex && part.endsWith(".") && !part.endsWith("..")) {
                part.dropLast(1) + ";"
            } else {
                part
            }
        }
        return SpeechUnit(first, last, spoken.joinToString(" "), IntArray(parts.size) { parts[it].length.coerceAtLeast(1) })
    }

    private fun showSentence(book: ParsedBook, idx: Int, label: String) {
        val sentence = book.allSentences[idx]
        _playbackState.value = _playbackState.value.copy(
            currentSentenceIndex = idx,
            currentPageIndex = sentence.pageIndex,
            activeEngineLabel = label
        )
        onProgressChanged(sentence.pageIndex, idx)
        ReaderPlaybackService.update(context, book.title, sentence.pageIndex + 1, book.totalPages)
    }

    /**
     * Read-ahead playback used by all neural engines: a producer synthesizes up to AHEAD_BUFFER
     * units ahead (short sentences grouped, see buildUnit) while the consumer streams them
     * gaplessly. Inside a group, the highlight advances sentence by sentence, at points
     * estimated from each sentence's share of the text.
     */
    private suspend fun runPipelinedLoop(
        book: ParsedBook,
        startIdx: Int,
        timeStretch: Boolean,
        label: () -> String,
        synth: suspend (String) -> Pcm?
    ) {
        val limits = groupLimitsFor(currentPrefs.engineType)
        val buffer = Channel<Pair<SpeechUnit, Pcm?>>(capacity = AHEAD_BUFFER)
        val producer = scope.launch(Dispatchers.Default) {
            try {
                var i = startIdx
                while (isActive && i < book.allSentences.size) {
                    val unit = buildUnit(book, i, limits)
                    val t0 = System.nanoTime()
                    val pcm = synth(unit.text)
                    val secs = (System.nanoTime() - t0) / 1e9
                    if (pcm != null && pcm.samples.isNotEmpty() && secs > 0) {
                        // >1 means this engine makes audio faster than it plays (it can keep up).
                        realtimeFactor = (pcm.samples.size / pcm.sampleRate.toDouble()) / secs
                    }
                    buffer.send(unit to pcm)
                    i = unit.last + 1
                }
                buffer.close()
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                buffer.close(t)
            }
        }
        var idx = startIdx
        try {
            while (scope.isActive && idx < book.allSentences.size) {
                if (idx != startIdx && consumeRestart(idx)) return
                val liveLabel = label() + (realtimeFactor?.let { " · %.1f× real-time".format(it) } ?: "")
                showSentence(book, idx, liveLabel)

                var received = buffer.tryReceive()
                if (received.isFailure && !received.isClosed) {
                    _playbackState.value = _playbackState.value.copy(isSynthesizing = true)
                    received = buffer.receiveCatching()
                }
                if (received.isClosed) {
                    received.exceptionOrNull()?.let { throw it }
                    break
                }
                val (unit, pcm) = received.getOrThrow()
                _playbackState.value = _playbackState.value.copy(isSynthesizing = false)

                if (pcm != null && pcm.samples.isNotEmpty()) {
                    playFloatPcmBlocking(pcm.samples, pcm.sampleRate, timeStretch, unit.lengths) { k ->
                        // Called from the audio thread as playback crosses into sentence k of the group.
                        scope.launch { if (_playbackState.value.isPlaying) showSentence(book, unit.first + k, liveLabel) }
                    }
                }
                idx = unit.last + 1
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = "${label()} synthesis error: ${t.message ?: t::class.java.simpleName}"
            )
            ReaderPlaybackService.stop(context)
            return
        } finally {
            producer.cancel()
            buffer.cancel()
        }
        if (idx >= book.allSentences.size) {
            _playbackState.value = _playbackState.value.copy(isPlaying = false, isSynthesizing = false)
            ReaderPlaybackService.stop(context)
        }
    }

    /** Returns the reference WAV for a Chatterbox voice, unpacking bundled clips from assets on first use. */
    private fun resolveChatterboxVoiceFile(code: String): java.io.File {
        val files = chatterboxModelManager.findInstalledModelFiles()
            ?: throw IllegalStateException("Chatterbox Nano is not installed")
        if (code == ChatterboxVoices.DEFAULT_CODE) return java.io.File(files.defaultVoicePath)
        val dir = java.io.File(files.rootDir, "voices").apply { mkdirs() }
        if (CustomVoiceLibrary.isCustom(code)) {
            val folder = currentPrefs.chatterboxVoiceFolderUri
                ?: throw IllegalStateException("No voice sample folder selected")
            val sample = CustomVoiceLibrary.list(context, android.net.Uri.parse(folder)).firstOrNull { it.code == code }
                ?: throw IllegalStateException("Sample not found in the voice folder")
            val key = (code + "|" + sample.size).hashCode().toUInt().toString(16)
            val out = java.io.File(dir, "custom_$key.wav")
            if (!out.exists() || out.length() == 0L) {
                CustomVoiceLibrary.prepareWav(context, sample.uri, out)
            }
            return out
        }
        val out = java.io.File(dir, "$code.wav")
        if (!out.exists() || out.length() == 0L) {
            val tmp = java.io.File(dir, "$code.wav.tmp")
            context.assets.open("chatterbox_voices/$code.wav").use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
        }
        return out
    }

    private suspend fun runChatterboxLoop(book: ParsedBook, startIdx: Int) {
        val voiceCode = currentPrefs.chatterboxVoiceCode
        val voiceName = ChatterboxVoices.nameFor(voiceCode)
        val label = "Chatterbox Nano ($voiceName)"
        _playbackState.value = _playbackState.value.copy(
            isSynthesizing = true,
            activeEngineLabel = "$label — loading model…"
        )

        val engine = runCatching { ensureChatterboxLoaded() }.getOrElse { err ->
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = "Could not load Chatterbox Nano (${err.message ?: err::class.java.simpleName})."
            )
            ReaderPlaybackService.stop(context)
            return
        }
        if (engine == null) {
            runSystemTtsLoop(book, startIdx)
            return
        }

        val voiceOk = runCatching {
            val wav = withContext(Dispatchers.IO) { resolveChatterboxVoiceFile(voiceCode) }
            _playbackState.value = _playbackState.value.copy(activeEngineLabel = "$label — preparing voice…")
            kokoroMutex.withLock {
                withContext(Dispatchers.Default) { engine.selectVoice(voiceCode, wav) }
            }
        }
        voiceOk.exceptionOrNull()?.let { err ->
            if (err is kotlinx.coroutines.CancellationException) throw err
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = "Could not load Chatterbox voice $voiceName (${err.message ?: err::class.java.simpleName})."
            )
            ReaderPlaybackService.stop(context)
            return
        }

        runPipelinedLoop(book, startIdx, timeStretch = true, label = { label }) { text ->
            kokoroMutex.withLock {
                withContext(Dispatchers.Default) { Pcm(engine.synthesize(text), ChatterboxEngine.SAMPLE_RATE) }
            }
        }
    }

    /** Removes the media notification (e.g. when the book is closed). */
    fun dismissNotification() {
        ReaderPlaybackService.dismiss(context)
    }

    fun release() {
        stop()
        PlaybackRemote.handler = null
        ReaderPlaybackService.dismiss(context)
        scope.cancel()
        runCatching { systemTts?.shutdown() }
        // The read-ahead may be inside a native synthesis call right now (it can't be interrupted).
        // Freeing an engine under it crashes the app, so wait for the engine lock (held for the
        // whole of every synthesis call) on a background thread, then free everything.
        val kokoro = kokoroTts; kokoroTts = null
        val supertonic = supertonicTts; supertonicTts = null
        val phonon = phononEngine; phononEngine = null
        val chatterbox = chatterboxEngine; chatterboxEngine = null
        val phonon40m = phonon40mEngine; phonon40mEngine = null
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            kokoroMutex.withLock {
                runCatching { kokoro?.release() }
                runCatching { supertonic?.release() }
                runCatching { phonon?.release() }
                runCatching { chatterbox?.release() }
                runCatching { phonon40m?.release() }
            }
            runCatching { audioDispatcher.close() }
        }
    }
}
