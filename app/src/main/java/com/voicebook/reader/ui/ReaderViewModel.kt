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

class ReaderViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = LibraryRepository(application)
    val modelManager = KokoroModelManager(application)
    val supertonicModelManager = SupertonicModelManager(application)
    val phononModelManager = PhononModelManager(application)
    val chatterboxModelManager = ChatterboxModelManager(application)
    val phonon40mModelManager = Phonon40mModelManager(application)
    private val ttsController = TtsController(
        context = application,
        modelManager = modelManager,
        supertonicModelManager = supertonicModelManager,
        phononModelManager = phononModelManager,
        chatterboxModelManager = chatterboxModelManager,
        phonon40mModelManager = phonon40mModelManager,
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
    val systemVoices = ttsController.systemVoices

    private val _activeBook = MutableStateFlow<ParsedBook?>(null)
    val activeBook: StateFlow<ParsedBook?> = _activeBook.asStateFlow()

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
        if (syncPlaybackCursor || !playbackState.value.isPlaying) {
            _followPlaybackPage.value = true
            ttsController.setManualCursor(safePage)
        } else {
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
        _followPlaybackPage.value = true
        if (!playbackState.value.isPlaying && _viewingPageIndex.value != playbackState.value.currentPageIndex) {
            val book = _activeBook.value
            val pageFirstSentence = book?.pages?.getOrNull(_viewingPageIndex.value)
                ?.paragraphs?.firstOrNull()?.sentences?.firstOrNull()?.index
            if (pageFirstSentence != null) {
                ttsController.playFrom(pageFirstSentence)
                return
            }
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

    fun downloadPhonon40mModel(hfToken: String) {
        viewModelScope.launch {
            phonon40mModelManager.downloadAndInstall(hfToken)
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
        ttsController.release()
    }
}
