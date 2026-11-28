package com.voicebook.reader.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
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

    fun updatePreferences(prefs: ReaderPreferences) {
        currentPrefs = prefs
        activeAudioTrack?.setVolume(prefs.volume.coerceIn(0f, 1f))
        systemTts?.setSpeechRate(prefs.speechSpeed.coerceIn(0.5f, 2.0f))
    }

    fun setManualCursor(pageIndex: Int, sentenceIndex: Int? = null) {
        val book = currentBook ?: return
        val safePage = pageIndex.coerceIn(0, (book.totalPages - 1).coerceAtLeast(0))
        val resolvedSentence = sentenceIndex
            ?: book.pages.getOrNull(safePage)?.paragraphs?.firstOrNull()?.sentences?.firstOrNull()?.index
            ?: 0

        val wasPlaying = _playbackState.value.isPlaying
        pause()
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

        playbackJob = scope.launch {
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

        // Synthesis runs ahead of playback in its own coroutine and keeps up to
        // AHEAD_BUFFER sentences ready, so short sentences "bank" time for long ones
        // instead of the engine sitting idle after preparing just one sentence.
        val buffer = Channel<Pair<Int, GeneratedAudio?>>(capacity = AHEAD_BUFFER)
        val producer = scope.launch(Dispatchers.Default) {
            try {
                var i = startIdx
                while (isActive && i < book.allSentences.size) {
                    buffer.send(i to synthesizeSentence(tts, book.allSentences[i].text, isSupertonic))
                    i++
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
                val sentence = book.allSentences[idx]
                val liveLabel = if (isSupertonic) {
                    "Supertonic AI (${SupertonicVoices.findBySpeakerId(currentPrefs.supertonicSpeakerId).name})"
                } else {
                    "Kokoro-82M AI (${KokoroVoices.findBySpeakerId(currentPrefs.kokoroSpeakerId).name})"
                }
                _playbackState.value = _playbackState.value.copy(
                    currentSentenceIndex = idx,
                    currentPageIndex = sentence.pageIndex,
                    activeEngineLabel = liveLabel
                )
                onProgressChanged(sentence.pageIndex, idx)
                ReaderPlaybackService.update(context, book.title, sentence.pageIndex + 1, book.totalPages)

                var received = buffer.tryReceive()
                if (received.isFailure && !received.isClosed) {
                    // Nothing ready yet: show the spinner while we wait for the engine.
                    _playbackState.value = _playbackState.value.copy(isSynthesizing = true)
                    received = buffer.receiveCatching()
                }
                if (received.isClosed) {
                    received.exceptionOrNull()?.let { throw it }
                    break
                }
                val (_, currentAudio) = received.getOrThrow()
                _playbackState.value = _playbackState.value.copy(isSynthesizing = false)

                if (currentAudio != null && currentAudio.samples.isNotEmpty()) {
                    playFloatPcmBlocking(currentAudio.samples, currentAudio.sampleRate)
                }

                idx++
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = "TTS synthesis error: ${t.message ?: t::class.java.simpleName}"
            )
            ReaderPlaybackService.stop(context)
            return
        } finally {
            producer.cancel()
            buffer.cancel()
            stopAudioTrackAndSystemTts()
        }

        if (idx >= book.allSentences.size) {
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false
            )
            ReaderPlaybackService.stop(context)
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

    private suspend fun playFloatPcmBlocking(samples: FloatArray, sampleRate: Int) {
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT
            ).coerceAtLeast(8192)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            activeAudioTrack = track
            track.setVolume(currentPrefs.volume.coerceIn(0f, 1f))
            track.play()

            try {
                var offset = 0
                val chunkSize = 2048
                while (isActive && offset < samples.size) {
                    val count = minOf(chunkSize, samples.size - offset)
                    val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                }
                if (isActive) {
                    track.stop()
                }
            } finally {
                if (activeAudioTrack === track) {
                    activeAudioTrack = null
                }
                runCatching {
                    track.pause()
                    track.flush()
                    track.release()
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

    private fun stopAudioTrackAndSystemTts() {
        pendingUtteranceSignal?.cancel()
        pendingUtteranceSignal = null
        runCatching { systemTts?.stop() }
        activeAudioTrack?.let { track ->
            runCatching {
                track.pause()
                track.flush()
                track.release()
            }
        }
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

        var nextPrefetch: Deferred<FloatArray>? = null
        var idx = startIdx
        try {
            while (scope.isActive && idx < book.allSentences.size) {
                val sentence = book.allSentences[idx]
                val liveVoiceName = PhononVoices.findByCode(currentPrefs.phononVoiceCode).name
                _playbackState.value = _playbackState.value.copy(
                    currentSentenceIndex = idx,
                    currentPageIndex = sentence.pageIndex,
                    activeEngineLabel = "Phonon 31M ($liveVoiceName)"
                )
                onProgressChanged(sentence.pageIndex, idx)
                ReaderPlaybackService.update(context, book.title, sentence.pageIndex + 1, book.totalPages)

                val samples = if (nextPrefetch != null) {
                    _playbackState.value = _playbackState.value.copy(isSynthesizing = false)
                    nextPrefetch.await()
                } else {
                    _playbackState.value = _playbackState.value.copy(isSynthesizing = true)
                    kokoroMutex.withLock {
                        withContext(Dispatchers.Default) {
                            engine.synthesize(sentence.text, voiceFile)
                        }
                    }
                }
                _playbackState.value = _playbackState.value.copy(isSynthesizing = false)

                val lookaheadIndex = idx + 1
                nextPrefetch = if (lookaheadIndex < book.allSentences.size) {
                    val nextText = book.allSentences[lookaheadIndex].text
                    scope.async(Dispatchers.Default) {
                        kokoroMutex.withLock {
                            engine.synthesize(nextText, voiceFile)
                        }
                    }
                } else {
                    null
                }

                if (samples.isNotEmpty()) {
                    playFloatPcmBlocking(samples, PhononEngine.SAMPLE_RATE)
                }
                idx++
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = "Phonon 31M synthesis error: ${t.message ?: t::class.java.simpleName}"
            )
            ReaderPlaybackService.stop(context)
            return
        } finally {
            nextPrefetch?.cancel()
            stopAudioTrackAndSystemTts()
        }

        if (idx >= book.allSentences.size) {
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false
            )
            ReaderPlaybackService.stop(context)
        }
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
        runPipelinedLoop(book, startIdx, label, Phonon40mEngine.SAMPLE_RATE) { text -> engine.synthesize(text) }
    }

    /**
     * Generic read-ahead playback: a producer synthesizes up to AHEAD_BUFFER sentences ahead
     * (one at a time, under the shared engine mutex) while the consumer plays them in order.
     */
    private suspend fun runPipelinedLoop(
        book: ParsedBook,
        startIdx: Int,
        label: String,
        sampleRate: Int,
        synth: (String) -> FloatArray
    ) {
        val buffer = Channel<FloatArray>(capacity = AHEAD_BUFFER)
        val producer = scope.launch(Dispatchers.Default) {
            try {
                var i = startIdx
                while (isActive && i < book.allSentences.size) {
                    val text = book.allSentences[i].text
                    buffer.send(kokoroMutex.withLock { synth(text) })
                    i++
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
                val sentence = book.allSentences[idx]
                _playbackState.value = _playbackState.value.copy(
                    currentSentenceIndex = idx,
                    currentPageIndex = sentence.pageIndex,
                    activeEngineLabel = label
                )
                onProgressChanged(sentence.pageIndex, idx)
                ReaderPlaybackService.update(context, book.title, sentence.pageIndex + 1, book.totalPages)

                var received = buffer.tryReceive()
                if (received.isFailure && !received.isClosed) {
                    _playbackState.value = _playbackState.value.copy(isSynthesizing = true)
                    received = buffer.receiveCatching()
                }
                if (received.isClosed) {
                    received.exceptionOrNull()?.let { throw it }
                    break
                }
                val samples = received.getOrThrow()
                _playbackState.value = _playbackState.value.copy(isSynthesizing = false)
                if (samples.isNotEmpty()) playFloatPcmBlocking(samples, sampleRate)
                idx++
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = "$label synthesis error: ${t.message ?: t::class.java.simpleName}"
            )
            ReaderPlaybackService.stop(context)
            return
        } finally {
            producer.cancel()
            buffer.cancel()
            stopAudioTrackAndSystemTts()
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
        val voice = ChatterboxVoices.findByCode(currentPrefs.chatterboxVoiceCode)
        val label = "Chatterbox Nano (${voice.name})"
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
            val wav = withContext(Dispatchers.IO) { resolveChatterboxVoiceFile(voice.code) }
            _playbackState.value = _playbackState.value.copy(activeEngineLabel = "$label — preparing voice…")
            kokoroMutex.withLock {
                withContext(Dispatchers.Default) { engine.selectVoice(voice.code, wav) }
            }
        }
        voiceOk.exceptionOrNull()?.let { err ->
            if (err is kotlinx.coroutines.CancellationException) throw err
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = "Could not load Chatterbox voice ${voice.name} (${err.message ?: err::class.java.simpleName})."
            )
            ReaderPlaybackService.stop(context)
            return
        }

        val buffer = Channel<FloatArray>(capacity = AHEAD_BUFFER)
        val producer = scope.launch(Dispatchers.Default) {
            try {
                var i = startIdx
                while (isActive && i < book.allSentences.size) {
                    val text = book.allSentences[i].text
                    buffer.send(kokoroMutex.withLock { engine.synthesize(text) })
                    i++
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
                val sentence = book.allSentences[idx]
                _playbackState.value = _playbackState.value.copy(
                    currentSentenceIndex = idx,
                    currentPageIndex = sentence.pageIndex,
                    activeEngineLabel = label
                )
                onProgressChanged(sentence.pageIndex, idx)
                ReaderPlaybackService.update(context, book.title, sentence.pageIndex + 1, book.totalPages)

                var received = buffer.tryReceive()
                if (received.isFailure && !received.isClosed) {
                    _playbackState.value = _playbackState.value.copy(isSynthesizing = true)
                    received = buffer.receiveCatching()
                }
                if (received.isClosed) {
                    received.exceptionOrNull()?.let { throw it }
                    break
                }
                val samples = received.getOrThrow()
                _playbackState.value = _playbackState.value.copy(isSynthesizing = false)

                if (samples.isNotEmpty()) {
                    playFloatPcmBlocking(samples, ChatterboxEngine.SAMPLE_RATE)
                }
                idx++
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false,
                errorMessage = "Chatterbox Nano synthesis error: ${t.message ?: t::class.java.simpleName}"
            )
            ReaderPlaybackService.stop(context)
            return
        } finally {
            producer.cancel()
            buffer.cancel()
            stopAudioTrackAndSystemTts()
        }

        if (idx >= book.allSentences.size) {
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false,
                isSynthesizing = false
            )
            ReaderPlaybackService.stop(context)
        }
    }

    fun release() {
        stop()
        scope.cancel()
        runCatching { kokoroTts?.release() }
        runCatching { supertonicTts?.release() }
        runCatching { phononEngine?.release() }
        runCatching { chatterboxEngine?.release() }
        runCatching { phonon40mEngine?.release() }
        runCatching { systemTts?.shutdown() }
    }
}
