package com.voicebook.reader.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.InputChip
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
import com.voicebook.reader.tts.CastEntry
import com.voicebook.reader.tts.VoiceCasting
import com.voicebook.reader.tts.CastVoices
import kotlin.math.roundToInt
import com.voicebook.reader.tts.ExtraInstallState
import com.voicebook.reader.tts.ExtraModel
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import com.voicebook.reader.parser.DialogueAnalyzer
import androidx.compose.material3.Switch
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.heightIn
import com.voicebook.reader.tts.CustomVoice
import androidx.compose.runtime.LaunchedEffect
import com.voicebook.reader.tts.Phonon40mInstallState
import com.voicebook.reader.tts.Phonon40mModelManager
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.voicebook.reader.tts.SupertonicInstallState
import com.voicebook.reader.tts.SupertonicVoices
import com.voicebook.reader.parser.Ambience
import com.voicebook.reader.parser.Space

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
    cast: List<CastEntry> = emptyList(),
    onSetCharacterVoices: (Boolean) -> Unit = {},
    onSetDialogueVoice: (String, Int) -> Unit = { _, _ -> },
    onSetCastVoice: (String, Int?) -> Unit = { _, _ -> },
    systemCast: List<VoiceCasting.SystemCastEntry> = emptyList(),
    onSetSystemDialogueVoice: (String, String?) -> Unit = { _, _ -> },
    onSetSystemCastVoice: (String, String?) -> Unit = { _, _ -> },
    engineCast: List<CastVoices.Entry> = emptyList(),
    onSetEngineDialogueVoice: (String, String) -> Unit = { _, _ -> },
    onSetEngineCastVoice: (String, String?) -> Unit = { _, _ -> },
    extraInstallStates: Map<ExtraModel, ExtraInstallState> = emptyMap(),
    onDownloadExtra: (ExtraModel) -> Unit = {},
    onDeleteExtra: (ExtraModel) -> Unit = {},
    onImportExtra: (ExtraModel) -> Unit = {},
    onSetKittenModel: (String) -> Unit = {},
    onSelectKittenVoice: (Int) -> Unit = {},
    onSelectPiperVoice: (Int) -> Unit = {},
    onSelectPocketVoice: (String) -> Unit = {},
    onPreviewVoice: (Int) -> Unit = {},
    currentAmbience: Ambience? = null,
    nowPlayingSound: String? = null,
    ambienceSummary: String? = null,
    ambiencePreview: Ambience? = null,
    onSetAmbienceEnabled: (Boolean) -> Unit = {},
    onSetAmbienceVolume: (Float) -> Unit = {},
    onPreviewAmbience: (Ambience?) -> Unit = {},
    stableAudioState: ExtraInstallState = ExtraInstallState.NotInstalled,
    aiStatus: com.voicebook.reader.tts.AiAmbience.Status = com.voicebook.reader.tts.AiAmbience.Status(),
    aiBookInfo: String? = null,
    onSetAiAmbience: (Boolean) -> Unit = {},
    onDownloadStableAudio: (String) -> Unit = {},
    onImportStableAudio: () -> Unit = {},
    onDeleteStableAudio: () -> Unit = {},
    onPrepareAiSounds: () -> Unit = {},
    onCancelAiSounds: () -> Unit = {},
    onClearAiSounds: () -> Unit = {},
    savedHfToken: String? = null,
    onForgetHfToken: () -> Unit = {},
    smartScenes: SmartScenesUi? = null,
    bookSounds: List<ReaderViewModel.BookSound> = emptyList(),
    aiPreview: String? = null,
    onPreviewAiSound: (String?) -> Unit = {},
    onMakeAiSound: (String) -> Unit = {},
    onRemakeAiSound: (String) -> Unit = {},
    aiStoreInfo: String? = null,
    userSounds: List<String> = emptyList(),
    userSoundError: String? = null,
    onAddUserSound: () -> Unit = {},
    onDeleteUserSound: (String) -> Unit = {},
    onSetAiSoundTakes: (Int) -> Unit = {},
    currentSpace: Space? = null,
    spaceSummary: String? = null,
    onSetRoomAcoustics: (Boolean) -> Unit = {},
    onSetRoomAcousticsStrength: (Float) -> Unit = {},
    onSelectSupertonicVoice: (Int) -> Unit,
    onSelectPhononVoice: (String) -> Unit,
    onSelectChatterboxVoice: (String) -> Unit,
    customVoices: List<CustomVoice>,
    onPickVoiceFolder: () -> Unit,
    onRefreshCustomVoices: () -> Unit,
    onSelectSystemVoice: (String) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSentencePauseChange: (Int) -> Unit = {},
    onRecast: () -> Unit = {},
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
    // a token that worked for an earlier download is filled in (gated models still need access granted on their page)
    var hfToken by remember(savedHfToken) { mutableStateOf(savedHfToken.orEmpty()) }
    // Voice picker for character voices: (title, current id, allow "Auto", on pick)
    var picker by remember { mutableStateOf<VoicePickRequest?>(null) }
    var systemPicker by remember { mutableStateOf<SystemPickRequest?>(null) }
    var enginePicker by remember { mutableStateOf<EnginePickRequest?>(null) }
    var piperFilter by remember { mutableStateOf("All") }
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
            } else if (preferences.engineType == TtsEngineType.KITTEN_TTS || preferences.engineType == TtsEngineType.PIPER_LIBRITTS ||
                preferences.engineType == TtsEngineType.POCKET_TTS
            ) {
                item {
                    ExtraEngineCard(
                        preferences = preferences,
                        states = extraInstallStates,
                        onDownload = onDownloadExtra,
                        onDelete = onDeleteExtra,
                        onImport = onImportExtra,
                        onSetKittenModel = onSetKittenModel
                    )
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
                val pauseMs = preferences.sentencePauseMs[preferences.engineType.name] ?: 0
                Text(
                    text = "Pause between sentences: " + if (pauseMs == 0) "off" else String.format("%.2f s", pauseMs / 1000f),
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    "Saved for this engine only. Paragraph breaks get a little longer.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = pauseMs.toFloat(),
                    onValueChange = { onSentencePauseChange((it / 50f).roundToInt() * 50) },
                    valueRange = 0f..1000f,
                    steps = 19
                )
            }

            item {
                AmbienceCard(
                    preferences = preferences,
                    current = currentAmbience,
                    nowPlaying = nowPlayingSound,
                    userSounds = userSounds,
                    userSoundError = userSoundError,
                    previewingAi = aiPreview,
                    onPreviewAi = onPreviewAiSound,
                    onAddUserSound = onAddUserSound,
                    onDeleteUserSound = onDeleteUserSound,
                    summary = ambienceSummary,
                    preview = ambiencePreview,
                    onToggle = onSetAmbienceEnabled,
                    onVolume = onSetAmbienceVolume,
                    onPreview = onPreviewAmbience
                )
            }

            item {
                AiSoundCard(
                    preferences = preferences,
                    state = stableAudioState,
                    status = aiStatus,
                    bookInfo = aiBookInfo,
                    onToggle = onSetAiAmbience,
                    onDownload = onDownloadStableAudio,
                    onImport = onImportStableAudio,
                    onDelete = onDeleteStableAudio,
                    onPrepare = onPrepareAiSounds,
                    onCancel = onCancelAiSounds,
                    onClear = onClearAiSounds,
                    savedToken = savedHfToken,
                    onForgetToken = onForgetHfToken,
                    sounds = bookSounds,
                    previewing = aiPreview,
                    onPreviewSound = onPreviewAiSound,
                    onMakeSound = onMakeAiSound,
                    onRemakeSound = onRemakeAiSound,
                    storeInfo = aiStoreInfo,
                    onSetTakes = onSetAiSoundTakes
                )
            }

            if (smartScenes != null && stableAudioState is ExtraInstallState.Installed) {
                item { SmartScenesCard(preferences, smartScenes) }
            }

            item {
                RoomAcousticsCard(
                    preferences = preferences,
                    current = currentSpace,
                    summary = spaceSummary,
                    onToggle = onSetRoomAcoustics,
                    onStrength = onSetRoomAcousticsStrength
                )
            }

            if (preferences.engineType == TtsEngineType.PHONON_31M || preferences.engineType == TtsEngineType.PHONON_40M) {
                item {
                    EngineCharacterVoicesCard(preferences.engineType, preferences, engineCast, onSetCharacterVoices, onPick = { enginePicker = it }, onRecast = onRecast)
                    Spacer(modifier = Modifier.height(10.dp))
                }
                item {
                    Text(if (preferences.characterVoices) "Narrator Voice" else "Select Phonon Voice", style = MaterialTheme.typography.titleSmall)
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
                    EngineCharacterVoicesCard(preferences.engineType, preferences, engineCast, onSetCharacterVoices, onPick = { enginePicker = it }, onRecast = onRecast)
                    Spacer(modifier = Modifier.height(10.dp))
                }
                item {
                    Text(if (preferences.characterVoices) "Narrator Voice" else "Select Supertonic AI Voice", style = MaterialTheme.typography.titleSmall)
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
                    CharacterVoicesCard(
                        preferences = preferences,
                        cast = cast,
                        onToggle = onSetCharacterVoices,
                        onPick = { picker = it },
                        onRecast = onRecast
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
                item {
                    Text(
                        if (preferences.characterVoices) "Narrator Voice" else "Select Kokoro AI Voice",
                        style = MaterialTheme.typography.titleSmall
                    )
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
            } else if (preferences.engineType == TtsEngineType.KITTEN_TTS || preferences.engineType == TtsEngineType.PIPER_LIBRITTS) {
                val isPiper = preferences.engineType == TtsEngineType.PIPER_LIBRITTS
                item {
                    EngineCharacterVoicesCard(preferences.engineType, preferences, engineCast, onSetCharacterVoices, onPick = { enginePicker = it }, onRecast = onRecast)
                    Spacer(modifier = Modifier.height(10.dp))
                }
                item {
                    Text(if (preferences.characterVoices) "Narrator Voice" else "Select Voice", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Tap ▶ to hear a voice (while the book isn't playing)." +
                            if (isPiper) " Male / female is estimated from each voice's pitch." else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (isPiper) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("All", "Female", "Male", "Neutral").forEach { g ->
                                FilterChip(selected = piperFilter == g, onClick = { piperFilter = g }, label = { Text(g) })
                            }
                        }
                    }
                }
                val rows: List<Triple<Int, String, String>> = if (isPiper) {
                    com.voicebook.reader.tts.PiperVoices.allVoices
                        .filter { piperFilter == "All" || it.gender == piperFilter }
                        .map { Triple(it.speakerId, "${it.name} (${it.gender})", it.detail) }
                } else {
                    com.voicebook.reader.tts.KittenVoices.allVoices.map { Triple(it.speakerId, "${it.name} (${it.gender})", "KittenTTS voice") }
                }
                val selectedId = if (isPiper) preferences.piperSpeakerId else preferences.kittenSpeakerId
                items(rows, key = { "x_" + it.first }) { (id, name, detail) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { if (isPiper) onSelectPiperVoice(id) else onSelectKittenVoice(id) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selectedId == id, onClick = { if (isPiper) onSelectPiperVoice(id) else onSelectKittenVoice(id) })
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.Medium)
                            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { onPreviewVoice(id) }) {
                            Icon(androidx.compose.material.icons.Icons.Default.PlayArrow, contentDescription = "Hear this voice")
                        }
                    }
                }
            } else if (preferences.engineType == TtsEngineType.POCKET_TTS) {
                item {
                    Text("Voice to clone", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Pocket TTS copies the voice in a short sample: the built-in samples below, or clips from your voice folder " +
                            "(the same folder as Chatterbox; 5–15 seconds of clear speech works best).",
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
                items(customVoices, key = { "pc_" + it.code }) { voice ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onSelectPocketVoice(voice.code) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = preferences.pocketVoiceCode == voice.code, onClick = { onSelectPocketVoice(voice.code) })
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = voice.name, fontWeight = FontWeight.Medium)
                    }
                }
                items(ChatterboxVoices.allVoices, key = { "pb_" + it.code }) { voice ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onSelectPocketVoice(voice.code) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = preferences.pocketVoiceCode == voice.code, onClick = { onSelectPocketVoice(voice.code) })
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (voice.code == ChatterboxVoices.DEFAULT_CODE) "Default (Pocket's sample)" else "${voice.name} (${voice.accent} ${voice.gender})",
                                fontWeight = FontWeight.Medium
                            )
                            Text(voice.style, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    SystemCharacterVoicesCard(
                        preferences = preferences,
                        cast = systemCast,
                        onToggle = onSetCharacterVoices,
                        onPick = { systemPicker = it },
                        onRecast = onRecast
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
                item {
                    Text(
                        if (preferences.characterVoices) "Narrator Voice (System TTS)" else "System TTS Voices",
                        style = MaterialTheme.typography.titleSmall
                    )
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
    enginePicker?.let { req ->
        EngineVoicePickerDialog(
            engine = preferences.engineType,
            request = req,
            onDismiss = { enginePicker = null },
            onPicked = { key ->
                enginePicker = null
                when (val target = req.target) {
                    is PickTarget.Default -> onSetEngineDialogueVoice(target.kind, key ?: return@EngineVoicePickerDialog)
                    is PickTarget.Character -> onSetEngineCastVoice(target.name, key)
                }
            }
        )
    }
    systemPicker?.let { req ->
        SystemVoicePickerDialog(
            request = req,
            voices = systemVoices,
            narratorVoice = preferences.systemVoiceName,
            onDismiss = { systemPicker = null },
            onPicked = { name ->
                systemPicker = null
                when (val target = req.target) {
                    is PickTarget.Default -> onSetSystemDialogueVoice(target.kind, name)
                    is PickTarget.Character -> onSetSystemCastVoice(target.name, name)
                }
            }
        )
    }
    picker?.let { req ->
        VoicePickerDialog(
            request = req,
            onDismiss = { picker = null },
            onPicked = { id ->
                picker = null
                when (val target = req.target) {
                    is PickTarget.Default -> onSetDialogueVoice(target.kind, id ?: return@VoicePickerDialog)
                    is PickTarget.Character -> onSetCastVoice(target.name, id)
                }
            }
        )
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

// ---- character voices ---------------------------------------------------------------------

private sealed interface PickTarget {
    data class Default(val kind: String) : PickTarget
    data class Character(val name: String) : PickTarget
}

private data class VoicePickRequest(
    val title: String,
    val currentId: Int,
    val preferGender: String?,
    val allowAuto: Boolean,
    val target: PickTarget
)

private fun voiceName(id: Int) = KokoroVoices.allVoices.firstOrNull { it.speakerId == id }?.let { "${it.name} (${it.accent} ${it.gender})" } ?: "Voice $id"

@Composable
private fun CharacterVoicesCard(
    preferences: ReaderPreferences,
    cast: List<CastEntry>,
    onToggle: (Boolean) -> Unit,
    onPick: (VoicePickRequest) -> Unit,
    onRecast: () -> Unit = {}
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Character voices (beta)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Dialogue is read in a voice for each character; narration uses the narrator voice below.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = preferences.characterVoices, onCheckedChange = onToggle)
            }
            if (!preferences.characterVoices) return@Column

            Spacer(modifier = Modifier.height(8.dp))
            Text("When the speaker isn't known", style = MaterialTheme.typography.labelLarge)
            listOf(
                Triple("male", "Man", preferences.dialogueMaleSid),
                Triple("female", "Woman", preferences.dialogueFemaleSid),
                Triple("other", "Other / unsure", preferences.dialogueOtherSid)
            ).forEach { (kind, label, id) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onPick(
                                VoicePickRequest(
                                    "$label — dialogue voice", id,
                                    when (kind) { "male" -> "Male"; "female" -> "Female"; else -> null },
                                    allowAuto = false, target = PickTarget.Default(kind)
                                )
                            )
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(voiceName(id), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Cast for this book", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                if (cast.isNotEmpty()) {
                    TextButton(onClick = onRecast) { Text("Recast") }
                }
            }
            if (cast.isEmpty()) {
                Text(
                    "Open a book to see its characters (found from speech tags like “said Anna”).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            cast.forEach { c ->
                val g = when (c.gender) {
                    DialogueAnalyzer.Gender.MALE -> "M"
                    DialogueAnalyzer.Gender.FEMALE -> "F"
                    DialogueAnalyzer.Gender.UNKNOWN -> "?"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onPick(
                                VoicePickRequest(
                                    c.name, c.speakerId,
                                    when (c.gender) {
                                        DialogueAnalyzer.Gender.MALE -> "Male"
                                        DialogueAnalyzer.Gender.FEMALE -> "Female"
                                        else -> null
                                    },
                                    allowAuto = true, target = PickTarget.Character(c.name)
                                )
                            )
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(c.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("$g · ${c.lines} lines", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        (if (c.isOverride) "" else "Auto: ") + voiceName(c.speakerId).substringBefore(" ("),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun VoicePickerDialog(
    request: VoicePickRequest,
    onDismiss: () -> Unit,
    onPicked: (Int?) -> Unit
) {
    // Voices of the character's gender first, then the rest.
    val voices = VoiceCasting.englishVoices().sortedBy { if (request.preferGender == null || it.gender == request.preferGender) 0 else 1 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(request.title) },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                if (request.allowAuto) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { onPicked(null) }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = false, onClick = { onPicked(null) })
                            Text("Automatic", fontWeight = FontWeight.Medium)
                        }
                    }
                }
                items(voices, key = { it.speakerId }) { v ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onPicked(v.speakerId) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = v.speakerId == request.currentId, onClick = { onPicked(v.speakerId) })
                        Column {
                            Text("${v.name} (${v.accent} ${v.gender})", fontWeight = FontWeight.Medium)
                            Text(v.style, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

// ---- character voices: Android System TTS ---------------------------------------------------

private data class SystemPickRequest(
    val title: String,
    val currentName: String?,
    /** For defaults: null means "use the narrator voice". For characters: null means "Automatic". */
    val nullLabel: String,
    val target: PickTarget
)

@Composable
private fun RoomAcousticsCard(
    preferences: ReaderPreferences,
    current: Space?,
    summary: String?,
    onToggle: (Boolean) -> Unit,
    onStrength: (Float) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Room acoustics (experimental)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "The voice takes on the sound of the scene's space: a small room, a great hall, a theater, a church or a cave. " +
                            "Outdoors stays dry. Changes blend in at scene changes.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = preferences.roomAcoustics, onCheckedChange = onToggle)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text("Now: " + (current?.label ?: "unknown (dry)"), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            summary?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (preferences.engineType == TtsEngineType.SYSTEM_TTS) {
                Text(
                    "Not available with Android System TTS, which plays its own audio.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text("Strength: ${(preferences.roomAcousticsStrength * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
            Slider(value = preferences.roomAcousticsStrength, onValueChange = onStrength, valueRange = 0f..1f)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AmbienceCard(
    preferences: ReaderPreferences,
    current: Ambience?,
    summary: String?,
    preview: Ambience?,
    nowPlaying: String? = null,
    userSounds: List<String> = emptyList(),
    userSoundError: String? = null,
    previewingAi: String? = null,
    onPreviewAi: (String?) -> Unit = {},
    onAddUserSound: () -> Unit = {},
    onDeleteUserSound: (String) -> Unit = {},
    onToggle: (Boolean) -> Unit,
    onVolume: (Float) -> Unit,
    onPreview: (Ambience?) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Background ambience (experimental)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Quiet background sound (rain, storm, sea, river, forest, fire, tavern…) when the narration clearly describes the setting. Silent otherwise. Dips under the voice while words are spoken.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = preferences.ambienceEnabled, onCheckedChange = onToggle)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                "Now: " + (nowPlaying ?: current?.label ?: "none"),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            summary?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text("Ambience level: ${(preferences.ambienceVolume * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
            Slider(value = preferences.ambienceVolume, onValueChange = onVolume, valueRange = 0f..1f)
            Text("Listen to each sound (10 s, tap again to stop)", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Ambience.entries.forEach { a ->
                    FilterChip(
                        selected = preview == a,
                        onClick = { onPreview(a) },
                        label = { Text(a.label) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text("Your own sounds", style = MaterialTheme.typography.labelLarge)
            Text(
                "Add a recording from your phone (MP3, M4A, OGG, WAV…; up to a minute is kept and looped). " +
                    "Choose it for any scene by tapping the sound label under the page slider.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                userSounds.forEach { p ->
                    val name = p.removePrefix(com.voicebook.reader.tts.AiAmbience.USER_PREFIX)
                    InputChip(
                        selected = previewingAi == p,
                        onClick = { onPreviewAi(p) },
                        label = { Text("🎵 $name", maxLines = 1) },
                        trailingIcon = {
                            Icon(
                                Icons.Default.Close, contentDescription = "Delete $name",
                                modifier = Modifier.size(18.dp).clickable { onDeleteUserSound(p) }
                            )
                        }
                    )
                }
            }
            userSoundError?.let { Text("Error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = onAddUserSound) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Add your own sound…")
            }
        }
    }
}

private data class EnginePickRequest(
    val title: String,
    val currentKey: String?,
    val preferGender: String?,
    val allowAuto: Boolean,
    val target: PickTarget
)

/** Character voices for Supertonic and the Phonon engines (voices from [CastVoices]). */
@Composable
private fun EngineCharacterVoicesCard(
    engine: TtsEngineType,
    preferences: ReaderPreferences,
    cast: List<CastVoices.Entry>,
    onToggle: (Boolean) -> Unit,
    onPick: (EnginePickRequest) -> Unit,
    onRecast: () -> Unit = {}
) {
    fun genderWord(g: DialogueAnalyzer.Gender) = when (g) {
        DialogueAnalyzer.Gender.MALE -> "Male"
        DialogueAnalyzer.Gender.FEMALE -> "Female"
        DialogueAnalyzer.Gender.UNKNOWN -> null
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Character voices (beta)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Dialogue is read in a voice for each character; narration uses the narrator voice below. " +
                            "Big casts also use deeper and lighter versions of each voice" +
                            (if (engine == TtsEngineType.SUPERTONIC_AI) " and blends of two voices." else "."),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = preferences.characterVoices, onCheckedChange = onToggle)
            }
            if (!preferences.characterVoices) return@Column

            Spacer(modifier = Modifier.height(8.dp))
            Text("When the speaker isn't known", style = MaterialTheme.typography.labelLarge)
            listOf(Triple("male", "Man", "Male"), Triple("female", "Woman", "Female"), Triple("other", "Other / unsure", null))
                .forEach { (kind, label, gender) ->
                    val key = CastVoices.dialogueVoice(engine, preferences, kind)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(EnginePickRequest("$label — dialogue voice", key, gender, false, PickTarget.Default(kind))) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text(CastVoices.label(engine, key), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }

            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Cast for this book", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                if (cast.isNotEmpty()) {
                    TextButton(onClick = onRecast) { Text("Recast") }
                }
            }
            if (cast.isEmpty()) {
                Text(
                    "Open a book to see its characters (found from speech tags like “said Anna”).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            cast.forEach { c ->
                val g = when (c.gender) {
                    DialogueAnalyzer.Gender.MALE -> "M"
                    DialogueAnalyzer.Gender.FEMALE -> "F"
                    DialogueAnalyzer.Gender.UNKNOWN -> "?"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(EnginePickRequest(c.name, if (c.isOverride) c.key else null, genderWord(c.gender), true, PickTarget.Character(c.name))) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(c.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("$g · ${c.lines} lines", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        (if (c.isOverride) "" else "Auto: ") + c.label,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2
                    )
                }
            }
        }
    }
}

@Composable
private fun EngineVoicePickerDialog(
    engine: TtsEngineType,
    request: EnginePickRequest,
    onDismiss: () -> Unit,
    onPicked: (String?) -> Unit
) {
    // The character's gender first; within that, plain voices before blends and variants.
    val voices = CastVoices.allVoices(engine).withIndex()
        .sortedWith(compareBy({ if (request.preferGender == null || it.value.gender == request.preferGender) 0 else 1 }, { it.index }))
        .map { it.value }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(request.title) },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                if (request.allowAuto) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { onPicked(null) }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = request.currentKey == null, onClick = { onPicked(null) })
                            Text("Automatic", fontWeight = FontWeight.Medium)
                        }
                    }
                }
                items(voices, key = { it.key }) { v ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onPicked(v.key) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = v.key == request.currentKey, onClick = { onPicked(v.key) })
                        Column {
                            Text("${v.name} (${v.gender})", fontWeight = FontWeight.Medium)
                            Text(v.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

/** Install card for KittenTTS (nano / mini), Piper LibriTTS and Pocket TTS. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtraEngineCard(
    preferences: ReaderPreferences,
    states: Map<ExtraModel, ExtraInstallState>,
    onDownload: (ExtraModel) -> Unit,
    onDelete: (ExtraModel) -> Unit,
    onImport: (ExtraModel) -> Unit,
    onSetKittenModel: (String) -> Unit
) {
    val model = when (preferences.engineType) {
        TtsEngineType.KITTEN_TTS -> if (preferences.kittenModel == "mini") ExtraModel.KITTEN_MINI else ExtraModel.KITTEN_NANO
        TtsEngineType.PIPER_LIBRITTS -> ExtraModel.PIPER_LIBRITTS
        else -> ExtraModel.POCKET
    }
    val about = when (model) {
        ExtraModel.KITTEN_NANO -> "Tiny and very fast (15M parameters): should keep up easily on any phone. 8 voices."
        ExtraModel.KITTEN_MINI -> "Fuller sound (80M parameters), 8 voices. The download is the 8-bit version, which sounds rough and is slower; " +
            "for best results import the full-precision archive (kitten-mini-en-v0_8-fp32.tar.bz2) instead."
        ExtraModel.PIPER_LIBRITTS -> "Fast, with 904 voices from the LibriTTS-R audiobook recordings — quality varies from voice to voice, so try a few."
        ExtraModel.POCKET -> "Kyutai's voice-cloning model (100M): speaks in the voice of a short sample. Fast enough for real time on recent phones."
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(model.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (preferences.engineType == TtsEngineType.KITTEN_TTS) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = model == ExtraModel.KITTEN_NANO, onClick = { onSetKittenModel("nano") }, label = { Text("Nano (fast)") })
                    FilterChip(selected = model == ExtraModel.KITTEN_MINI, onClick = { onSetKittenModel("mini") }, label = { Text("Mini (fuller)") })
                }
            }
            Text(about, style = MaterialTheme.typography.bodySmall)
            Spacer(modifier = Modifier.height(8.dp))
            when (val st = states[model] ?: ExtraInstallState.NotInstalled) {
                is ExtraInstallState.Installed -> {
                    val precision = remember(st.dir) { ExtraModel.installedPrecision(st.dir) }
                    Text(
                        "Installed" + (precision?.let { " ($it)" } ?: "") + " · ${model.license}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (model.precision == "fp32" && precision == "int8") {
                        Text(
                            "This is the older int8 version. Remove it and download again for the better-sounding fp32 one from ${model.source}.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
                        )
                    }
                    Row {
                        TextButton(onClick = { onDelete(model) }) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Remove")
                        }
                        TextButton(onClick = { onImport(model) }) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Replace from archive…")
                        }
                    }
                }
                is ExtraInstallState.Downloading -> {
                    Text(st.statusText, style = MaterialTheme.typography.bodySmall)
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { st.progress }, modifier = Modifier.fillMaxWidth())
                }
                is ExtraInstallState.Error, ExtraInstallState.NotInstalled -> {
                    if (st is ExtraInstallState.Error) {
                        Text("Error: ${st.message}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    Button(onClick = { onDownload(model) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Download ${model.title}${model.precision?.let { " $it" } ?: ""} (~${model.approxMb} MB)")
                    }
                    Text(
                        "From ${model.source}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = { onImport(model) }) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import archive (.tar.bz2)…")
                    }
                }
            }
        }
    }
}

/** Stable Audio Open Small: AI-made background loops (optional download, ~1.1 GB). */
@Composable
private fun AiSoundCard(
    preferences: ReaderPreferences,
    state: ExtraInstallState,
    status: com.voicebook.reader.tts.AiAmbience.Status,
    bookInfo: String?,
    onToggle: (Boolean) -> Unit,
    onDownload: (String) -> Unit,
    onImport: () -> Unit,
    onDelete: () -> Unit,
    onPrepare: () -> Unit,
    onCancel: () -> Unit,
    onClear: () -> Unit,
    savedToken: String? = null,
    onForgetToken: () -> Unit = {},
    sounds: List<ReaderViewModel.BookSound> = emptyList(),
    previewing: String? = null,
    onPreviewSound: (String?) -> Unit = {},
    onMakeSound: (String) -> Unit = {},
    onRemakeSound: (String) -> Unit = {},
    storeInfo: String? = null,
    onSetTakes: (Int) -> Unit = {}
) {
    var token by remember(savedToken) { mutableStateOf(savedToken.orEmpty()) }
    val uriHandler = LocalUriHandler.current
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("AI background sounds (experimental)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Stable Audio Open Small makes a recorded-sounding loop for each kind of scene (a ship at sea, a tavern, rain on a window…). " +
                            "Each sound is made once, in the background, and kept; the built-in sound plays until it's ready.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (state is ExtraInstallState.Installed) Switch(checked = preferences.aiAmbience, onCheckedChange = onToggle)
            }
            Spacer(modifier = Modifier.height(8.dp))
            when (state) {
                is ExtraInstallState.Installed -> {
                    if (!preferences.ambienceEnabled) {
                        Text("Turn on background ambience above to hear them.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    bookInfo?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
                    storeInfo?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Length of new sounds", style = MaterialTheme.typography.labelLarge)
                    FlowRowCompat {
                        listOf(1 to "~8 s", 2 to "~17 s", 3 to "~25 s").forEach { (n, label) ->
                            FilterChip(selected = preferences.aiSoundTakes == n, onClick = { onSetTakes(n) }, label = { Text(label) })
                        }
                    }
                    Text(
                        "Longer sounds repeat less often but take that many times longer to make (each take is one ~10 s generation). " +
                            "Sounds already made keep playing until the longer one is ready.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (sounds.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "Tap a sound to hear it (tap again to stop). No mark = one of the built-in scene types; ✨ = a place the scene reader found; " +
                                "⏳ = not made yet (tap to make it next).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRowCompat {
                            sounds.forEach { snd ->
                                val busy = status.working == snd.prompt
                                FilterChip(
                                    selected = previewing == snd.prompt || busy,
                                    onClick = { if (snd.ready) onPreviewSound(snd.prompt) else onMakeSound(snd.prompt) },
                                    label = {
                                        Text(
                                            (if (snd.fromReader) "✨ " else "") + snd.label +
                                                when { busy -> " (making…)"; !snd.ready -> " ⏳"; else -> "" },
                                            maxLines = 1
                                        )
                                    }
                                )
                            }
                        }
                        sounds.firstOrNull { it.prompt == previewing && !com.voicebook.reader.tts.AiAmbience.isUserSound(it.prompt) }?.let { snd ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Playing: ${snd.label}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1)
                                TextButton(onClick = { onRemakeSound(snd.prompt) }) { Text("Don't like it? Remake") }
                            }
                        }
                    }
                    status.working?.let { w ->
                        val total = maxOf(status.batchTotal, status.batchDone + 1 + status.queued)
                        val n = (status.batchDone + 1).coerceAtMost(total)
                        val overall = ((status.batchDone + status.clipProgress) / total).coerceIn(0f, 1f)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            (if (total > 1) "Making sound $n of $total: " else "Making: ") + w.substringBefore(","),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1
                        )
                        LinearProgressIndicator(progress = { overall }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                        Text(
                            "${(overall * 100).toInt()}%" + if (status.clipProgress > 0.42f && status.clipProgress < 1f) " · finishing this sound…" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    status.lastSeconds?.let { Text("Last sound took ${it.toInt()} s to make.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    status.lastError?.let { Text("Error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    FlowRowCompat {
                        if (status.working == null) TextButton(onClick = onPrepare) { Text("Make this book's sounds now") }
                        else TextButton(onClick = onCancel) { Text("Stop making") }
                        TextButton(onClick = onClear) { Text("Delete made sounds") }
                        TextButton(onClick = onDelete) { Text("Remove model") }
                    }
                    Text(
                        "Stability AI Community License. Making a sound uses all CPU cores for ~20–60 s; while reading it runs at low priority.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                is ExtraInstallState.Downloading -> {
                    Text(state.statusText, style = MaterialTheme.typography.bodySmall)
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
                }
                is ExtraInstallState.Error, ExtraInstallState.NotInstalled -> {
                    if (state is ExtraInstallState.Error) {
                        Text("Error: ${state.message}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    Text(
                        "1.1 GB, from Hugging Face. First accept the license on the model page (while signed in), then download with your access token " +
                            "(the same one as for Phonon 40M works). A token that worked is remembered on this phone only. " +
                            "Or import the four files if you downloaded them on a PC.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    TextButton(onClick = { uriHandler.openUri(com.voicebook.reader.tts.StableAudioModelManager.TERMS_URL) }) { Text("Open the model page") }
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("Hugging Face access token") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Button(onClick = { onDownload(token) }, enabled = token.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Download Stable Audio Open Small (~1.1 GB)")
                    }
                    if (savedToken != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Using your saved token.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = onForgetToken) { Text("Forget it") }
                        }
                    }
                    TextButton(onClick = onImport) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import the files (spiece.model + 3 .tflite)…")
                    }
                }
            }
        }
    }
}

/** Everything the smart-scenes card needs, in one bundle. */
class SmartScenesUi(
    val supported: Boolean,
    val state: ExtraInstallState,
    val status: com.voicebook.reader.tts.SceneReaderService.Status,
    val bookId: String?,
    val onToggle: (Boolean) -> Unit,
    val onDownload: () -> Unit,
    val onImport: () -> Unit,
    val onDelete: () -> Unit,
    val onCancel: () -> Unit,
    val onReread: () -> Unit
)

/** Qwen3 4B reads a few passages per chapter to find settings the word rules miss. */
@Composable
private fun SmartScenesCard(preferences: ReaderPreferences, ui: SmartScenesUi) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Smart scenes (experimental)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "A small language model (Qwen3 4B) reads a few passages from each part of the book the word rules left empty, " +
                            "names the kind of place (a factory floor, a kitchen, a ship's deck…) and its sounds, and AI background sounds makes a loop for it. " +
                            "Each book is read once, in the background.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (ui.supported && ui.state is ExtraInstallState.Installed) Switch(checked = preferences.smartScenes, onCheckedChange = ui.onToggle)
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (!ui.supported) {
                Text("Not available on this phone (needs a 64-bit phone).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                return@Column
            }
            when (val state = ui.state) {
                is ExtraInstallState.Installed -> {
                    val st = ui.status.takeIf { it.bookId != null && it.bookId == ui.bookId }
                    when {
                        ui.bookId == null -> Text("Open a book to read its scenes.", style = MaterialTheme.typography.bodySmall)
                        !preferences.smartScenes -> {}
                        !preferences.ambienceEnabled || !preferences.aiAmbience ->
                            Text("Needs background ambience and AI sounds on.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        st == null -> Text("Starting…", style = MaterialTheme.typography.bodySmall)
                        else -> {
                            if (st.running) {
                                val frac = if (st.total > 0) st.done.toFloat() / st.total else 0f
                                Text(
                                    if (st.total > 0) "Reading section ${(st.done + 1).coerceAtMost(st.total)} of ${st.total}" else "Loading the model…",
                                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium
                                )
                                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                                st.secondsPerChapter?.let {
                                    Text("About ${it.toInt()} s per section.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            } else if (st.finished) {
                                Text("This book has been read.", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            }
                            if (st.found.isNotEmpty()) {
                                Text(
                                    "Places found: " + st.found.take(12).joinToString(", ") + if (st.found.size > 12) "…" else "",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            } else if (st.finished) {
                                Text("No extra places found.", style = MaterialTheme.typography.bodySmall)
                            }
                            st.error?.let { Text("Error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                    FlowRowCompat {
                        if (ui.status.running) TextButton(onClick = ui.onCancel) { Text("Stop reading") }
                        if (ui.bookId != null) TextButton(onClick = ui.onReread) { Text("Read this book again") }
                        TextButton(onClick = ui.onDelete) { Text("Remove model") }
                    }
                    Text(
                        "Apache 2.0. Uses ~3 GB of memory while reading; freed when the book is done.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                is ExtraInstallState.Downloading -> {
                    Text(state.statusText, style = MaterialTheme.typography.bodySmall)
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
                }
                is ExtraInstallState.Error, ExtraInstallState.NotInstalled -> {
                    if (state is ExtraInstallState.Error) {
                        Text("Error: ${state.message}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    Text(
                        "2.5 GB from Hugging Face (no token needed; a cut-off download carries on where it stopped). " +
                            "Or import ${com.voicebook.reader.tts.SceneModelManager.FILE} if you downloaded it on a PC.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Button(onClick = ui.onDownload, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Download Qwen3 4B (~2.5 GB)")
                    }
                    TextButton(onClick = ui.onImport) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import the .gguf file…")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowCompat(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) { content() }
}

@Composable
private fun SystemCharacterVoicesCard(
    preferences: ReaderPreferences,
    cast: List<VoiceCasting.SystemCastEntry>,
    onToggle: (Boolean) -> Unit,
    onPick: (SystemPickRequest) -> Unit,
    onRecast: () -> Unit = {}
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Character voices (beta)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Android doesn't label its voices as male or female, so pick a voice for each below. " +
                            "Characters sharing a voice get their own pitch.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(checked = preferences.characterVoices, onCheckedChange = onToggle)
            }
            if (!preferences.characterVoices) return@Column

            Spacer(modifier = Modifier.height(8.dp))
            Text("Dialogue voices", style = MaterialTheme.typography.labelLarge)
            listOf(
                Triple("male", "Men", preferences.systemDialogueMaleVoice),
                Triple("female", "Women", preferences.systemDialogueFemaleVoice),
                Triple("other", "Other / unsure", preferences.systemDialogueOtherVoice)
            ).forEach { (kind, label, current) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onPick(SystemPickRequest("$label — dialogue voice", current, "Same as narrator", PickTarget.Default(kind)))
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(current ?: "Same as narrator", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Cast for this book", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                if (cast.isNotEmpty()) {
                    TextButton(onClick = onRecast) { Text("Recast") }
                }
            }
            if (cast.isEmpty()) {
                Text(
                    "Open a book to see its characters.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            cast.forEach { c ->
                val g = when (c.gender) {
                    DialogueAnalyzer.Gender.MALE -> "M"
                    DialogueAnalyzer.Gender.FEMALE -> "F"
                    DialogueAnalyzer.Gender.UNKNOWN -> "?"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onPick(SystemPickRequest(c.name, if (c.isOverride) c.voiceLabel else null, "Automatic", PickTarget.Character(c.name)))
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(c.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("$g · ${c.lines} lines", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        (if (c.isOverride) "" else "Auto: ") + c.voiceLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2
                    )
                }
            }
        }
    }
}

@Composable
private fun SystemVoicePickerDialog(
    request: SystemPickRequest,
    voices: List<Voice>,
    narratorVoice: String?,
    onDismiss: () -> Unit,
    onPicked: (String?) -> Unit
) {
    // The narrator's language first, then everything else.
    val lang = voices.firstOrNull { it.name == narratorVoice }?.locale?.language
    val sorted = voices.sortedWith(compareBy({ if (lang != null && it.locale.language == lang) 0 else 1 }, { it.locale.displayName }, { it.name }))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(request.title) },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onPicked(null) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = request.currentName == null, onClick = { onPicked(null) })
                        Text(request.nullLabel, fontWeight = FontWeight.Medium)
                    }
                }
                items(sorted, key = { "sv_" + it.name }) { v ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onPicked(v.name) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = v.name == request.currentName, onClick = { onPicked(v.name) })
                        Column {
                            Text(v.name, fontWeight = FontWeight.Medium)
                            Text(v.locale.displayName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

/**
 * Choose the background sound for one scene of the open book (remembered for that book):
 * automatic, none, one of the built-in sounds, or any AI sound that's been made.
 */
@Composable
fun SoundPickerDialog(
    picker: ReaderViewModel.SoundPicker,
    previewKind: Ambience?,
    previewAi: String?,
    onPreviewKind: (Ambience?) -> Unit,
    onPreviewAi: (String?) -> Unit,
    onChoose: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    val selected = picker.current
    @Composable
    fun Choice(label: String, choice: String?, onPreview: (() -> Unit)? = null, previewing: Boolean = false) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onChoose(choice) }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = selected == choice, onClick = { onChoose(choice) })
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 2)
            if (onPreview != null) {
                IconButton(onClick = onPreview) {
                    Icon(
                        if (previewing) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = if (previewing) "Stop" else "Hear it"
                    )
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Background sound for this scene") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 460.dp)) {
                item {
                    Text(picker.where, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "Your choice is remembered for this scene in this book.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                item { Choice("Automatic (${picker.automatic})", null) }
                item { Choice("No sound", "none") }
                item { Text("Built-in sounds", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp)) }
                items(Ambience.entries) { a ->
                    Choice(a.label, "kind:${a.name}", onPreview = { onPreviewKind(a) }, previewing = previewKind == a)
                }
                if (picker.aiAvailable && picker.aiSounds.isNotEmpty()) {
                    item { Text("AI sounds you've made", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp)) }
                    items(picker.aiSounds) { (prompt, label) ->
                        Choice("✨ $label", "ai:$prompt", onPreview = { onPreviewAi(prompt) }, previewing = previewAi == prompt)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
