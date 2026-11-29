package com.voicebook.reader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.voicebook.reader.ui.DisplaySettingsSheet
import com.voicebook.reader.ui.LibraryScreen
import com.voicebook.reader.ui.NavigationSheet
import com.voicebook.reader.ui.ReaderScreen
import com.voicebook.reader.ui.ReaderViewModel
import com.voicebook.reader.ui.VoiceSettingsSheet

class MainActivity : ComponentActivity() {

    private val viewModel: ReaderViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                VoiceBookApp(
                    viewModel = viewModel,
                    onTakePersistablePermission = { uri ->
                        runCatching {
                            contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun VoiceBookApp(
    viewModel: ReaderViewModel,
    onTakePersistablePermission: (android.net.Uri) -> Unit
) {
    val recentBooks by viewModel.recentBooks.collectAsState()
    val preferences by viewModel.preferences.collectAsState()
    val modelInstallState by viewModel.modelInstallState.collectAsState()
    val supertonicInstallState by viewModel.supertonicInstallState.collectAsState()
    val phononInstallState by viewModel.phononInstallState.collectAsState()
    val chatterboxInstallState by viewModel.chatterboxInstallState.collectAsState()
    val phonon40mInstallState by viewModel.phonon40mInstallState.collectAsState()
    val customVoices by viewModel.customVoices.collectAsState()
    val followPlayback by viewModel.followPlaybackPage.collectAsState()
    val playbackState by viewModel.playbackState.collectAsState()
    val systemVoices by viewModel.systemVoices.collectAsState()
    val activeBook by viewModel.activeBook.collectAsState()
    val viewingPageIndex by viewModel.viewingPageIndex.collectAsState()
    val isLoadingBook by viewModel.isLoadingBook.collectAsState()
    val loadError by viewModel.loadError.collectAsState()

    var showVoiceSheet by remember { mutableStateOf(false) }
    var showDisplaySheet by remember { mutableStateOf(false) }
    var showNavSheet by remember { mutableStateOf(false) }

    val context = androidx.compose.ui.platform.LocalContext.current
    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {}

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val openBookLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onTakePersistablePermission(uri)
            viewModel.openBookUri(uri)
        }
    }

    val pickVoiceFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            onTakePersistablePermission(uri)
            viewModel.setChatterboxVoiceFolder(uri)
        }
    }

    val importModelLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importKokoroArchive(uri)
        }
    }

    val importSupertonicLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importSupertonicArchive(uri)
        }
    }

    val book = activeBook
    if (book == null) {
        LibraryScreen(
            recentBooks = recentBooks,
            preferences = preferences,
            modelInstallState = modelInstallState,
            supertonicInstallState = supertonicInstallState,
            phononInstallState = phononInstallState,
            chatterboxInstallState = chatterboxInstallState,
            phonon40mInstallState = phonon40mInstallState,
            isLoadingBook = isLoadingBook,
            loadError = loadError,
            onOpenFilePicker = {
                openBookLauncher.launch(
                    arrayOf(
                        "application/epub+zip",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        "text/plain",
                        "*/*"
                    )
                )
            },
            onOpenRecentBook = viewModel::openRecentBook,
            onDeleteRecentBook = viewModel::removeRecentBook,
            onOpenVoiceSetup = { showVoiceSheet = true },
            onDismissError = viewModel::clearLoadError
        )
    } else {
        val currentBookBookmarks = recentBooks.firstOrNull { it.id == book.id }?.bookmarks.orEmpty()
        ReaderScreen(
            book = book,
            viewingPageIndex = viewingPageIndex,
            playbackState = playbackState,
            modelInstallState = modelInstallState,
            preferences = preferences,
            bookmarks = currentBookBookmarks,
            onBack = viewModel::closeBook,
            onTurnPage = viewModel::turnPage,
            onGoToPage = { pageIdx -> viewModel.goToPage(pageIdx, syncPlaybackCursor = false) },
            onTapSentence = viewModel::tapSentence,
            onTogglePlayPause = viewModel::togglePlayPause,
            onStepSentence = viewModel::stepSentence,
            onToggleBookmark = viewModel::toggleBookmarkOnCurrentPage,
            onOpenNavigation = { showNavSheet = true },
            onOpenVoiceSettings = { showVoiceSheet = true },
            onOpenDisplaySettings = { showDisplaySheet = true },
            followPlayback = followPlayback,
            onUserScrolledAway = viewModel::stopFollowingPlayback,
            onReturnToNarration = viewModel::returnToNarration,
            onFontSizeChange = viewModel::setFontSize
        )

        if (showDisplaySheet) {
            DisplaySettingsSheet(
                preferences = preferences,
                onDismiss = { showDisplaySheet = false },
                onSelectTheme = viewModel::setTheme,
                onSelectFont = viewModel::setFont,
                onFontSizeChange = viewModel::setFontSize,
                onLineHeightChange = viewModel::setLineHeight
            )
        }

        if (showNavSheet) {
            NavigationSheet(
                chapters = book.chapters,
                bookmarks = currentBookBookmarks,
                onDismiss = { showNavSheet = false },
                onSelectChapter = { chapter ->
                    showNavSheet = false
                    viewModel.goToPage(chapter.startPage, syncPlaybackCursor = true)
                },
                onSelectBookmark = { bm ->
                    showNavSheet = false
                    viewModel.jumpToBookmark(bm)
                },
                onRemoveBookmark = viewModel::removeBookmark
            )
        }
    }

    if (showVoiceSheet) {
        VoiceSettingsSheet(
            preferences = preferences,
            modelInstallState = modelInstallState,
            supertonicInstallState = supertonicInstallState,
            phononInstallState = phononInstallState,
            chatterboxInstallState = chatterboxInstallState,
            phonon40mInstallState = phonon40mInstallState,
            systemVoices = systemVoices,
            onDismiss = { showVoiceSheet = false },
            onSelectEngine = viewModel::setEngineType,
            onSelectKokoroVoice = viewModel::setKokoroSpeakerId,
            onSelectSupertonicVoice = viewModel::setSupertonicSpeakerId,
            onSelectPhononVoice = viewModel::setPhononVoiceCode,
            onSelectChatterboxVoice = viewModel::setChatterboxVoiceCode,
            customVoices = customVoices,
            onPickVoiceFolder = { pickVoiceFolderLauncher.launch(null) },
            onRefreshCustomVoices = viewModel::refreshCustomVoices,
            onSelectSystemVoice = viewModel::setSystemVoiceName,
            onSpeedChange = viewModel::setSpeechSpeed,
            onVolumeChange = viewModel::setVolume,
            onDownloadKokoro = viewModel::downloadKokoroModel,
            onImportKokoroArchive = {
                importModelLauncher.launch(arrayOf("application/x-bzip2", "application/octet-stream", "*/*"))
            },
            onDeleteKokoro = viewModel::deleteKokoroModel,
            onDownloadSupertonic = viewModel::downloadSupertonicModel,
            onImportSupertonicArchive = {
                importSupertonicLauncher.launch(arrayOf("application/x-bzip2", "application/octet-stream", "*/*"))
            },
            onDeleteSupertonic = viewModel::deleteSupertonicModel,
            onDownloadPhonon = viewModel::downloadPhononModel,
            onDeletePhonon = viewModel::deletePhononModel,
            onDownloadChatterbox = viewModel::downloadChatterboxModel,
            onDeleteChatterbox = viewModel::deleteChatterboxModel,
            onDownloadPhonon40m = viewModel::downloadPhonon40mModel,
            onDeletePhonon40m = viewModel::deletePhonon40mModel
        )
    }
}
