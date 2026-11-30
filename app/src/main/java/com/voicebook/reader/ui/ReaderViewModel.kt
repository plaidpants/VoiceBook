package com.voicebook.reader.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.voicebook.reader.data.LibraryRepository
import com.voicebook.reader.model.Bookmark
import com.voicebook.reader.model.ParsedBook
import com.voicebook.reader.model.ReaderFont
import com.voicebook.reader.model.ReaderPreferences
import com.voicebook.reader.model.ReaderTheme
import com.voicebook.reader.model.RecentBook
import com.voicebook.reader.model.TtsEngineType
import com.voicebook.reader.parser.BookLoader
import com.voicebook.reader.tts.KokoroModelManager
import com.voicebook.reader.tts.KokoroModelVariant
import com.voicebook.reader.tts.ModelInstallState
import com.voicebook.reader.tts.PhononInstallState
import com.voicebook.reader.tts.ChatterboxInstallState
import com.voicebook.reader.tts.ChatterboxModelManager
import com.voicebook.reader.tts.CustomVoice
import com.voicebook.reader.tts.CastEntry
import com.voicebook.reader.tts.VoiceCasting
import com.voicebook.reader.tts.CastVoices
import com.voicebook.reader.tts.ExtraInstallState
import com.voicebook.reader.tts.ExtraModel
import com.voicebook.reader.tts.ExtraModelManager
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import com.voicebook.reader.parser.DialogueAnalyzer
import kotlinx.coroutines.flow.combine
import com.voicebook.reader.tts.CustomVoiceLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import com.voicebook.reader.tts.Phonon40mInstallState
import com.voicebook.reader.tts.Phonon40mModelManager
import com.voicebook.reader.tts.PhononModelManager
import com.voicebook.reader.tts.PlaybackUiState
import com.voicebook.reader.tts.SupertonicInstallState
import com.voicebook.reader.tts.SupertonicModelManager
import com.voicebook.reader.tts.TtsController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import com.voicebook.reader.parser.Ambience
import com.voicebook.reader.parser.AmbienceDetector
import com.voicebook.reader.parser.SceneRules
import com.voicebook.reader.parser.Space
import com.voicebook.reader.parser.SpaceDetector
import com.voicebook.reader.tts.AmbiencePlayer
import com.voicebook.reader.tts.AiAmbience
import com.voicebook.reader.tts.LlamaEngine
import com.voicebook.reader.tts.SceneModelManager
import com.voicebook.reader.tts.SceneReader
import com.voicebook.reader.tts.SceneReaderService
import com.voicebook.reader.tts.AmbiencePrompts
import com.voicebook.reader.tts.StableAudioModelManager
import com.voicebook.reader.tts.HfToken
import com.voicebook.reader.tts.ambienceGainFor

class ReaderViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = LibraryRepository(application)
    val modelManager = KokoroModelManager(application)
    val supertonicModelManager = SupertonicModelManager(application)
    val phononModelManager = PhononModelManager(application)
    val chatterboxModelManager = ChatterboxModelManager(application)
    val phonon40mModelManager = Phonon40mModelManager(application)
    /** KittenTTS (nano / mini), Piper LibriTTS and Pocket TTS models. */
    val extraModelManagers: Map<ExtraModel, ExtraModelManager> =
        ExtraModel.entries.associateWith { ExtraModelManager(application, it) }
    private val ttsController = TtsController(
        context = application,
        modelManager = modelManager,
        supertonicModelManager = supertonicModelManager,
        phononModelManager = phononModelManager,
        chatterboxModelManager = chatterboxModelManager,
        phonon40mModelManager = phonon40mModelManager,
        extraModels = extraModelManagers,
        onProgressChanged = { pageIndex, sentenceIndex ->
            val bookId = _activeBook.value?.id ?: return@TtsController
            viewModelScope.launch {
                repository.updateProgress(bookId, pageIndex, sentenceIndex)
            }
            if (_followPlaybackPage.value) {
                _viewingPageIndex.value = pageIndex
            }
        }
    )

    val recentBooks: StateFlow<List<RecentBook>> = repository.recentBooks
    val preferences: StateFlow<ReaderPreferences> = repository.preferences
    val modelInstallState: StateFlow<ModelInstallState> = modelManager.state
    val supertonicInstallState: StateFlow<SupertonicInstallState> = supertonicModelManager.state
    val phononInstallState: StateFlow<PhononInstallState> = phononModelManager.state
    val chatterboxInstallState: StateFlow<ChatterboxInstallState> = chatterboxModelManager.state
    val phonon40mInstallState: StateFlow<Phonon40mInstallState> = phonon40mModelManager.state
    val playbackState: StateFlow<PlaybackUiState> = ttsController.playbackState
    val extraInstallStates: StateFlow<Map<ExtraModel, ExtraInstallState>> =
        combine(extraModelManagers.map { (m, mgr) -> mgr.state.map { m to it } }) { it.toMap() }
            .stateIn(viewModelScope, SharingStarted.Eagerly, extraModelManagers.mapValues { it.value.state.value })
    val systemVoices = ttsController.systemVoices

    private val _activeBook = MutableStateFlow<ParsedBook?>(null)
    val activeBook: StateFlow<ParsedBook?> = _activeBook.asStateFlow()

    private val _dialoguePlan = MutableStateFlow<DialogueAnalyzer.Plan?>(null)
    private val _cast = MutableStateFlow<List<CastEntry>>(emptyList())
    /** The current book's characters and their voices (empty until the book has been analysed). */
    val cast: StateFlow<List<CastEntry>> = _cast.asStateFlow()
    private val _systemCast = MutableStateFlow<List<VoiceCasting.SystemCastEntry>>(emptyList())
    val systemCast: StateFlow<List<VoiceCasting.SystemCastEntry>> = _systemCast.asStateFlow()
    private val _engineCast = MutableStateFlow<List<CastVoices.Entry>>(emptyList())
    /** Cast for Supertonic / Phonon (the engine selected now). */
    val engineCast: StateFlow<List<CastVoices.Entry>> = _engineCast.asStateFlow()

    private val _viewingPageIndex = MutableStateFlow(0)
    val viewingPageIndex: StateFlow<Int> = _viewingPageIndex.asStateFlow()

    private val _followPlaybackPage = MutableStateFlow(true)
    val followPlaybackPage: StateFlow<Boolean> = _followPlaybackPage.asStateFlow()

    private val _isLoadingBook = MutableStateFlow(false)
    val isLoadingBook: StateFlow<Boolean> = _isLoadingBook.asStateFlow()

    private val _loadError = MutableStateFlow<String?>(null)
    val loadError: StateFlow<String?> = _loadError.asStateFlow()

    private val _customVoices = MutableStateFlow<List<CustomVoice>>(emptyList())
    val customVoices: StateFlow<List<CustomVoice>> = _customVoices.asStateFlow()

    // Background ambience (declared before init, which starts the updates)
    private val ambiencePlayer = AmbiencePlayer()
    private val _ambiencePlan = MutableStateFlow<AmbienceDetector.Result?>(null)

    // AI background sound (Stable Audio Open Small): optional model, clips made in the background
    val stableAudioModels = StableAudioModelManager(application)
    private val aiAmbience = AiAmbience(application, stableAudioModels)
    val stableAudioState: StateFlow<ExtraInstallState> = stableAudioModels.state
    val aiStatus: StateFlow<AiAmbience.Status> = aiAmbience.status
    // Smart scenes: an on-phone LLM (Qwen3 4B via llama.cpp) reads a few passages per chapter
    val sceneModels = SceneModelManager(application)
    private val sceneReader = SceneReaderService(application, sceneModels)
    val sceneModelState: StateFlow<ExtraInstallState> = sceneModels.state
    val sceneReaderStatus: StateFlow<SceneReaderService.Status> = sceneReader.status
    /** False on phones the native library isn't built for. */
    val sceneReaderSupported: Boolean = LlamaEngine.available
    /** The rule-based AI plan for the open book (book id to plan), before the LLM's places are added. */
    private val _ruleAiPlan = MutableStateFlow<Pair<String, AiPlan>?>(null)
    private val _smartPicks = MutableStateFlow<List<SceneReader.Pick>>(emptyList())
    private var smartReaderBook: String? = null
    /** The open book's scenes as (first sentence, prompt), in order; and the prompt for each sentence. */
    private class AiPlan(val scenes: List<Pair<Int, String>>, val promptAt: Array<String?>)
    private val _aiPlan = MutableStateFlow<AiPlan?>(null)
    private val _aiBookInfo = MutableStateFlow<String?>(null)
    /** e.g. "9 sounds for this book · 3 still to make · 7 MB stored" */
    val aiBookInfo: StateFlow<String?> = _aiBookInfo.asStateFlow()
    private val _aiStoreInfo = MutableStateFlow<String?>(null)
    /** e.g. "14 sounds stored · 13 MB, shared by all your books" */
    val aiStoreInfo: StateFlow<String?> = _aiStoreInfo.asStateFlow()
    private val _ambiencePreview = MutableStateFlow<Ambience?>(null)
    private val _aiPreview = MutableStateFlow<String?>(null)
    /** A background sound chosen by hand for sentences [range]: "none", "kind:RAIN" or "ai:<prompt>". */
    data class SoundOverride(val range: IntRange, val choice: String)
    private val _soundOverrides = MutableStateFlow<List<SoundOverride>>(emptyList())
    /** The "choose the sound for this scene" dialog, while open. */
    data class SoundPicker(
        val range: IntRange,
        val where: String,                         // e.g. "pages 41–43 · “The rain had not stopped…”"
        val automatic: String,                     // what the app picked, e.g. "🌧 Rain" or "No sound"
        val current: String?,                      // the chosen override, or null for automatic
        val aiSounds: List<Pair<String, String>>,  // (prompt, label) of every AI sound that's made
        val aiAvailable: Boolean
    )
    private val _soundPicker = MutableStateFlow<SoundPicker?>(null)
    val soundPicker: StateFlow<SoundPicker?> = _soundPicker.asStateFlow()
    // (declared before init: its collectors start straight away)
    private val _userSounds = MutableStateFlow<List<String>>(emptyList())
    /** The user's own sounds ("My sound: <name>"). */
    val userSounds: StateFlow<List<String>> = _userSounds.asStateFlow()
    private val _userSoundError = MutableStateFlow<String?>(null)
    val userSoundError: StateFlow<String?> = _userSoundError.asStateFlow()
    /** The AI sound (by prompt) being auditioned from settings, if any. */
    val aiPreview: StateFlow<String?> = _aiPreview.asStateFlow()
    /** One AI sound the open book uses. [fromReader]: a place the scene reader found. */
    data class BookSound(val prompt: String, val label: String, val ready: Boolean, val fromReader: Boolean, val scenes: Int)
    private val _bookSounds = MutableStateFlow<List<BookSound>>(emptyList())
    val bookSounds: StateFlow<List<BookSound>> = _bookSounds.asStateFlow()
    private var previewJob: Job? = null
    private val _currentAmbience = MutableStateFlow<Ambience?>(null)
    /** The ambience for the sentence being read (whether or not ambience is switched on). */
    val currentAmbience: StateFlow<Ambience?> = _currentAmbience.asStateFlow()
    private val _nowPlayingSound = MutableStateFlow<String?>(null)
    /** What the ambience player is actually playing: "✨ AI: Ship deck" or a built-in type. */
    val nowPlayingSound: StateFlow<String?> = _nowPlayingSound.asStateFlow()
    /** Which sound is being auditioned from settings, if any. */
    val ambiencePreview: StateFlow<Ambience?> = _ambiencePreview.asStateFlow()
    // Room acoustics
    private val _spacePlan = MutableStateFlow<SpaceDetector.Result?>(null)
    private val _currentSpace = MutableStateFlow<Space?>(null)
    /** Where the sentence being read takes place, if known. */
    val currentSpace: StateFlow<Space?> = _currentSpace.asStateFlow()
    private val _spaceSummary = MutableStateFlow<String?>(null)
    val spaceSummary: StateFlow<String?> = _spaceSummary.asStateFlow()

    private val _ambienceSummary = MutableStateFlow<String?>(null)
    /** e.g. "12 scenes: Sea 9, Wind 2, Fireside 1 · 31% of the book" */
    val ambienceSummary: StateFlow<String?> = _ambienceSummary.asStateFlow()

    /**
     * Short label for the page being viewed (not necessarily the one being read), e.g.
     * "🌧 Rain · 🏛 Hall" or "🔥 Fire → 🌲 Forest" when the scene changes on the page. Shown only
     * while ambience or room acoustics are on; null when there's nothing to show.
     */
    val pageSceneLabel: StateFlow<String?> =
        combine(_viewingPageIndex, _activeBook, combine(_ambiencePlan, _aiPlan, aiAmbience.version, _soundOverrides) { a, b, _, o -> Triple(a, b, o) }, _spacePlan, preferences) { page, book, plans, space, prefs ->
            val (amb, ai, overrides) = plans
            if (book == null || (!prefs.ambienceEnabled && !prefs.roomAcoustics)) return@combine null
            val indices = book.pages.getOrNull(page)?.paragraphs?.flatMap { p -> p.sentences.map { it.index } }.orEmpty()
            fun <T> runsOf(at: (Int) -> T?): List<T> = indices.mapNotNull(at).fold(ArrayList<T>()) { acc, v ->
                if (acc.lastOrNull() != v) acc.add(v); acc
            }.distinct().take(2)
            val parts = ArrayList<String>()
            if (prefs.ambienceEnabled) {
                // ✨ = an AI-made sound will play here (a built-in type, or a place the scene reader found)
                val useAi = prefs.aiAmbience && stableAudioModels.state.value is ExtraInstallState.Installed
                val ready = HashMap<String, Boolean>()
                fun labelAt(i: Int): String? {
                    val ov = overrideAt(overrides, i)
                    val kind = if (ov != null) resolveChoice(ov).first else amb?.at(i)
                    val prompt = ai?.promptAt?.getOrNull(i)?.takeIf { useAi || AiAmbience.isUserSound(it) }
                    val made = prompt != null && ready.getOrPut(prompt) { aiAmbience.isReady(prompt) }
                    val mark = if (ov != null) " ✎" else ""     // ✎ = chosen by hand
                    return when {
                        kind != null -> ambienceShort(kind) + (if (made) " ✨" else "") + mark
                        prompt != null && AiAmbience.isUserSound(prompt) -> "🎵 " + prompt.removePrefix(AiAmbience.USER_PREFIX) + mark
                        prompt != null -> "✨ " + prompt.substringBefore(",") + (if (made) "" else " (to make)") + mark
                        ov == "none" -> "🔇 Off ✎"
                        else -> null
                    }
                }
                // nothing detected on this page: still show something to tap, to choose a sound
                parts += runsOf { labelAt(it) }.takeIf { it.isNotEmpty() }?.joinToString(" → ") ?: "🔇 No sound"
            }
            if (prefs.roomAcoustics && space != null) {
                runsOf { space.at(it) }.takeIf { it.isNotEmpty() }?.let { list -> parts += list.joinToString(" → ") { spaceShort(it) } }
            }
            parts.joinToString("  ·  ").ifEmpty { null }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun ambienceShort(a: Ambience) = when (a) {
        Ambience.RAIN -> "🌧 Rain"
        Ambience.WIND -> "💨 Wind"
        Ambience.SEA -> "🌊 Sea"
        Ambience.FIRE -> "🔥 Fire"
        Ambience.NIGHT -> "🌙 Night"
        Ambience.STORM -> "⛈ Storm"
        Ambience.RIVER -> "💧 River"
        Ambience.FOREST -> "🌲 Forest"
        Ambience.CAVE -> "🦇 Cave"
        Ambience.CROWD -> "🍺 Tavern"
    }

    private fun spaceShort(s: Space) = when (s) {
        Space.OUTDOORS -> "☁ Outside"
        Space.TINY -> "📦 Small"
        Space.ROOM -> "🚪 Room"
        Space.HALL -> "🏛 Hall"
        Space.THEATER -> "🎭 Theater"
        Space.CHURCH -> "⛪ Church"
        Space.CAVE -> "🕳 Cave"
    }

    init {
        viewModelScope.launch {
            repository.preferences.collectLatest { prefs ->
                ttsController.updatePreferences(prefs)
            }
        }
        viewModelScope.launch {
            repository.preferences.map { it.chatterboxVoiceFolderUri }.distinctUntilChanged().collectLatest {
                refreshCustomVoices()
            }
        }
        startCastUpdates()
        startAmbienceUpdates()
        startSmartScenes()
    }

    /** Re-scans the voice sample folder (also called when the voice sheet opens). */
    fun refreshCustomVoices() {
        viewModelScope.launch {
            val folder = preferences.value.chatterboxVoiceFolderUri
            _customVoices.value = if (folder == null) emptyList() else withContext(Dispatchers.IO) {
                runCatching { CustomVoiceLibrary.list(getApplication<Application>(), Uri.parse(folder)) }.getOrDefault(emptyList())
            }
        }
    }

    // ---- character voices ------------------------------------------------------------------

    private fun analyzeDialogue(book: ParsedBook) {
        _dialoguePlan.value = null
        ttsController.setDialoguePlan(null)
        _ambiencePlan.value = null
        _aiPlan.value = null
        _ruleAiPlan.value = null
        _smartPicks.value = emptyList()
        _ambienceSummary.value = null
        _spacePlan.value = null
        _spaceSummary.value = null
        ttsController.setSpacePlan(null)
        viewModelScope.launch {
            val plan = withContext(Dispatchers.Default) {
                runCatching {
                    DialogueAnalyzer.analyze(
                        book.allSentences.map { DialogueAnalyzer.InputSentence(it.text, it.paragraphIndex) }
                    )
                }.getOrNull()
            }
            if (_activeBook.value?.id == book.id) {
                _dialoguePlan.value = plan
                ttsController.setDialoguePlan(plan)
            }
            val ambience = withContext(Dispatchers.Default) {
                runCatching {
                    AmbienceDetector.analyze(
                        book.allSentences.mapIndexed { i, s ->
                            AmbienceDetector.InputSentence(narrationOf(plan, i, s.text), s.chapterIndex)
                        }
                    )
                }.getOrNull()
            }
            if (_activeBook.value?.id == book.id) {
                _ambiencePlan.value = ambience
                val rulePlan = run {
                    val at = arrayOfNulls<String>(book.totalSentences)
                    val scenes = ambience?.scenes.orEmpty().map { sc ->
                        val prompt = AmbiencePrompts.forScene(sc.ambience, sc.clues)
                        for (i in sc.startSentence..sc.endSentence) if (i in at.indices) at[i] = prompt
                        sc.startSentence to prompt
                    }
                    AiPlan(scenes, at)
                }
                // answers from an earlier read of this book (if any) apply straight away
                _smartPicks.value = withContext(Dispatchers.IO) { runCatching { sceneReader.saved(book.id).first }.getOrDefault(emptyList()) }
                _ruleAiPlan.value = book.id to rulePlan
                _ambienceSummary.value = ambience?.let { summarize(it, book.totalSentences) }
            }
            val spaces = withContext(Dispatchers.Default) {
                runCatching {
                    SpaceDetector.analyze(
                        book.allSentences.mapIndexed { i, s -> SceneRules.Input(narrationOf(plan, i, s.text), s.chapterIndex) }
                    )
                }.getOrNull()
            }
            if (_activeBook.value?.id == book.id) {
                _spacePlan.value = spaces
                ttsController.setSpacePlan(spaces)
                _spaceSummary.value = spaces?.let { r ->
                    if (r.scenes.isEmpty()) "No clear settings found in this book."
                    else r.scenes.groupingBy { it.kind }.eachCount().entries.sortedByDescending { it.value }
                        .joinToString(", ", prefix = "${r.scenes.size} scenes: ") { "${it.key.label} ${it.value}" }
                }
            }
        }
    }

    /** The narration part of a sentence: dialogue removed (by the analyzer, or by quote marks). */
    private fun narrationOf(plan: DialogueAnalyzer.Plan?, index: Int, text: String): String {
        val segments = plan?.segments?.getOrNull(index)
        if (segments != null) return segments.filter { !it.dialogue }.joinToString(" ") { it.text }
        return text.replace(Regex("[\"“][^\"”]*[\"”]?"), " ")
    }

    // ---- smart scenes (LLM) ---------------------------------------------------------------

    /** Sentence range of each chapter. */
    private fun chapterRanges(book: ParsedBook): List<Pair<Int, IntRange>> =
        book.chapters.mapIndexed { i, c ->
            val end = (book.chapters.getOrNull(i + 1)?.startSentenceIndex ?: book.totalSentences) - 1
            c.index to (c.startSentenceIndex..end)
        }.filter { !it.second.isEmpty() }

    /**
     * What the scene reader reads: each chapter, cut into sections of about [SECTION_WORDS] words at
     * paragraph boundaries (a scene break like "* * *" always starts a new one). Long chapters (or a
     * text file with no headings at all) get several places instead of one.
     */
    private class SceneSection(val index: Int, val range: IntRange, val paragraphs: List<String>)

    private fun sceneSections(book: ParsedBook): List<SceneSection> {
        val plan = _dialoguePlan.value
        val out = ArrayList<SceneSection>()
        for ((_, range) in chapterRanges(book)) {
            // paragraphs of this chapter: (first sentence, last sentence, narration text, is a scene break)
            data class P(val first: Int, val last: Int, val text: String, val brk: Boolean)
            val paras = ArrayList<P>()
            var start = range.first
            val sb = StringBuilder()
            var raw = StringBuilder()
            for (i in range) {
                val s = book.allSentences.getOrNull(i) ?: continue
                sb.append(narrationOf(plan, i, s.text)).append(' ')
                raw.append(s.text).append(' ')
                val next = book.allSentences.getOrNull(i + 1)
                if (i == range.last || next == null || next.paragraphIndex != s.paragraphIndex) {
                    paras += P(start, i, sb.toString().trim(), com.voicebook.reader.parser.TextChapters.isSceneBreak(raw.toString()))
                    sb.clear(); raw = StringBuilder(); start = i + 1
                }
            }
            var cur = ArrayList<P>()
            var words = 0
            fun flush() {
                if (cur.isEmpty()) return
                out += SceneSection(out.size, cur.first().first..cur.last().last, cur.map { it.text }.filter { it.isNotBlank() })
                cur = ArrayList(); words = 0
            }
            for (p in paras) {
                if (p.brk && words >= SECTION_WORDS / 4) { flush(); continue }
                cur += p
                words += p.text.count { it == ' ' } + 1
                if (words >= SECTION_WORDS) flush()
            }
            // a short tail joins the section before it (in the same chapter)
            if (cur.isNotEmpty() && words < SECTION_WORDS / 4 && out.isNotEmpty() && out.last().range.last + 1 == cur.first().first) {
                val prev = out.removeAt(out.size - 1)
                out += SceneSection(prev.index, prev.range.first..cur.last().last, prev.paragraphs + cur.map { it.text }.filter { it.isNotBlank() })
                cur = ArrayList()
            }
            flush()
        }
        return out
    }

    /** The rules' plan plus the LLM's places for sections the rules left (mostly) empty. */
    private fun mergeAiPlan(book: ParsedBook, base: AiPlan, picks: List<SceneReader.Pick>): AiPlan {
        if (picks.isEmpty()) return base
        val at = base.promptAt.copyOf()
        val scenes = base.scenes.toMutableList()
        val ranges = sceneSections(book).associate { it.index to it.range }
        for (p in SceneReader.limit(picks)) {
            val prompt = p.prompt ?: continue
            val range = ranges[p.chapter] ?: continue
            var start = -1
            for (i in range) if (i in at.indices && at[i] == null) { at[i] = prompt; if (start < 0) start = i }
            if (start >= 0) scenes += start to prompt
        }
        return AiPlan(scenes.sortedBy { it.first }, at)
    }

    private companion object { const val SECTION_WORDS = 3000 }

    private fun startSmartScenes() {
        // the merged plan the player uses
        viewModelScope.launch {
            combine(_ruleAiPlan, _smartPicks, preferences.map { it.smartScenes }.distinctUntilChanged(), _soundOverrides) { base, picks, on, overrides ->
                val book = _activeBook.value
                if (base == null || book == null || book.id != base.first) null
                else withContext(Dispatchers.Default) {
                    applyOverrides(if (!on) base.second else mergeAiPlan(book, base.second, picks), overrides)
                }
            }.collect { _aiPlan.value = it }
        }
        // the open book's hand-picked sounds
        viewModelScope.launch {
            combine(_activeBook, preferences.map { it.ambienceOverrides }.distinctUntilChanged()) { book, all ->
                book?.let { b -> parseOverrides(all[b.id].orEmpty()) }.orEmpty()
            }.distinctUntilChanged().collect { _soundOverrides.value = it }
        }
        // run the reader while it's wanted and possible
        viewModelScope.launch {
            combine(_ruleAiPlan, preferences, sceneModels.state, stableAudioModels.state) { base, prefs, scene, sao ->
                val wanted = sceneReaderSupported && prefs.ambienceEnabled && prefs.aiAmbience && prefs.smartScenes &&
                    scene is ExtraInstallState.Installed && sao is ExtraInstallState.Installed
                if (wanted) base?.first else null
            }.distinctUntilChanged().collect { bookId ->
                if (bookId == null) {
                    if (smartReaderBook != null) { sceneReader.cancel(); smartReaderBook = null }
                } else {
                    val book = _activeBook.value ?: return@collect
                    if (book.id == bookId) launchSmartReader(book)
                }
            }
        }
    }

    private suspend fun launchSmartReader(book: ParsedBook) {
        smartReaderBook = book.id
        val input = withContext(Dispatchers.Default) { smartSceneInput(book) }
        if (_activeBook.value?.id != book.id) return
        sceneReader.start(book.id, input.first, input.second, shouldWait = { aiAmbience.status.value.working != null }) { picks ->
            viewModelScope.launch { if (_activeBook.value?.id == book.id) _smartPicks.value = picks }
        }
    }

    /** Sections (narration only, by paragraph) and the ones the word rules already cover well. */
    private fun smartSceneInput(book: ParsedBook): Pair<List<SceneReader.Chapter>, Set<Int>> {
        val rules = _ambiencePlan.value
        val skip = HashSet<Int>()
        val sections = sceneSections(book).map { sec ->
            val covered = rules?.perSentence?.let { per -> sec.range.count { it in per.indices && per[it] != null } } ?: 0
            if (covered * 4 > sec.range.count()) skip += sec.index
            SceneReader.Chapter(sec.index, sec.range.first, sec.range.last, sec.paragraphs)
        }
        return sections to skip
    }

    fun setSmartScenes(enabled: Boolean) {
        viewModelScope.launch { repository.updatePreferences { it.copy(smartScenes = enabled) } }
    }

    fun downloadSceneModel() { viewModelScope.launch { sceneModels.download() } }

    fun importSceneModel(uri: Uri) { viewModelScope.launch { sceneModels.import(uri) } }

    fun deleteSceneModel() {
        sceneReader.cancel()
        smartReaderBook = null
        viewModelScope.launch { sceneModels.delete() }
    }

    fun cancelSmartScenes() {
        sceneReader.cancel()
    }

    /** Forget this book's smart-scene answers and read it again. */
    fun rereadSmartScenes() {
        val book = _activeBook.value ?: return
        val wasRunning = smartReaderBook == book.id
        sceneReader.forget(book.id)
        _smartPicks.value = emptyList()
        if (wasRunning) viewModelScope.launch { launchSmartReader(book) }
    }

    private fun summarize(result: AmbienceDetector.Result, total: Int): String {
        if (result.scenes.isEmpty()) return "No scenes with a clear setting found in this book."
        val counts = result.scenes.groupingBy { it.ambience }.eachCount().entries
            .sortedByDescending { it.value }.joinToString(", ") { "${it.key.label} ${it.value}" }
        val pct = if (total > 0) 100 * result.perSentence.count { it != null } / total else 0
        return "${result.scenes.size} scenes: $counts · $pct% of the book"
    }

    private fun startAmbienceUpdates() {
        viewModelScope.launch {
            combine(playbackState, _spacePlan) { pb, plan -> plan?.at(pb.currentSentenceIndex) }
                .distinctUntilChanged().collect { _currentSpace.value = it }
        }
        // what the scene being read wants: its sound type and, with AI sounds on, its prompt
        val aiInputs = combine(_aiPlan, aiAmbience.version, stableAudioModels.state, _aiPreview, _soundOverrides) { plan, version, state, aiPreview, overrides ->
            AiInputs(plan, version, state is ExtraInstallState.Installed, aiPreview, overrides)
        }
        viewModelScope.launch {
            combine(playbackState, preferences, _ambiencePlan, _ambiencePreview, aiInputs) { pb, prefs, plan, preview, ai ->
                val (aiPlan, version, installed, aiPreview, overrides) = ai
                val ov = overrideAt(overrides, pb.currentSentenceIndex)
                val scene = if (ov != null) resolveChoice(ov).first else plan?.at(pb.currentSentenceIndex)
                _currentAmbience.value = scene
                val audible = preview != null || (prefs.ambienceEnabled && pb.isPlaying)
                val gain = ambienceGainFor(prefs.ambienceVolume) * prefs.volume
                if (aiPreview != null && installed) return@combine AmbienceTarget(null, aiPreview, version, true, gain, preview = true)
                val planned = aiPlan?.promptAt?.getOrNull(pb.currentSentenceIndex)
                // the user's own sounds play without the AI model; made sounds need AI sounds on
                val prompt = if (preview == null && planned != null && (AiAmbience.isUserSound(planned) || prefs.aiAmbience && installed)) planned else null
                AmbienceTarget(preview ?: scene, prompt, version, audible, gain)
            }.distinctUntilChanged().collect { t ->
                // a generated loop if this scene's one is ready (read from disk off the main thread)
                val clip = t.prompt?.let { p -> withContext(Dispatchers.IO) { aiAmbience.loop(p) }?.let { p to it } }
                ambiencePlayer.update(t.kind, t.audible, t.gain, clip, fromStart = t.preview)
                val playing = when {
                    clip != null -> "✨ AI sound: " + clip.first.substringBefore(",")
                    t.kind != null -> "Built-in: " + t.kind.label + (if (t.prompt != null) " (AI sound not made yet)" else "")
                    t.prompt != null -> "Waiting for AI sound: " + t.prompt.substringBefore(",")
                    else -> null
                }
                if (playing != _nowPlayingSound.value) {
                    _nowPlayingSound.value = playing
                    android.util.Log.i("VoiceBookAmbience", "now: ${playing ?: "nothing"} (audible=${t.audible}, prompt=${t.prompt})")
                }
            }
        }
        // ask for the clips of the scene being read and the next two, ahead of time
        viewModelScope.launch {
            combine(playbackState, preferences, _aiPlan, stableAudioModels.state) { pb, prefs, plan, state ->
                if (plan == null || !prefs.ambienceEnabled || !prefs.aiAmbience || state !is ExtraInstallState.Installed) null
                else {
                    val idx = pb.currentSentenceIndex
                    val current = plan.scenes.indexOfLast { it.first <= idx }.coerceAtLeast(0)
                    val wanted = plan.promptAt.getOrNull(idx)?.let { listOf(it) }.orEmpty() +
                        plan.scenes.drop(current).filter { it.first > idx }.take(2).map { it.second }
                    Triple(wanted.distinct(), pb.isPlaying, pb.isSynthesizing || pb.isPlaying)
                }
            }.distinctUntilChanged().collect { req ->
                if (req != null && req.first.isNotEmpty()) aiAmbience.request(req.first, urgent = true, busyReading = req.third)
            }
        }
        // the list of this book's AI sounds (for the ▶ buttons)
        viewModelScope.launch {
            combine(_aiPlan, _ruleAiPlan, aiAmbience.version) { plan, base, _ -> plan to base }.collect { (plan, base) ->
                _bookSounds.value = if (plan == null) emptyList() else withContext(Dispatchers.IO) {
                    val ruleSet = base?.second?.scenes?.map { it.second }?.toSet().orEmpty()
                    plan.scenes.groupingBy { it.second }.eachCount().map { (prompt, n) ->
                        val ready = aiAmbience.isReady(prompt)
                        if (ready) aiAmbience.rememberPrompt(prompt)
                        BookSound(prompt, prompt.substringBefore(",").trim(), ready, prompt !in ruleSet, n)
                    }.sortedWith(compareBy({ it.fromReader }, { -it.scenes }))
                }
            }
        }
        viewModelScope.launch {
            preferences.map { it.aiSoundTakes }.distinctUntilChanged().collect { aiAmbience.takes = it; aiAmbience.bumpVersion() }
        }
        viewModelScope.launch {
            aiAmbience.version.collect { _userSounds.value = withContext(Dispatchers.IO) { aiAmbience.userSounds() } }
        }
        // how many sounds are stored, and the space they take (all books)
        viewModelScope.launch {
            aiAmbience.version.collect {
                _aiStoreInfo.value = withContext(Dispatchers.IO) {
                    val n = aiAmbience.cacheCount()
                    if (n == 0) "No sounds stored yet"
                    else "$n sound${if (n == 1) "" else "s"} stored · ${aiAmbience.cacheMb().coerceAtLeast(1)} MB, shared by all your books"
                }
            }
        }
        // the "AI sounds for this book" line
        viewModelScope.launch {
            combine(_aiPlan, aiAmbience.version, aiAmbience.status) { plan, _, _ -> plan }.collect { plan ->
                _aiBookInfo.value = plan?.let { p ->
                    withContext(Dispatchers.IO) {
                        val prompts = p.scenes.map { it.second }.distinct()
                        val missing = prompts.count { !aiAmbience.isReady(it) }
                        "${prompts.size} sounds for this book" + (if (missing > 0) " · $missing still to make" else " · all ready")
                    }
                }
            }
        }
    }

    fun setRoomAcoustics(enabled: Boolean) {
        viewModelScope.launch { repository.updatePreferences { it.copy(roomAcoustics = enabled) } }
    }

    fun setRoomAcousticsStrength(strength: Float) {
        viewModelScope.launch { repository.updatePreferences { it.copy(roomAcousticsStrength = strength.coerceIn(0f, 1f)) } }
    }

    private data class AiInputs(val plan: AiPlan?, val version: Int, val installed: Boolean, val preview: String?, val overrides: List<SoundOverride>)

    // ---- hand-picked sounds ----------------------------------------------------------------

    private fun parseOverrides(lines: List<String>): List<SoundOverride> = lines.mapNotNull { line ->
        val (r, choice) = line.split('|', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
        val a = r.substringBefore('-').toIntOrNull() ?: return@mapNotNull null
        val b = r.substringAfter('-').toIntOrNull() ?: return@mapNotNull null
        SoundOverride(a..b, choice)
    }

    private fun overrideAt(list: List<SoundOverride>, i: Int): String? = list.lastOrNull { i in it.range }?.choice

    /** The built-in sound and the AI prompt a choice stands for. */
    private fun resolveChoice(choice: String): Pair<Ambience?, String?> = when {
        choice.startsWith("kind:") -> runCatching { Ambience.valueOf(choice.removePrefix("kind:")) }.getOrNull()
            ?.let { it to AmbiencePrompts.forScene(it, emptyList()) } ?: (null to null)
        choice.startsWith("ai:") -> null to choice.removePrefix("ai:")
        else -> null to null   // "none"
    }

    private fun applyOverrides(plan: AiPlan, overrides: List<SoundOverride>): AiPlan {
        if (overrides.isEmpty()) return plan
        val at = plan.promptAt.copyOf()
        val scenes = plan.scenes.filter { (start, _) -> overrides.none { start in it.range } }.toMutableList()
        for (o in overrides) {
            val prompt = resolveChoice(o.choice).second
            for (i in o.range) if (i in at.indices) at[i] = prompt
            if (prompt != null) scenes += o.range.first to prompt
        }
        return AiPlan(scenes.sortedBy { it.first }, at)
    }

    /** The sentence the picker is about: the one being read if it's on screen, else the page's first. */
    private fun pickerSentence(book: ParsedBook): Int {
        val pb = playbackState.value
        val page = _viewingPageIndex.value
        if (book.allSentences.getOrNull(pb.currentSentenceIndex)?.pageIndex == page) return pb.currentSentenceIndex
        return book.pages.getOrNull(page)?.paragraphs?.firstOrNull()?.sentences?.firstOrNull()?.index ?: pb.currentSentenceIndex
    }

    /** Opens the "choose the sound for this scene" dialog for the scene being read (or on screen). */
    fun openSoundPicker() {
        val book = _activeBook.value ?: return
        viewModelScope.launch {
            val idx = pickerSentence(book)
            val amb = _ambiencePlan.value
            val ai = _aiPlan.value
            val overrides = _soundOverrides.value
            // the scene: the run of sentences around idx with the same sound, within the chapter
            fun key(i: Int) = overrideAt(overrides, i) ?: "${amb?.at(i)}|${ai?.promptAt?.getOrNull(i)}"
            val chapter = book.allSentences.getOrNull(idx)?.chapterIndex
            val k = key(idx)
            var a = idx; var b = idx
            while (a > 0 && book.allSentences[a - 1].chapterIndex == chapter && key(a - 1) == k) a--
            while (b < book.totalSentences - 1 && book.allSentences[b + 1].chapterIndex == chapter && key(b + 1) == k) b++
            val pages = book.allSentences[a].pageIndex + 1 to book.allSentences[b].pageIndex + 1
            val snippet = book.allSentences[a].text.trim().let { if (it.length > 50) it.take(50).trimEnd() + "…" else it }
            val where = (if (pages.first == pages.second) "page ${pages.first}" else "pages ${pages.first}–${pages.second}") + " · “$snippet”"
            val autoKind = amb?.at(idx)
            val basePrompt = _ruleAiPlan.value?.second?.promptAt?.getOrNull(idx)
                ?: SceneReader.limit(_smartPicks.value).let { picks -> sceneSections(book).firstOrNull { idx in it.range }?.let { sec -> picks.firstOrNull { it.chapter == sec.index }?.prompt } }
            val automatic = when {
                autoKind != null -> ambienceShort(autoKind)
                basePrompt != null -> "✨ " + basePrompt.substringBefore(",")
                else -> "No sound"
            }
            val aiOn = stableAudioModels.state.value is ExtraInstallState.Installed
            val sounds = withContext(Dispatchers.IO) {
                // your own sounds, this book's sounds, then everything made for other books
                (aiAmbience.userSounds() + _bookSounds.value.filter { it.ready }.map { it.prompt } + aiAmbience.storedPrompts())
                    .distinct()
                    .filter { aiOn || AiAmbience.isUserSound(it) }
                    .map { p -> p to (if (AiAmbience.isUserSound(p)) "🎵 " + p.removePrefix(AiAmbience.USER_PREFIX) else "✨ " + p.substringBefore(",").trim()) }
            }
            _soundPicker.value = SoundPicker(a..b, where, automatic, overrideAt(overrides, idx), sounds, sounds.isNotEmpty())
        }
    }

    fun closeSoundPicker() {
        _soundPicker.value = null
        previewAmbience(null); previewAiSound(null)
    }

    /** Remember [choice] for the picker's scene in this book ("none", "kind:X", "ai:<prompt>"); null = automatic. */
    fun setSceneSound(choice: String?) {
        val picker = _soundPicker.value ?: return
        val book = _activeBook.value ?: return
        closeSoundPicker()
        viewModelScope.launch {
            repository.updatePreferences { prefs ->
                val kept = parseOverrides(prefs.ambienceOverrides[book.id].orEmpty())
                    .filter { it.range.last < picker.range.first || it.range.first > picker.range.last }
                val list = kept + listOfNotNull(choice?.let { SoundOverride(picker.range, it) })
                val lines = list.map { "${it.range.first}-${it.range.last}|${it.choice}" }
                prefs.copy(ambienceOverrides = if (lines.isEmpty()) prefs.ambienceOverrides - book.id else prefs.ambienceOverrides + (book.id to lines))
            }
        }
    }

    private data class AmbienceTarget(val kind: Ambience?, val prompt: String?, val version: Int, val audible: Boolean, val gain: Float, val preview: Boolean = false)

    // ---- the user's own sounds and sound length ------------------------------------------------


    /** Adds an audio file the user picked as a sound they can choose for any scene. */
    fun addUserSound(uri: Uri) {
        viewModelScope.launch {
            _userSoundError.value = null
            val app = getApplication<Application>()
            val name = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }
                }.getOrNull()
            }?.substringBeforeLast('.')?.take(40)?.ifBlank { null } ?: "Sound"
            withContext(Dispatchers.Default) { runCatching { aiAmbience.addUserSound(app, uri, name) } }
                .onFailure { _userSoundError.value = it.message ?: "Couldn't use that file" }
        }
    }

    fun deleteUserSound(prompt: String) {
        if (_aiPreview.value == prompt) previewAiSound(null)
        viewModelScope.launch(Dispatchers.IO) { aiAmbience.deleteUserSound(prompt) }
    }

    fun setAiSoundTakes(takes: Int) {
        viewModelScope.launch { repository.updatePreferences { it.copy(aiSoundTakes = takes.coerceIn(1, AiAmbience.MAX_TAKES)) } }
    }

    fun setAiAmbience(enabled: Boolean) {
        viewModelScope.launch { repository.updatePreferences { it.copy(aiAmbience = enabled) } }
        if (!enabled) aiAmbience.cancelAll()
    }

    /** Make every sound the open book needs now (while not reading is best: it uses all cores). */
    fun prepareAiSoundsForBook() {
        val plan = _aiPlan.value ?: return
        aiAmbience.request(plan.scenes.map { it.second }, urgent = false, busyReading = playbackState.value.isPlaying)
    }

    fun cancelAiSounds() = aiAmbience.cancelAll()

    fun clearAiSounds() = aiAmbience.clearCache()

    fun downloadStableAudio(hfToken: String) {
        viewModelScope.launch {
            stableAudioModels.downloadAndInstall(hfToken)
            rememberTokenIfWorked(hfToken, stableAudioModels.state.value is ExtraInstallState.Installed)
        }
    }

    fun importStableAudio(uris: List<Uri>) {
        viewModelScope.launch { stableAudioModels.importFiles(uris) }
    }

    fun deleteStableAudio() {
        aiAmbience.cancelAll()
        viewModelScope.launch { stableAudioModels.delete() }
    }

    fun setAmbienceEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.updatePreferences { it.copy(ambienceEnabled = enabled) } }
    }

    fun setAmbienceVolume(volume: Float) {
        viewModelScope.launch { repository.updatePreferences { it.copy(ambienceVolume = volume.coerceIn(0f, 1f)) } }
    }

    /** Audition one sound for a few seconds; the same sound again (or null) stops it. */
    fun previewAmbience(kind: Ambience?) {
        previewJob?.cancel()
        if (kind == null || _ambiencePreview.value == kind) {
            _ambiencePreview.value = null
            return
        }
        _aiPreview.value = null
        _ambiencePreview.value = kind
        previewJob = viewModelScope.launch {
            delay(10_000)
            _ambiencePreview.value = null
        }
    }

    /** Audition one AI sound (if it's been made) for a few seconds; the same one again stops it. */
    fun previewAiSound(prompt: String?) {
        previewJob?.cancel()
        if (prompt == null || _aiPreview.value == prompt) {
            _aiPreview.value = null
            return
        }
        _ambiencePreview.value = null
        _aiPreview.value = prompt
        previewJob = viewModelScope.launch {
            // the loop twice through, so you hear it wrap around (plus the fade-in)
            val loopSec = withContext(Dispatchers.IO) { aiAmbience.loop(prompt) }?.let { it.frames.toFloat() / it.rate } ?: 8f
            // long loops: once through and past the loop point is enough
            val playSec = if (loopSec > 12f) loopSec + 6f else 2 * loopSec + 2.5f
            delay((playSec * 1000).toLong())
            _aiPreview.value = null
        }
    }

    /** Delete one made sound and make a different one in its place. */
    fun remakeAiSound(prompt: String) {
        if (_aiPreview.value == prompt) { previewJob?.cancel(); _aiPreview.value = null }
        aiAmbience.remake(prompt, busyReading = playbackState.value.isPlaying)
    }

    /** Make one sound now (front of the queue). */
    fun makeAiSound(prompt: String) {
        aiAmbience.request(listOf(prompt), urgent = true, busyReading = playbackState.value.isPlaying)
    }

    private fun startCastUpdates() {
        viewModelScope.launch {
            combine(_dialoguePlan, preferences, _activeBook) { plan, prefs, book ->
                if (plan == null || book == null) Triple(emptyList<CastEntry>(), emptyList(), emptyList())
                else Triple(
                    VoiceCasting.cast(plan, prefs, book.id),
                    VoiceCasting.systemCast(plan, prefs, book.id),
                    if (CastVoices.supports(prefs.engineType)) CastVoices.cast(plan, prefs.engineType, prefs, book.id) else emptyList()
                )
            }.collect { (kokoro, system, engine) ->
                _cast.value = kokoro
                _systemCast.value = system
                _engineCast.value = engine
            }
        }
    }

    /**
     * "Recast": a fresh automatic cast for the open book (on every engine). Voices picked by
     * hand stay as they are.
     */
    fun recast() {
        val bookId = _activeBook.value?.id ?: return
        viewModelScope.launch {
            repository.updatePreferences { prefs ->
                var seed = kotlin.random.Random.nextInt(1, Int.MAX_VALUE)
                if (seed == prefs.castSeeds[bookId]) seed = seed / 2 + 1
                prefs.copy(castSeeds = prefs.castSeeds + (bookId to seed))
            }
        }
    }

    fun setCharacterVoices(enabled: Boolean) {
        viewModelScope.launch { repository.updatePreferences { it.copy(characterVoices = enabled) } }
    }

    /** kind: "male" / "female" / "other" — voice for dialogue whose speaker isn't known. */
    fun setDialogueVoice(kind: String, speakerId: Int) {
        viewModelScope.launch {
            repository.updatePreferences {
                when (kind) {
                    "male" -> it.copy(dialogueMaleSid = speakerId)
                    "female" -> it.copy(dialogueFemaleSid = speakerId)
                    else -> it.copy(dialogueOtherSid = speakerId)
                }
            }
        }
    }

    /** Supertonic / Phonon: voice for dialogue whose speaker isn't known ("male"/"female"/"other"). */
    fun setEngineDialogueVoice(kind: String, key: String) {
        viewModelScope.launch {
            repository.updatePreferences { prefs ->
                val engine = CastVoices.engineKey(prefs.engineType)
                val forEngine = prefs.engineDialogueVoices[engine].orEmpty() + (kind to key)
                prefs.copy(engineDialogueVoices = prefs.engineDialogueVoices + (engine to forEngine))
            }
        }
    }

    /** Supertonic / Phonon: voice for one character in the open book; null returns them to automatic. */
    fun setEngineCastVoice(name: String, key: String?) {
        val bookId = _activeBook.value?.id ?: return
        viewModelScope.launch {
            repository.updatePreferences { prefs ->
                val engine = CastVoices.engineKey(prefs.engineType)
                val books = prefs.engineCastOverrides[engine].orEmpty().toMutableMap()
                val forBook = books[bookId].orEmpty().toMutableMap()
                if (key == null) forBook.remove(name) else forBook[name] = key
                if (forBook.isEmpty()) books.remove(bookId) else books[bookId] = forBook
                prefs.copy(engineCastOverrides = prefs.engineCastOverrides + (engine to books))
            }
        }
    }

    /** System TTS: default voice name for dialogue whose speaker is unknown ("male"/"female"/"other"). */
    fun setSystemDialogueVoice(kind: String, voiceName: String?) {
        viewModelScope.launch {
            repository.updatePreferences {
                when (kind) {
                    "male" -> it.copy(systemDialogueMaleVoice = voiceName)
                    "female" -> it.copy(systemDialogueFemaleVoice = voiceName)
                    else -> it.copy(systemDialogueOtherVoice = voiceName)
                }
            }
        }
    }

    /** System TTS: voice for one character in the open book; null returns them to automatic. */
    fun setSystemCastVoice(name: String, voiceName: String?) {
        val bookId = _activeBook.value?.id ?: return
        viewModelScope.launch {
            repository.updatePreferences { prefs ->
                val forBook = prefs.systemCastOverrides[bookId].orEmpty().toMutableMap()
                if (voiceName == null) forBook.remove(name) else forBook[name] = voiceName
                val all = prefs.systemCastOverrides.toMutableMap()
                if (forBook.isEmpty()) all.remove(bookId) else all[bookId] = forBook
                prefs.copy(systemCastOverrides = all)
            }
        }
    }

    /** Choose a voice for one character in the open book; null returns them to automatic casting. */
    fun setCastVoice(name: String, speakerId: Int?) {
        val bookId = _activeBook.value?.id ?: return
        viewModelScope.launch {
            repository.updatePreferences { prefs ->
                val forBook = prefs.castOverrides[bookId].orEmpty().toMutableMap()
                if (speakerId == null) forBook.remove(name) else forBook[name] = speakerId
                val all = prefs.castOverrides.toMutableMap()
                if (forBook.isEmpty()) all.remove(bookId) else all[bookId] = forBook
                prefs.copy(castOverrides = all)
            }
        }
    }

    fun setChatterboxVoiceFolder(uri: Uri) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(chatterboxVoiceFolderUri = uri.toString()) }
        }
    }

    fun openBookUri(uri: Uri) {
        viewModelScope.launch {
            _isLoadingBook.value = true
            _loadError.value = null
            runCatching {
                val parsed = BookLoader.loadFromUri(getApplication(), uri)
                val saved = repository.upsertBook(uri.toString(), parsed)
                _activeBook.value = parsed
                _followPlaybackPage.value = true
                _viewingPageIndex.value = saved.lastPageIndex
                ttsController.attachBook(parsed, saved.lastPageIndex, saved.lastSentenceIndex)
                analyzeDialogue(parsed)
            }.onFailure { err ->
                _loadError.value = err.message ?: "Failed to open ebook."
            }
            _isLoadingBook.value = false
        }
    }

    fun openRecentBook(recentBook: RecentBook) {
        openBookUri(Uri.parse(recentBook.uriString))
    }

    fun closeBook() {
        ttsController.pause()
        sceneReader.cancel()
        smartReaderBook = null
        _ruleAiPlan.value = null
        _smartPicks.value = emptyList()
        _ambiencePlan.value = null
        _spacePlan.value = null
        ttsController.dismissNotification()
        _activeBook.value = null
    }

    fun clearLoadError() {
        _loadError.value = null
    }

    fun goToPage(pageIndex: Int, syncPlaybackCursor: Boolean = false) {
        val book = _activeBook.value ?: return
        val safePage = pageIndex.coerceIn(0, (book.totalPages - 1).coerceAtLeast(0))
        _viewingPageIndex.value = safePage
        if (syncPlaybackCursor) {
            // Explicit choice (e.g. a chapter from the contents): read from there.
            _followPlaybackPage.value = true
            ttsController.setManualCursor(safePage)
        } else {
            // Browsing (page turns, swipes, the page slider) never moves the reading position,
            // playing or paused. Tap / long-press a sentence to choose where to read from.
            _followPlaybackPage.value = (safePage == playbackState.value.currentPageIndex)
        }
    }

    fun turnPage(delta: Int) {
        goToPage(_viewingPageIndex.value + delta, syncPlaybackCursor = false)
    }

    fun tapSentence(sentenceIndex: Int, startReading: Boolean) {
        val book = _activeBook.value ?: return
        val sentence = book.allSentences.getOrNull(sentenceIndex) ?: return
        _followPlaybackPage.value = true
        _viewingPageIndex.value = sentence.pageIndex
        if (startReading) {
            ttsController.playFrom(sentenceIndex)
        } else {
            ttsController.setManualCursor(sentence.pageIndex, sentenceIndex)
        }
    }

    fun togglePlayPause() {
        // Play resumes at the reading position (not the page being browsed) and brings the view back.
        _followPlaybackPage.value = true
        if (!playbackState.value.isPlaying) {
            _viewingPageIndex.value = playbackState.value.currentPageIndex
        }
        ttsController.togglePlayPause()
    }

    /** The reader scrolled away from the sentence being read: stop auto-following until they return. */
    fun stopFollowingPlayback() {
        if (playbackState.value.isPlaying) _followPlaybackPage.value = false
    }

    /** "Back to narration": jump to the page being read and resume auto-scrolling. */
    fun returnToNarration() {
        _followPlaybackPage.value = true
        _viewingPageIndex.value = playbackState.value.currentPageIndex
    }

    fun stepSentence(delta: Int) {
        _followPlaybackPage.value = true
        ttsController.stepSentence(delta)
    }

    fun toggleBookmarkOnCurrentPage() {
        val book = _activeBook.value ?: return
        val pageIdx = _viewingPageIndex.value
        val page = book.pages.getOrNull(pageIdx) ?: return
        val firstSentence = page.paragraphs.firstOrNull()?.sentences?.firstOrNull()
        val sentenceIdx = if (playbackState.value.currentPageIndex == pageIdx) {
            playbackState.value.currentSentenceIndex
        } else {
            firstSentence?.index ?: 0
        }
        val snippet = book.allSentences.getOrNull(sentenceIdx)?.text ?: page.chapterTitle
        viewModelScope.launch {
            repository.toggleBookmark(book.id, pageIdx, sentenceIdx, snippet)
        }
    }

    fun jumpToBookmark(bookmark: Bookmark) {
        _followPlaybackPage.value = true
        _viewingPageIndex.value = bookmark.pageIndex
        ttsController.setManualCursor(bookmark.pageIndex, bookmark.sentenceIndex)
    }

    fun removeBookmark(bookmarkId: String) {
        val bookId = _activeBook.value?.id ?: return
        viewModelScope.launch {
            repository.removeBookmark(bookId, bookmarkId)
        }
    }

    fun removeRecentBook(bookId: String) {
        viewModelScope.launch {
            repository.removeRecentBook(bookId)
        }
    }

    fun downloadKokoroModel(variant: KokoroModelVariant) {
        viewModelScope.launch {
            modelManager.downloadAndInstall(variant)
        }
    }

    fun importKokoroArchive(uri: Uri) {
        viewModelScope.launch {
            modelManager.importArchiveFromUri(uri)
        }
    }

    fun deleteKokoroModel() {
        viewModelScope.launch {
            ttsController.pause()
            modelManager.deleteInstalledModel()
        }
    }

    fun downloadSupertonicModel() {
        viewModelScope.launch {
            supertonicModelManager.downloadAndInstall()
        }
    }

    fun importSupertonicArchive(uri: Uri) {
        viewModelScope.launch {
            supertonicModelManager.importArchiveFromUri(uri)
        }
    }

    fun deleteSupertonicModel() {
        viewModelScope.launch {
            ttsController.pause()
            supertonicModelManager.deleteInstalledModel()
        }
    }

    fun downloadPhononModel() {
        viewModelScope.launch {
            phononModelManager.downloadAndInstall()
        }
    }

    fun setPhononVoiceCode(code: String) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(phononVoiceCode = code) }
        }
    }

    fun deletePhononModel() {
        viewModelScope.launch {
            ttsController.pause()
            phononModelManager.deleteInstalledModel()
        }
    }

    private val _savedHfToken = MutableStateFlow(HfToken.get(application))
    /** A Hugging Face token that worked before (reused for the next gated download). */
    val savedHfToken: StateFlow<String?> = _savedHfToken.asStateFlow()

    private fun rememberTokenIfWorked(token: String, installed: Boolean) {
        if (installed && token.isNotBlank()) {
            HfToken.save(getApplication(), token)
            _savedHfToken.value = token.trim()
        }
    }

    fun forgetHfToken() {
        HfToken.clear(getApplication())
        _savedHfToken.value = null
    }

    fun downloadPhonon40mModel(hfToken: String) {
        viewModelScope.launch {
            phonon40mModelManager.downloadAndInstall(hfToken)
            rememberTokenIfWorked(hfToken, phonon40mModelManager.state.value is Phonon40mInstallState.Installed)
        }
    }

    fun deletePhonon40mModel() {
        viewModelScope.launch {
            ttsController.pause()
            phonon40mModelManager.deleteInstalledModel()
        }
    }

    fun setChatterboxVoiceCode(code: String) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(chatterboxVoiceCode = code) }
        }
    }

    fun downloadChatterboxModel() {
        viewModelScope.launch {
            chatterboxModelManager.downloadAndInstall()
        }
    }

    fun deleteChatterboxModel() {
        viewModelScope.launch {
            ttsController.pause()
            chatterboxModelManager.deleteInstalledModel()
        }
    }

    fun downloadExtraModel(model: ExtraModel) {
        viewModelScope.launch { extraModelManagers.getValue(model).downloadAndInstall() }
    }

    fun importExtraModel(model: ExtraModel, uri: Uri) {
        viewModelScope.launch {
            ttsController.pause()
            extraModelManagers.getValue(model).importArchive(uri)
        }
    }

    fun deleteExtraModel(model: ExtraModel) {
        viewModelScope.launch {
            ttsController.pause()
            extraModelManagers.getValue(model).delete()
        }
    }

    fun setKittenModel(size: String) {
        viewModelScope.launch { repository.updatePreferences { it.copy(kittenModel = size) } }
    }

    fun setKittenSpeakerId(id: Int) {
        viewModelScope.launch { repository.updatePreferences { it.copy(kittenSpeakerId = id) } }
    }

    fun setPiperSpeakerId(id: Int) {
        viewModelScope.launch { repository.updatePreferences { it.copy(piperSpeakerId = id) } }
    }

    fun setPocketVoiceCode(code: String) {
        viewModelScope.launch { repository.updatePreferences { it.copy(pocketVoiceCode = code) } }
    }

    /** Plays a short sample of a KittenTTS / Piper voice (while not reading). */
    fun previewVoice(speakerId: Int) = ttsController.previewVoice(speakerId)

    fun setEngineType(type: TtsEngineType) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(engineType = type) }
        }
    }

    fun setKokoroSpeakerId(speakerId: Int) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(kokoroSpeakerId = speakerId) }
        }
    }

    fun setSupertonicSpeakerId(speakerId: Int) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(supertonicSpeakerId = speakerId) }
        }
    }

    fun setSystemVoiceName(name: String) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(systemVoiceName = name) }
        }
    }

    fun setSpeechSpeed(speed: Float) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(speechSpeed = speed.coerceIn(0.5f, 2.0f)) }
        }
    }

    /** Extra pause after each sentence for the engine in use (ms at 1x). */
    fun setSentencePause(ms: Int) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(sentencePauseMs = it.sentencePauseMs + (it.engineType.name to ms.coerceIn(0, 1500))) }
        }
    }

    fun setVolume(volume: Float) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(volume = volume.coerceIn(0f, 1f)) }
        }
    }

    fun setFontSize(sizeSp: Float) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(fontSizeSp = sizeSp.coerceIn(10f, 30f)) }
        }
    }

    fun setLineHeight(multiplier: Float) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(lineHeightMultiplier = multiplier.coerceIn(1.2f, 2.0f)) }
        }
    }

    fun setTheme(theme: ReaderTheme) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(theme = theme) }
        }
    }

    fun setFont(font: ReaderFont) {
        viewModelScope.launch {
            repository.updatePreferences { it.copy(font = font) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        ambiencePlayer.release()
        aiAmbience.release()
        sceneReader.release()
        ttsController.release()
    }
}
