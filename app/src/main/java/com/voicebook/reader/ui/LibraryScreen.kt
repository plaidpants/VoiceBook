package com.voicebook.reader.ui

import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voicebook.reader.model.ReaderPreferences
import com.voicebook.reader.model.RecentBook
import com.voicebook.reader.model.TtsEngineType
import com.voicebook.reader.tts.ModelInstallState
import com.voicebook.reader.tts.PhononInstallState
import com.voicebook.reader.tts.ChatterboxInstallState
import com.voicebook.reader.tts.Phonon40mInstallState
import com.voicebook.reader.tts.SupertonicInstallState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    recentBooks: List<RecentBook>,
    preferences: ReaderPreferences,
    modelInstallState: ModelInstallState,
    supertonicInstallState: SupertonicInstallState,
    phononInstallState: PhononInstallState,
    chatterboxInstallState: ChatterboxInstallState,
    phonon40mInstallState: Phonon40mInstallState,
    isLoadingBook: Boolean,
    loadError: String?,
    onOpenFilePicker: () -> Unit,
    onOpenRecentBook: (RecentBook) -> Unit,
    onDeleteRecentBook: (String) -> Unit,
    onOpenVoiceSetup: () -> Unit,
    onDismissError: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.AutoStories,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        // one line, shrunk to fit beside the engine chip (never split mid-word)
                        val baseSize = MaterialTheme.typography.titleLarge.fontSize
                        var titleSize by remember { mutableStateOf(baseSize) }
                        var titleFits by remember { mutableStateOf(false) }
                        Text(
                            "VoiceBook",
                            fontWeight = FontWeight.Bold,
                            fontSize = titleSize,
                            maxLines = 1,
                            softWrap = false,
                            onTextLayout = { layout ->
                                if (layout.hasVisualOverflow && titleSize.value > 12f) titleSize = titleSize * 0.92f
                                else titleFits = true
                            },
                            modifier = Modifier.drawWithContent { if (titleFits) drawContent() }
                        )
                    }
                },
                actions = {
                    AssistChip(
                        onClick = onOpenVoiceSetup,
                        label = {
                            val chipText = when (preferences.engineType) {
                                TtsEngineType.KOKORO_AI -> when (modelInstallState) {
                                    is ModelInstallState.Installed -> "Kokoro AI Ready"
                                    is ModelInstallState.Downloading -> "Installing Kokoro..."
                                    else -> "Setup Kokoro AI"
                                }
                                TtsEngineType.SUPERTONIC_AI -> when (supertonicInstallState) {
                                    is SupertonicInstallState.Installed -> "Supertonic Ready"
                                    is SupertonicInstallState.Downloading -> "Installing Supertonic..."
                                    else -> "Setup Supertonic"
                                }
                                TtsEngineType.PHONON_31M -> when (phononInstallState) {
                                    is PhononInstallState.Installed -> "Phonon 31M Ready"
                                    is PhononInstallState.Downloading -> "Installing Phonon..."
                                    else -> "Setup Phonon 31M"
                                }
                                TtsEngineType.PHONON_40M -> when (phonon40mInstallState) {
                                    is Phonon40mInstallState.Installed -> "Phonon 40M Ready"
                                    is Phonon40mInstallState.Downloading -> "Installing Phonon 40M..."
                                    else -> "Setup Phonon 40M"
                                }
                                TtsEngineType.CHATTERBOX_NANO -> when (chatterboxInstallState) {
                                    is ChatterboxInstallState.Installed -> "Chatterbox Ready"
                                    is ChatterboxInstallState.Downloading -> "Installing Chatterbox..."
                                    else -> "Setup Chatterbox Nano"
                                }
                                TtsEngineType.KITTEN_TTS -> "KittenTTS"
                                TtsEngineType.PIPER_LIBRITTS -> "Piper LibriTTS"
                                TtsEngineType.POCKET_TTS -> "Pocket TTS"
                                TtsEngineType.SYSTEM_TTS -> "System TTS"
                            }
                            Text(chipText, maxLines = 1)
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        modifier = Modifier.padding(end = 12.dp)
                    )
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (isLoadingBook) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            Spacer(modifier = Modifier.width(12.dp))
                            Text("Opening ebook and preparing pages...")
                        }
                    }
                }
            }

            if (loadError != null) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = loadError,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            FilledTonalButton(onClick = onDismissError) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }

            item {
                Button(
                    onClick = onOpenFilePicker,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("Open Ebook (EPUB, DOCX or TXT)", style = MaterialTheme.typography.titleMedium)
                }
            }

            if (modelInstallState !is ModelInstallState.Installed) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "Expressive On-Device AI Voice",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Download the offline Kokoro-82M neural voice pack for natural, expressive narration in real time. Android System TTS is also ready immediately.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            FilledTonalButton(onClick = onOpenVoiceSetup) {
                                Icon(Icons.Default.GraphicEq, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Configure AI Voice Model")
                            }
                        }
                    }
                }
            }

            val continueBook = recentBooks.firstOrNull()
            if (continueBook != null) {
                item {
                    Text(
                        text = "Continue Reading",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    ContinueReadingCard(
                        book = continueBook,
                        onClick = { onOpenRecentBook(continueBook) }
                    )
                }
            }

            if (recentBooks.isNotEmpty()) {
                item {
                    Text(
                        text = "Recent Books",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                items(recentBooks, key = { it.id }) { book ->
                    RecentBookRow(
                        book = book,
                        onOpen = { onOpenRecentBook(book) },
                        onDelete = { onDeleteRecentBook(book.id) }
                    )
                }
            } else {
                item {
                    Surface(
                        tonalElevation = 1.dp,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoStories,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "No books opened yet",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Tap \"Open Ebook\" above to select an .epub, .docx or .txt file from your phone.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinueReadingCard(book: RecentBook, onClick: () -> Unit) {
    val progress = ((book.lastPageIndex + 1).toFloat() / book.totalPages.coerceAtLeast(1).toFloat())
        .coerceIn(0f, 1f)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = book.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${book.author} • ${book.format}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                FilledTonalButton(onClick = onClick) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Resume")
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Page ${book.lastPageIndex + 1} of ${book.totalPages} • ${(progress * 100).toInt()}%",
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}

@Composable
private fun RecentBookRow(
    book: RecentBook,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${book.format} • Page ${book.lastPageIndex + 1} of ${book.totalPages}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (book.bookmarks.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Bookmark,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${book.bookmarks.size} bookmark(s)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Remove from recent"
                )
            }
        }
    }
}
