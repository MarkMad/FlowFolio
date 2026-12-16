package com.flowfolio.feature.reader

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flowfolio.core.data.Ambience
import com.flowfolio.core.data.BookTextRepository
import com.flowfolio.core.data.FolioScanner
import com.flowfolio.core.data.NotYetReadableException
import com.flowfolio.core.data.OpenedBook
import com.flowfolio.core.data.OpenedEpub
import com.flowfolio.core.data.ReaderRepository
import com.flowfolio.core.data.SettingsRepository
import com.flowfolio.core.data.effective
import com.flowfolio.core.data.flow.DynamicFlow
import com.flowfolio.core.designsystem.R as DesignR
import com.flowfolio.core.designsystem.fontRes
import com.flowfolio.core.epub.EpubException
import com.flowfolio.core.model.Annotation
import com.flowfolio.core.model.AppStyle
import com.flowfolio.core.model.BookHealth
import com.flowfolio.core.model.Bookmark
import com.flowfolio.core.model.FlowStatus
import com.flowfolio.core.model.HighlightColor
import com.flowfolio.core.model.NarratorSkip
import com.flowfolio.core.model.OutlineEntry
import com.flowfolio.core.model.PageLabels
import com.flowfolio.core.model.PageRect
import com.flowfolio.core.model.PageTurn
import com.flowfolio.core.model.PixelSize
import com.flowfolio.core.model.ReaderText
import com.flowfolio.core.model.ReadingFont
import com.flowfolio.core.model.UserSettings
import com.flowfolio.core.model.atmosphereInForce
import com.flowfolio.core.pdf.PageText
import com.flowfolio.core.pdf.PdfDocument
import com.flowfolio.core.pdf.PdfException
import com.flowfolio.core.reflow.CodeFace
import com.flowfolio.core.reflow.Locator
import com.flowfolio.core.voice.Handover
import com.flowfolio.core.voice.Overleaf
import com.flowfolio.core.voice.PageSpeech
import com.flowfolio.core.voice.SpeechSegment
import com.flowfolio.core.voice.SpeechText
import com.flowfolio.feature.reader.cache.PageCache
import com.flowfolio.feature.reader.cache.PageKey
import com.flowfolio.feature.reader.cache.PdfPageSource
import com.flowfolio.feature.reader.cache.TileCache
import com.flowfolio.feature.reader.cache.TileKey
import com.flowfolio.feature.reader.layout.ReaderLayout
import com.flowfolio.feature.reader.layout.Spreads
import com.flowfolio.feature.reader.layout.chooseLayout
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface ReaderState {
    data object Loading : ReaderState

    data class NeedsPassword(val wrongPassword: Boolean) : ReaderState

    data class Failed(val missingFile: Boolean, val epub: Boolean = false) : ReaderState

    data class Ready(
        val title: String,
        val pageCount: Int,
        val layout: ReaderLayout,
        /** Page in single layout, spread unit in spread layout. */
        val unit: Int,
        val unitCount: Int,
        val anchorPage: Int,
        /** Spread pairing (reader setting): the cover alone, or pages paired from the first. */
        val coverAlone: Boolean = true,
        /** The paper the pages are shown on (the Aa sheet's swatch, Auto resolved for the app's theme). */
        val tone: PageTone = PageTone.PRINTED,
        /** How pages turn. */
        val turn: PageTurn = PageTurn.CURL,
        /** Width / height of the page in view, for sizing pages not rendered yet (Scroll). */
        val pageAspect: Float = ReaderViewModel.LETTER_ASPECT,
        /** The pages are laid out by FlowFolio (an EPUB): a pinch sets the text size instead of zooming the page. */
        val reflowable: Boolean = false,
        /** An EPUB's pages as Scroll shows them, one continuous column of text; null for PDFs. */
        val scrollBands: ScrollBands? = null,
        /** The open EPUB's own body font (ADR-0030), shown on the "Book's font" card; null when it ships none. */
        val bookFont: android.graphics.Typeface? = null
    ) : ReaderState
}

/**
 * Dynamic Flow for the open book (ADR-0045): [available] for PDFs; [reading] while the reader shows its Dynamic Flow;
 * [wanted] once the reader chose it (the PDF shows until the book is converted); [status] its conversion.
 */
data class FlowState(
    val available: Boolean = false,
    val reading: Boolean = false,
    val wanted: Boolean = false,
    val status: FlowStatus = FlowStatus.None,
    /** The conversion's health once the book is converted (M2); null before then. */
    val health: BookHealth? = null
)

/** Window in pixels and dp, as measured by the reader's root layout, and whether the app is showing dark mode. */
data class Viewport(
    val widthPx: Int,
    val heightPx: Int,
    val widthDp: Float,
    val heightDp: Float,
    val dark: Boolean = false
)

// One handler per reader event, with a PDF path and an EPUB path for opening, layout and planning.
@Suppress("TooManyFunctions", "LargeClass", "LongParameterList")
@HiltViewModel
class ReaderViewModel @Inject constructor(
    private val repository: ReaderRepository,
    private val settingsRepository: SettingsRepository,
    private val saved: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val ambience: Ambience,
    dynamicFlow: DynamicFlow,
    /** The book's own text settings, over the defaults (ADR-0052). */
    private val bookText: BookTextRepository = BookTextRepository.None
) : ViewModel() {
    /** The ambience being started: cancelled when the atmosphere changes, so two sounds never race. */
    private var sound: Job? = null

    private val bookId: String = checkNotNull(saved[ARG_BOOK_ID]) { "reader needs a bookId" }
    private val forcedLayout: ReaderLayout? = saved.get<String>(ARG_LAYOUT)?.let {
        runCatching { ReaderLayout.valueOf(it.uppercase()) }.getOrNull()
    }

    private val dynamic = ReaderFlow(
        bookId,
        viewModelScope,
        repository,
        dynamicFlow,
        object : ReaderFlow.Host {
            override val anchorPage get() = this@ReaderViewModel.anchorPage
            override val showing get() = _state.value is ReaderState.Ready

            override fun reopen(view: Boolean) = this@ReaderViewModel.reopen(view)

            override suspend fun flowOnOpen() = settingsRepository.settings.first().dynamicFlowOnOpen

            override suspend fun savePlace() = saveFlowPlace()
        }
    )

    /** The book's Dynamic Flow: the "Aa" sheet's switch and its progress ring, the bar by the page number. */
    internal val flow: StateFlow<FlowState> = dynamic.state

    /** Collectors of the open book's caches, cancelled when the book is closed for a switch of view. */
    private val bookJobs = ArrayList<Job>()

    private val _state = MutableStateFlow<ReaderState>(ReaderState.Loading)
    val state: StateFlow<ReaderState> = _state.asStateFlow()

    private val _navigation = MutableStateFlow(BookNavigation())

    /** Outline and printed page labels, loaded in the background after the book opens. */
    val navigation: StateFlow<BookNavigation> = _navigation.asStateFlow()

    private val _links = MutableStateFlow<Map<Int, List<ReaderLink>>>(emptyMap())

    /** The EPUB layout the links in [_links] were found in; a new layout moves them. */
    private var linksRevision = -1

    /** Links of the pages read so far (and the ones about to be shown), by page. */
    internal val links: StateFlow<Map<Int, List<ReaderLink>>> = _links.asStateFlow()

    private var opened: OpenedBook? = null

    /** Page thumbnails for the riffle scrubber's loupe (ADR-0022), once the book is open. */
    internal var thumbnails: ReaderThumbnails? = null
        private set

    private val _cover = MutableStateFlow<android.graphics.Bitmap?>(null)

    /** The book's cover, small, for the riffle scrubber's board colours; null without one. */
    internal val cover: StateFlow<android.graphics.Bitmap?> = _cover.asStateFlow()

    /** The open EPUB, when the book is one (ADR-0019). */
    private var epub: EpubSession? = null

    /** A fixed-layout EPUB's pages, when the book declares `rendition:layout: pre-paginated` (Phase 6 M2). */
    private var fixed: FixedEpubPageSource? = null

    /** The fixed-layout book itself, kept so the reader's title and progress are the book's. */
    private var fixedBook: com.flowfolio.core.model.Book? = null

    /** Where an EPUB reader is: kept across layouts (fold, unfold, spreads) and saved with the book. */
    private var locator: Locator?
        get() = Locator.decode(saved[KEY_LOCATOR])
        set(value) {
            saved[KEY_LOCATOR] = value?.encode()
        }
    private var layoutJob: Job? = null
    private var nearJob: Job? = null

    /** An EPUB's saved page when it has no locator yet, used by its first layout. */
    private var startPage: Int? = null

    private val _relayingOut = MutableStateFlow(false)

    /**
     * An EPUB is being laid out again (new text settings, fold or unfold), from the start of the layout until the pages
     * in view are drawn: the reader shows the hourglass meanwhile instead of half-drawn pages.
     */
    internal val relayingOut: StateFlow<Boolean> = _relayingOut.asStateFlow()

    /** The pane and text settings a layout is under way for. */
    private var pendingLayout: EpubLayout? = null

    /** The reading fonts loaded so far: each is read from the APK once, when first used. */
    private val fonts = java.util.concurrent.ConcurrentHashMap<ReadingFont, android.graphics.Typeface>()

    private val _islandWork = MutableStateFlow<IslandWork?>(null)

    /** The next equations, SVG or tables for the island WebView to lay out or draw (EPUBs only). */
    internal val islandWork: StateFlow<IslandWork?> = _islandWork.asStateFlow()

    /** The open EPUB's archive for the island WebView; null when the book has no islands (no WebView then). */
    internal val epubArchive get() = epub?.takeIf { it.islands.any }?.opened?.archive

    /** The open document (for page text when selecting); null until the book is open. */
    internal val document: PdfDocument? get() = opened?.document

    private val _layoutRevision = MutableStateFlow(0)

    /**
     * Raised whenever an EPUB's pages change (a layout, its later chapters settling, a chapter laid out again for its
     * islands): highlights and ribbons are placed again (ADR-0040).
     */
    internal val layoutRevision: StateFlow<Int> = _layoutRevision.asStateFlow()

    /** Where each EPUB page text handed out came from, so a selection on it finds its chapter offsets. */
    private val glyphsOf = java.util.WeakHashMap<com.flowfolio.core.pdf.PageText, EpubPageText>()

    /** [page]'s text and character boxes for selecting: PDFium's for a PDF, the layout's for an EPUB. */
    internal suspend fun pageText(page: Int): com.flowfolio.core.pdf.PageText? {
        val session = epub ?: return runCatching { document?.pageText(page) }.getOrNull()
        val text = session.pageText(page)
        if (text != null) synchronized(glyphsOf) { glyphsOf[text.text] = text }
        return text?.text
    }

    /**
     * A selection of [range] on an EPUB page's [text] as the book's locator (`chapter:offset` of its first character)
     * and its chapter offsets; null for a PDF (its highlights stay by page).
     */
    internal fun bookRange(text: com.flowfolio.core.pdf.PageText, range: IntRange): Pair<String, IntRange>? {
        val glyphs = synchronized(glyphsOf) { glyphsOf[text] }?.glyphs ?: return null
        val first = glyphs.offsets.getOrNull(range.first)
        val last = glyphs.offsets.getOrNull(range.last)
        return if (first == null || last == null) null else Locator(glyphs.chapter, first).encode() to first..last
    }

    /** The book's highlights placed in the current layout near [pages] (EPUBs); a PDF's stay as they are. */
    internal suspend fun place(all: List<Annotation>, pages: Set<Int>): Placement =
        epub?.place(all, pages) ?: Placement(all, emptyList(), exact = true)

    /** Ribbons on the pages now showing their text (EPUBs); a PDF's stay as they are. */
    internal suspend fun placeRibbons(marks: List<Bookmark>): List<Bookmark> = epub?.placeRibbons(marks) ?: marks

    /** The text at the top of [page] as a locator, for an EPUB ribbon; null for a PDF. */
    internal fun locatorOfPage(page: Int): String? = epub?.locatorOf(page)?.encode()

    /** The EPUB's pages are final for this layout (no chapters estimated), so placed pages may be saved. */
    internal val pagesFinal: Boolean get() = epub?.exact ?: true

    /** The EPUB picture [path] for the image viewer, decoded for a screen [maxSide] pixels on its longer side. */
    internal suspend fun picture(path: String, maxSide: Int): ImageBitmap? = epub?.picture(path, maxSide)
    private var source: PdfPageSource? = null
    private var cache: PageCache? = null
    private var tileCache: TileCache? = null
    private val _tiles = MutableStateFlow<Map<TileKey, ImageBitmap>>(emptyMap())

    /** Zoom tiles that are ready (empty unless the reader is zoomed in). */
    val tiles: StateFlow<Map<TileKey, ImageBitmap>> = _tiles.asStateFlow()
    private val sizes = HashMap<Int, com.flowfolio.core.model.PageSize>()
    private val currentKeys = MutableStateFlow<Map<Int, PageKey>>(emptyMap())
    private val cacheImages = MutableStateFlow<Map<PageKey, ImageBitmap>>(emptyMap())
    private var viewport: Viewport? = null
    private var wanted: List<PageKey> = emptyList()
    private var planJob: Job? = null
    private var progressJob: Job? = null

    /** Page index -> image at the current layout's size, for pages that are ready. */
    val pageImages: StateFlow<Map<Int, ImageBitmap>> = combine(cacheImages, currentKeys) { images, current ->
        current.mapNotNull { (page, key) -> (images[key] ?: earlierDrawing(images, key))?.let { page to it } }.toMap()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /**
     * The page as last drawn in the same layout, while it is drawn again with newly ready equations (ADR-0041): the
     * same text, so it shows instead of blank paper, and the hourglass need not wait for every equation.
     */
    private fun earlierDrawing(images: Map<PageKey, ImageBitmap>, key: PageKey): ImageBitmap? = images.entries
        .filter { (k, _) -> k.page == key.page && k.size == key.size && k.tone == key.tone && k.layout == key.layout }
        .maxByOrNull { it.key.revision }?.value

    private var anchorPage: Int
        get() = saved[KEY_ANCHOR] ?: 0
        set(value) {
            saved[KEY_ANCHOR] = value
        }

    /** Reader settings (spreads on/off, pairing); a change re-lays the book out at the same page. */
    private var settings = UserSettings()

    private val _userSettings = MutableStateFlow(UserSettings())

    /** The reader's settings as the chrome needs them: auto-hide, paper sounds, scrub haptics (spec 5.7). */
    internal val userSettings: StateFlow<UserSettings> = _userSettings.asStateFlow()

    /** Remembers that a first-use guide was shown (owner, 2026-11-07). */
    fun markGuideSeen(id: String) {
        viewModelScope.launch { settingsRepository.markGuideSeen(id) }
    }

    /** "Never show tips again": turns first-use tips off and remembers the guide as seen (owner, 2026-11-07). */
    fun disableTips(id: String) {
        viewModelScope.launch {
            settingsRepository.setTipsEnabled(false)
            settingsRepository.markGuideSeen(id)
        }
    }

    init {
        open(password = null)
        viewModelScope.launch {
            bookText.effective(bookId, settingsRepository.settings).collect {
                settings = it
                _userSettings.value = it
                playAmbience(it)
                publishReady()
                replan()
            }
        }
    }

    fun submitPassword(password: String) = open(password)

    private fun open(password: String?, view: Boolean? = null) {
        viewModelScope.launch {
            _state.value = ReaderState.Loading
            if (dynamic.opensFlow(view)) {
                openEpub(flow = true)
                return@launch
            }
            val book = try {
                repository.open(bookId, password)
            } catch (_: PdfException.PasswordRequired) {
                _state.value = ReaderState.NeedsPassword(wrongPassword = password != null)
                return@launch
            } catch (_: FileNotFoundException) {
                _state.value = ReaderState.Failed(missingFile = true)
                return@launch
            } catch (_: NotYetReadableException) {
                openEpub()
                return@launch
            } catch (_: PdfException) {
                _state.value = ReaderState.Failed(missingFile = false)
                return@launch
            }
            opened = book
            val pageSource = PdfPageSource(book.document)
            thumbnails = ReaderThumbnails(viewModelScope) { page, size, tone ->
                pageSource.render(PageKey(page, size, tone))
            }
            loadCover(book.book.coverPath)
            source = pageSource
            cache = PageCache(pageSource, viewModelScope, budgetBytes = 0, onEvicted = ::releaseLater).also { c ->
                bookJobs += viewModelScope.launch { c.images.collect { cacheImages.value = it } }
            }
            tileCache = TileCache(pageSource, viewModelScope, MAX_TILES, onEvicted = ::releaseLater).also { c ->
                bookJobs += viewModelScope.launch { c.tiles.collect { _tiles.value = it } }
            }
            // A recreated reader (rotation, process death) keeps its own position; a fresh open resumes where the
            // book was left (milestone 4).
            val start = if (saved.contains(KEY_ANCHOR)) anchorPage else book.book.lastPage ?: 0
            anchorPage = start.coerceIn(0, (book.document.pageCount - 1).coerceAtLeast(0))
            publishReady()
            replan()
            loadNavigation(book)
        }
    }

    /** Switches the book's view, bringing the changes or not (the "Aa" sheet's Dynamic Flow switch; ADR-0045). */
    fun setFlow(on: Boolean, carry: Boolean) = dynamic.switch(on, carry)

    /** Dynamic Flow keeps the PDF's page up to date as it is read; makes sure the latest is saved before leaving it. */
    private suspend fun saveFlowPlace() {
        progressJob?.join()
        epub?.let { session ->
            val at = locator ?: session.locatorOf(anchorPage)
            dynamic.savePlace(at.encode(), session.sourcePageOf(at))
        }
    }

    /** Closes the open book and opens it again in the other view. */
    private fun reopen(view: Boolean) {
        closeBook()
        open(password = null, view = view)
    }

    /** Lets go of everything the open book holds, so it can open again (in the other view). */
    private fun closeBook() {
        stopNarration()
        layoutJob?.cancel()
        planJob?.cancel()
        nearJob?.cancel()
        nearJob = null
        bookJobs.forEach { it.cancel() }
        bookJobs.clear()
        thumbnails?.clear()
        thumbnails = null
        cache?.clear()
        cache = null
        tileCache?.clear()
        tileCache = null
        source?.release()
        source = null
        opened?.document?.close()
        opened = null
        epub?.close()
        epub = null
        fixed?.close()
        fixed = null
        fixedBook = null
        sizes.clear()
        wanted = emptyList()
        currentKeys.value = emptyMap()
        cacheImages.value = emptyMap()
        _tiles.value = emptyMap()
        _links.value = emptyMap()
        linksRevision = -1
        _navigation.value = BookNavigation()
        _islandWork.value = null
        pendingLayout = null
        startPage = null
        _relayingOut.value = false
        saved.remove<Int>(KEY_ANCHOR)
        saved.remove<String>(KEY_LOCATOR)
        _layoutRevision.update { it + 1 }
        dynamic.shown(reading = false)
    }

    /** An EPUB (or a PDF's Dynamic Flow, [flow]): parse it, then lay it out once the reader knows its pane. */
    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private suspend fun openEpub(flow: Boolean = false) {
        val opened = try {
            if (flow) repository.openFlow(bookId) else repository.openEpub(bookId)
        } catch (_: FileNotFoundException) {
            _state.value = ReaderState.Failed(missingFile = true, epub = true)
            return
        } catch (_: EpubException) {
            _state.value = ReaderState.Failed(missingFile = false, epub = true)
            return
        }
        if (opened.pkg.fixedLayout) {
            openFixedLayout(opened)
            return
        }
        val session = try {
            // Headings in the app's display face (Fraunces), as on the library's covers.
            val heading = runCatching { context.resources.getFont(DesignR.font.fraunces) }.getOrNull()
            // Code in the app's own monospaced face (JetBrains Mono): the phone's may not be monospaced.
            runCatching { context.resources.getFont(DesignR.font.code_jetbrains_mono) }.getOrNull()?.let(CodeFace::use)
            EpubSession.open(opened, heading, ::readingFont, java.io.File(context.cacheDir, ISLAND_DIR))
        } catch (_: FileNotFoundException) {
            _state.value = ReaderState.Failed(missingFile = true, epub = true)
            return
        } catch (_: EpubException) {
            _state.value = ReaderState.Failed(missingFile = false, epub = true)
            return
        }
        epub = session
        thumbnails = ReaderThumbnails(viewModelScope) { page, size, tone -> session.thumbnail(page, size, tone) }
        loadCover(session.opened.book.coverPath)
        val book = session.opened.book
        if (flow) {
            // From the PDF's page when switching; else where Dynamic Flow was left; else the PDF's page.
            val fromPdf = dynamic.takeSourcePage()
            locator = when {
                fromPdf != null -> session.locatorOfSourcePage(fromPdf)
                locator != null -> locator
                else -> Locator.decode(book.lastLocator) ?: book.lastPage?.let(session::locatorOfSourcePage)
            }
            dynamic.shown(reading = true)
        } else {
            if (locator == null) locator = Locator.decode(book.lastLocator)
            // No locator but a saved page (set by the measurement scripts): open there once laid out.
            if (locator == null) startPage = book.lastPage
        }
        cache = PageCache(session, viewModelScope, budgetBytes = 0, onEvicted = ::releaseLater).also { c ->
            bookJobs += viewModelScope.launch { c.images.collect { cacheImages.value = it } }
        }
        ensureEpubLayout()
    }

    /** A fixed-layout EPUB: one WebView page per spine item, read like a PDF (page turns, no reflow). */
    private suspend fun openFixedLayout(opened: OpenedEpub) {
        val source = FixedEpubPageSource(context, opened.archive, opened.pkg)
        fixed = source
        fixedBook = opened.book
        thumbnails = ReaderThumbnails(viewModelScope) { page, size, tone -> source.render(PageKey(page, size, tone)) }
        loadCover(opened.book.coverPath)
        cache = PageCache(source, viewModelScope, budgetBytes = 0, onEvicted = ::releaseLater).also { c ->
            bookJobs += viewModelScope.launch { c.images.collect { cacheImages.value = it } }
        }
        sizes.clear()
        repeat(source.pageCount) { page -> sizes[page] = com.flowfolio.core.model.PageSize(FIXED_W, FIXED_H) }
        anchorPage =
            (saved[KEY_ANCHOR] ?: opened.book.lastPage ?: 0).coerceIn(0, (source.pageCount - 1).coerceAtLeast(0))
        loadFixedNavigation(opened)
        publishReady()
        replan()
    }

    /** A fixed-layout EPUB's contents, from its navigation document (each entry points at a spine item, a page). */
    private fun loadFixedNavigation(opened: OpenedEpub) {
        val pathToPage = opened.pkg.spine.filter { it.linear && it.mediaType.contains("html") }
            .map { it.path }.withIndex().associate { (i, path) -> path to i }
        val outline = ArrayList<OutlineEntry>()
        fun walk(points: List<com.flowfolio.core.epub.NavPoint>, depth: Int) {
            for (p in points) {
                pathToPage[p.href.substringBefore('#')]?.let { outline += OutlineEntry(depth, it, p.label) }
                walk(p.children, depth + 1)
            }
        }
        walk(opened.pkg.toc, 0)
        _navigation.value = BookNavigation(outline = outline)
    }

    /**
     * Lays an EPUB out again when its page pane changed size (first open, fold, unfold, spreads on or off) or its text
     * settings changed (M3), keeping the reader on the same text. Returns true while a layout is under way (callers
     * wait for it).
     */
    private fun ensureEpubLayout(): Boolean {
        val session = epub
        val v = viewport
        val pane = v?.let {
            PixelSize(
                if (layoutFor(it) ==
                    ReaderLayout.SPREAD
                ) {
                    it.widthPx / 2
                } else {
                    it.widthPx
                },
                it.heightPx
            )
        }
        val shift = if (layoutFor(v) == ReaderLayout.SPREAD) (if (settings.spreadCoverAlone) 1 else 0) else null
        val wanted = pane?.let { EpubLayout(it, settings.text, shift) }
        return when {
            session == null -> false

            v == null || wanted == null -> true

            session.laidOut == wanted -> false

            pendingLayout == wanted -> true

            else -> {
                startLayout(session, v, wanted)
                true
            }
        }
    }

    private fun startLayout(session: EpubSession, v: Viewport, layout: EpubLayout) {
        layoutJob?.cancel()
        pendingLayout = layout
        if (session.laidOut != null) _relayingOut.value = true
        layoutJob = viewModelScope.launch {
            val started = android.os.SystemClock.elapsedRealtime()
            // The reader's chapter first when re-laying out an open book (ADR-0041); the first layout (and a
            // start page) is whole.
            val chapterFirst = session.laidOut != null && startPage == null
            anchorPage = session.layOut(layout, v.widthPx / v.widthDp, locator, chapterFirst)
            android.util.Log.i(
                LAYOUT_TAG,
                "laid out ${session.pageCount} pages in ${android.os.SystemClock.elapsedRealtime() - started} ms"
            )
            startPage?.let { page ->
                anchorPage = page.coerceIn(0, (session.pageCount - 1).coerceAtLeast(0))
                locator = session.locatorOf(anchorPage)
                startPage = null
            }
            pendingLayout = null
            _layoutRevision.update { it + 1 }
            _navigation.value = session.navigation()
            publishReady()
            // The equations of the pages in view, read on all cores before they are drawn (ADR-0041).
            (_state.value as? ReaderState.Ready)?.let { session.preloadIslands(pagesInView(it)) }
            replan()
            nextIslandWork()
            // The pages in view drawn (or a moment passed): the hourglass goes and the reader sees the new pages. The
            // pages about to be shown are drawn after them (M5: waiting for those too kept the hourglass up twice as
            // long). Logged for the phase exit criterion: the reader's page within 300 ms of a text change.
            val inView = (_state.value as? ReaderState.Ready)?.let(::pagesInView) ?: listOf(anchorPage)
            withTimeoutOrNull(DRAWN_WAIT_MS) { pageImages.first { images -> inView.all { it in images } } }
            android.util.Log.i(
                LAYOUT_TAG,
                "pages in view shown ${android.os.SystemClock.elapsedRealtime() - started} ms after the change"
            )
            _relayingOut.value = false
            finishLayout(session)
            session.trimIslands()
            session.packIslands()
        }
    }

    /**
     * The rest of a chapter-first layout: page numbers settle, images already drawn move to their new numbers, and
     * the contents, scrubber and links follow.
     */
    private suspend fun finishLayout(session: EpubSession) {
        val moves = session.finishLayout() ?: return
        cache?.rekey { key -> moves(key.page)?.let { key.copy(page = it) } }
        anchorPage = session.pageOf(locator ?: session.locatorOf(anchorPage))
        _layoutRevision.update { it + 1 }
        _links.value = emptyMap()
        linksRevision = -1
        thumbnails?.clear()
        _navigation.value = session.navigation()
        publishReady()
        replan()
    }

    /** Outline first (the contents list), then labels; both go through the PDFium thread between page renders. */
    private fun loadNavigation(book: OpenedBook) {
        viewModelScope.launch {
            val doc = book.document
            val outline = runCatching { doc.outline() }.getOrDefault(emptyList())
            _navigation.value = BookNavigation(outline = outline)
            // Printed page numbers (owner, 2026-10-18): the PDF's labels, else the numbers printed in its margins,
            // found once and kept with the book; with none, pages count from the cover.
            val stored = book.book.pageLabels
            val runs = if (stored != null) {
                PageLabels.decode(stored)
            } else {
                val fromPdf = (0 until doc.pageCount).map { runCatching { doc.pageLabel(it) }.getOrNull() }
                val found = if (fromPdf.any { it != null }) PageLabels.compress(fromPdf) else FolioScanner.scan(doc)
                runCatching { repository.savePageLabels(book.book.id, PageLabels.encode(found)) }
                found
            }
            _navigation.value = BookNavigation(outline, PageLabels.expand(runs, doc.pageCount))
        }
    }

    /** Jumps to [page] (contents, Go to page, scrubber). The curl follows the published unit. */
    fun goToPage(page: Int) {
        lastTurnAt = android.os.SystemClock.uptimeMillis()
        val ready = _state.value as? ReaderState.Ready ?: return
        val nextAnchor = page.coerceIn(0, (ready.pageCount - 1).coerceAtLeast(0))
        val pageChanged = nextAnchor != anchorPage
        anchorPage = nextAnchor
        publishReady()
        replan()
        saveProgress()
        if (pageChanged && _narrating.value && narrator != null) readPage(anchorPage)
    }

    /** In-book search (Phase 6 M1): the hits for the query typed so far, and how far the search has got. */
    private val searchRun = SearchRun(viewModelScope, debounceMs = SEARCH_DEBOUNCE_MS)
    internal val searchResults: StateFlow<List<SearchHit>> = searchRun.hits
    internal val searchProgress: StateFlow<Float?> = searchRun.progress
    internal val searchMore: StateFlow<Boolean> = searchRun.more

    /** The query as typed, kept so re-opening the search panel restores the last search (owner, 2026-11-07). */
    private val _searchQuery = MutableStateFlow("")
    internal val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    /** The transient highlight marking the search hit the reader last jumped to; null when search is idle. */
    private val _searchHighlight = MutableStateFlow<Annotation?>(null)
    internal val searchHighlight: StateFlow<Annotation?> = _searchHighlight.asStateFlow()

    /** "Match case" in the search panel (ADR-0052). */
    private val _searchMatchCase = MutableStateFlow(false)
    internal val searchMatchCase: StateFlow<Boolean> = _searchMatchCase.asStateFlow()

    internal fun setSearchMatchCase(on: Boolean) {
        if (on == _searchMatchCase.value) return
        _searchMatchCase.value = on
        search(_searchQuery.value, force = true)
    }

    /** Searches the open book for [query] in the current view (reflowed text or the PDF's page text). */
    internal fun search(query: String, force: Boolean = false) {
        if (query != _searchQuery.value || force) {
            _searchQuery.value = query
            _searchHighlight.value = null // a different query invalidates the last jump's highlight
        }
        val q = query.trim()
        // Nothing for one letter, and a short wait while typing (ADR-0052: "p" matched half the book).
        when {
            q.length < SEARCH_MIN_CHARS -> searchRun.clear()
            epub != null -> searchRun.start(epubSearch(q, SearchFrom(), emptyList()))
            else -> searchRun.start(pdfSearch(q, SearchFrom(), emptyList()))
        }
    }

    /** "Continue searching": the next batch of matches after the last. */
    internal fun continueSearch() = searchRun.continueSearch()

    /** The search panel opened: a search it stopped on closing runs again. */
    internal fun resumeSearch() = searchRun.resume()

    /** The search panel closed: a search still reading the book stops, rather than keep the processor busy. */
    internal fun pauseSearch() = searchRun.pause()

    /** The reflowed text's search from [from], after the earlier batches' [before] matches. */
    private fun epubSearch(query: String, from: SearchFrom, before: List<SearchHit>): SearchWork = { report ->
        val session = epub
        val (found, next) = if (session != null) {
            searchEpub(session, query, report, from, before)
        } else {
            SearchBatch(emptyList(), null)
        }
        val all = before + found
        // While Dynamic Flow is still preparing, chapters not yet converted have no text: the PDF's own text layer
        // answers instead of "No matches" (ADR-0052). Its pages are PDF pages, which the PDF view opens at.
        val preparing = flow.value.status.let { it is FlowStatus.Converting || it == FlowStatus.Queued }
        if (all.isEmpty() && preparing) {
            pdfSearch(query, SearchFrom(), emptyList())(report)
        } else {
            SearchResult(all, next?.let { epubSearch(query, it, all) })
        }
    }

    /** The PDF's search from [from], after the earlier batches' [before] matches. */
    private fun pdfSearch(query: String, from: SearchFrom, before: List<SearchHit>): SearchWork = { report ->
        val (found, next) = searchPdf(query, report, from, before)
        val all = before + found
        SearchResult(all, next?.let { pdfSearch(query, it, all) })
    }

    /** A batch of matches in the reflowed text from [from] (see [searchBatch]). */
    private suspend fun searchEpub(
        session: EpubSession,
        query: String,
        report: SearchReport,
        from: SearchFrom,
        before: List<SearchHit>
    ): SearchBatch = searchBatch(
        session.chapterCount,
        from,
        SEARCH_CAP,
        SearchProgress(session.chapterCount, report),
        before,
        textOf = { chapter ->
            // A search typed over stops here: a big book is parsed again chapter by chapter (ADR-0061).
            currentCoroutineContext().ensureActive()
            session.chapterText(chapter).takeIf { it.first.isNotEmpty() }
        },
        matches = { (text, _) -> findMatches(text, query, _searchMatchCase.value) }
    ) { chapter, (text, offsets), range ->
        val start = offsets[range.first]
        // The end is exclusive, like a PDF match's: the last matched character's offset, plus one.
        val end = offsets[range.last] + 1
        val locator = Locator(chapter, start)
        val page = session.pageOf(locator)
        SearchHit(page, locator.encode(), start, end, text.substring(range), snippet(text, range), labelFor(page))
    }

    /** A batch of matches in the PDF's text from [from] (see [searchBatch]). */
    private suspend fun searchPdf(
        query: String,
        report: SearchReport,
        from: SearchFrom,
        before: List<SearchHit>
    ): SearchBatch {
        val doc = document ?: return SearchBatch(emptyList(), null)
        return searchBatch(
            doc.pageCount,
            from,
            SEARCH_CAP,
            SearchProgress(doc.pageCount, report),
            before,
            textOf = { page -> runCatching { doc.pageText(page).text }.getOrNull() },
            matches = { text -> findMatches(text, query, _searchMatchCase.value) }
        ) { page, text, range ->
            SearchHit(
                page,
                null,
                range.first,
                range.last + 1,
                text.substring(range),
                snippet(text, range),
                labelFor(page)
            )
        }
    }

    /** The section (else chapter) a page is in, for a result's label. */
    private fun labelFor(page: Int): String? {
        val outline = _navigation.value.outline
        return PageLookup.subtitleAt(outline, page) ?: PageLookup.chapterTitleAt(outline, page)
    }

    /** Jumps to [hit] and highlights its text (cleared when the next search starts). */
    internal fun jumpTo(hit: SearchHit) {
        goToPage(hit.page)
        viewModelScope.launch(Dispatchers.Default) { _searchHighlight.value = buildHighlight(hit) }
    }

    private suspend fun buildHighlight(hit: SearchHit): Annotation? {
        val base = searchAnnotation(hit)
        val session = epub
        if (session != null) return session.place(listOf(base), setOf(hit.page)).primary.firstOrNull()
        val pageText = runCatching { document?.pageText(hit.page) }.getOrNull()
        return pageText?.let { base.copy(page = hit.page, rects = rectsOf(it, hit.start, hit.end)) }
    }

    private fun searchAnnotation(hit: SearchHit): Annotation = Annotation(
        id = SEARCH_ANNOTATION_ID,
        bookId = bookId,
        page = hit.page,
        label = null,
        start = hit.start,
        end = hit.end,
        text = hit.text,
        rects = emptyList(),
        color = HighlightColor.YELLOW,
        note = null,
        createdAtMillis = 0L,
        updatedAtMillis = 0L,
        locator = hit.locator
    )

    private fun rectsOf(text: PageText, start: Int, end: Int, keep: (Int) -> Boolean = { true }): List<PageRect> {
        val out = ArrayList<PageRect>()
        for (i in start until end.coerceAtMost(text.length)) {
            if (text.hasBox(i) && keep(i)) out += PageRect(text.left(i), text.top(i), text.right(i), text.bottom(i))
        }
        return out
    }

    /** Narrator Mode: reads the page aloud with the phone's speech engine (ADR-0059), made on first use. */
    private var narrator: Narrator? = null

    private val narratorMutex = kotlinx.coroutines.sync.Mutex()

    /** Audio focus and the headphones: losing either stops the narrator (it never talks over a call). */
    private val narratorFocus = NarratorAudioFocus(context) {
        if (_narrating.value) stopNarration()
    }
    private var voiceLoadJob: Job? = null
    private var pageReadJob: Job? = null
    private var nextPrefetchJob: Job? = null
    private var rateJob: Job? = null

    private val _narrating = MutableStateFlow(false)
    internal val narrating: StateFlow<Boolean> = _narrating.asStateFlow()

    /** Whether this book's narration is under way, playing or paused: the floating player shows meanwhile. */
    internal val narrationSession: StateFlow<Boolean> = NarrationHub.nowPlaying
        .map { it?.bookId == bookId }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        // Every way narration ends (stopped, the book's end, a failure) gives the audio focus back.
        viewModelScope.launch { _narrating.collect { on -> if (!on) narratorFocus.release() } }
    }

    /** Each page's speech as it was prepared for reading, for the previous and next buttons. */
    private val narratorSegments = java.util.concurrent.ConcurrentHashMap<Int, List<SpeechSegment>>()

    /** For a page whose last sentence the voice finishes from the next page: that page, and where its words begin. */
    private val overleafs = java.util.concurrent.ConcurrentHashMap<Int, Pair<Int, Overleaf>>()

    /** What of the page before's speech is said from each page: the rest of the sentence its break cut. */
    private val carriedIn = java.util.concurrent.ConcurrentHashMap<Int, List<String>>()

    /** What each page's speech left out at its top, because the page before took it ([Handover]). */
    private val handovers = java.util.concurrent.ConcurrentHashMap<Int, Handover>()

    /** The page whose cut last sentence has turned the page at a word, so the turn is made once, not at every word. */
    @Volatile
    private var turnedAtWord: Int = -1

    /** What the lock screen, the notifications and a headset ask of this reader's narrator ([NarrationHub]). */
    private val narrationCommands = object : NarrationCommands {
        override fun play() {
            if (!_narrating.value) startNarration()
        }

        override fun pause() {
            if (_narrating.value) stopNarration()
        }

        override fun next() = skipNarration(forward = true)

        override fun previous() = skipNarration(forward = false)

        override fun cycleSpeed() {
            val current = SPEEDS.indices.minBy { kotlin.math.abs(SPEEDS[it] - _narratorRate.value) }
            setNarratorRate(SPEEDS[(current + 1) % SPEEDS.size])
        }

        override fun close() {
            stopNarration()
            NarrationHub.detach(this)
        }
    }

    private fun currentBook() = opened?.book ?: epub?.opened?.book ?: fixedBook

    private fun nowPlaying(): NowPlaying? {
        val book = currentBook() ?: return null
        val outline = _navigation.value.outline
        val chapter = PageLookup.chapterTitleAt(outline, anchorPage) ?: PageLookup.subtitleAt(outline, anchorPage)
        return NowPlaying(
            bookId = bookId,
            title = book.title,
            author = book.author,
            chapter = chapter,
            coverPath = book.coverPath,
            playing = _narrating.value,
            rate = _narratorRate.value
        )
    }

    private fun publishNowPlaying() {
        nowPlaying()?.let { NarrationHub.update(narrationCommands, it) }
    }

    /** The narrator's previous or next button: by paragraph, page, chapter or subchapter (Settings, Sound & voice). */
    private fun skipNarration(forward: Boolean) {
        val ready = _state.value as? ReaderState.Ready ?: return
        viewModelScope.launch {
            val page = if (currentSegmentPage >= 0) currentSegmentPage else anchorPage
            val at = NarratorSkips.Place(page, if (currentSegmentPage == page) currentSegmentIndex else 0)
            val starts = NarratorSkips.paragraphStarts(segmentsFor(page))
            val how = settings.narratorSkip
            val outline = _navigation.value.outline
            val target = if (forward) {
                NarratorSkips.next(how, at, starts, outline, ready.pageCount)
            } else {
                val before = if (how == NarratorSkip.PARAGRAPH && page > 0) segmentsFor(page - 1) else emptyList()
                NarratorSkips.previous(how, at, starts, outline) { NarratorSkips.paragraphStarts(before) }
            }
            if (target != null) jumpNarration(target, ready.pageCount)
        }
    }

    private suspend fun segmentsFor(page: Int): List<SpeechSegment> =
        narratorSegments[page] ?: SpeechText.segments(pageText(page)?.text.orEmpty())

    /** Moves the narrator to [target], turning to its page; it reads on from there if it was reading. */
    private fun jumpNarration(target: NarratorSkips.Place, pageCount: Int) {
        val page = target.page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        currentSegmentPage = page
        currentSegmentIndex = target.segment
        if (page != anchorPage) {
            lastTurnAt = android.os.SystemClock.uptimeMillis()
            anchorPage = page
            publishReady()
            replan()
            saveProgress()
        }
        publishNowPlaying()
        if (_narrating.value) readPage(page, resumeSegment = true)
    }

    private val _narratorRate = MutableStateFlow(1f)
    internal val narratorRate: StateFlow<Float> = _narratorRate.asStateFlow()

    private val _narratorContinuous = MutableStateFlow(true)
    internal val narratorContinuous: StateFlow<Boolean> = _narratorContinuous.asStateFlow()

    /** The voice chosen (Settings keeps it); null until the engine's default is known. */
    private val _narratorVoice = MutableStateFlow<String?>(null)
    internal val narratorVoice: StateFlow<String?> = _narratorVoice.asStateFlow()

    /** The engine's voices in the phone's languages, once the engine has started. */
    private val _narratorVoices = MutableStateFlow<List<NarratorVoice>>(emptyList())
    internal val narratorVoices: StateFlow<List<NarratorVoice>> = _narratorVoices.asStateFlow()

    /**
     * What is being read, highlighted on its page (owner, 2026-11-13): the sentence, and the word being said in a
     * stronger colour. Empty when the narrator is quiet.
     */
    private val spokenMarks = MutableStateFlow<List<Annotation>>(emptyList())
    internal val spokenHighlight: StateFlow<List<Annotation>> = spokenMarks.asStateFlow()

    /** Each page's spoken sentences matched to its text, made when the voice first reaches the page. */
    private val spokenPlaces = java.util.concurrent.ConcurrentHashMap<Int, SpokenPlaces>()
    private var spokenJob: Job? = null

    @Volatile
    private var currentSegmentPage: Int = -1

    @Volatile
    private var currentSegmentIndex: Int = 0

    /** A narrator failure the panel should tell the reader about (no speech engine, no audio focus). */
    private val _narratorError = MutableStateFlow<String?>(null)
    internal val narratorError: StateFlow<String?> = _narratorError.asStateFlow()

    fun toggleNarration() {
        if (_narrating.value) stopNarration() else startNarration()
    }

    /** Stops narrating and ends the session: the players, the widget's controls and the floating player go. */
    fun endNarration() = narrationCommands.close()

    fun setNarratorRate(rate: Float) {
        _narratorRate.value = rate
        narrator?.setRate(rate)
        if (_narrating.value && narrator != null) {
            rateJob?.cancel()
            rateJob = viewModelScope.launch {
                delay(NARRATOR_RATE_DEBOUNCE_MS)
                if (_narrating.value) narrator?.refreshConfig()
            }
        }
    }

    fun setNarratorContinuous(on: Boolean) {
        _narratorContinuous.value = on
        if (!on) {
            nextPrefetchJob?.cancel()
            narrator?.setNextPage(null)
        } else if (_narrating.value) {
            prefetchNextNarratorPage(anchorPage)
        }
    }

    /** Reads on in the voice named [name], or (not reading) says a line in it so the reader hears it. */
    fun setNarratorVoice(name: String) {
        _narratorVoice.value = name
        viewModelScope.launch { settingsRepository.setNarratorVoice(name) }
        val current = narrator ?: return
        current.setVoice(name)
        if (_narrating.value) {
            current.refreshConfig()
        } else {
            current.preview(context.getString(R.string.reader_narrator_preview))
        }
    }

    /** The narrator panel opened: start the engine now, so its voices are there to choose from. */
    fun prepareNarrator() {
        if (narrator == null) viewModelScope.launch { ensureNarratorReady() }
    }

    /** Opens the phone's own speech settings: more voices, and the engine itself. */
    fun openSpeechSettings() {
        runCatching { context.startActivity(Narrator.settingsIntent()) }
    }

    private fun startNarration() {
        _narratorError.value = null
        if (!narratorFocus.acquire()) {
            _narratorError.value = context.getString(R.string.reader_narrator_no_focus)
            return
        }
        _narrating.value = true
        // Keeps narration going with the app in the background or the phone locked, and shows its players.
        nowPlaying()?.let { NarrationHub.attach(narrationCommands, it) }
        NarratorService.start(context)
        voiceLoadJob?.cancel()
        voiceLoadJob = viewModelScope.launch {
            if (ensureNarratorReady() && _narrating.value) readPage(anchorPage, resumeSegment = true)
        }
    }

    /** Starts the phone's speech engine once (well under a second), with the chosen voice and speed. */
    private suspend fun ensureNarratorReady(): Boolean = narratorMutex.withLock {
        val existing = narrator
        if (existing != null) {
            existing.setRate(_narratorRate.value)
            return@withLock true
        }
        val created = Narrator(context)
        if (!created.awaitReady()) {
            created.release()
            _narratorError.value = context.getString(R.string.reader_narrator_no_engine)
            _narrating.value = false
            return@withLock false
        }
        narrator = created
        loadVoices(created)
        created.setRate(_narratorRate.value)
        true
    }

    /** The engine's voices for the picker, and the saved choice (or the engine's default) put in place. */
    private suspend fun loadVoices(n: Narrator) {
        val all = n.voices()
        val locales = android.os.LocaleList.getDefault().let { list -> (0 until list.size()).map { list[it] } }
        _narratorVoices.value = NarratorVoices.of(all, locales + java.util.Locale.ENGLISH)
        val saved = settingsRepository.settings.first().narratorVoice
        val chosen = saved?.takeIf { name -> all.any { it.name == name } } ?: n.defaultVoice()
        _narratorVoice.value = chosen
        n.setVoice(chosen)
    }

    /** Shows sentence [index] of [page] as being read, and within it the word at [start]..[end] when known. */
    private fun markSpoken(segmentPage: Int, segmentIndex: Int, segmentStart: Int = -1, segmentEnd: Int = -1) {
        var page = segmentPage
        // Sentences carried over from the page before come first in this page's places.
        var index = segmentIndex + carriedIn[segmentPage].orEmpty().size
        var start = segmentStart
        var end = segmentEnd
        val (nextPage, overleaf) = overleafs[segmentPage] ?: (-1 to null)
        if (overleaf != null && overleaf.reached(segmentIndex, segmentStart)) {
            // The voice has reached the next page's words in a sentence the page break cut: the page turns here.
            page = nextPage
            index = segmentIndex - overleaf.segment
            if (segmentIndex == overleaf.segment) {
                start -= overleaf.char
                end -= overleaf.char
            }
            if (turnedAtWord != segmentPage) {
                turnedAtWord = segmentPage
                showNarratedPage(nextPage)
            }
        }
        spokenJob?.cancel()
        spokenJob = viewModelScope.launch(Dispatchers.Default) {
            val text = pageText(page) ?: return@launch
            val places = placesOn(page, text.text)
            val sentence = places.sentence(index) ?: return@launch
            val word = if (start >= 0) places.word(index, start, end) else null
            val marks = ArrayList<Annotation>(2)
            val around = rectsOf(text, sentence.first, sentence.last + 1) { word == null || it !in word }
            marks += spokenAnnotation(SPOKEN_SENTENCE_ID, page, sentence, around, HighlightColor.TEAL)
            if (word != null) {
                marks += spokenAnnotation(
                    SPOKEN_WORD_ID,
                    page,
                    word,
                    rectsOf(text, word.first, word.last + 1),
                    HighlightColor.ORANGE
                )
            }
            if (_narrating.value) spokenMarks.value = marks
        }
    }

    /**
     * [page]'s spoken sentences matched to its [text]: what the page before carried over, then its own. A page whose
     * own sentences are not prepared yet is matched for now, and kept only once they are.
     */
    private fun placesOn(page: Int, text: String): SpokenPlaces {
        spokenPlaces[page]?.let { return it }
        val own = narratorSegments[page]
        val places = SpokenPlaces(text, carriedIn[page].orEmpty() + own.orEmpty().map { it.text })
        if (own != null) spokenPlaces[page] = places
        return places
    }

    private fun spokenAnnotation(id: Long, page: Int, range: IntRange, rects: List<PageRect>, color: HighlightColor) =
        Annotation(
            id = id,
            bookId = bookId,
            page = page,
            label = null,
            start = range.first,
            end = range.last + 1,
            text = "",
            rects = rects,
            color = color,
            note = null,
            createdAtMillis = 0L,
            updatedAtMillis = 0L,
            locator = null
        )

    private fun stopNarration() {
        _narrating.value = false
        spokenJob?.cancel()
        spokenMarks.value = emptyList()
        voiceLoadJob?.cancel()
        rateJob?.cancel()
        pageReadJob?.cancel()
        nextPrefetchJob?.cancel()
        narrator?.stop()
    }

    /**
     * Reads [page] aloud. [continuing] when narration ran on from the page before, which already said a word
     * hyphenated across the break; otherwise that word is said whole at the top of [page].
     */
    private fun readPage(page: Int, resumeSegment: Boolean = false, continuing: Boolean = false) {
        pageReadJob?.cancel()
        nextPrefetchJob?.cancel()
        pageReadJob = viewModelScope.launch {
            turnedAtWord = -1
            val nextPage = if (_narratorContinuous.value) findNextReadablePage(page + 1) else null
            val segments = prepareSpeech(page, continuing, nextPage)
            if (segments.isEmpty()) {
                handleBlankNarratorPage(page)
                return@launch
            }
            val startIndex = if (resumeSegment && currentSegmentPage == page) {
                currentSegmentIndex.coerceIn(0, segments.lastIndex)
            } else {
                0
            }
            currentSegmentPage = page
            currentSegmentIndex = startIndex
            if (_narrating.value) {
                narrator?.speak(
                    page = page,
                    segments = segments,
                    startIndex = startIndex,
                    onSegment = { segPage, index ->
                        currentSegmentPage = segPage
                        currentSegmentIndex = index
                        markSpoken(segPage, index)
                    },
                    onWord = { segPage, index, start, end -> markSpoken(segPage, index, start, end) },
                    onPageAdvance = ::onNarratorPageAdvance,
                    done = { finishedPage ->
                        currentSegmentIndex = 0
                        advanceOrStop(finishedPage)
                    }
                )
                if (_narratorContinuous.value && nextPage != null) {
                    val nextSegments = prepareSpeech(nextPage, continuing = true, findNextReadablePage(nextPage + 1))
                    if (nextSegments.isNotEmpty()) narrator?.setNextPage(nextPage, nextSegments)
                }
            }
        }
    }

    /**
     * Shows [page] while the voice is still in a sentence the page before began, at the first of [page]'s words in
     * it. Only the view turns: the narrator's own move to [page] ([onNarratorPageAdvance]) follows when the sentence
     * ends, and prepares the pages ahead.
     */
    private fun showNarratedPage(page: Int) {
        if (!_narrating.value) return
        lastTurnAt = android.os.SystemClock.uptimeMillis()
        val ready = _state.value as? ReaderState.Ready ?: return
        anchorPage = page.coerceIn(0, (ready.pageCount - 1).coerceAtLeast(0))
        publishReady()
        replan()
        saveProgress()
        publishNowPlaying()
    }

    private fun onNarratorPageAdvance(newPage: Int) {
        if (!_narrating.value) return
        lastTurnAt = android.os.SystemClock.uptimeMillis()
        val ready = _state.value as? ReaderState.Ready ?: return
        anchorPage = newPage.coerceIn(0, (ready.pageCount - 1).coerceAtLeast(0))
        currentSegmentPage = anchorPage
        currentSegmentIndex = 0
        publishReady()
        replan()
        saveProgress()
        publishNowPlaying()
        if (_narratorContinuous.value) {
            prefetchNextNarratorPage(anchorPage)
        }
    }

    private fun prefetchNextNarratorPage(currentPage: Int) {
        nextPrefetchJob?.cancel()
        nextPrefetchJob = viewModelScope.launch {
            val nextPage = findNextReadablePage(currentPage + 1)
            if (nextPage == null || !_narrating.value || !_narratorContinuous.value) {
                narrator?.setNextPage(null)
                return@launch
            }
            val segments = prepareSpeech(nextPage, continuing = true, findNextReadablePage(nextPage + 1))
            if (segments.isNotEmpty() && _narrating.value && _narratorContinuous.value) {
                narrator?.setNextPage(nextPage, segments)
            }
        }
    }

    /**
     * Prepares [page]'s speech ([SpeechText.pageSpeech]), [continuing] from the page before or starting on it, and
     * finishing on it a sentence that runs on to [nextPage]; returns its sentences. Read on, the page leaves out only
     * what the page before was prepared to take from it ([handovers]): one prepared without it took nothing.
     */
    private suspend fun prepareSpeech(page: Int, continuing: Boolean, nextPage: Int?): List<SpeechSegment> {
        val previousRaw = if (page > 0) pageText(page - 1)?.text else null
        val ownRaw = pageText(page)?.text.orEmpty()
        // Only the very next page goes on with this one: a blank page between ends what was cut.
        val following = nextPage?.takeIf { it == page + 1 }
        val nextRaw = following?.let { pageText(it)?.text.orEmpty() }
        val from = if (continuing) handovers[page] else null
        val speech: PageSpeech = SpeechText.pageSpeech(ownRaw, previousRaw, nextRaw, from)
        narratorSegments[page] = speech.segments
        if (from?.sentence != true) carriedIn.remove(page)
        spokenPlaces.remove(page)
        handovers.remove(page + 1)
        nextPage?.let { handovers.remove(it) }
        if (following != null) {
            handovers[following] = speech.handover
            val overleaf = speech.overleaf
            if (overleaf != null) {
                overleafs[page] = following to overleaf
                carriedIn[following] = speech.overleafTexts()
            } else {
                overleafs.remove(page)
                carriedIn.remove(following)
            }
            spokenPlaces.remove(following)
        } else {
            overleafs.remove(page)
        }
        return speech.segments
    }

    private suspend fun handleBlankNarratorPage(page: Int) {
        if (_narratorContinuous.value) {
            val next = findNextReadablePage(page + 1)
            if (next != null && _narrating.value) {
                autoAdvanceToPage(next)
            } else {
                _narrating.value = false
                _narratorError.value = context.getString(R.string.reader_narrator_no_text)
            }
        } else {
            _narrating.value = false
            _narratorError.value = context.getString(R.string.reader_narrator_no_text)
        }
    }

    private fun advanceOrStop(page: Int) {
        if (!_narrating.value) return
        if (!_narratorContinuous.value) {
            _narrating.value = false
            return
        }
        pageReadJob?.cancel()
        pageReadJob = viewModelScope.launch {
            val next = findNextReadablePage(page + 1)
            if (next != null && _narrating.value) {
                autoAdvanceToPage(next)
            } else {
                _narrating.value = false
            }
        }
    }

    private suspend fun findNextReadablePage(startPage: Int): Int? {
        val count = (_state.value as? ReaderState.Ready)?.pageCount ?: 0
        for (candidate in startPage until count) {
            val text = SpeechText.normalize(pageText(candidate)?.text.orEmpty())
            if (text.isNotBlank()) return candidate
        }
        return null
    }

    private fun autoAdvanceToPage(page: Int) {
        lastTurnAt = android.os.SystemClock.uptimeMillis()
        val ready = _state.value as? ReaderState.Ready ?: return
        anchorPage = page.coerceIn(0, (ready.pageCount - 1).coerceAtLeast(0))
        publishReady()
        replan()
        saveProgress()
        publishNowPlaying()
        readPage(anchorPage, continuing = true)
    }

    /** The reader's root layout reports the window size whenever it changes (fold, unfold, rotation, resize). */
    fun onViewport(viewport: Viewport) {
        if (viewport == this.viewport) return
        this.viewport = viewport
        publishReady()
        replan()
    }

    /** The page curl settled on [unit] (a page in single layout, a spread in spread layout). */
    fun onUnitShown(unit: Int) {
        lastTurnAt = android.os.SystemClock.uptimeMillis()
        val ready = _state.value as? ReaderState.Ready ?: return
        if (unit == ready.unit) return
        val pageCount = ready.pageCount
        val previousAnchor = anchorPage
        anchorPage = when (ready.layout) {
            ReaderLayout.SINGLE -> unit

            ReaderLayout.SPREAD -> if (Spreads.pagesOf(unit, pageCount, ready.coverAlone).contains(anchorPage)) {
                anchorPage
            } else {
                Spreads.anchorOf(unit, pageCount, ready.coverAlone)
            }
        }
        publishReady(unit)
        replan()
        saveProgress()
        if (anchorPage != previousAnchor && _narrating.value && narrator != null) {
            readPage(anchorPage)
        }
    }

    private fun saveProgress() {
        val page = anchorPage
        epub?.let { session ->
            val at = session.locatorOf(page).also { locator = it }
            progressJob?.cancel()
            progressJob = viewModelScope.launch {
                if (dynamic.reading) {
                    // A PDF's Dynamic Flow: its own place, and the PDF page it is in (the library's progress).
                    dynamic.savePlace(at.encode(), session.sourcePageOf(at))
                } else {
                    repository.saveEpubProgress(bookId, at.encode(), page, session.pageCount)
                }
            }
            return
        }
        // One small UPDATE per turn; conflated so a fast run of turns writes only the latest page.
        progressJob?.cancel()
        progressJob = viewModelScope.launch { repository.saveProgress(bookId, page) }
    }

    /** The zoomed view settled: render these tiles, most important first. Empty when leaving zoom (frees them all). */
    fun showTiles(keys: List<TileKey>) {
        val tone = (_state.value as? ReaderState.Ready)?.tone ?: PageTone.PRINTED
        if (keys.isEmpty()) tileCache?.clear() else tileCache?.request(keys.map { it.copy(tone = tone) })
    }

    /** Android asked apps to free memory: keep only what is on screen. */
    fun onTrimMemory() {
        tileCache?.clear()
        val ready = _state.value as? ReaderState.Ready ?: return
        cache?.trimToVisible(wanted, keep = if (ready.layout == ReaderLayout.SPREAD) 2 else 1)
    }

    private fun layoutFor(v: Viewport?): ReaderLayout = when {
        forcedLayout != null -> forcedLayout
        !settings.readerSpreads || v == null || settings.pageTurn == PageTurn.SCROLL -> ReaderLayout.SINGLE
        else -> chooseLayout(v.widthDp, v.heightDp)
    }

    @Suppress("CyclomaticComplexMethod")
    private fun publishReady(unitOverride: Int? = null) {
        val session = epub
        val book = opened?.book ?: session?.opened?.book ?: fixedBook
        val pageCount = opened?.document?.pageCount ?: session?.pageCount ?: fixed?.pageCount
        val layingOut = session != null && ensureEpubLayout()
        if (book == null || pageCount == null || layingOut) return
        val layout = layoutFor(viewport)
        val coverAlone = settings.spreadCoverAlone
        val spread = layout == ReaderLayout.SPREAD
        val unit = unitOverride ?: if (spread) Spreads.unitOf(anchorPage, coverAlone) else anchorPage
        _state.update {
            ReaderState.Ready(
                title = book.title,
                pageCount = pageCount,
                layout = layout,
                unit = unit,
                unitCount = if (spread) Spreads.unitCount(pageCount, coverAlone) else pageCount,
                anchorPage = anchorPage,
                coverAlone = coverAlone,
                tone = settings.paperStyle.tone(
                    appDark = viewport?.dark == true,
                    rustic = settings.appStyle == AppStyle.RUSTIC
                ),
                turn = settings.pageTurn,
                pageAspect = session?.pane?.let { it.width.toFloat() / it.height }
                    ?: sizes[anchorPage]?.let { it.widthPt / it.heightPt } ?: LETTER_ASPECT,
                reflowable = session != null,
                scrollBands = session?.scrollBands,
                bookFont = session?.bookFont
            )
        }
    }

    /** Works out which pages to hold, at which size, in priority order, and hands that to the cache. */
    private fun replan() {
        val ready = _state.value as? ReaderState.Ready
        val v = viewport
        val session = epub
        val book = opened
        val fixedSource = fixed
        when {
            ready == null || v == null -> Unit
            session != null -> if (!ensureEpubLayout()) planEpub(ready, session)
            fixedSource != null -> planFixed(ready, v)
            book != null -> planPdf(ready, v, book)
        }
    }

    /** Fixed-layout pages are drawn at the pane size; the cache holds the visible unit and the ones a turn reveals. */
    private fun planFixed(ready: ReaderState.Ready, v: Viewport) {
        planJob?.cancel()
        planJob = viewModelScope.launch {
            val spread = ready.layout == ReaderLayout.SPREAD
            val paneWidth = if (spread) v.widthPx / 2 else v.widthPx
            val paneHeight = if (ready.turn == PageTurn.SCROLL) UNBOUNDED_HEIGHT else v.heightPx
            val units = listOf(ready.unit, ready.unit + 1, ready.unit - 1, ready.unit + 2)
                .filter { it in 0 until ready.unitCount }
            val pages = units.flatMap { u ->
                if (spread) Spreads.pagesOf(u, ready.pageCount, ready.coverAlone) else listOf(u)
            }
            val keys = pages.map { page ->
                val size = sizes.getOrPut(page) { com.flowfolio.core.model.PageSize(FIXED_W, FIXED_H) }
                PageKey(page, size.fitInside(paneWidth, paneHeight), ready.tone)
            }
            wanted = keys
            currentKeys.value = keys.associateBy { it.page }
            cache?.request(keys, newBudgetBytes = minOf(keys.sumOf { it.size.argbBytes }, MAX_CACHE_BYTES))
        }
    }

    private fun planPdf(ready: ReaderState.Ready, v: Viewport, book: OpenedBook) {
        planJob?.cancel()
        planJob = viewModelScope.launch {
            val spread = ready.layout == ReaderLayout.SPREAD
            val paneWidth = if (spread) v.widthPx / 2 else v.widthPx
            // Scroll shows pages at the full width, however tall that makes them; the other styles fit the screen.
            val paneHeight = if (ready.turn == PageTurn.SCROLL) UNBOUNDED_HEIGHT else v.heightPx
            // Visible unit, the one a forward turn reveals, the one a backward turn reveals, then one more ahead.
            // (Dropping the extra one saved no measurable memory on the Fold, ADR-0013.)
            val order = listOf(ready.unit, ready.unit + 1, ready.unit - 1, ready.unit + 2)
            val units = order.filter { it in 0 until ready.unitCount }
            val pages = units.flatMap { u ->
                if (spread) Spreads.pagesOf(u, ready.pageCount, ready.coverAlone) else listOf(u)
            }
            val keys = pages.mapNotNull { page ->
                val size = sizes.getOrPut(page) {
                    try {
                        book.document.pageSize(page)
                    } catch (_: PdfException) {
                        return@mapNotNull null
                    }
                }
                PageKey(page, size.fitInside(paneWidth, paneHeight), ready.tone)
            }
            wanted = keys
            currentKeys.value = keys.associateBy { it.page }
            cache?.request(keys, newBudgetBytes = minOf(keys.sumOf { it.size.argbBytes }, MAX_CACHE_BYTES))
            loadLinks(book, pages)
        }
    }

    /** EPUB pages are exactly the pane: the visible unit, the ones a turn reveals, and one more ahead. */
    private fun planEpub(ready: ReaderState.Ready, session: EpubSession) {
        val pane = session.pane ?: return
        val spread = ready.layout == ReaderLayout.SPREAD
        val units =
            listOf(ready.unit, ready.unit + 1, ready.unit - 1, ready.unit + 2).filter { it in 0 until ready.unitCount }
        val pages =
            units.flatMap { u -> if (spread) Spreads.pagesOf(u, ready.pageCount, ready.coverAlone) else listOf(u) }
        val keys = pages.map { PageKey(it, pane, ready.tone, session.islandRevision, session.layout) }
        wanted = keys
        currentKeys.value = keys.associateBy { it.page }
        cache?.request(keys, newBudgetBytes = minOf(keys.sumOf { it.size.argbBytes }, MAX_CACHE_BYTES))
        if (pendingLayout == null) nextIslandWork()
        viewModelScope.launch { loadEpubLinks(session, pages) }
        if (pendingLayout == null) layOutNear(session, pages)
    }

    /**
     * A big book lays out the chapters about to be shown as the reader reaches them (ADR-0061); its page numbers
     * settle as it goes, so the reader's place is kept by its locator.
     *
     * The layout centres on [anchorPage], the page being shown: [locator] still holds the place before a jump here,
     * since [saveProgress] runs after [replan]. Once laid out, the place is read back from [locator], which by then
     * follows every page shown while the layout ran.
     */
    private fun layOutNear(session: EpubSession, pages: List<Int>) {
        if (nearJob?.isActive == true || !session.needsLayout(pages)) return
        nearJob = viewModelScope.launch {
            if (!session.layOutNear(pages, session.locatorOf(anchorPage)) || epub !== session) return@launch
            anchorPage = session.pageOf(locator ?: session.locatorOf(anchorPage))
            _layoutRevision.update { it + 1 }
            _navigation.value = session.navigation()
            publishReady()
            // This job is done: let replan's own layOutNear lay out pages shown while it ran, rather than be refused.
            nearJob = null
            replan()
        }
    }

    /** An EPUB's links for [pages], found in the current layout; a new layout drops the old ones. */
    private suspend fun loadEpubLinks(session: EpubSession, pages: List<Int>) {
        val revision = session.revision
        if (revision != linksRevision) {
            linksRevision = revision
            _links.value = emptyMap()
        }
        for (page in pages) {
            if (page in _links.value) continue
            val found = session.links(page)
            if (session.revision == linksRevision) _links.update { it + (page to found) }
        }
    }

    /** EPUB island [id] at its own size on the current paper, for the zoomed view; null when not drawn yet. */
    internal suspend fun islandImage(id: Int): ImageBitmap? {
        val tone = (_state.value as? ReaderState.Ready)?.tone ?: return null
        return epub?.islandImage(id, tone)
    }

    /** The text of the EPUB footnote or endnote [href] points at, or null. */
    internal fun footnote(href: String): CharSequence? = epub?.footnote(href)

    /**
     * What the island WebView does next: lay out the chapter being read (its pages depend on it), draw the islands on
     * the pages in view and about to be, then lay out the other chapters, nearest first.
     */
    private fun nextIslandWork() {
        val session = epub ?: return
        val chapter = session.chapterOf(anchorPage)
        val tone = (_state.value as? ReaderState.Ready)?.tone ?: PageTone.PRINTED
        _islandWork.value = session.islands.toMeasure(chapter, onlyCurrent = true)
            ?: session.islandsToRender(wanted.map { it.page }, tone)
            ?: session.islands.toMeasure(chapter)
            ?: session.islandsToCache(anchorPage, tone)
    }

    /** When the reader last turned or jumped (uptime ms): drawing ahead for the disk cache waits for a still moment. */
    @Volatile
    internal var lastTurnAt = 0L
        private set

    /**
     * The island WebView finished [work]: sizes lay the book out again (keeping the reader's place); images are drawn
     * into the pages showing them.
     */
    internal fun onIslandsDone(
        work: IslandWork,
        boxes: Map<Int, IslandBox>,
        images: Map<Int, android.graphics.Bitmap>
    ) {
        val session = epub ?: return
        if (session.column != work.bodyPx to work.widthPx) return
        val disk = session.islands.disk
        if (work.render.isEmpty()) {
            session.islands.addSizes(work, boxes)?.let { measured ->
                viewModelScope.launch(Dispatchers.IO) { disk?.saveSizes(work.chapter, measured) }
            }
            layoutJob = viewModelScope.launch {
                anchorPage = session.relayOut(work.chapter, locator)
                _layoutRevision.update { it + 1 }
                _navigation.value = session.navigation()
                publishReady()
                replan()
            }
        } else {
            val drawn = session.islands.addImages(work, images)
            viewModelScope.launch(Dispatchers.IO) {
                drawn.forEach { d ->
                    disk?.save(d.id, d.ink, d.bitmap)
                    // Freed now rather than at the next garbage collection: a first visit draws many.
                    if (!d.inUse) d.bitmap.recycle()
                }
                // Background work is only stored; what comes next waits until it is on disk.
                if (work.background) withContext(Dispatchers.Main) { nextIslandWork() }
            }
            if (!work.background) replan()
        }
    }

    /** Links are small; once read for a page they are kept for the session. */
    private suspend fun loadLinks(book: OpenedBook, pages: List<Int>) {
        for (page in pages) {
            if (page in _links.value) continue
            val found = runCatching { book.document.links(page) }.getOrDefault(emptyList())
            _links.update { it + (page to found.mapNotNull { link -> link.toReaderLink() }) }
        }
    }

    /**
     * Evicted pages are GPU-backed bitmaps whose memory the garbage collector does not see, so it can lag far behind
     * (measured: +29% graphics/total memory over 300 turns without this). Recycle them once Compose can no longer be
     * drawing them, unless the page came back on screen in the meantime.
     */
    private fun releaseLater(image: ImageBitmap) {
        viewModelScope.launch {
            delay(RELEASE_DELAY_MS)
            if (image !in pageImages.value.values) image.asAndroidBitmap().recycle()
        }
    }

    /**
     * The EPUB text size, from a pinch on the page (M3); the book is laid out again at the reader's place. A pinch sets
     * this book's size only (ADR-0052); Settings → Text holds the default.
     */
    fun setTextSize(sizeSp: Int) {
        val text = settings.text.copy(sizeSp = sizeSp.coerceIn(ReaderText.MIN_SIZE_SP, ReaderText.MAX_SIZE_SP))
        viewModelScope.launch { bookText.set(bookId, text) }
    }

    /** [font] as a typeface with its bold and italic, loaded once; null (the system serif) if it can't be read. */
    private fun readingFont(font: ReadingFont): android.graphics.Typeface? = fonts[font]
        ?: runCatching { context.resources.getFont(font.fontRes) }.getOrNull()?.also { fonts[font] = it }

    /** The cover, decoded small (its colours are all that is needed), off the main thread. */
    private fun loadCover(path: String?) {
        path ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = COVER_SAMPLE }
            _cover.value = runCatching { android.graphics.BitmapFactory.decodeFile(path, options) }.getOrNull()
        }
    }

    /**
     * The Reading Atmosphere's ambience, kept in step with the settings (owner, M5): it starts when the atmosphere
     * is on and one is chosen, follows a change of atmosphere or volume, and falls silent the moment it is switched
     * off. It plays for as long as this ViewModel lives, which is exactly as long as the book is open.
     */
    private fun playAmbience(settings: UserSettings) {
        val chosen = settings.atmosphereInForce()?.takeIf { settings.atmosphereOn && !it.silent }
        sound?.cancel()
        if (chosen == null) {
            ambience.stop()
            return
        }
        sound = viewModelScope.launch { ambience.play(chosen.ambient, chosen.volume, chosen.soundUri) }
    }

    init {
        // The lock screen and the notifications follow playing, paused and the speed. Kept after every property
        // (Kotlin runs initialisers in order, and viewModelScope starts this at once): the flows must exist.
        viewModelScope.launch { combine(_narrating, _narratorRate) { _, _ -> }.collect { publishNowPlaying() } }
        // The Narrator widget's Play, with nothing playing, opened this book: narrate once the pages are ready.
        viewModelScope.launch {
            _state.first { it is ReaderState.Ready }
            if (NarrationHub.takeStartOnOpen(bookId) && !_narrating.value) startNarration()
        }
    }

    override fun onCleared() {
        ambience.stop()
        thumbnails?.clear()
        cache?.clear()
        tileCache?.clear()
        source?.release()
        opened?.document?.close()
        epub?.close()
        fixed?.close()
        narrator?.release()
        narratorFocus.release()
        NarrationHub.detach(narrationCommands)
    }

    companion object {
        /** How long the hourglass waits for the new pages to be drawn after a layout, at most. */
        private const val DRAWN_WAIT_MS = 2_000L

        /** Logcat tag for EPUB layout times (M3's 300 ms target for a text change). */
        private const val LAYOUT_TAG = "FlowFolioLayout"
        const val ARG_BOOK_ID = "bookId"
        private const val SEARCH_MIN_CHARS = 2
        private const val SEARCH_DEBOUNCE_MS = 250L
        const val ARG_LAYOUT = "layout"
        private const val KEY_ANCHOR = "anchorPage"
        private const val KEY_LOCATOR = "locator"

        /** In-book search (Phase 6 M1): the matches found in one go; "Continue searching" finds the next batch. */
        private const val SEARCH_CAP = 50

        /** The id of the transient highlight marking a search hit; persisted highlights start at 1. */
        private const val SEARCH_ANNOTATION_ID = -1L

        /** The island disk cache (ADR-0021), under the app's cache directory. */
        private const val ISLAND_DIR = "islands"

        /** The page size (points) a fixed-layout EPUB's pages are reported at (Phase 6 M2). */
        private const val FIXED_W = 600f
        private const val FIXED_H = 800f

        /** Long enough for any frame that still referenced an evicted page to finish. */
        private const val RELEASE_DELAY_MS = 1_000L

        /** Zoom tiles held at once: 40 x 512 x 512 x 2 bytes = 20 MB, enough to cover the inner screen ~1.5 times. */
        private const val MAX_TILES = 40

        /** Hard cap for page images; the wish list (4 units) normally needs far less. */
        private const val MAX_CACHE_BYTES = 96L * 1024 * 1024

        /** US Letter, the most common textbook page, until the real page size is known. */
        const val LETTER_ASPECT = 8.5f / 11f

        private const val UNBOUNDED_HEIGHT = 1 shl 20

        /** Covers are decoded at a quarter of their size: only their colours are needed. */
        private const val COVER_SAMPLE = 4

        private const val NARRATOR_RATE_DEBOUNCE_MS = 90L
    }
}
