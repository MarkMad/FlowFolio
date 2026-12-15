package com.flowfolio.feature.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flowfolio.core.designsystem.ButtonStyle
import com.flowfolio.core.designsystem.FlowFolio
import com.flowfolio.core.designsystem.FlowFolioButton
import com.flowfolio.core.designsystem.FlowFolioGhostButton
import com.flowfolio.core.designsystem.FlowFolioMenu
import com.flowfolio.core.designsystem.FlowFolioPrimaryButton
import com.flowfolio.core.designsystem.FlowFolioToggle
import com.flowfolio.core.designsystem.FlowFolioType

/** Narrator Mode's controls: play/pause, speed, page turns, and the phone speech engine's voice (ADR-0059). */
@Suppress("LongMethod") // the panel's rows, one after another
@Composable
internal fun ReaderNarratorPanel(
    narrating: Boolean,
    rate: Float,
    continuous: Boolean,
    voices: List<NarratorVoice>,
    currentVoice: String?,
    error: String?,
    onToggle: () -> Unit,
    onRate: (Float) -> Unit,
    onContinuous: (Boolean) -> Unit,
    onVoice: (String) -> Unit,
    onSpeechSettings: () -> Unit,
    onShown: () -> Unit = {}
) {
    androidx.compose.runtime.LaunchedEffect(Unit) { onShown() }
    // Scrolls when the panel's height cap is shorter than its content, as on a small phone.
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp)
    ) {
        Text(
            stringResource(R.string.reader_narrator),
            style = FlowFolioType.screenTitle.copy(fontSize = 22.sp).merge(FlowFolio.title)
        )
        if (narrating) {
            FlowFolioGhostButton(
                text = stringResource(R.string.reader_narrator_pause),
                onClick = onToggle,
                modifier = Modifier.padding(top = 12.dp)
            )
        } else {
            FlowFolioPrimaryButton(
                text = stringResource(R.string.reader_narrator_play),
                onClick = onToggle,
                modifier = Modifier.padding(top = 12.dp)
            )
        }
        if (error != null) {
            Text(error, style = FlowFolioType.rowLabel.merge(FlowFolio.item), modifier = Modifier.padding(top = 12.dp))
        }
        Text(
            stringResource(R.string.reader_narrator_rate),
            style = FlowFolioType.rowLabel.merge(FlowFolio.item),
            modifier = Modifier.padding(top = 16.dp)
        )
        NarratorSpeed(rate, onRate, Modifier.padding(top = 8.dp))
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                stringResource(R.string.reader_narrator_continuous),
                style = FlowFolioType.rowLabel.merge(FlowFolio.item)
            )
            FlowFolioToggle(continuous, onContinuous)
        }
        // "More voices" sits on the heading's line, so the voice below has the panel's width to itself.
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                stringResource(R.string.reader_narrator_voice),
                style = FlowFolioType.rowLabel.merge(FlowFolio.item),
                modifier = Modifier.weight(1f)
            )
            FlowFolioButton(
                text = stringResource(R.string.reader_narrator_speech_settings),
                onClick = onSpeechSettings,
                style = ButtonStyle.GHOST,
                small = true
            )
        }
        VoicePicker(voices, currentVoice, onVoice, Modifier.padding(top = 8.dp))
        // The chosen voice's own name, as its row in the menu shows it.
        voices.firstOrNull { it.name == currentVoice }?.let { VoiceName(it.name, Modifier.padding(top = 4.dp)) }
    }
}

/** "Voice 2" for a voice the engine names by a code, else its own name ("Captain Silas Blackwater"). */
@Composable
private fun voiceLabel(v: NarratorVoice): String =
    if (v.numbered) stringResource(R.string.reader_narrator_voice_number, v.label) else v.label

/** "Voice 2 · Online": a voice in the menu, under its language's heading. */
@Composable
private fun voiceRow(v: NarratorVoice): String = stringResource(
    R.string.reader_narrator_voice_row,
    voiceLabel(v),
    stringResource(if (v.online) R.string.reader_narrator_online else R.string.reader_narrator_offline)
)

/** "English (Australia) · Voice 2 · Online": the chosen voice on its button, the menu's heading and row together. */
@Composable
private fun voiceLine(v: NarratorVoice): String = stringResource(
    R.string.reader_narrator_voice_line,
    v.language,
    voiceLabel(v),
    stringResource(if (v.online) R.string.reader_narrator_online else R.string.reader_narrator_offline)
)

/**
 * The engine's own name for a voice ("en-us-x-sfg-network"), on a line of its own: it is left to right whatever the
 * phone's language, so it is never mixed into a line of words, and a long one is cut rather than wrapped.
 */
@Composable
private fun VoiceName(name: String, modifier: Modifier = Modifier) {
    Text(
        name,
        style = FlowFolioType.rowDetail.merge(FlowFolio.hint),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

/** The voice and a menu of the engine's voices, a language heading over each language's voices. */
@Composable
private fun VoicePicker(
    voices: List<NarratorVoice>,
    current: String?,
    onVoice: (String) -> Unit,
    modifier: Modifier = Modifier
) = Box(modifier) {
    var open by remember { mutableStateOf(false) }
    val selected = voices.firstOrNull { it.name == current }
    val label = selected?.let { voiceLine(it) } ?: stringResource(R.string.reader_narrator_voice_default)
    FlowFolioGhostButton(text = label, onClick = { if (voices.isNotEmpty()) open = true })
    FlowFolioMenu(expanded = open, onDismissRequest = { open = false }) {
        var language: String? = null
        voices.forEach { v ->
            if (v.language != language) {
                language = v.language
                Text(
                    v.language,
                    style = FlowFolioType.rowDetail.merge(FlowFolio.hint),
                    modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 2.dp)
                )
            }
            DropdownMenuItem(
                text = {
                    Column {
                        Text(
                            voiceRow(v),
                            color = if (v.name == current) FlowFolio.palette.accent else FlowFolio.palette.text
                        )
                        VoiceName(v.name)
                    }
                },
                onClick = {
                    open = false
                    onVoice(v.name)
                }
            )
        }
    }
}
