# ADR-0061: Parse EPUB chapters on demand

- **Status:** Proposed (2026-12-15). Amends ADR-0041 (the reader's chapter laid out first) and ADR-0031 (EPUB memory).
- **Date:** 2026-12-15
- **Deciders:** product owner, lead engineer
- **Phase:** maintenance after sign-off (issue #31)

## Context

`ReflowBook` parses every chapter in the spine when a book opens, and keeps them all (`ReflowBook.chapters`). After
the first page shows, `layOutRest` lays out every other chapter in the background and keeps every page's text layout.
Both scale with the whole book.

A web-novel compilation of 7,520 chapters and 91.6 million characters crashes on open with `OutOfMemoryError`, inside
`ChapterParser`, before any page is drawn: its text alone is about 183 MB as UTF-16, against a 256 MB heap on the
reporter's phone (issue #31). `tools/testepubs/make_test_epubs.py --large` makes a book of the same shape
(`serial-large.epub`: 7,600 chapters, 89.5 M characters), which crashes the same way on a 192 MB emulator.

What depends on every chapter being parsed today:
- **page estimates:** `estimate()` uses each chapter's exact text length;
- **island ids:** a counter across the whole book, so an id depends on every chapter before it; `IslandStore` caches
  drawn islands by id;
- **`EpubIslands`:** builds its index of islands and equations from every chapter when the session opens;
- **links:** `locatorOf(href)` reads the target chapter's anchors, used by the contents, the page list and the
  converter's source-page markers;
- **search:** `chapterText` for each chapter in turn;
- **`layOutRest`:** lays out every chapter and keeps all their pages;
- **`FlowCarrier`:** reads chapters near a moved highlight.

## Options considered

1. **`android:largeHeap`.** Raises the limit on some phones only (about 512 MB). The book would still be close to the
   limit, opening would still parse 100 MB of XHTML first, and the pages kept by `layOutRest` would grow past it.
2. **Parse on demand, keep everything else as it is.** Stops the crash on open, but `layOutRest` still parses and
   keeps every chapter's pages, so the app runs out of memory a minute later instead.
3. **Parse on demand, and keep pages only near the reader.** Chapters are parsed when needed and held in a cache
   bounded by text size. Pages far from the reader keep their place and size but not their text layout.

## Decision

Option 3.

1. **Chapters on demand.** `ReflowBook` keeps a light list of spine items and parses a chapter on first use, one
   parse per chapter at a time (`ChapterCache`). Parsed chapters sit in an LRU cache bounded by text length: 1/32 of
   the heap in characters (8 M characters, about 16 MB of UTF-16, on a 256 MB heap); only a big book's cache lets
   chapters go. `chapters` stays a `List`, backed by the cache, so callers did not change.
2. **Big books.** A book is *big* when its spine's XHTML is over 8 MB uncompressed (about 4 M characters or more; the
   size is known from the zip before anything is parsed). A book that is not big is parsed whole when it opens and
   behaves exactly as before; everything below about pages near the reader, the background layout and unparsed
   anchors applies to big books only.
3. **Lengths before parsing.** An unparsed chapter's length is estimated from its entry's uncompressed size, at the
   text-to-bytes ratio of the chapters parsed so far. Once parsed, its real length is kept (an `IntArray`, cheap for
   any book).
4. **Island ids per chapter.** An island's id is `chapter × 65,536 + its index in the chapter`, so it no longer depends
   on parse order. `IslandStore.VERSION` goes from 2 to 3, so every book's drawn equations are drawn once more.
5. **Pages near the reader.** In a big book, exact pages (with their text layouts) are kept for the reader's chapter
   and the two on each side, and for the chapters just laid out for the pages about to be shown (a spread and the
   next pages can reach further). Others keep `Page`s without slices:
   - **Laid out once:** exact start and end offsets, so page numbers are exact.
   - **Never laid out:** estimated pages, as now.
   When the pages the reader is about to show fall in such a chapter, the view model asks `EpubSession.layOutNear`,
   which lays those chapters out (`ReflowBook.layOutNear`), lets the far ones go, and keeps the reader's place by its
   locator. Layout is deterministic, so the pages come out the same.
6. **No background layout for big books.** An ordinary book is laid out chapter first and then whole by `layOutRest`,
   as now. A big book opens at the reader's chapter (or its first) and `layOutRest` does nothing: chapters are laid
   out as the reader comes near them, and estimated page numbers settle as they go. This saves minutes of CPU and
   battery on a huge book.
7. **Book-wide indexes become per chapter.** `EpubIslands` indexes a chapter's islands when it is parsed (and again
   when a big book parses it once more), without taking its own lock. In a big book `contents()` and `printedPages()`
   resolve an anchor in an unparsed chapter to the chapter's start (page-list markers are spread evenly over its
   estimated length instead), and the island queue looks two chapters each side of the reader rather than the whole
   book. A single lookup reads its chapter: a link (`locatorOf(href)`) and a
   converted PDF's page markers, which are kept by chapter and anchor and placed when asked for
   (`locatorOfSourcePage`, `sourcePageOf`). Whatever reads chapters through once (search, `FlowCarrier`, those
   lookups) uses `chapterAside`: the held chapter, or in a big book a parse of its own that the cache does not keep
   and the island index never sees, so the chapters near the reader stay.

As built (2026-12-15), this departs from the text first approved in three places: the cache is 1/32 of the heap
rather than 1/16; "big" is measured in XHTML bytes (8 MB) rather than characters (4 M), since characters are not known
before parsing; and `chapters` was kept as a lazy list instead of becoming `chapterCount` plus `chapter(i)`.

## Consequences

- Positive: books of any length open. Time to first page no longer depends on the book's size, since only the reader's
  chapter is parsed and laid out. Memory is bounded by the cache and the pages near the reader.
- Negative / accepted risks:
  - **Page numbers in big books are estimates** until the reader gets near a chapter, so "page N of M"
    and the riffle bar move a little while reading. Highlights, ribbons and the reading place are stored by locator, so
    they are not affected.
  - **The island cache is drawn once more** for every book (the id change).
  - **Search in a huge book is slower:** it parses every chapter not held, on every search.
  - **Contents entries pointing inside an unparsed chapter** go to the chapter's start until it is parsed.
  - **Concurrency:** `layOutAll` lays chapters out in parallel, so the cache must be safe for parallel readers, with
    one parse per chapter.
- Verification:
  - unit tests for the cache (bound, eviction, one parse per chapter), the length estimate and the island ids;
  - `serial-large.epub` opens on a device under the heap limit, with time to first page and memory measured;
  - the reported book opens on the reporter's phone;
  - `RobustnessOnDeviceTest` and `PaginationOnDeviceTest` still pass, and `EpubPageTurnBenchmark` is no slower.
- Verified 2026-12-15 (debug build, `Pixel_9a` emulator, API 37, 192 MB heap limit):
  - `ChapterCacheTest` (6) and `BigBookTest` (7 at first) pass, with the existing `:core:reflow`, `:core:epub` and
    `:feature:reader` unit tests, detekt, lint and Spotless.
  - `serial-large.epub` (89.5 M characters, 7,600 chapters), which crashed on open before, shows its first page in
    2.8 s (`am start -W`, cold) at 44 MB of Java heap and 167 MB PSS. Opened at page 60,000 (chapter 5,626) it shows
    1.7 s later at the same memory; turning forward and back across chapter boundaries lays the next chapter out
    and shows its text. The page count settles from 81,059 to 81,061 as estimates become exact.
  - `RobustnessOnDeviceTest` and `PaginationOnDeviceTest` pass on the generated set (synthetic textbook, RTL sample,
    the hostile books); the IDPF samples were not on this machine.
  - An ordinary book with islands (the synthetic textbook) opens as before and caches its islands under the new ids
    (`v3`, chapters 0-9); a table island shows in chapter 1.
  - The reported book (7,520 chapters, 91.6 M characters) on the reporter's phone (Motorola edge 50 neo, Android 16,
    256 MB heap limit): it opens at the saved place, chapter 1,912, in 1.4 s (`am start -W`, cold) at 47 MB of Java
    heap and 282 MB PSS. Fourteen turns forward cross into chapter 1,913 (55 MB of Java heap), and fourteen back
    return to the same page.
  - Jumps through Contents land on the chapter's first page: 2,229 to 2,230 (nearby), and 4,060 to 4,910 and back
    (far). The first far jump found a bug, fixed before this record: the layout started by the jump was centred on
    the place saved before the jump, so the reader snapped back to it. It now centres on the page shown, lays out
    off the main thread and puts the pages in on it, and finds the reader's place again by locator.
  - A code review then found four faults, fixed and checked the same day: an ordinary book was held to the big book's
    cache budget; search let the chapters near the reader go; a converted PDF's page markers were placed once, at
    the start of every unparsed chapter; and a layout's own replan was refused while the job ran, so pages shown
    meanwhile stayed blank. Freeing that replan exposed chapters laid out and then trimmed at once, which would ask
    for themselves forever; `applyNear` now keeps what it lays out. `BigBookTest` (12) covers each. On the emulator,
    a Contents jump followed at once by twelve turns shows drawn text with the app idle after (no layout loop), and a
    whole-book search of `serial-large.epub` leaves the reader's chapters drawn.
  - A second review found four more: the near-chapter layout job outlived the book it was laying out; a converted
    PDF's page markers parsed their chapter once per marker; a search typed over kept scanning the whole book (it had
    no point at which to stop); and a page-list chapter not parsed gave all its pages its last printed number. Fixed:
    the job is cancelled with the book and checks the session before it applies; markers read their chapter once,
    and the last chapter read aside is kept; search stops between chapters; and the markers of a chapter not parsed
    are spread evenly over its estimated length (exact once it is near). `BigBookTest` (13) covers the labels.
  - Not yet checked: `EpubPageTurnBenchmark`, and an island drawn on screen in a chapter after the first.
