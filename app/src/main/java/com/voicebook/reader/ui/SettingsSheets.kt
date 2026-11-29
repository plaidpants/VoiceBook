package com.voicebook.reader.ui

import android.speech.tts.Voice
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.voicebook.reader.model.Bookmark
import com.voicebook.reader.model.Chapter
import com.voicebook.reader.model.ReaderFont
import com.voicebook.reader.model.ReaderPreferences
import com.voicebook.reader.model.ReaderTheme
import com.voicebook.reader.model.TtsEngineType
import com.voicebook.reader.tts.KokoroModelVariant
import com.voicebook.reader.tts.KokoroVoices
import com.voicebook.reader.tts.ModelInstallState
import com.voicebook.reader.tts.PhononInstallState
import com.voicebook.reader.tts.PhononVoices
import com.voicebook.reader.tts.ChatterboxInstallState
import com.voicebook.reader.tts.ChatterboxVoices
import com.voicebook.reader.tts.CustomVoice
import androidx.compose.runtime.LaunchedEffect
import com.voicebook.reader.tts.Phonon40mInstallState
import com.voicebook.reader.tts.Phonon40mModelManager
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.voicebook.reader.tts.SupertonicInstallState
import com.voicebook.reader.tts.SupertonicVoices

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsSheet(
    preferences: ReaderPreferences,
    modelInstallState: ModelInstallState,
    supertonicInstallState: SupertonicInstallState,
    phononInstallState: PhononInstallState,
    chatterboxInstallState: ChatterboxInstallState,
    phonon40mInstallState: Phonon40mInstallState,
    systemVoices: List<Voice>,
    onDismiss: () -> Unit,
    onSelectEngine: (TtsEngineType) -> Unit,
    onSelectKokoroVoice: (Int) -> Unit,
    onSelectSupertonicVoice: (Int) -> Unit,
    onSelectPhononVoice: (String) -> Unit,
    onSelectChatterboxVoice: (String) -> Unit,
    customVoices: List<CustomVoice>,
    onPickVoiceFolder: () -> Unit,
    onRefreshCustomVoices: () -> Unit,
    onSelectSystemVoice: (String) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onDownloadKokoro: (KokoroModelVariant) -> Unit,
    onImportKokoroArchive: () -> Unit,
    onDeleteKokoro: () -> Unit,
    onDownloadSupertonic: () -> Unit,
    onImportSupertonicArchive: () -> Unit,
    onDeleteSupertonic: () -> Unit,
    onDownloadPhonon: () -> Unit,
    onDeletePhonon: () -> Unit,
    onDownloadChatterbox: () -> Unit,
    onDeleteChatterbox: () -> Unit,
    onDownloadPhonon40m: (String) -> Unit,
    onDeletePhonon40m: () -> Unit
) {
    var hfToken by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { onRefreshCustomVoices() }
    val uriHandler = LocalUriHandler.current
    var genderFilter by remember { mutableStateOf("All") }
    var accentFilter by remember { mutableStateOf("All") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    text = "Voice & AI Speech Engine",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }

            item {
                Text("Speech Engine", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TtsEngineType.entries.forEach { engine ->
                        FilterChip(
                            selected = preferences.engineType == engine,
                            onClick = { onSelectEngine(engine) },
                            label = { Text(engine.label) }
                        )
                    }
                }
            }

            if (preferences.engineType == TtsEngineType.PHONON_40M) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Phonon 40M On-Device AI (Best quality)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            when (phonon40mInstallState) {
                                is Phonon40mInstallState.Installed -> {
                                    Text(
                                        text = "Installed (Gradium runtime, Q8). Non-commercial license (CC BY-NC 4.0). Uses the Phonon voice list below.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    TextButton(onClick = onDeletePhonon40m) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Remove Phonon 40M Model")
                                    }
                                }
                                is Phonon40mInstallState.Downloading -> {
                                    Text(
                                        text = phonon40mInstallState.statusText,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    LinearProgressIndicator(
                                        progress = { phonon40mInstallState.progress },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                is Phonon40mInstallState.Error, Phonon40mInstallState.NotInstalled -> {
                                    if (phonon40mInstallState is Phonon40mInstallState.Error) {
                                        Text(
                                            text = "Error: ${phonon40mInstallState.message}",
                                            color = MaterialTheme.colorScheme.error,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                    }
                                    Text(
                                        text = "Gated model (~80 MB). 1) Log in to Hugging Face and accept the terms on the model page. 2) Create a Read access token (Settings → Access Tokens) and paste it below. The token is only used for this download and isn't saved.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    TextButton(onClick = { uriHandler.openUri(Phonon40mModelManager.TERMS_URL) }) {
                                        Text("Open model page to accept terms")
                                    }
                                    OutlinedTextField(
                                        value = hfToken,
                                        onValueChange = { hfToken = it },
                                        label = { Text("Hugging Face token (hf_…)") },
                                        singleLine = true,
                                        visualTransformation = PasswordVisualTransformation(),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Button(
                                        onClick = { onDownloadPhonon40m(hfToken) },
                                        enabled = hfToken.isNotBlank(),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.CloudDownload, contentDescription = null)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Download Phonon 40M (~80 MB)")
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (preferences.engineType == TtsEngineType.CHATTERBOX_NANO) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Chatterbox Nano On-Device AI (Expressive)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            when (chatterboxInstallState) {
                                is ChatterboxInstallState.Installed -> {
                                    Text(
                                        text = "Installed (Resemble AI 110M, MIT). The first sentence after opening takes longer while the model loads. Heavier than the other engines — older phones may not keep up in real time.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    TextButton(onClick = onDeleteChatterbox) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Remove Chatterbox Nano Model")
                                    }
                                }
                                is ChatterboxInstallState.Downloading -> {
                                    Text(
                                        text = chatterboxInstallState.statusText,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    LinearProgressIndicator(
                                        progress = { chatterboxInstallState.progress },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                is ChatterboxInstallState.Error, ChatterboxInstallState.NotInstalled -> {
                                    if (chatterboxInstallState is ChatterboxInstallState.Error) {
                                        Text(
                                            text = "Error: ${chatterboxInstallState.message}",
                                            color = MaterialTheme.colorScheme.error,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                    }
                                    Text(
                                        text = "Resemble AI's 110M expressive model (community ONNX build). Large download — Wi-Fi recommended:",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Button(
                                        onClick = onDownloadChatterbox,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.CloudDownload, contentDescription = null)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Download Chatterbox Nano (~570 MB)")
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (preferences.engineType == TtsEngineType.PHONON_31M) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Phonon 31M On-Device AI (Natural)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            when (phononInstallState) {
                                is PhononInstallState.Installed -> {
                                    Text(
                                        text = "Installed (24 kHz INT8 streaming neural voice, Apache 2.0).",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    TextButton(onClick = onDeletePhonon) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Remove Phonon 31M Model")
                                    }
                                }
                                is PhononInstallState.Downloading -> {
                                    Text(
                                        text = phononInstallState.statusText,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    LinearProgressIndicator(
                                        progress = { phononInstallState.progress },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                is PhononInstallState.Error, PhononInstallState.NotInstalled -> {
                                    if (phononInstallState is PhononInstallState.Error) {
                                        Text(
                                            text = "Error: ${phononInstallState.message}",
                                            color = MaterialTheme.colorScheme.error,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                    }
                                    Text(
                                        text = "Ultra-light 31M-param model ranked #3 on tts-bench (~63 MB total):",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Button(
                                        onClick = onDownloadPhonon,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.CloudDownload, contentDescription = null)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Download Phonon 31M (~63 MB)")
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (preferences.engineType == TtsEngineType.SUPERTONIC_AI) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Supertonic-3 On-Device AI (Zero-Skip)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            when (supertonicInstallState) {
                                is SupertonicInstallState.Installed -> {
                                    Text(
                                        text = "Installed (44.1 kHz HD audio, character-indexed so no words are skipped).",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    TextButton(onClick = onDeleteSupertonic) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Remove Supertonic Model")
                                    }
                                }
                                is SupertonicInstallState.Downloading -> {
                                    Text(
                                        text = supertonicInstallState.statusText,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    LinearProgressIndicator(
                                        progress = { supertonicInstallState.progress },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                is SupertonicInstallState.Error, SupertonicInstallState.NotInstalled -> {
                                    if (supertonicInstallState is SupertonicInstallState.Error) {
                                        Text(
                                            text = "Error: ${supertonicInstallState.message}",
                                            color = MaterialTheme.colorScheme.error,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                    }
                                    Text(
                                        text = "Fast quantized INT8 neural model with 10 expressive voices and zero OOV word skipping:",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Button(
                                        onClick = onDownloadSupertonic,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.CloudDownload, contentDescription = null)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Download Supertonic-3 AI (~123 MB)")
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    TextButton(
                                        onClick = onImportSupertonicArchive,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Import .tar.bz2 from Phone Storage")
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Kokoro-82M On-Device AI Model",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        Spacer(modifier = Modifier.height(6.dp))
                        when (modelInstallState) {
                            is ModelInstallState.Installed -> {
                                Text(
                                    text = "Installed and ready for offline expressive narration.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                TextButton(onClick = onDeleteKokoro) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Remove Downloaded Model")
                                }
                            }
                            is ModelInstallState.Downloading -> {
                                Text(
                                    text = modelInstallState.statusText,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                LinearProgressIndicator(
                                    progress = { modelInstallState.progress },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            is ModelInstallState.Error, ModelInstallState.NotInstalled -> {
                                if (modelInstallState is ModelInstallState.Error) {
                                    Text(
                                        text = "Error: ${modelInstallState.message}",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                }
                                Text(
                                    text = "Choose a voice pack to run 100% offline on your phone:",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Button(
                                    onClick = { onDownloadKokoro(KokoroModelVariant.MULTI_LANG) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.CloudDownload, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Download Multi-Lang (53 Voices, ~333 MB)")
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                OutlinedButton(
                                    onClick = { onDownloadKokoro(KokoroModelVariant.ENGLISH_COMPACT) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Download English Compact (~304 MB)")
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                TextButton(
                                    onClick = onImportKokoroArchive,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Import .tar.bz2 from Phone Storage")
                                }
                            }
                        }
                    }
                }
            }
            }

            item {
                Text(
                    text = "Speed: ${String.format("%.2fx", preferences.speechSpeed)}",
                    style = MaterialTheme.typography.titleSmall
                )
                Slider(
                    value = preferences.speechSpeed,
                    onValueChange = onSpeedChange,
                    valueRange = 0.5f..2.0f
                )
                Text(
                    text = "Volume: ${(preferences.volume * 100).toInt()}%",
                    style = MaterialTheme.typography.titleSmall
                )
                Slider(
                    value = preferences.volume,
                    onValueChange = onVolumeChange,
                    valueRange = 0f..1f
                )
            }

            if (preferences.engineType == TtsEngineType.PHONON_31M || preferences.engineType == TtsEngineType.PHONON_40M) {
                item {
                    Text("Select Phonon Voice", style = MaterialTheme.typography.titleSmall)
                }
                items(PhononVoices.allVoices, key = { it.code }) { voice ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectPhononVoice(voice.code) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = preferences.phononVoiceCode == voice.code,
                            onClick = { onSelectPhononVoice(voice.code) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${voice.name} (${voice.accent} ${voice.gender})",
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = voice.style,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else if (preferences.engineType == TtsEngineType.SUPERTONIC_AI) {
                item {
                    Text("Select Supertonic AI Voice", style = MaterialTheme.typography.titleSmall)
                }
                items(SupertonicVoices.allVoices, key = { it.speakerId }) { voice ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectSupertonicVoice(voice.speakerId) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = preferences.supertonicSpeakerId == voice.speakerId,
                            onClick = { onSelectSupertonicVoice(voice.speakerId) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${voice.name} (${voice.gender})",
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = voice.style,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else if (preferences.engineType == TtsEngineType.KOKORO_AI) {
                item {
                    Text("Select Kokoro AI Voice", style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("All", "Female", "Male").forEach { g ->
                            FilterChip(
                                selected = genderFilter == g,
                                onClick = { genderFilter = g },
                                label = { Text(g) }
                            )
                        }
                        listOf("All", "American", "British").forEach { a ->
                            FilterChip(
                                selected = accentFilter == a,
                                onClick = { accentFilter = a },
                                label = { Text(if (a == "All") "All Accents" else a) }
                            )
                        }
                    }
                }

                val filtered = KokoroVoices.allVoices.filter { v ->
                    (genderFilter == "All" || v.gender == genderFilter) &&
                        (accentFilter == "All" || v.accent == accentFilter)
                }

                items(filtered, key = { it.speakerId }) { voice ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectKokoroVoice(voice.speakerId) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = preferences.kokoroSpeakerId == voice.speakerId,
                            onClick = { onSelectKokoroVoice(voice.speakerId) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${voice.name} (${voice.accent} ${voice.gender})",
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = voice.style,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else if (preferences.engineType == TtsEngineType.CHATTERBOX_NANO) {
                item {
                    Text("Select Chatterbox Nano Voice", style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Chatterbox imitates a short sample clip. Each voice is prepared once the first time you play it (a few seconds).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                item {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Your voices (voice cloning)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = if (preferences.chatterboxVoiceFolderUri == null) {
                            "Pick a folder of audio clips (wav, mp3, m4a…). Each clip becomes a voice. Best results: 5–10 s of one person speaking clearly, no music. Only use voices you have permission to use."
                        } else {
                            "${customVoices.size} clip(s) found. Clips are trimmed to 10 s; the first use of each takes a few extra seconds. Only use voices you have permission to use."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row {
                        TextButton(onClick = onPickVoiceFolder) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (preferences.chatterboxVoiceFolderUri == null) "Choose voice folder" else "Change folder")
                        }
                        if (preferences.chatterboxVoiceFolderUri != null) {
                            TextButton(onClick = onRefreshCustomVoices) { Text("Rescan") }
                        }
                    }
                }
                items(customVoices, key = { "cbc_" + it.code }) { voice ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectChatterboxVoice(voice.code) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = preferences.chatterboxVoiceCode == voice.code,
                            onClick = { onSelectChatterboxVoice(voice.code) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = voice.name, fontWeight = FontWeight.Medium)
                    }
                }
                item {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Built-in voices", style = MaterialTheme.typography.titleSmall)
                }
                items(ChatterboxVoices.allVoices, key = { "cb_" + it.code }) { voice ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectChatterboxVoice(voice.code) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = preferences.chatterboxVoiceCode == voice.code,
                            onClick = { onSelectChatterboxVoice(voice.code) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${voice.name} (${voice.accent} ${voice.gender})",
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = voice.style,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                item {
                    Text("System TTS Voices", style = MaterialTheme.typography.titleSmall)
                }
                items(systemVoices.take(25), key = { it.name }) { voice ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectSystemVoice(voice.name) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = preferences.systemVoiceName == voice.name,
                            onClick = { onSelectSystemVoice(voice.name) }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(voice.name, fontWeight = FontWeight.Medium)
                            Text(
                                voice.locale.displayName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DisplaySettingsSheet(
    preferences: ReaderPreferences,
    onDismiss: () -> Unit,
    onSelectTheme: (ReaderTheme) -> Unit,
    onSelectFont: (ReaderFont) -> Unit,
    onFontSizeChange: (Float) -> Unit,
    onLineHeightChange: (Float) -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Reading Appearance",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            Text("Theme", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReaderTheme.entries.forEach { theme ->
                    FilterChip(
                        selected = preferences.theme == theme,
                        onClick = { onSelectTheme(theme) },
                        label = { Text(theme.label) },
                        leadingIcon = if (preferences.theme == theme) {
                            { Icon(Icons.Default.Check, contentDescription = null) }
                        } else null
                    )
                }
            }

            Text("Font Family", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReaderFont.entries.forEach { font ->
                    FilterChip(
                        selected = preferences.font == font,
                        onClick = { onSelectFont(font) },
                        label = { Text(font.label) }
                    )
                }
            }

            Text("Text Size: ${preferences.fontSizeSp.toInt()} sp", style = MaterialTheme.typography.titleSmall)
            Slider(
                value = preferences.fontSizeSp,
                onValueChange = onFontSizeChange,
                valueRange = 10f..30f
            )

            Text(
                text = "Line Spacing: ${String.format("%.2fx", preferences.lineHeightMultiplier)}",
                style = MaterialTheme.typography.titleSmall
            )
            Slider(
                value = preferences.lineHeightMultiplier,
                onValueChange = onLineHeightChange,
                valueRange = 1.2f..2.0f
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NavigationSheet(
    chapters: List<Chapter>,
    bookmarks: List<Bookmark>,
    onDismiss: () -> Unit,
    onSelectChapter: (Chapter) -> Unit,
    onSelectBookmark: (Bookmark) -> Unit,
    onRemoveBookmark: (String) -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth()) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Chapters (${chapters.size})") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Bookmarks (${bookmarks.size})") }
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(380.dp)
                    .padding(horizontal = 16.dp)
            ) {
                if (selectedTab == 0) {
                    items(chapters, key = { it.index }) { chapter ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectChapter(chapter) }
                                .padding(vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = chapter.title,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Page ${chapter.startPage + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        HorizontalDivider()
                    }
                } else {
                    if (bookmarks.isEmpty()) {
                        item {
                            Text(
                                text = "No bookmarks yet. Tap the bookmark icon in the reader to mark a page.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 24.dp)
                            )
                        }
                    } else {
                        items(bookmarks, key = { it.id }) { bm ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectBookmark(bm) }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Page ${bm.pageIndex + 1}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = bm.snippet,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                                IconButton(onClick = { onRemoveBookmark(bm.id) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete bookmark")
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}
