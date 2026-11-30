package com.voicebook.reader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.runtime.mutableLongStateOf
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voicebook.reader.model.Bookmark
import com.voicebook.reader.model.Paragraph
import com.voicebook.reader.model.ParsedBook
import com.voicebook.reader.model.ReaderFont
import com.voicebook.reader.model.ReaderPreferences
import com.voicebook.reader.model.ReaderTheme
import com.voicebook.reader.model.TtsEngineType
import com.voicebook.reader.tts.KokoroVoices
import com.voicebook.reader.tts.ModelInstallState
import com.voicebook.reader.tts.PhononVoices
import com.voicebook.reader.tts.PlaybackUiState
import com.voicebook.reader.tts.SupertonicVoices

data class ThemeColors(
    val background: Color,
    val surface: Color,
    val text: Color,
    val mutedText: Color,
    val highlightBg: Color,
    val highlightText: Color
)

fun themeColorsFor(theme: ReaderTheme): ThemeColors = when (theme) {
    ReaderTheme.PAPER -> ThemeColors(
        background = Color(0xFFFAF8F5),
        surface = Color(0xFFF1EDE6),
        text = Color(0xFF1E1E1E),
        mutedText = Color(0xFF66625B),
        highlightBg = Color(0xFFFFE082),
        highlightText = Color(0xFF111111)
    )
    ReaderTheme.SEPIA -> ThemeColors(
        background = Color(0xFFF4ECD8),
        surface = Color(0xFFE9DEC4),
        text = Color(0xFF3B2F23),
        mutedText = Color(0xFF736250),
        highlightBg = Color(0xFFE6B86A),
        highlightText = Color(0xFF23190E)
    )
    ReaderTheme.DARK -> ThemeColors(
        background = Color(0xFF1A1B1E),
        surface = Color(0xFF25262B),
        text = Color(0xFFE4E2DD),
        mutedText = Color(0xFF9E9B95),
        highlightBg = Color(0xFF3E4C63),
        highlightText = Color(0xFFFFFFFF)
    )
    ReaderTheme.MIDNIGHT -> ThemeColors(
        background = Color(0xFF000000),
        surface = Color(0xFF121316),
        text = Color(0xFFD6D8DC),
        mutedText = Color(0xFF838891),
        highlightBg = Color(0xFF2B4162),
        highlightText = Color(0xFFFFFFFF)
    )
}

fun fontFamilyFor(font: ReaderFont): FontFamily = when (font) {
    ReaderFont.SERIF -> FontFamily.Serif
    ReaderFont.SANS -> FontFamily.SansSerif
    ReaderFont.MONO -> FontFamily.Monospace
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    book: ParsedBook,
    viewingPageIndex: Int,
    playbackState: PlaybackUiState,
    modelInstallState: ModelInstallState,
    preferences: ReaderPreferences,
    bookmarks: List<Bookmark>,
    onBack: () -> Unit,
    onTurnPage: (Int) -> Unit,
    onGoToPage: (Int) -> Unit,
    onTapSentence: (sentenceIndex: Int, startReading: Boolean) -> Unit,
    onTogglePlayPause: () -> Unit,
    onStepSentence: (Int) -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenNavigation: () -> Unit,
    onOpenVoiceSettings: () -> Unit,
    onOpenDisplaySettings: () -> Unit,
    followPlayback: Boolean = true,
    onUserScrolledAway: () -> Unit = {},
    onReturnToNarration: () -> Unit = {},
    onFontSizeChange: (Float) -> Unit = {},
    /** Detected ambience / room for the page on screen (see ReaderViewModel.pageSceneLabel). */
    pageScene: String? = null,
    /** Tapping the sound label: choose the background sound for this scene. */
    onEditSceneSound: () -> Unit = {}
) {
    // Pinch-to-zoom text size: previewed live while pinching, saved when the fingers lift.
    var pinchFontSp by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(preferences.fontSizeSp) { pinchFontSp = null }
    val savedFontSp = rememberUpdatedState(preferences.fontSizeSp)
    val onFontSizeChangeState = rememberUpdatedState(onFontSizeChange)
    val textPrefs = pinchFontSp?.let { preferences.copy(fontSizeSp = it) } ?: preferences

    val colors = themeColorsFor(preferences.theme)
    // Each page starts at the top.
    // One scroll position per page (the outgoing page keeps its own while it slides away);
    // a page always opens at the top.
    val scrollStates = remember(book) { mutableMapOf<Int, ScrollState>() }
    val scrollState = remember(viewingPageIndex) { ScrollState(0).also { scrollStates[viewingPageIndex] = it } }
    val isPlayingState = rememberUpdatedState(playbackState.isPlaying)
    val onScrolledAwayState = rememberUpdatedState(onUserScrolledAway)
    // A finger-driven scroll while narrating means "let me look around": stop auto-following.
    // (Auto-scrolls are programmatic, so they don't arrive here as UserInput.)
    val userScrollWatcher = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f && isPlayingState.value) {
                    onScrolledAwayState.value()
                }
                return Offset.Zero
            }
        }
    }
    val autoScroll = followPlayback && playbackState.isPlaying

    // Where the sentence being read sits inside the scrolling column (px), reported by its paragraph.
    var activeBounds by remember(viewingPageIndex) { mutableStateOf<Pair<Float, Float>?>(null) }
    LaunchedEffect(activeBounds, autoScroll, scrollState.viewportSize) {
        val (top, bottom) = activeBounds ?: return@LaunchedEffect
        if (!autoScroll) return@LaunchedEffect
        val viewport = scrollState.viewportSize
        if (viewport <= 0) return@LaunchedEffect
        val visibleTop = scrollState.value
        val visibleBottom = visibleTop + viewport
        val margin = viewport * 0.15f
        // Off screen (or about to run off the bottom): bring it to ~a quarter of the way down.
        if (top < visibleTop || bottom > visibleBottom - margin) {
            scrollState.animateScrollTo((top - viewport * 0.25f).toInt().coerceIn(0, scrollState.maxValue))
        }
    }

    // After scrolling away, resume following once the reader has left the screen alone for
    // IDLE_RETURN_MS. Any touch anywhere on the reader restarts the countdown; the
    // "Back to narration" button returns immediately.
    var lastTouchMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(followPlayback, playbackState.isPlaying, lastTouchMs, viewingPageIndex) {
        if (!followPlayback && playbackState.isPlaying) {
            delay(IDLE_RETURN_MS)
            onReturnToNarration()
        }
    }
    val fontFamily = fontFamilyFor(preferences.font)
    val page = book.pages.getOrNull(viewingPageIndex) ?: book.pages.first()
    val isBookmarked = bookmarks.any { it.pageIndex == viewingPageIndex }

    var showGoToPageDialog by remember { mutableStateOf(false) }
    var dragAccumulated by remember { mutableFloatStateOf(0f) }

    Scaffold(
        modifier = Modifier.pointerInput(Unit) {
            // Observe (never consume) every touch on the reader, bottom bar included.
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial)
                    lastTouchMs = System.currentTimeMillis()
                }
            }
        },
        containerColor = colors.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.surface,
                    titleContentColor = colors.text,
                    navigationIconContentColor = colors.text,
                    actionIconContentColor = colors.text
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Library")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = page.chapterTitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onToggleBookmark) {
                        Icon(
                            imageVector = if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            contentDescription = "Bookmark page",
                            tint = if (isBookmarked) Color(0xFFD97706) else colors.text
                        )
                    }
                    IconButton(onClick = onOpenNavigation) {
                        Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = "Chapters and Bookmarks")
                    }
                    IconButton(onClick = onOpenDisplaySettings) {
                        Icon(Icons.Default.TextFields, contentDescription = "Display Settings")
                    }
                }
            )
        },
        bottomBar = {
            ReaderBottomBar(
                book = book,
                viewingPageIndex = viewingPageIndex,
                playbackState = playbackState,
                preferences = preferences,
                colors = colors,
                onTurnPage = onTurnPage,
                onGoToPage = onGoToPage,
                onOpenGoToPageDialog = { showGoToPageDialog = true },
                onTogglePlayPause = onTogglePlayPause,
                onStepSentence = onStepSentence,
                onOpenVoiceSettings = onOpenVoiceSettings,
                pageScene = pageScene,
                onEditSceneSound = onEditSceneSound
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(colors.background)
                .nestedScroll(userScrollWatcher)
                .pointerInput(Unit) {
                    // Runs in the Initial pass so a two-finger pinch is taken before the page's
                    // scrolling, swiping and sentence taps see it; one-finger input passes through.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        var startSp: Float? = null
                        var zoom = 1f
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                if (startSp == null) startSp = pinchFontSp ?: savedFontSp.value
                                zoom *= event.calculateZoom()
                                pinchFontSp = (startSp * zoom).coerceIn(MIN_FONT_SP, MAX_FONT_SP)
                                event.changes.forEach { it.consume() }
                            } else if (startSp != null) {
                                // One finger left after a pinch: swallow it so it doesn't scroll or tap.
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                        val finalSp = pinchFontSp
                        if (startSp != null && finalSp != null) {
                            val rounded = finalSp.roundToInt().toFloat()
                            pinchFontSp = rounded
                            onFontSizeChangeState.value(rounded)
                        }
                    }
                }
                .pointerInput(viewingPageIndex, book.totalPages) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragAccumulated = 0f },
                        onHorizontalDrag = { _, dragAmount -> dragAccumulated += dragAmount },
                        onDragEnd = {
                            if (dragAccumulated < -120f && viewingPageIndex < book.totalPages - 1) {
                                onTurnPage(1)
                            } else if (dragAccumulated > 120f && viewingPageIndex > 0) {
                                onTurnPage(-1)
                            }
                            dragAccumulated = 0f
                        }
                    )
                }
        ) {
            val awayFromReading = !followPlayback &&
                (playbackState.isPlaying || viewingPageIndex != playbackState.currentPageIndex)
            // Page turns slide: forward pages come in from the right, backward from the left.
            AnimatedContent(
                targetState = viewingPageIndex,
                transitionSpec = {
                    val forward = targetState > initialState
                    (slideInHorizontally(tween(PAGE_SLIDE_MS)) { w -> if (forward) w else -w })
                        .togetherWith(slideOutHorizontally(tween(PAGE_SLIDE_MS)) { w -> if (forward) -w else w })
                },
                label = "pageTurn"
            ) { shownPage ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollStates[shownPage] ?: scrollState)
                        .padding(horizontal = 22.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (modelInstallState is ModelInstallState.Downloading) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "Please wait: ${modelInstallState.statusText}",
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                androidx.compose.material3.LinearProgressIndicator(
                                    progress = { modelInstallState.progress },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    if (playbackState.errorMessage != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = playbackState.errorMessage,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }

                    Text(
                        text = "Tap any sentence to select • Long-press to read from there",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.mutedText
                    )

                    for (paragraph in (book.pages.getOrNull(shownPage) ?: page).paragraphs) {
                        ParagraphBlock(
                            paragraph = paragraph,
                            activeSentenceIndex = playbackState.currentSentenceIndex,
                            isPlaying = playbackState.isPlaying,
                            autoScroll = autoScroll,
                            onActiveBounds = { top, bottom -> if (shownPage == viewingPageIndex) activeBounds = top to bottom },
                            preferences = textPrefs,
                            colors = colors,
                            fontFamily = fontFamily,
                            onTapSentence = onTapSentence
                        )
                    }

                    // Room to scroll the last lines up above the "Back to reading position" button
                    // (56 dp button + its 16 dp margin + a little air) so nothing stays hidden under it.
                    Spacer(modifier = Modifier.height(if (awayFromReading) 96.dp else 24.dp))
                }
            }

            if (awayFromReading) {
                ExtendedFloatingActionButton(
                    onClick = onReturnToNarration,
                    icon = { Icon(Icons.Default.GraphicEq, contentDescription = null) },
                    text = {
                        val label = if (playbackState.isPlaying) "Back to narration" else "Back to reading position"
                        Text(
                            if (playbackState.currentPageIndex == viewingPageIndex) label
                            else "$label · page ${playbackState.currentPageIndex + 1}"
                        )
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 16.dp)
                )
            }
        }
    }

    if (showGoToPageDialog) {
        GoToPageDialog(
            currentPage = viewingPageIndex + 1,
            totalPages = book.totalPages,
            onDismiss = { showGoToPageDialog = false },
            onConfirm = { targetPageOneBased ->
                showGoToPageDialog = false
                onGoToPage(targetPageOneBased - 1)
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ParagraphBlock(
    paragraph: Paragraph,
    activeSentenceIndex: Int,
    isPlaying: Boolean,
    autoScroll: Boolean,
    onActiveBounds: (top: Float, bottom: Float) -> Unit,
    preferences: ReaderPreferences,
    colors: ThemeColors,
    fontFamily: FontFamily,
    onTapSentence: (sentenceIndex: Int, startReading: Boolean) -> Unit
) {
    val annotated = remember(paragraph, activeSentenceIndex, isPlaying, colors) {
        buildAnnotatedString {
            paragraph.sentences.forEachIndexed { idx, sentence ->
                val isCurrent = sentence.index == activeSentenceIndex
                val start = length
                append(sentence.text)
                val end = length
                addStringAnnotation(
                    tag = "sentence",
                    annotation = sentence.index.toString(),
                    start = start,
                    end = end
                )
                if (isCurrent) {
                    addStyle(
                        style = SpanStyle(
                            background = colors.highlightBg,
                            color = colors.highlightText,
                            fontWeight = if (isPlaying) FontWeight.Medium else FontWeight.Normal
                        ),
                        start = start,
                        end = end
                    )
                }
                if (idx < paragraph.sentences.lastIndex) {
                    append(" ")
                }
            }
        }
    }

    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    var paragraphTop by remember { mutableStateOf<Float?>(null) }
    val containsActive = paragraph.sentences.any { it.index == activeSentenceIndex }

    // Report the active sentence's top/bottom (in the page column's coordinates) so the screen
    // can scroll to it. Re-reported when the sentence, the layout or the paragraph position changes.
    LaunchedEffect(activeSentenceIndex, layoutResult, paragraphTop) {
        if (!containsActive) return@LaunchedEffect
        val layout = layoutResult ?: return@LaunchedEffect
        val y0 = paragraphTop ?: return@LaunchedEffect
        var start = 0
        var end = 0
        for ((i, sentence) in paragraph.sentences.withIndex()) {
            end = start + sentence.text.length
            if (sentence.index == activeSentenceIndex) break
            start = end + if (i < paragraph.sentences.lastIndex) 1 else 0
        }
        val textLen = layout.layoutInput.text.length
        if (textLen == 0) return@LaunchedEffect
        val top = layout.getLineTop(layout.getLineForOffset(start.coerceIn(0, textLen - 1)))
        val bottom = layout.getLineBottom(layout.getLineForOffset((end - 1).coerceIn(0, textLen - 1)))
        onActiveBounds(y0 + top, y0 + bottom)
    }

    Text(
        text = annotated,
        color = colors.text,
        fontSize = preferences.fontSizeSp.sp,
        lineHeight = (preferences.fontSizeSp * preferences.lineHeightMultiplier).sp,
        fontFamily = fontFamily,
        onTextLayout = { layoutResult = it },
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { paragraphTop = it.positionInParent().y }
            .pointerInput(annotated) {
                detectTapGestures(
                    onTap = { offset ->
                        val layout = layoutResult ?: return@detectTapGestures
                        val charOffset = layout.getOffsetForPosition(offset)
                        val sentenceIdx = annotated
                            .getStringAnnotations("sentence", charOffset, charOffset)
                            .firstOrNull()?.item?.toIntOrNull()
                        if (sentenceIdx != null) {
                            onTapSentence(sentenceIdx, isPlaying)
                        }
                    },
                    onLongPress = { offset ->
                        val layout = layoutResult ?: return@detectTapGestures
                        val charOffset = layout.getOffsetForPosition(offset)
                        val sentenceIdx = annotated
                            .getStringAnnotations("sentence", charOffset, charOffset)
                            .firstOrNull()?.item?.toIntOrNull()
                        if (sentenceIdx != null) {
                            onTapSentence(sentenceIdx, true)
                        }
                    }
                )
            }
    )
}

@Composable
private fun ReaderBottomBar(
    book: ParsedBook,
    viewingPageIndex: Int,
    playbackState: PlaybackUiState,
    preferences: ReaderPreferences,
    colors: ThemeColors,
    onTurnPage: (Int) -> Unit,
    onGoToPage: (Int) -> Unit,
    onOpenGoToPageDialog: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onStepSentence: (Int) -> Unit,
    onOpenVoiceSettings: () -> Unit,
    pageScene: String? = null,
    onEditSceneSound: () -> Unit = {}
) {
    val voiceLabel = when (preferences.engineType) {
        TtsEngineType.KOKORO_AI -> KokoroVoices.findBySpeakerId(preferences.kokoroSpeakerId).name
        TtsEngineType.SUPERTONIC_AI -> SupertonicVoices.findBySpeakerId(preferences.supertonicSpeakerId).code
        TtsEngineType.PHONON_31M, TtsEngineType.PHONON_40M -> PhononVoices.findByCode(preferences.phononVoiceCode).name
        TtsEngineType.CHATTERBOX_NANO -> com.voicebook.reader.tts.ChatterboxVoices.nameFor(preferences.chatterboxVoiceCode)
        TtsEngineType.KITTEN_TTS -> com.voicebook.reader.tts.KittenVoices.find(preferences.kittenSpeakerId).name
        TtsEngineType.PIPER_LIBRITTS -> com.voicebook.reader.tts.PiperVoices.find(preferences.piperSpeakerId).name
        TtsEngineType.POCKET_TTS -> com.voicebook.reader.tts.ChatterboxVoices.nameFor(preferences.pocketVoiceCode)
        TtsEngineType.SYSTEM_TTS -> "System"
    }

    Surface(
        color = colors.surface,
        tonalElevation = 4.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            // Progress through the current chapter, sentence by sentence (the page slider below
            // spans the whole book, so it barely moves while listening).
            // Measured exactly like the notification's bar (characters through the chapter), so the
            // two always agree. This follows the VOICE; the slider below follows the displayed page.
            val charPrefix = remember(book) {
                LongArray(book.totalSentences + 1).also { pfx ->
                    for (i in book.allSentences.indices) pfx[i + 1] = pfx[i] + book.allSentences[i].text.length + 1
                }
            }
            val position = playbackState.currentSentenceIndex.coerceIn(0, (book.totalSentences - 1).coerceAtLeast(0))
            val chapterIdx = book.allSentences.getOrNull(position)?.chapterIndex ?: 0
            val chapterStart = book.chapters.getOrNull(chapterIdx)?.startSentenceIndex ?: 0
            val chapterEnd = (book.chapters.getOrNull(chapterIdx + 1)?.startSentenceIndex ?: book.totalSentences)
                .coerceAtLeast(chapterStart + 1)
            val chapterChars = (charPrefix[chapterEnd] - charPrefix[chapterStart]).coerceAtLeast(1L)
            val chapterFraction = ((charPrefix[position] - charPrefix[chapterStart]).toFloat() / chapterChars).coerceIn(0f, 1f)
            val bookPercent = (charPrefix[position] * 100 / charPrefix[book.totalSentences].coerceAtLeast(1L)).toInt()
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = book.chapters.getOrNull(chapterIdx)?.title ?: "Chapter ${chapterIdx + 1}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.mutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${(chapterFraction * 100).toInt()}% of chapter · $bookPercent% of book",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.mutedText
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { chapterFraction },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { onTurnPage(-1) },
                    enabled = viewingPageIndex > 0,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "Previous page",
                        tint = colors.text
                    )
                }

                Slider(
                    value = viewingPageIndex.toFloat(),
                    onValueChange = { onGoToPage(it.toInt()) },
                    valueRange = 0f..(book.totalPages - 1).coerceAtLeast(1).toFloat(),
                    modifier = Modifier.weight(1f)
                )

                IconButton(
                    onClick = { onTurnPage(1) },
                    enabled = viewingPageIndex < book.totalPages - 1,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Next page",
                        tint = colors.text
                    )
                }

                TextButton(onClick = onOpenGoToPageDialog) {
                    Text(
                        text = "${viewingPageIndex + 1}/${book.totalPages}",
                        color = colors.text,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            // What this page sounds like: follows the slider and page turns, not the narration.
            pageScene?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.mutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onEditSceneSound)   // choose a different sound for this scene
                        .padding(start = 42.dp, end = 6.dp, top = 2.dp, bottom = 4.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AssistChip(
                    onClick = onOpenVoiceSettings,
                    // follow the reading theme (the app theme's purple is unreadable on the dark page)
                    colors = androidx.compose.material3.AssistChipDefaults.assistChipColors(
                        labelColor = colors.text,
                        leadingIconContentColor = colors.text
                    ),
                    border = androidx.compose.foundation.BorderStroke(1.dp, colors.mutedText),
                    label = {
                        Text(
                            text = "$voiceLabel • ${String.format("%.2gx", preferences.speechSpeed)}",
                            maxLines = 1
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Default.GraphicEq,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onStepSentence(-1) }) {
                        Icon(
                            Icons.Default.SkipPrevious,
                            contentDescription = "Previous sentence",
                            tint = colors.text
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    FloatingActionButton(
                        onClick = onTogglePlayPause,
                        shape = CircleShape,
                        modifier = Modifier.size(48.dp)
                    ) {
                        if (playbackState.isSynthesizing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.5.dp
                            )
                        } else {
                            Icon(
                                imageVector = if (playbackState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (playbackState.isPlaying) "Pause" else "Play"
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    IconButton(onClick = { onStepSentence(1) }) {
                        Icon(
                            Icons.Default.SkipNext,
                            contentDescription = "Next sentence",
                            tint = colors.text
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GoToPageDialog(
    currentPage: Int,
    totalPages: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    var input by remember { mutableStateOf(currentPage.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go to Page") },
        text = {
            Column {
                Text("Enter a page number between 1 and $totalPages:")
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { value -> input = value.filter { it.isDigit() } },
                    singleLine = true,
                    label = { Text("Page") }
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val target = (input.toIntOrNull() ?: currentPage).coerceIn(1, totalPages)
                    onConfirm(target)
                }
            ) {
                Text("Go")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private const val MIN_FONT_SP = 10f // same range as the Text Size slider
private const val MAX_FONT_SP = 30f
private const val IDLE_RETURN_MS = 10_000L
private const val PAGE_SLIDE_MS = 250
