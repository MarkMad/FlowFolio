package com.flowfolio.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flowfolio.core.designsystem.FlowFolio
import com.flowfolio.core.designsystem.FlowFolioAlertDialog
import com.flowfolio.core.designsystem.FlowFolioGlyph
import com.flowfolio.core.designsystem.FlowFolioIconButton
import com.flowfolio.core.designsystem.Glyph
import com.flowfolio.core.designsystem.ScreenEntrance
import com.flowfolio.core.designsystem.cascade
import com.flowfolio.core.model.OutlineEntry

/**
 * The book's table of contents; the current chapter is highlighted and scrolled into view. Go to page ([onGoTo]) sits
 * at the panel's top right (owner, M3T1). A long contents (web-novel compilations run to thousands of chapters) has a
 * chapter-number field above the list: the list scrolls to the chapter as it is typed, and Go opens it.
 */
@Composable
internal fun ContentsList(
    outline: List<OutlineEntry>,
    labels: List<String?>,
    currentPage: Int,
    onPick: (Int) -> Unit,
    onGoTo: () -> Unit,
    /** The Contents | Ribbons tabs under the title (ADR-0052); none when there are no ribbons to list. */
    tabs: (@Composable () -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            stringResource(R.string.reader_contents),
            style = MaterialTheme.typography.titleLarge.merge(FlowFolio.title),
            modifier = Modifier.weight(1f).padding(vertical = 6.dp)
        )
        FlowFolioIconButton(
            onGoTo,
            Modifier.testTag(ReaderTestTags.GO_TO),
            glass = true,
            tooltip = stringResource(R.string.reader_go_to)
        ) {
            FlowFolioGlyph(Glyph.GoTo, stringResource(R.string.reader_go_to))
        }
    }
    tabs?.invoke()
    if (outline.isEmpty()) {
        Text(
            stringResource(R.string.reader_contents_empty),
            style = MaterialTheme.typography.bodyMedium.merge(FlowFolio.hint),
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp)
        )
        return
    }
    val current = PageLookup.chapterAt(outline, currentPage)
    val first = (current - CONTEXT_ROWS).coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = first)
    if (outline.size >= FIND_MIN_ENTRIES) {
        ChapterFind(outline, onPick) { list.scrollToItem(it) }
    }
    // The rows on show when the panel opens pour in from the top, one after another.
    ScreenEntrance(holdForLandings = false) {
        LazyColumn(state = list, modifier = Modifier.testTag(ReaderTestTags.CONTENTS_LIST)) {
            itemsIndexed(outline) { index, entry ->
                ContentsRow(entry, labels, index == current, onPick, Modifier.cascade(index - first))
            }
        }
    }
}

@Composable
private fun ContentsRow(
    entry: OutlineEntry,
    labels: List<String?>,
    current: Boolean,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val target = entry.pageIndex
    Row(
        modifier
            .fillMaxWidth()
            .clickable(enabled = target >= 0) { onPick(target) }
            .padding(
                start = 20.dp + INDENT * entry.depth.coerceAtMost(MAX_INDENT_LEVELS),
                end = 20.dp,
                top = 12.dp,
                bottom = 12.dp
            )
    ) {
        // Chapters are items, nested sections sub-items; the chapter you are in is lit in the title colour.
        // `.toc .tr.cur` (ADR-0052): the chapter you are in, in the accent.
        val role = when {
            current -> androidx.compose.ui.text.TextStyle(color = FlowFolio.palette.accent)
            entry.depth == 0 -> FlowFolio.item
            else -> FlowFolio.subItem
        }
        Text(
            entry.title,
            style = MaterialTheme.typography.bodyLarge.merge(role),
            fontWeight = if (current || entry.depth == 0) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (target >= 0) {
            Text(
                PageLookup.labelOf(target, labels),
                style = MaterialTheme.typography.bodyMedium.merge(FlowFolio.hint),
                modifier = Modifier.padding(start = 16.dp)
            )
        }
    }
}

/** The contents' chapter-number field: [scrollTo] the entry as the number is typed, [onPick] its page on Go. */
@Composable
private fun ChapterFind(outline: List<OutlineEntry>, onPick: (Int) -> Unit, scrollTo: suspend (Int) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val match = remember(outline, text) { PageLookup.chapterNumbered(outline, text) }
    LaunchedEffect(match) { match?.let { scrollTo(it) } }
    val missing = text.isNotBlank() && match == null
    OutlinedTextField(
        value = text,
        onValueChange = { typed -> text = typed.filter(Char::isDigit).take(MAX_CHAPTER_DIGITS) },
        singleLine = true,
        isError = missing,
        label = { Text(stringResource(R.string.reader_contents_find_label)) },
        supportingText = if (missing) {
            { Text(stringResource(R.string.reader_contents_find_none, text)) }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = {
            match?.let { outline[it].pageIndex }?.takeIf { it >= 0 }?.let(onPick)
        }),
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp, bottom = 4.dp)
            .fillMaxWidth()
            .testTag(ReaderTestTags.CONTENTS_FIND)
    )
}

/** Go to a page by its printed number (e.g. "214", "xiv") or its position in the file. */
@Composable
internal fun GoToForm(labels: List<String?>, pageCount: Int, onGo: (Int) -> Unit, onCancel: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var notFound by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val submit = {
        val page = PageLookup.resolve(text, labels, pageCount)
        if (page != null) onGo(page) else notFound = true
    }
    Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp)) {
        Text(
            stringResource(R.string.reader_go_to_title),
            style = MaterialTheme.typography.titleLarge.merge(FlowFolio.title)
        )
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                notFound = false
            },
            singleLine = true,
            isError = notFound,
            label = { Text(stringResource(R.string.reader_go_to_label)) },
            supportingText = {
                Text(
                    if (notFound) {
                        stringResource(R.string.reader_go_to_not_found, pageCount)
                    } else {
                        stringResource(R.string.reader_go_to_hint, pageCount)
                    }
                )
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { submit() }),
            modifier = Modifier
                .padding(top = 12.dp, end = 8.dp)
                .fillMaxWidth()
                .focusRequester(focus)
                .testTag(ReaderTestTags.GO_TO_FIELD)
        )
        Row(Modifier.align(Alignment.End)) {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.reader_cancel)) }
            TextButton(onClick = submit) { Text(stringResource(R.string.reader_go_to_confirm)) }
        }
    }
}

private val INDENT = 20.dp
private const val MAX_INDENT_LEVELS = 4
private const val CONTEXT_ROWS = 3

/** Contents this long get the chapter-number field; shorter ones are quicker to scroll. */
private const val FIND_MIN_ENTRIES = 30
private const val MAX_CHAPTER_DIGITS = 6

/** PDFs can carry any address, so web links are confirmed before leaving the book. */
@Composable
internal fun WebLinkDialog(uri: String, onOpen: () -> Unit, onDismiss: () -> Unit) {
    FlowFolioAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reader_link_title)) },
        text = { Text(uri) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onOpen() // a missing browser just means nothing opens
            }) { Text(stringResource(R.string.reader_link_open)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.reader_cancel)) } }
    )
}
