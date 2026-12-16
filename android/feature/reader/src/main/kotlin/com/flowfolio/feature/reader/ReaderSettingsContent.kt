package com.flowfolio.feature.reader

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flowfolio.core.designsystem.FlowFolio
import com.flowfolio.core.designsystem.FlowFolioChip
import com.flowfolio.core.designsystem.FlowFolioGlyph
import com.flowfolio.core.designsystem.FlowFolioMenu
import com.flowfolio.core.designsystem.FlowFolioSegmented
import com.flowfolio.core.designsystem.FlowFolioSlider
import com.flowfolio.core.designsystem.FlowFolioTabs
import com.flowfolio.core.designsystem.FlowFolioToggle
import com.flowfolio.core.designsystem.FlowFolioType
import com.flowfolio.core.designsystem.Glyph
import com.flowfolio.core.designsystem.Motion
import com.flowfolio.core.designsystem.swipeTabs
import com.flowfolio.core.model.ControlsAutoHide
import com.flowfolio.core.model.PageTurn
import com.flowfolio.core.model.PaperStyle
import com.flowfolio.core.model.UserSettings
import com.flowfolio.core.model.allAtmospheres
import com.flowfolio.core.model.atmosphereInForce

/**
 * The reading sheet ("Aa"), in tabs so it stays under half the screen (owner, 2026-10-21): Text (EPUBs: font, size,
 * spacing, margins, justification and hyphenation), Page (paper, how pages turn, direction, spreads) and Controls
 * (when the bars hide, sounds, haptics). The tab row stays put; each tab scrolls if it must. Shown on glass by
 * [ReaderPanels].
 */
@Composable
internal fun ColumnScope.ReaderSettingsContent(
    reflowable: Boolean,
    bookFont: android.graphics.Typeface? = null,
    flow: FlowState? = null,
    onFlow: ((Boolean, Boolean) -> Unit)? = null,
    viewModel: ReaderSettingsViewModel = hiltViewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val peek = LocalPanelPeek.current
    val tabs = buildList {
        if (reflowable) add(SheetTab(stringResource(R.string.reader_tab_text), Glyph.TextSize, ReaderTestTags.TAB_TEXT))
        add(SheetTab(stringResource(R.string.reader_tab_page), Glyph.Page, ReaderTestTags.TAB_PAGE))
        add(SheetTab(stringResource(R.string.reader_tab_controls), Glyph.Sliders, ReaderTestTags.TAB_CONTROLS))
    }
    var selected by rememberSaveable(reflowable) { mutableIntStateOf(0) }
    val flowRow = flow?.takeIf { it.available }
    // `.tabs` (ADR-0052): Text, Page and Behaviour, underlined in the accent.
    FlowFolioTabs(
        tabs.map { it.label },
        selected.coerceIn(0, tabs.lastIndex),
        { selected = it },
        Modifier.testTag(ReaderTestTags.SETTINGS_SHEET)
    )
    // The tabs slide over each other: the next tab comes in from the side it lies on.
    AnimatedContent(
        selected.coerceIn(0, tabs.lastIndex),
        modifier = Modifier
            .weight(1f, fill = false)
            .swipeTabs(selected.coerceIn(0, tabs.lastIndex), tabs.size) { selected = it },
        transitionSpec = {
            val way = if (targetState > initialState) 1 else -1
            (slideInHorizontally(tween(Motion.MEDIUM_MS, easing = Motion.EaseOut)) { it * way } + fadeIn())
                .togetherWith(
                    slideOutHorizontally(tween(Motion.MEDIUM_MS, easing = Motion.EaseOut)) { -it * way } + fadeOut()
                )
                .using(SizeTransform(clip = true))
        },
        label = "sheetTab"
    ) { index ->
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(top = 8.dp)
        ) {
            // A PDF's Dynamic Flow (ADR-0045) heads the first tab as the mock's "View" row: it changes the whole book.
            val switchView = onFlow
            if (index == 0 && flowRow != null && switchView != null) {
                DynamicFlowRow(
                    flowRow,
                    settings.flowCarry,
                    FlowActions(switchView, viewModel::setFlowCarry, viewModel::hasNotes)
                )
            }
            when (tabs[index].tag) {
                ReaderTestTags.TAB_TEXT -> {
                    BookTextScope(viewModel)
                    TextChoice(settings.text, bookFont) {
                        peek?.show()
                        viewModel.setText(it)
                    }
                }

                ReaderTestTags.TAB_PAGE -> PageChoice(settings, viewModel)

                else -> ControlsChoice(settings, viewModel)
            }
        }
    }
}

/** Page (`ptab === 'page'`): the paper, the atmosphere, how pages turn, which way they run, and the spreads. */
@Composable
private fun PageChoice(settings: UserSettings, viewModel: ReaderSettingsViewModel) {
    val reveal = LocalPaperReveal.current
    val peek = LocalPanelPeek.current
    StackedOpt(stringResource(R.string.reader_paper)) {
        PaperSwatches(settings.paperStyle) { style ->
            peek?.show()
            if (reveal != null) reveal.change(style, viewModel::setPaperStyle) else viewModel.setPaperStyle(style)
        }
    }
    AtmosphereRow(settings) {
        peek?.show()
        viewModel.chooseAtmosphere(it)
    }
    OptRow(stringResource(R.string.reader_turn)) {
        FlowFolioSegmented(
            listOf(
                stringResource(R.string.reader_turn_curl),
                stringResource(R.string.reader_turn_slide),
                stringResource(R.string.reader_turn_scroll)
            ),
            PageTurn.entries.indexOf(settings.pageTurn),
            { viewModel.setPageTurn(PageTurn.entries[it]) },
            modifier = Modifier.testTag(ReaderTestTags.SETTING_TURN)
        )
    }
    DirectionChoice(viewModel, peek)
    val scroll = settings.pageTurn == PageTurn.SCROLL
    SwitchRow(
        stringResource(R.string.reader_two_pages),
        settings.readerSpreads,
        ReaderTestTags.SETTING_SPREADS,
        enabled = !scroll,
        onChange = {
            peek?.show()
            viewModel.setSpreads(it)
        }
    )
    SwitchRow(
        stringResource(R.string.reader_cover_alone),
        settings.spreadCoverAlone,
        ReaderTestTags.SETTING_COVER,
        enabled = settings.readerSpreads && !scroll,
        divider = false,
        onChange = {
            peek?.show()
            viewModel.setCoverAlone(it)
        }
    )
}

/** Which way this book's pages run (a per-book choice): right to left for Arabic, Hebrew and similar books. */
@Composable
private fun DirectionChoice(viewModel: ReaderSettingsViewModel, peek: PanelPeek?) {
    val rightToLeft by viewModel.rightToLeft.collectAsStateWithLifecycle()
    OptRow(stringResource(R.string.reader_direction)) {
        FlowFolioSegmented(
            listOf(
                stringResource(R.string.reader_direction_ltr_short),
                stringResource(R.string.reader_direction_rtl_short)
            ),
            if (rightToLeft) 1 else 0,
            {
                peek?.show()
                viewModel.setRightToLeft(it == 1)
            },
            modifier = Modifier.testTag(ReaderTestTags.SETTING_DIRECTION)
        )
    }
}

/** Behaviour: when the controls hide, the two paper sounds with their loudness, brightness, haptics, the screen. */
@Suppress("LongMethod") // one row per setting
@Composable
private fun ControlsChoice(settings: UserSettings, viewModel: ReaderSettingsViewModel) {
    StackedOpt(stringResource(R.string.reader_auto_hide)) {
        FlowFolioSegmented(
            ControlsAutoHide.entries.map { stringResource(it.label) },
            ControlsAutoHide.entries.indexOf(settings.controlsAutoHide),
            { viewModel.setControlsAutoHide(ControlsAutoHide.entries[it]) },
            modifier = Modifier.fillMaxWidth().testTag(ReaderTestTags.SETTING_AUTO_HIDE)
        )
    }
    val sounds = LocalReaderSounds.current
    SoundRow(
        stringResource(R.string.reader_chip_turn_sound),
        settings.turnSound,
        settings.turnVolume,
        ReaderTestTags.SETTING_TURN_SOUND to ReaderTestTags.SETTING_TURN_VOLUME,
        stringResource(R.string.reader_turn_volume),
        onToggle = viewModel::setTurnSound
    ) {
        viewModel.setTurnVolume(it)
        sounds?.let { s -> s.settings = s.settings.copy(turnVolume = it) }
        sounds?.previewTurn()
    }
    SoundRow(
        stringResource(R.string.reader_chip_riffle_sound),
        settings.riffleSound,
        settings.riffleVolume,
        ReaderTestTags.SETTING_RIFFLE_SOUND to ReaderTestTags.SETTING_RIFFLE_VOLUME,
        stringResource(R.string.reader_riffle_volume),
        onToggle = viewModel::setRiffleSound
    ) {
        viewModel.setRiffleVolume(it)
        sounds?.let { s -> s.settings = s.settings.copy(riffleVolume = it) }
        sounds?.previewRiffle()
    }
    BrightnessRow(settings, viewModel)
    SwitchRow(
        stringResource(R.string.reader_chip_haptics),
        settings.scrubHaptics,
        ReaderTestTags.SETTING_HAPTICS,
        onChange = viewModel::setScrubHaptics
    )
    SwitchRow(
        stringResource(R.string.reader_chip_keep_screen_on),
        settings.keepScreenOn,
        ReaderTestTags.SETTING_KEEP_SCREEN_ON,
        divider = false,
        onChange = viewModel::setKeepScreenOn
    )
}

@Composable
private fun BrightnessRow(settings: UserSettings, viewModel: ReaderSettingsViewModel) {
    val brightnessOn = settings.readerBrightness >= 0f
    val brightnessValue = if (brightnessOn) settings.readerBrightness.coerceIn(0f, 1f) else DEFAULT_SLIDER_BRIGHTNESS
    val peek = LocalPanelPeek.current
    SoundRow(
        stringResource(R.string.reader_chip_brightness),
        on = brightnessOn,
        volume = brightnessValue,
        tags = ReaderTestTags.SETTING_BRIGHTNESS to ReaderTestTags.SETTING_BRIGHTNESS_SLIDER,
        volumeLabel = stringResource(R.string.reader_brightness_slider),
        sliderAlwaysEnabled = true,
        onToggle = { viewModel.setReaderBrightness(if (brightnessOn) -1f else DEFAULT_SLIDER_BRIGHTNESS) }
    ) {
        peek?.show()
        viewModel.setReaderBrightness(it.coerceIn(MIN_BRIGHTNESS, 1f))
    }
}

/**
 * `.opt.col` with a switch: the sound's name and switch on one line, its loudness under it while it is on. Letting go
 * of the slider plays the sound at the new loudness (ADR-0026).
 */
@Suppress("LongParameterList") // a sound's switch, its loudness and their names: one row's parts
@Composable
private fun SoundRow(
    label: String,
    on: Boolean,
    volume: Float,
    tags: Pair<String, String>,
    volumeLabel: String,
    sliderAlwaysEnabled: Boolean = false,
    onToggle: (Boolean) -> Unit,
    onVolume: (Float) -> Unit
) {
    val p = FlowFolio.palette
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = FlowFolioType.body.copy(fontSize = 15.sp, color = p.ink),
                modifier = Modifier.weight(1f)
            )
            FlowFolioToggle(on, onToggle, Modifier.testTag(tags.first))
        }
        if (on || sliderAlwaysEnabled) {
            FlowFolioSlider(
                volume,
                onValueChangeFinished = onVolume,
                label = volumeLabel,
                enabled = on || sliderAlwaysEnabled,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag(tags.second)
            )
        }
        Box(Modifier.padding(top = 10.dp).fillMaxWidth().height(1.dp).background(p.line))
    }
}

/** The auto-hide delay's short name. */
private val ControlsAutoHide.label: Int
    get() = when (this) {
        ControlsAutoHide.S3 -> R.string.reader_auto_hide_3
        ControlsAutoHide.S5 -> R.string.reader_auto_hide_5
        ControlsAutoHide.S8 -> R.string.reader_auto_hide_8
        ControlsAutoHide.S15 -> R.string.reader_auto_hide_15
        ControlsAutoHide.NEVER -> R.string.reader_auto_hide_never
    }

/** `.paper-sw`: a round swatch per paper showing "Aa" in its ink; the chosen one grows and gets a ring. */
@Composable
private fun PaperSwatches(selected: PaperStyle, onSelect: (PaperStyle) -> Unit) {
    val p = FlowFolio.palette
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag(ReaderTestTags.PAPER_SWATCHES),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PaperStyle.entries.forEach { style ->
            val (paper, ink, label) = when (style) {
                PaperStyle.AUTO -> Triple(p.background, p.ink, "A")
                PaperStyle.PAPER -> Triple(PageTone.PAPER.paper, PageTone.PAPER.ink!!, "Aa")
                PaperStyle.SEPIA -> Triple(PageTone.SEPIA.paper, PageTone.SEPIA.ink!!, "Aa")
                PaperStyle.NIGHT -> Triple(PageTone.NIGHT.paper, PageTone.NIGHT.ink!!, "Aa")
                PaperStyle.BLACK -> Triple(PageTone.BLACK.paper, PageTone.BLACK.ink!!, "Aa")
                PaperStyle.RUSTIC -> Triple(PageTone.RUSTIC.paper, PageTone.RUSTIC.ink!!, "Aa")
            }
            Swatch(style, label, paper, ink, style == selected) { onSelect(style) }
        }
    }
}

@Composable
private fun Swatch(style: PaperStyle, label: String, paper: Color, ink: Color, on: Boolean, onClick: () -> Unit) {
    val p = FlowFolio.palette
    val name = stringResource(style.label)
    // `.papers button`: a 56 dp circle of the paper with "Aa" in its ink; Auto is split light and dark.
    Box(
        Modifier
            .size(SWATCH + 8.dp)
            .border(if (on) 2.5.dp else 0.dp, if (on) p.accent else Color.Transparent, CircleShape)
            .padding(4.dp)
            .clip(CircleShape)
            .drawBehind {
                if (style == PaperStyle.AUTO) {
                    drawRect(AUTO_LIGHT)
                    val half = androidx.compose.ui.graphics.Path().apply {
                        moveTo(size.width, 0f)
                        lineTo(size.width, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                    drawPath(half, AUTO_DARK)
                } else {
                    drawCircle(paper)
                }
            }
            .border(1.dp, p.line, CircleShape)
            .selectable(on, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center
    ) {
        val face = FlowFolioType.heroTitle.fontFamily
        Text(
            label,
            style = TextStyle(
                color = if (style == PaperStyle.AUTO) AUTO_INK else ink,
                fontSize = 17.sp,
                fontFamily = face
            )
        )
    }
}

private val AUTO_LIGHT = Color(0xFFFBF7EF)
private val AUTO_DARK = Color(0xFF1E1A16)
private val AUTO_INK = Color(0xFF8A7A66)

private val PaperStyle.label: Int
    get() = when (this) {
        PaperStyle.AUTO -> R.string.reader_paper_auto
        PaperStyle.PAPER -> R.string.reader_paper_paper
        PaperStyle.SEPIA -> R.string.reader_paper_sepia
        PaperStyle.NIGHT -> R.string.reader_paper_night
        PaperStyle.BLACK -> R.string.reader_paper_black
        PaperStyle.RUSTIC -> R.string.reader_paper_rustic
    }

private val SWATCH = 48.dp
private const val DEFAULT_SLIDER_BRIGHTNESS = 0.75f
private const val MIN_BRIGHTNESS = 0.05f

/**
 * The Reading Atmosphere on the "Aa" sheet's Page tab (owner, M5): the one in force, and a menu of the rest.
 *
 * Choosing one here applies its page settings and turns the atmosphere on, so the mood can be changed without
 * leaving the book; Settings keeps the universal switch for turning it all off again.
 */
@Composable
private fun AtmosphereRow(settings: UserSettings, onChoose: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val chosen = settings.atmosphereInForce()
    OptRow(stringResource(R.string.reader_atmosphere), stringResource(R.string.reader_atmosphere_sub)) {
        Box {
            Row(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { open = true }
                    .padding(horizontal = 6.dp, vertical = 6.dp)
                    .testTag(ReaderTestTags.ATMOSPHERE),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    chosen?.name ?: stringResource(R.string.reader_atmosphere_none),
                    style = FlowFolioType.body.copy(fontSize = 15.sp, color = FlowFolio.palette.ink2)
                )
                FlowFolioGlyph(
                    Glyph.Back,
                    null,
                    color = FlowFolio.palette.ink3,
                    size = 16.dp,
                    glow = false,
                    modifier = Modifier.graphicsLayer { rotationZ = 180f }
                )
            }
            FlowFolioMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.reader_atmosphere_none), style = FlowFolio.item) },
                    onClick = {
                        open = false
                        onChoose(null)
                    }
                )
                settings.allAtmospheres().forEach { atmosphere ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                atmosphere.name,
                                style = if (atmosphere.name == chosen?.name) FlowFolio.title else FlowFolio.item
                            )
                        },
                        onClick = {
                            open = false
                            onChoose(atmosphere.name)
                        }
                    )
                }
            }
        }
    }
}

/**
 * Whose text this is (ADR-0052): the Aa panel sets this book's text; Settings → Text holds the defaults. Once the book
 * has its own, it can go back to the defaults or make its own the new default.
 */
@Composable
private fun BookTextScope(viewModel: ReaderSettingsViewModel) {
    val own by viewModel.ownText.collectAsStateWithLifecycle()
    val p = com.flowfolio.core.designsystem.FlowFolio.palette
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Text(
            stringResource(if (own) R.string.reader_text_own else R.string.reader_text_defaults),
            style = com.flowfolio.core.designsystem.FlowFolioType.body.copy(fontSize = 12.5.sp, color = p.ink2)
        )
        if (own) {
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                com.flowfolio.core.designsystem.FlowFolioButton(
                    stringResource(R.string.reader_text_reset),
                    viewModel::resetText,
                    style = com.flowfolio.core.designsystem.ButtonStyle.GHOST,
                    small = true
                )
                com.flowfolio.core.designsystem.FlowFolioButton(
                    stringResource(R.string.reader_text_make_default),
                    viewModel::useTextAsDefault,
                    style = com.flowfolio.core.designsystem.ButtonStyle.SOFT,
                    small = true
                )
            }
        }
    }
}
