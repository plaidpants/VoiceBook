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
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsPocketModelConfig
import com.k2fsa.sherpa.onnx.GenerationConfig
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
import kotlinx.coroutines.ensureActive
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
    // KittenTTS reads at most ~400 tokens per call; Piper is fast and copes with long text.
    TtsEngineType.KITTEN_TTS -> GroupLimits(shortChars = 60, maxChars = 200, maxSentences = 4)
    TtsEngineType.PIPER_LIBRITTS -> GroupLimits(shortChars = 80, maxChars = 300, maxSentences = 5)
    // Pocket keeps up on the S20 Ultra; it splits at . ! ? itself, so groups only save call overhead.
    TtsEngineType.POCKET_TTS -> GroupLimits(shortChars = 60, maxChars = 200, maxSentences = 4)
    TtsEngineType.SYSTEM_TTS -> GroupLimits(shortChars = 0, maxChars = 0, maxSentences = 1)
}

class TtsController(
    private val context: Context,
    private val modelManager: KokoroModelManager,
    private val supertonicModelManager: SupertonicModelManager,
    private val phononModelManager: PhononModelManager,
    private val chatterboxModelManager: ChatterboxModelManager,
    private val phonon40mModelManager: Phonon40mModelManager,
    private val extraModels: Map<ExtraModel, ExtraModelManager> = emptyMap(),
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
        PlaybackRemote.seekHandler = { ms -> seekInChapter(ms) }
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
                        // A sentence may be queued as several pieces (character voices): wait for the last.
                        val last = lastUtteranceId
                        if (last == null || utteranceId == last) pendingUtteranceSignal?.complete(Unit)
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

    /** Who speaks each sentence of the current book (set by the view model after analysis). */
    @Volatile private var dialoguePlan: com.voicebook.reader.parser.DialogueAnalyzer.Plan? = null

    /** Where each scene takes place, for the room acoustics (null = not analysed yet). */
    @Volatile private var spacePlan: com.voicebook.reader.parser.SpaceDetector.Result? = null
    private val roomAcoustics = RoomAcoustics()
    @Volatile private var roomAcousticsRinging = false

    fun setSpacePlan(plan: com.voicebook.reader.parser.SpaceDetector.Result?) {
        spacePlan = plan
    }

    /** Adds the scene's room sound to the speech when room acoustics are on (takes effect at once). */
    private fun applyRoom(audio: FloatArray, sampleRate: Int, firstSentence: Int): FloatArray {
        val prefs = currentPrefs
        val space = if (prefs.roomAcoustics && firstSentence >= 0) spacePlan?.at(firstSentence) else null
        val out = runCatching { roomAcoustics.process(audio, sampleRate, space, prefs.roomAcousticsStrength) }.getOrDefault(audio)
        // keep processing for a few seconds after switching off so the last room rings out
        roomAcousticsRinging = prefs.roomAcoustics || out !== audio
        return out
    }

    fun setDialoguePlan(plan: com.voicebook.reader.parser.DialogueAnalyzer.Plan?) {
        dialoguePlan = plan
        if (_playbackState.value.isPlaying && currentPrefs.characterVoices &&
            (currentPrefs.engineType == TtsEngineType.KOKORO_AI || CastVoices.supports(currentPrefs.engineType))
        ) restartPending = true
    }

    /** charPrefix[i] = characters before sentence i (for time estimates on the notification bar). */
    private var charPrefix = LongArray(1)

    /** Estimated narration rate: ~14 characters/second at 1.0x (typical audiobook pace). */
    private fun charsPerSecond(): Double = 14.0 * currentPrefs.speechSpeed.coerceIn(0.5f, 2.0f)

    private fun chapterBounds(book: ParsedBook, idx: Int): Pair<Int, Int> {
        val ch = book.allSentences.getOrNull(idx)?.chapterIndex ?: 0
        val start = book.chapters.getOrNull(ch)?.startSentenceIndex ?: 0
        val end = book.chapters.getOrNull(ch + 1)?.startSentenceIndex ?: book.totalSentences
        return start to end.coerceAtLeast(start + 1)
    }

    private fun chapterProgress(book: ParsedBook, idx: Int): ChapterProgress? {
        if (charPrefix.size != book.totalSentences + 1 || book.totalSentences == 0) return null
        val (start, end) = chapterBounds(book, idx)
        val cps = charsPerSecond()
        val ch = book.allSentences.getOrNull(idx)?.chapterIndex ?: 0
        return ChapterProgress(
            chapterTitle = book.chapters.getOrNull(ch)?.title ?: "",
            positionMs = ((charPrefix[idx] - charPrefix[start]) * 1000 / cps).toLong(),
            durationMs = ((charPrefix[end] - charPrefix[start]) * 1000 / cps).toLong()
        )
    }

    /** Dragging the notification bar: jump to the sentence at that point of the chapter. */
    private fun seekInChapter(positionMs: Long) {
        val book = currentBook ?: return
        if (charPrefix.size != book.totalSentences + 1) return
        val (start, end) = chapterBounds(book, _playbackState.value.currentSentenceIndex)
        val targetChars = charPrefix[start] + (positionMs / 1000.0 * charsPerSecond()).toLong()
        var idx = start
        while (idx + 1 < end && charPrefix[idx + 1] <= targetChars) idx++
        setManualCursor(book.allSentences[idx].pageIndex, idx)
    }

    fun attachBook(book: ParsedBook, initialPageIndex: Int, initialSentenceIndex: Int) {
        stop()
        currentBook = book
        charPrefix = LongArray(book.totalSentences + 1).also { p ->
            for (i in book.allSentences.indices) p[i + 1] = p[i] + book.allSentences[i].text.length + 1
        }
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

    private fun castVoicesChanged(old: ReaderPreferences, new: ReaderPreferences) =
        old.characterVoices != new.characterVoices || old.engineDialogueVoices != new.engineDialogueVoices ||
            old.engineCastOverrides != new.engineCastOverrides || old.castSeeds != new.castSeeds

    private fun needsRestart(old: ReaderPreferences, new: ReaderPreferences): Boolean {
        if (old.engineType != new.engineType) return true
        return when (new.engineType) {
            // These two bake speed into the audio they pre-synthesize, so speed counts too.
            TtsEngineType.KOKORO_AI -> old.kokoroSpeakerId != new.kokoroSpeakerId || old.speechSpeed != new.speechSpeed ||
                old.characterVoices != new.characterVoices || old.dialogueMaleSid != new.dialogueMaleSid ||
                old.dialogueFemaleSid != new.dialogueFemaleSid || old.dialogueOtherSid != new.dialogueOtherSid ||
                old.castOverrides != new.castOverrides || old.castSeeds != new.castSeeds
            TtsEngineType.SUPERTONIC_AI -> old.supertonicSpeakerId != new.supertonicSpeakerId || old.speechSpeed != new.speechSpeed ||
                castVoicesChanged(old, new)
            TtsEngineType.PHONON_31M, TtsEngineType.PHONON_40M -> old.phononVoiceCode != new.phononVoiceCode ||
                castVoicesChanged(old, new)
            TtsEngineType.CHATTERBOX_NANO -> old.chatterboxVoiceCode != new.chatterboxVoiceCode
            TtsEngineType.KITTEN_TTS -> old.kittenModel != new.kittenModel || old.kittenSpeakerId != new.kittenSpeakerId ||
                old.speechSpeed != new.speechSpeed || castVoicesChanged(old, new)
            TtsEngineType.PIPER_LIBRITTS -> old.piperSpeakerId != new.piperSpeakerId || old.speechSpeed != new.speechSpeed ||
                castVoicesChanged(old, new)
            TtsEngineType.POCKET_TTS -> old.pocketVoiceCode != new.pocketVoiceCode
            TtsEngineType.SYSTEM_TTS -> old.systemVoiceName != new.systemVoiceName ||
                old.characterVoices != new.characterVoices ||
                old.systemDialogueMaleVoice != new.systemDialogueMaleVoice ||
                old.systemDialogueFemaleVoice != new.systemDialogueFemaleVoice ||
                old.systemDialogueOtherVoice != new.systemDialogueOtherVoice ||
                old.systemCastOverrides != new.systemCastOverrides || old.castSeeds != new.castSeeds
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
        } else {
            ReaderPlaybackService.refreshPaused(
                context, book.title, safePage + 1, book.totalPages, chapterProgress(book, resolvedSentence)
            )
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
        ReaderPlaybackService.start(
            context, book.title, startSentence.pageIndex + 1, book.totalPages,
            chapterProgress(book, startIdx), progressRate()
        )

        realtimeFactor = null
        roomAcoustics.reset()
        previewJob?.cancel()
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
                TtsEngineType.KITTEN_TTS, TtsEngineType.PIPER_LIBRITTS, TtsEngineType.POCKET_TTS -> {
                    runExtraLoop(book, startIdx)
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
                // silenceScale 1: keep the model's own pauses (the 0.2 default squeezes every pause
                // longer than 0.2 s to a fifth, which runs sentences together and clips quiet sounds)
                val ttsConfig = OfflineTtsConfig(model = modelConfig, silenceScale = 1.0f)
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
                    voiceStyle = supertonicModelManager.mixedVoiceStylePath(files)
                )
                val modelConfig = OfflineTtsModelConfig(
                    supertonic = supertonicConfig,
                    numThreads = 4,
                    debug = false,
                    provider = "cpu"
                )
                // silenceScale 1: keep the model's own pauses (the 0.2 default squeezes every pause
                // longer than 0.2 s to a fifth, which runs sentences together and clips quiet sounds)
                val ttsConfig = OfflineTtsConfig(model = modelConfig, silenceScale = 1.0f)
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

        // A typed suspend lambda (an inline lambda inside if/else wouldn't be inferred as suspend).
        val castSynth: suspend (SpeechUnit) -> Pcm? = { unit -> synthesizeWithCast(tts, book, unit) }
        val supertonicCast: suspend (SpeechUnit) -> Pcm? = { unit ->
            synthesizeWithCastVoices(book, unit, TtsEngineType.SUPERTONIC_AI, nativeSpeed = true) { text, base, speedFactor ->
                synthesizeSentence(
                    tts, text, isSupertonic = true,
                    speakerIdOverride = base.toIntOrNull(),
                    speedOverride = currentPrefs.speechSpeed * speedFactor
                )?.let { Pcm(it.samples, it.sampleRate) }
            }
        }
        runPipelinedLoop(
            book, startIdx, timeStretch = false,
            label = {
                (if (isSupertonic) "Supertonic AI (${SupertonicVoices.findBySpeakerId(currentPrefs.supertonicSpeakerId).name})"
                else "Kokoro-82M AI (${KokoroVoices.findBySpeakerId(currentPrefs.kokoroSpeakerId).name})") +
                    if (currentPrefs.characterVoices) " + cast" else ""
            },
            unitSynth = if (isSupertonic) supertonicCast else castSynth
        ) { text ->
            synthesizeSentence(tts, text, isSupertonic)?.let { Pcm(it.samples, it.sampleRate) }
        }
    }

    /**
     * Character voices (Kokoro): speaks a unit piece by piece — narration in the narrator voice, each
     * quote in its speaker's voice — merging neighbouring pieces that share a voice. Returns null when
     * character voices don't apply, so the caller falls back to one voice.
     */
    private suspend fun synthesizeWithCast(tts: OfflineTts, book: ParsedBook, unit: SpeechUnit): Pcm? {
        val prefs = currentPrefs
        val plan = dialoguePlan ?: return null
        if (!prefs.characterVoices || plan.segments.size != book.totalSentences) return null
        val segments = (unit.first..unit.last).flatMap { plan.segments[it] }
        if (segments.none { it.dialogue }) return null
        val maxSid = (tts.numSpeakers() - 1).coerceAtLeast(0)
        val cast = VoiceCasting.castMap(plan, prefs, book.id, maxSid)
        val runs = ArrayList<Pair<Int, StringBuilder>>()
        for (seg in segments) {
            val sid = VoiceCasting.speakerIdFor(seg, prefs, cast).coerceIn(0, maxSid)
            if (runs.isNotEmpty() && runs.last().first == sid) runs.last().second.append(' ').append(seg.text)
            else runs.add(sid to StringBuilder(seg.text))
        }
        val parts = ArrayList<FloatArray>()
        var rate = 24_000
        for ((sid, text) in runs) {
            val audio = synthesizeSentence(tts, text.toString(), isSupertonic = false, speakerIdOverride = sid) ?: continue
            rate = audio.sampleRate
            // Tighten the joins between voices so "…," she said, "…" flows as one sentence.
            parts.add(StreamPlayer.trimSilence(audio.samples, rate, leadMs = 20, tailMs = 90))
        }
        if (parts.isEmpty()) return null
        val out = FloatArray(parts.sumOf { it.size })
        var off = 0
        for (p in parts) { p.copyInto(out, off); off += p.size }
        return Pcm(out, rate)
    }

    /**
     * Character voices for Supertonic and the Phonon engines (see [CastVoices]): like
     * [synthesizeWithCast], narration and each quote are spoken separately in their own voice.
     * [speak] makes audio for (text, base voice, speed factor). A "deeper"/"lighter" variant is the
     * base voice resampled; engines with their own speed control ([nativeSpeed]) speak it at
     * speed/pitch first so the pace doesn't change. Returns null when character voices don't apply.
     */
    private suspend fun synthesizeWithCastVoices(
        book: ParsedBook,
        unit: SpeechUnit,
        engine: TtsEngineType,
        nativeSpeed: Boolean,
        speak: suspend (text: String, baseVoice: String, speedFactor: Float) -> Pcm?
    ): Pcm? {
        val prefs = currentPrefs
        val plan = dialoguePlan ?: return null
        if (!prefs.characterVoices || plan.segments.size != book.totalSentences) return null
        val segments = (unit.first..unit.last).flatMap { plan.segments[it] }
        if (segments.none { it.dialogue }) return null
        val cast = CastVoices.castMap(plan, engine, prefs, book.id)
        val runs = ArrayList<Pair<String, StringBuilder>>()
        for (seg in segments) {
            val key = CastVoices.voiceFor(seg, engine, prefs, cast)
            if (runs.isNotEmpty() && runs.last().first == key) runs.last().second.append(' ').append(seg.text)
            else runs.add(key to StringBuilder(seg.text))
        }
        val parts = ArrayList<FloatArray>()
        var rate = 24_000
        for ((key, text) in runs) {
            val (base, variant) = CastVoices.split(key)
            val pcm = speak(text.toString(), base, if (nativeSpeed) 1f / variant.pitch else 1f) ?: continue
            rate = pcm.sampleRate
            val voiced = CastVoices.pitchShift(pcm.samples, variant.pitch)
            parts.add(StreamPlayer.trimSilence(voiced, rate, leadMs = 20, tailMs = 90))
        }
        if (parts.isEmpty()) return null
        val out = FloatArray(parts.sumOf { it.size })
        var off = 0
        for (p in parts) { p.copyInto(out, off); off += p.size }
        return Pcm(out, rate)
    }

    private suspend fun synthesizeSentence(
        tts: OfflineTts,
        text: String,
        isSupertonic: Boolean,
        speakerIdOverride: Int? = null,
        speedOverride: Float? = null
    ): GeneratedAudio? {
        return kokoroMutex.withLock {
            withContext(Dispatchers.Default) {
                val maxSid = (tts.numSpeakers() - 1).coerceAtLeast(0)
                val rawSid = speakerIdOverride
                    ?: if (isSupertonic) currentPrefs.supertonicSpeakerId else currentPrefs.kokoroSpeakerId
                val sid = rawSid.coerceIn(0, maxSid)
                val speed = (speedOverride ?: currentPrefs.speechSpeed).coerceIn(0.5f, 2.0f)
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
        firstSentence: Int = -1,
        pausesMs: IntArray? = null,
        onSentence: (Int) -> Unit = {}
    ) {
        val player = kotlin.coroutines.coroutineContext[StreamPlayer] ?: return
        val trimmed = StreamPlayer.trimSilence(samples, sampleRate)
        // Where each later sentence of a group starts, by its share of the characters.
        var marks: IntArray = if (sentenceLengths == null || sentenceLengths.size < 2) IntArray(0) else {
            val total = sentenceLengths.sum().toDouble()
            var acc = 0
            IntArray(sentenceLengths.size - 1) { k ->
                acc += sentenceLengths[k]
                (trimmed.size * (acc / total)).toInt()
            }
        }
        // Extra pauses between sentences (before the room effect, so its echo rings into them).
        var paused = trimmed
        if (pausesMs != null && pausesMs.any { it > 0 }) {
            val (a, m) = withContext(Dispatchers.Default) {
                SentencePauses.insert(trimmed, sampleRate, marks, IntArray(pausesMs.size) { pausesMs[it] * sampleRate / 1000 })
            }
            paused = a; marks = m
        }
        val audio = if (!currentPrefs.roomAcoustics && firstSentence >= 0 && !roomAcousticsRinging) paused
            else withContext(Dispatchers.Default) { applyRoom(paused, sampleRate, firstSentence) }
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
                SpeechEnvelope.onWrite(track, sampleRate, player.framesWritten, audio, offset, count)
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

    @Volatile private var lastUtteranceId: String? = null

    /**
     * Queues one sentence on the system engine. With character voices on, narration and each quote
     * are queued as separate pieces, each with its own voice and pitch (switching is free here).
     */
    private fun speakSystemSentence(engine: TextToSpeech, book: ParsedBook, idx: Int, params: Bundle) {
        val prefs = currentPrefs
        val plan = dialoguePlan
        val narrator = prefs.systemVoiceName?.let { n -> _systemVoices.value.firstOrNull { it.name == n } }
        val pieces: List<Pair<VoiceCasting.SystemVoice, String>> =
            if (prefs.characterVoices && plan != null && plan.segments.size == book.totalSentences &&
                plan.segments[idx].any { it.dialogue }
            ) {
                val ranks = VoiceCasting.characterRanks(plan)
                val runs = ArrayList<Pair<VoiceCasting.SystemVoice, StringBuilder>>()
                for (seg in plan.segments[idx]) {
                    val v = VoiceCasting.systemVoiceFor(seg, prefs, book.id, ranks)
                    if (runs.isNotEmpty() && runs.last().first == v) runs.last().second.append(' ').append(seg.text)
                    else runs.add(v to StringBuilder(seg.text))
                }
                runs.map { it.first to it.second.toString() }
            } else {
                listOf(VoiceCasting.SystemVoice(prefs.systemVoiceName, 1f) to book.allSentences[idx].text)
            }
        pieces.forEachIndexed { i, (voice, text) ->
            val v = voice.voiceName?.let { n -> _systemVoices.value.firstOrNull { it.name == n } } ?: narrator
            if (v != null) engine.voice = v
            engine.setPitch(voice.pitch)
            val id = "s_${idx}_$i"
            if (i == pieces.lastIndex) lastUtteranceId = id
            // Voice and pitch are captured per request, so pieces can be queued back to back.
            engine.speak(text, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, params, id)
        }
        engine.setPitch(1f)
        // The pause slider: a silent request after the sentence, which the wait then includes.
        val pause = pauseAfterMs(book, idx, sentencePauseMs(prefs), prefs.speechSpeed)
        if (pause > 0) {
            val id = "p_$idx"
            lastUtteranceId = id
            engine.playSilentUtterance(pause.toLong(), TextToSpeech.QUEUE_ADD, id)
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
                activeEngineLabel = "Android System TTS" + if (currentPrefs.characterVoices) " + cast" else ""
            )
            onProgressChanged(sentence.pageIndex, idx)
            ReaderPlaybackService.update(
                context, book.title, sentence.pageIndex + 1, book.totalPages,
                chapterProgress(book, idx), progressRate()
            )

            val signal = CompletableDeferred<Unit>()
            pendingUtteranceSignal = signal

            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, currentPrefs.volume.coerceIn(0f, 1f))
            }
            speakSystemSentence(engine, book, idx, params)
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

        val castSynth: suspend (SpeechUnit) -> Pcm? = { unit ->
            synthesizeWithCastVoices(book, unit, TtsEngineType.PHONON_31M, nativeSpeed = false) { text, base, _ ->
                // voices download on first use; if one can't be fetched, that line uses the narrator
                val file = runCatching { phononModelManager.ensureVoiceFile(base) }.getOrElse { voiceFile }
                kokoroMutex.withLock {
                    withContext(Dispatchers.Default) { Pcm(engine.synthesize(text, file), PhononEngine.SAMPLE_RATE) }
                }
            }
        }
        runPipelinedLoop(
            book, startIdx, timeStretch = true,
            label = { "Phonon 31M (${PhononVoices.findByCode(currentPrefs.phononVoiceCode).name})" + if (currentPrefs.characterVoices) " + cast" else "" },
            unitSynth = castSynth
        ) { text ->
            kokoroMutex.withLock {
                withContext(Dispatchers.Default) { Pcm(engine.synthesize(text, voiceFile), PhononEngine.SAMPLE_RATE) }
            }
        }
    }

    // ---- KittenTTS, Piper, Pocket TTS (all through sherpa-onnx) ----------------------------------

    private var extraTts: OfflineTts? = null
    private var loadedExtra: ExtraModel? = null
    private var previewJob: kotlinx.coroutines.Job? = null

    private fun extraModelFor(prefs: ReaderPreferences): ExtraModel? = when (prefs.engineType) {
        TtsEngineType.KITTEN_TTS -> if (prefs.kittenModel == "mini") ExtraModel.KITTEN_MINI else ExtraModel.KITTEN_NANO
        TtsEngineType.PIPER_LIBRITTS -> ExtraModel.PIPER_LIBRITTS
        TtsEngineType.POCKET_TTS -> ExtraModel.POCKET
        else -> null
    }

    private fun extraTitle(prefs: ReaderPreferences): String = when (prefs.engineType) {
        TtsEngineType.KITTEN_TTS -> "KittenTTS ${if (prefs.kittenModel == "mini") "mini" else "nano"} (${KittenVoices.find(prefs.kittenSpeakerId).name})"
        TtsEngineType.PIPER_LIBRITTS -> "Piper LibriTTS (${PiperVoices.find(prefs.piperSpeakerId).name})"
        TtsEngineType.POCKET_TTS -> "Pocket TTS (${ChatterboxVoices.nameFor(prefs.pocketVoiceCode)})"
        else -> prefs.engineType.label
    }

    private suspend fun ensureExtraLoaded(model: ExtraModel): OfflineTts? {
        val mgr = extraModels[model] ?: return null
        if (mgr.installedDir() == null) return null
        return kokoroMutex.withLock {
            if (extraTts != null && loadedExtra == model) return@withLock extraTts
            withContext(Dispatchers.IO) {
                releaseHeavyEngines()
                fun need(what: String, p: (String) -> Boolean) = mgr.file(p) ?: throw IllegalStateException("$what missing from ${model.title}")
                val espeak = mgr.dir("espeak-ng-data") ?: ""
                val modelConfig = when (model) {
                    ExtraModel.KITTEN_NANO, ExtraModel.KITTEN_MINI -> OfflineTtsModelConfig(
                        kitten = OfflineTtsKittenModelConfig(
                            model = need("model") { it.endsWith(".onnx") },
                            voices = need("voices.bin") { it == "voices.bin" },
                            tokens = need("tokens.txt") { it == "tokens.txt" },
                            dataDir = espeak
                        ),
                        numThreads = 4, debug = false, provider = "cpu"
                    )
                    ExtraModel.PIPER_LIBRITTS -> OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = need("model") { it.endsWith(".onnx") },
                            tokens = need("tokens.txt") { it == "tokens.txt" },
                            dataDir = espeak
                        ),
                        numThreads = 4, debug = false, provider = "cpu"
                    )
                    ExtraModel.POCKET -> OfflineTtsModelConfig(
                        pocket = OfflineTtsPocketModelConfig(
                            lmFlow = need("lm_flow") { it.startsWith("lm_flow") && it.endsWith(".onnx") },
                            lmMain = need("lm_main") { it.startsWith("lm_main") && it.endsWith(".onnx") },
                            encoder = need("encoder") { it.startsWith("encoder") && it.endsWith(".onnx") },
                            decoder = need("decoder") { it.startsWith("decoder") && it.endsWith(".onnx") },
                            textConditioner = need("text_conditioner") { it.startsWith("text_conditioner") && it.endsWith(".onnx") },
                            vocabJson = need("vocab.json") { it == "vocab.json" },
                            tokenScoresJson = need("token_scores.json") { it == "token_scores.json" }
                        ),
                        numThreads = 4, debug = false, provider = "cpu"
                    )
                }
                val instance = OfflineTts(assetManager = null, config = OfflineTtsConfig(model = modelConfig, silenceScale = 1.0f))
                extraTts = instance
                loadedExtra = model
                instance
            }
        }
    }

    /**
     * Switching engines mid-speech cancels the old session, but a cancelled coroutine still runs
     * until its next suspension point — and the new session may already have freed that model.
     * Calling into a freed sherpa-onnx engine is a native crash, so every call checks first (while
     * holding the engine lock, so nothing can free it in between).
     */
    private suspend fun ensureStillLoaded(tts: OfflineTts) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (tts !== extraTts) throw kotlinx.coroutines.CancellationException("engine was switched")
    }

    private suspend fun runExtraLoop(book: ParsedBook, startIdx: Int) {
        val prefs = currentPrefs
        val model = extraModelFor(prefs) ?: return runSystemTtsLoop(book, startIdx)
        val title = extraTitle(prefs)
        _playbackState.value = _playbackState.value.copy(isSynthesizing = true, activeEngineLabel = "$title — loading model…")
        val tts = runCatching { ensureExtraLoaded(model) }.getOrElse { err ->
            if (err is kotlinx.coroutines.CancellationException) throw err
            _playbackState.value = _playbackState.value.copy(
                isPlaying = false, isSynthesizing = false,
                errorMessage = "Could not load ${model.title} (${err.message ?: err::class.java.simpleName}). Try re-downloading it in Voice Settings."
            )
            ReaderPlaybackService.stop(context)
            return
        }
        if (tts == null) {
            val downloading = extraModels[model]?.state?.value is ExtraInstallState.Downloading
            _playbackState.value = _playbackState.value.copy(
                activeEngineLabel = "System TTS (${model.title} ${if (downloading) "is still installing — please wait" else "not installed yet"})"
            )
            runSystemTtsLoop(book, startIdx)
            return
        }
        val engine = prefs.engineType

        if (engine == TtsEngineType.POCKET_TTS) {
            val reference = runCatching { withContext(Dispatchers.IO) { loadPocketReference(prefs.pocketVoiceCode) } }.getOrElse { err ->
                _playbackState.value = _playbackState.value.copy(
                    isPlaying = false, isSynthesizing = false,
                    errorMessage = "Could not load the voice sample (${err.message ?: err::class.java.simpleName})."
                )
                ReaderPlaybackService.stop(context)
                return
            }
            // Pocket's own speed option isn't relied on: the track time-stretches, as for Phonon.
            runPipelinedLoop(book, startIdx, timeStretch = true, label = { extraTitle(currentPrefs) }) { text ->
                kokoroMutex.withLock {
                    ensureStillLoaded(tts)
                    withContext(Dispatchers.Default) {
                        val config = GenerationConfig(
                            // 1 = keep pauses as generated (the 0.2 default cuts quiet stretches out,
                            // which sounded rushed and left clicks between words and sentences)
                            silenceScale = 1.0f,
                            speed = 1.0f,
                            referenceAudio = reference,
                            referenceSampleRate = 24_000,
                            numSteps = 5,
                            extra = mapOf(
                                // don't split a sentence part-way (it restarts the voice mid-sentence)
                                "max_char_in_sentence" to "400",
                                // frames kept after the model says "done": more than ~2 adds
                                // speech-like babble after the last word (checked by transcribing)
                                "frames_after_eos" to "2",
                                "max_reference_audio_len" to "10"
                            )
                        )
                        val audio = tts.generateWithConfig(text, config)
                        Pcm(audio.samples, audio.sampleRate)
                    }
                }
            }
            return
        }

        val maxSid = kokoroMutex.withLock { ensureStillLoaded(tts); (tts.numSpeakers() - 1).coerceAtLeast(0) }
        suspend fun say(text: String, sid: Int, speed: Float): Pcm = kokoroMutex.withLock {
            ensureStillLoaded(tts)
            withContext(Dispatchers.Default) {
                val audio = tts.generate(text = text, sid = sid.coerceIn(0, maxSid), speed = speed.coerceIn(0.5f, 2.0f))
                Pcm(audio.samples, audio.sampleRate)
            }
        }
        val castSynth: suspend (SpeechUnit) -> Pcm? = { unit ->
            synthesizeWithCastVoices(book, unit, engine, nativeSpeed = true) { text, base, speedFactor ->
                say(text, base.toIntOrNull() ?: 0, currentPrefs.speechSpeed * speedFactor)
            }
        }
        val narratorSid = (if (engine == TtsEngineType.KITTEN_TTS) prefs.kittenSpeakerId else prefs.piperSpeakerId)
        runPipelinedLoop(
            book, startIdx, timeStretch = false,
            label = { extraTitle(currentPrefs) + if (currentPrefs.characterVoices) " + cast" else "" },
            unitSynth = castSynth
        ) { text -> say(text, narratorSid, currentPrefs.speechSpeed) }
    }

    /** A voice sample for Pocket TTS to clone: built-in (shared with Chatterbox) or from your folder. */
    private fun loadPocketReference(code: String): FloatArray {
        val modelDir = extraModels[ExtraModel.POCKET]?.installedDir() ?: throw IllegalStateException("Pocket TTS is not installed")
        val dir = java.io.File(modelDir, "voices").apply { mkdirs() }
        val file = when {
            code == ChatterboxVoices.DEFAULT_CODE ->
                java.io.File(modelDir, "test_wavs/bria.wav").takeIf { it.exists() }
                    ?: modelDir.walkTopDown().first { it.extension == "wav" }
            CustomVoiceLibrary.isCustom(code) -> {
                val folder = currentPrefs.chatterboxVoiceFolderUri ?: throw IllegalStateException("No voice sample folder selected")
                val sample = CustomVoiceLibrary.list(context, android.net.Uri.parse(folder)).firstOrNull { it.code == code }
                    ?: throw IllegalStateException("Sample not found in the voice folder")
                val key = (code + "|" + sample.size).hashCode().toUInt().toString(16)
                java.io.File(dir, "custom_$key.wav").also {
                    if (!it.exists() || it.length() == 0L) CustomVoiceLibrary.prepareWav(context, sample.uri, it)
                }
            }
            else -> java.io.File(dir, "$code.wav").also { out ->
                if (!out.exists() || out.length() == 0L) {
                    context.assets.open("chatterbox_voices/$code.wav").use { input -> out.outputStream().use { input.copyTo(it) } }
                }
            }
        }
        return cleanReference(readWavMono24k(file, maxSeconds = 30f))
    }

    /**
     * Pocket uses at most 10 s of the sample and cuts it off wherever that falls. A sample that
     * ends mid-speech makes the model carry on from it — a stray "and" or "a" at the start of
     * sentences (checked by transcribing test output: 5 stray words in 18 lines with a hard cut,
     * none with this). So: drop leading / trailing silence, end at the quietest moment between
     * 6 and 9.5 s, fade the edges, then add half a second of silence so the sample clearly ends.
     */
    private fun cleanReference(x: FloatArray): FloatArray {
        val rate = 24_000
        val trimmed = StreamPlayer.trimSilence(x, rate, leadMs = 20, tailMs = 60)
        var out = trimmed
        if (trimmed.size > rate * 19 / 2) {
            val frame = rate / 50                       // 20 ms
            var best = rate * 19 / 2
            var bestE = Double.MAX_VALUE
            var p = rate * 6
            while (p + frame <= rate * 19 / 2) {
                var e = 0.0
                for (i in p until p + frame) e += trimmed[i] * trimmed[i]
                if (e < bestE) { bestE = e; best = p + frame / 2 }
                p += frame / 2
            }
            out = trimmed.copyOf(best)
        }
        val fade = rate / 100                           // 10 ms
        for (i in 0 until minOf(fade, out.size / 2)) {
            val g = i.toFloat() / fade
            out[i] *= g
            out[out.size - 1 - i] *= g
        }
        return out.copyOf(out.size + rate / 2)          // + 0.5 s of silence
    }

    /** 16-bit PCM WAV -> mono float at 24 kHz (linear resampling), at most [maxSeconds] long. */
    private fun readWavMono24k(file: java.io.File, maxSeconds: Float): FloatArray {
        val bytes = file.readBytes()
        val bb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        require(bytes.size > 44 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") { "not a WAV file" }
        var pos = 12
        var channels = 1; var rate = 24_000; var bits = 16
        var dataStart = -1; var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val len = bb.getInt(pos + 4)
            if (id == "fmt ") {
                channels = bb.getShort(pos + 10).toInt()
                rate = bb.getInt(pos + 12)
                bits = bb.getShort(pos + 22).toInt()
            } else if (id == "data") {
                dataStart = pos + 8
                dataLen = minOf(len, bytes.size - dataStart)
                break
            }
            pos += 8 + len + (len and 1)
        }
        require(dataStart > 0 && bits == 16) { "only 16-bit PCM WAV samples are supported" }
        val frames = dataLen / (2 * channels)
        val mono = FloatArray(frames) { f ->
            var s = 0f
            for (c in 0 until channels) s += bb.getShort(dataStart + (f * channels + c) * 2) / 32768f
            s / channels
        }
        val resampled = if (rate == 24_000) mono else {
            val n = (mono.size.toLong() * 24_000 / rate).toInt()
            FloatArray(n) { i ->
                val p = i.toDouble() * rate / 24_000
                val k = p.toInt().coerceAtMost(mono.size - 1)
                val t = (p - k).toFloat()
                mono[k] * (1 - t) + mono[(k + 1).coerceAtMost(mono.size - 1)] * t
            }
        }
        val max = (24_000 * maxSeconds).toInt()
        return if (resampled.size > max) resampled.copyOf(max) else resampled
    }

    /** Plays a short sample of one KittenTTS / Piper voice (only while not reading). */
    fun previewVoice(speakerId: Int) {
        if (_playbackState.value.isPlaying) return
        val model = extraModelFor(currentPrefs)?.takeIf { it != ExtraModel.POCKET } ?: return
        previewJob?.cancel()
        val player = StreamPlayer()
        previewJob = scope.launch(player) {
            try {
                val tts = ensureExtraLoaded(model) ?: return@launch
                val audio = kokoroMutex.withLock {
                    ensureStillLoaded(tts)
                    withContext(Dispatchers.Default) {
                        tts.generate(text = PREVIEW_TEXT, sid = speakerId.coerceIn(0, (tts.numSpeakers() - 1).coerceAtLeast(0)), speed = currentPrefs.speechSpeed)
                    }
                }
                playFloatPcmBlocking(audio.samples, audio.sampleRate)
                player.drain(1f)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                android.util.Log.w("TtsController", "Voice preview failed", t)
            } finally {
                player.release()
            }
        }
    }

    private val PREVIEW_TEXT = "Hello. This is how I would sound reading your book."

    /** Chatterbox (~600 MB) and Phonon 40M stay loaded otherwise; free them when switching away. */
    private fun releaseHeavyEngines() {
        chatterboxEngine?.release(); chatterboxEngine = null; loadedChatterboxRoot = null
        phonon40mEngine?.release(); phonon40mEngine = null
        extraTts?.release(); extraTts = null; loadedExtra = null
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

    /** As [ensureStillLoaded], for Phonon 40M (freed when another heavy engine loads). */
    private suspend fun ensurePhonon40mLoaded(engine: Phonon40mEngine) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (engine !== phonon40mEngine) throw kotlinx.coroutines.CancellationException("engine was switched")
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
        val castSynth: suspend (SpeechUnit) -> Pcm? = { unit ->
            synthesizeWithCastVoices(book, unit, TtsEngineType.PHONON_40M, nativeSpeed = false) { text, base, _ ->
                kokoroMutex.withLock {
                    ensurePhonon40mLoaded(engine)
                    withContext(Dispatchers.Default) {
                        engine.selectVoice(base)
                        Pcm(engine.synthesize(text), Phonon40mEngine.SAMPLE_RATE)
                    }
                }
            }
        }
        runPipelinedLoop(
            book, startIdx, timeStretch = true,
            label = { label + if (currentPrefs.characterVoices) " + cast" else "" },
            unitSynth = castSynth
        ) { text ->
            kokoroMutex.withLock {
                ensurePhonon40mLoaded(engine)
                withContext(Dispatchers.Default) {
                    engine.selectVoice(voice.code)      // a character may have been speaking
                    Pcm(engine.synthesize(text), Phonon40mEngine.SAMPLE_RATE)
                }
            }
        }
    }

    private class Pcm(val samples: FloatArray, val sampleRate: Int)

    /** The pause slider for the engine in use, in ms at 1x. */
    private fun sentencePauseMs(prefs: ReaderPreferences): Int = prefs.sentencePauseMs[prefs.engineType.name] ?: 0

    /** Pause after a sentence: longer before a new paragraph, and shorter at faster speeds. */
    private fun pauseAfterMs(book: ParsedBook, sentence: Int, base: Int, speed: Float): Int {
        val next = book.allSentences.getOrNull(sentence + 1) ?: return 0
        val newParagraph = next.paragraphIndex != book.allSentences[sentence].paragraphIndex
        return ((base * if (newParagraph) 1.8f else 1f) / speed.coerceIn(0.5f, 2f)).toInt()
    }

    /**
     * Pauses for each sentence of [unit] (the last one is played after the unit). Engines whose
     * track is time-stretched get the 1x length: the stretch shortens it with the speech.
     */
    private fun sentencePausesFor(book: ParsedBook, unit: SpeechUnit, timeStretch: Boolean): IntArray? {
        val prefs = currentPrefs
        val base = sentencePauseMs(prefs)
        if (base <= 0) return null
        val speed = if (timeStretch) 1f else prefs.speechSpeed
        return IntArray(unit.last - unit.first + 1) { k -> pauseAfterMs(book, unit.first + k, base, speed) }
    }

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
        ReaderPlaybackService.update(
            context, book.title, sentence.pageIndex + 1, book.totalPages,
            chapterProgress(book, idx), progressRate()
        )
    }

    /** Positions/durations are already scaled by the speech speed, so the bar runs at real time. */
    private fun progressRate(): Float = 1f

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
        unitSynth: (suspend (SpeechUnit) -> Pcm?)? = null,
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
                    val pcm = unitSynth?.invoke(unit) ?: synth(unit.text)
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
                    playFloatPcmBlocking(pcm.samples, pcm.sampleRate, timeStretch, unit.lengths, unit.first, sentencePausesFor(book, unit, timeStretch)) { k ->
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
        PlaybackRemote.seekHandler = null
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
        val extra = extraTts; extraTts = null
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            kokoroMutex.withLock {
                runCatching { kokoro?.release() }
                runCatching { supertonic?.release() }
                runCatching { phonon?.release() }
                runCatching { chatterbox?.release() }
                runCatching { phonon40m?.release() }
                runCatching { extra?.release() }
            }
            runCatching { audioDispatcher.close() }
        }
    }
}
