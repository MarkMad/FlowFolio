package com.flowfolio.feature.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flowfolio.core.designsystem.FlowFolio
import com.flowfolio.core.designsystem.FlowFolioTabs
import com.flowfolio.core.designsystem.FlowFolioType
import com.flowfolio.core.designsystem.Motion
import com.flowfolio.core.designsystem.dragDownToDismiss
import com.flowfolio.core.designsystem.glass
import com.flowfolio.core.designsystem.swipeTabs
import com.flowfolio.core.model.Bookmark
import kotlinx.coroutines.delay

/**
 * Catches taps outside an open panel and closes it (and Back closes it), so a tap meant to dismiss never turns a
 * page. Sits under the bars, so they stay usable.
 */
@Composable
internal fun BoxScope.PanelDismiss(panel: Panel, onDismiss: () -> Unit) {
    BackHandler(enabled = panel != Panel.NONE, onBack = onDismiss)
    if (panel != Panel.NONE) {
        Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { onDismiss() } })
    }
}

/**
 * The reader's panels, on glass that blurs the page behind (they are drawn in the reader's own window: a sheet or a
 * dialog is a separate window, which glass cannot see through). Contents, Go to page and the ribbon colours drop from
 * under the top bar; the reading sheet ("Aa") rises from the bottom like the mock's `.sheet`.
 */
@Composable
internal fun BoxScope.ReaderPanels(
    panel: Panel,
    s: ReaderState.Ready,
    navigation: BookNavigation,
    mark: ChromeMark,
    jump: (Int) -> Unit,
    onDismiss: () -> Unit,
    flow: FlowState? = null,
    onFlow: ((Boolean, Boolean) -> Unit)? = null,
    onPanel: (Panel) -> Unit = {},
    hits: List<SearchHit> = emptyList(),
    searchQuery: String = "",
    onSearchQuery: (String) -> Unit = {},
    searchMatchCase: Boolean = false,
    onSearchMatchCase: (Boolean) -> Unit = {},
    onSearchJump: (SearchHit) -> Unit = {},
    search: SearchUi = SearchUi(),
    narrator: NarratorUi = NarratorUi(),
    onNarratorToggle: () -> Unit = {},
    onNarratorRate: (Float) -> Unit = {},
    onNarratorContinuous: (Boolean) -> Unit = {},
    onNarratorVoice: (String) -> Unit = {},
    onSpeechSettings: () -> Unit = {},
    onNarratorShown: () -> Unit = {}
) {
    DockPanel(panel == Panel.CONTENTS, inner = LIST_PADDING, onDismiss = onDismiss) {
        ContentsPanel(navigation, s.anchorPage, mark.all, jump) { onPanel(Panel.GO_TO) }
    }
    DockPanel(panel == Panel.DICTIONARY, onDismiss = onDismiss) {
        // ADR-0052: Words, on History from the dock (a selection opens it on Define or Translate).
        WordsPanel(null, WordsTab.HISTORY, navigation, jump, onClose = null)
    }
    DockPanel(panel == Panel.ANNOTATIONS, inner = LIST_PADDING, onDismiss = onDismiss) {
        AnnotationList(mark.notes, navigation, jump)
    }
    DockPanel(panel == Panel.GO_TO, inner = LIST_PADDING, onDismiss = onDismiss) {
        GoToForm(navigation.labels, s.pageCount, jump, onDismiss)
    }
    DockPanel(panel == Panel.MARK, inner = LIST_PADDING, onDismiss = onDismiss) {
        ColourStrip(mark) { chosen ->
            if (chosen == null) mark.onUnmark() else mark.onMark(chosen)
            onDismiss()
        }
        RibbonList(mark.all, navigation, jump)
    }
    // Aa changes how the page looks, so it fades while a change shows on the page (owner, 2026-12-16).
    DockPanel(panel == Panel.SETTINGS, peeks = true, onDismiss = onDismiss) {
        ReaderSettingsContent(s.reflowable, s.bookFont, flow, onFlow)
    }
    DockPanel(panel == Panel.SEARCH, onDismiss = onDismiss) {
        ReaderSearchPanel(
            searchQuery,
            hits,
            onSearchQuery,
            onSearchJump,
            navigation,
            s.anchorPage,
            searchMatchCase,
            onSearchMatchCase,
            onDismiss,
            search.progress,
            search.onOpened,
            search.onClosed,
            search.more,
            search.onMore
        )
    }
    DockPanel(panel == Panel.NARRATOR, onDismiss = onDismiss) {
        ReaderNarratorPanel(
            narrator.narrating,
            narrator.rate,
            narrator.continuous,
            narrator.voices,
            narrator.voice,
            narrator.error,
            onNarratorToggle,
            onNarratorRate,
            onNarratorContinuous,
            onNarratorVoice,
            onSpeechSettings,
            onNarratorShown
        )
    }
}

/** Narrator Mode's state, collected in [ReadyReader] and passed to [ReaderNarratorPanel] (Phase 6 M3). */
internal data class NarratorUi(
    val narrating: Boolean = false,
    val rate: Float = 1f,
    val continuous: Boolean = true,
    val voices: List<NarratorVoice> = emptyList(),
    val voice: String? = null,
    val error: String? = null
)

/**
 * The running in-book search, for [ReaderSearchPanel]: how far it has got, the panel opening and closing, and whether
 * there are more matches than the batch found ([more]), the next batch found by [onMore].
 */
internal data class SearchUi(
    val progress: Float? = null,
    val onOpened: () -> Unit = {},
    val onClosed: () -> Unit = {},
    val more: Boolean = false,
    val onMore: () -> Unit = {}
)

/** `.rpanel` Contents (ADR-0052): the book's contents, and its ribbons under a second tab. */
@Composable
private fun ContentsPanel(
    navigation: BookNavigation,
    page: Int,
    ribbonMarks: List<Bookmark>,
    jump: (Int) -> Unit,
    onGoTo: () -> Unit
) {
    // `.rpanel` Contents (ADR-0052): Contents and Ribbons as tabs, the ribbons with their count.
    var ribbons by rememberSaveable { mutableStateOf(false) }
    val tabs: @Composable () -> Unit = {
        FlowFolioTabs(
            listOf(stringResource(R.string.reader_contents), stringResource(R.string.reader_ribbons_tab)),
            if (ribbons) 1 else 0,
            { ribbons = it == 1 },
            Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp),
            counts = listOf(null, ribbonMarks.size)
        )
    }
    // A Column, as the panel is: the title, tabs and list below one another.
    Column(Modifier.swipeTabs(if (ribbons) 1 else 0, 2) { ribbons = it == 1 }) {
        if (ribbons) {
            ContentsHeaderless(tabs) { RibbonList(ribbonMarks, navigation, jump, heading = false) }
        } else {
            ContentsList(navigation.outline, navigation.labels, page, jump, onGoTo, tabs)
        }
    }
}

/** The Ribbons tab under the Contents title, with the tabs above it. */
@Composable
private fun ContentsHeaderless(tabs: @Composable () -> Unit, content: @Composable () -> Unit) {
    Text(
        stringResource(R.string.reader_contents),
        style = FlowFolioType.dialogTitle.copy(fontSize = 20.sp, color = FlowFolio.palette.ink),
        modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 10.dp)
    )
    tabs()
    content()
}

/**
 * Every reader panel (`.rpanel`, ADR-0052): a glass card as wide as the dock (560 dp unfolded, the width less a margin
 * folded), [PANEL_GAP] above it, or above the keyboard while one is up, rising into place. [LocalDockSpace] says how
 * tall the dock is, so the gap is the same for every panel, folded and unfolded (owner, 2026-11-10). A panel that
 * [peeks] fades nearly away for a moment whenever its content calls [LocalPanelPeek], so the page shows the change.
 */
@Composable
private fun BoxScope.DockPanel(
    visible: Boolean,
    inner: Dp = PANEL_PADDING,
    peeks: Boolean = false,
    onDismiss: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    val density = LocalDensity.current
    val dock = LocalDockSpace.current.height
    val ime = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val status = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    val bottom = if (ime > 0.dp) ime + PANEL_GAP else dock + PANEL_GAP
    val room = LocalWindowInfo.current.containerDpSize.height - bottom - status - TOP_BAR_CLEARANCE
    AnimatedVisibility(
        visible,
        Modifier
            .align(Alignment.BottomCenter)
            .padding(start = PANEL_INSET, end = PANEL_INSET, bottom = bottom),
        enter = fadeIn(tween(Motion.FAST_MS)) +
            slideInVertically(tween(Motion.RISE_MS, easing = Motion.Rise)) { it / DROP_FRACTION },
        exit = fadeOut(tween(Motion.FAST_MS)) +
            slideOutVertically(tween(Motion.FAST_MS, easing = Motion.EmphasizedExit)) { it / DROP_FRACTION }
    ) {
        val peek = remember { PanelPeek() }
        var faded by remember { mutableStateOf(false) }
        LaunchedEffect(peek.changes) {
            if (peek.changes > 0) {
                faded = true
                delay(PEEK_MS)
                faded = false
            }
        }
        val alpha by animateFloatAsState(if (faded) PEEK_ALPHA else 1f, tween(Motion.MEDIUM_MS), label = "peek")
        CompositionLocalProvider(LocalPanelPeek provides peek.takeIf { peeks }) {
            Column(
                Modifier
                    .widthIn(max = READER_DOCK_WIDTH)
                    .fillMaxWidth()
                    .heightIn(max = room.coerceAtLeast(MIN_PANEL))
                    .graphicsLayer { this.alpha = alpha }
                    .dragDownToDismiss(onDismiss)
                    .glass(PanelShape)
                    // Room above the content for the grip that says "pull down to close".
                    .padding(start = inner, end = inner, bottom = inner, top = maxOf(inner, GRIP_CLEARANCE)),
                content = content
            )
        }
    }
}

private val PanelShape = RoundedCornerShape(24.dp)
private val GRIP_CLEARANCE = 16.dp
private val PANEL_GAP = 10.dp
private val PANEL_PADDING = 18.dp
private val LIST_PADDING = 4.dp
private val MIN_PANEL = 160.dp
private val PANEL_INSET = 10.dp

/** The top bar is 8 + 56 + 8 dp unfolded, and 2 rows folded; panels start clearly below it. */
private val TOP_BAR_CLEARANCE = 78.dp

private const val DROP_FRACTION = 8
