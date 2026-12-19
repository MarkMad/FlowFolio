# CLAUDE.md: FlowFolio project memory

Read this first. It holds what every session needs; the full record (phases, releases, every known issue in detail,
the decision log) is in `docs/project-history.md`. Keep this file short: put history in `CHANGELOG.md`, ADRs and
`docs/plans/`, not here.

## Status

The project is complete (owner sign-off 2026-11-12, `docs/plans/project-signoff.md`); work is maintenance: tweaks
and fixes in batches, each released through the workflow. Latest release: **0.7.0-beta.9 (build 700009)**, the fork's first, signed with its own key
(ADR-0062).
In flight: the narrator on the phone's default engine (ADR-0060, proposed, PR #34) and big EPUBs (ADR-0061,
proposed).

**Branches (2026-12-16).** This checkout is the fork `MarkMad/FlowFolio` (remote `fork`), which has diverged from
upstream `mgmourad/FlowFolio` (remote `origin`) and is not meant to be merged back whole. The fork's `main` is the
build line: work goes on a feature branch, is merged into `main` and pushed to `fork`, and the phone's build comes
from `main`. Its in-app update check reads the fork's releases. Anything meant for upstream starts on a new branch
from `origin/main` and carries only that change; never open an upstream PR from a fork branch, and never push fork
branches to `origin`.

## Product direction (owner, 2026-10-16)

- Foldables first (reference: Galaxy Z Fold): one page on the cover screen, a spread unfolded; phones and tablets
  must still work well.
- Conversion runs on the device (ADR-0009). Dynamic Flow (ADR-0045): one book, PDF and reflowed views.
- Any PDF or EPUB must work; textbooks are the hardest case, not the only one.

## Working agreement

- One change at a time; plan before code; never claim something works without running it ("tested",
  "implemented but untested", or "stubbed"). Ask before adding a dependency (licence, last release, alternatives).
- Every significant decision gets an ADR (`docs/adr/NNNN-title.md` from `0000-template.md`; accepted ADRs are never
  edited, only superseded). Keep `CHANGELOG.md`. Conventional Commits (scopes `android`, `ci`, `docs`, `tools`).
- **Delivery (owner, 2026-11-02):** CI gates run at phase boundaries. Tweaks are verified locally
  (`spotlessCheck detekt lintDebug testDebugUnitTest` and the emulator) and say plainly that CI has not run. At the end
  of a batch, hand over the debug APK and update the docs it needs in one pass.
- **Releases** (ADR-0042, ADR-0050, ADR-0058): set `flowfolio.versionName`/`versionCode` in
  `android/gradle.properties`, add the CHANGELOG heading, commit, push, green CI, then push a `v*` tag:
  `.github/workflows/release.yml` builds both editions (Essential, Full) per processor. Never sign a release with
  the dev key (`checkReleaseSigning` enforces it); the release key lives in `~/.flowfolio`, never in the repo.
- **Delegating (owner, 2026-12-14):** the main session keeps the plan, design, ADRs, anything touching concurrency,
  pagination, locators, memory or native code, device checks, final review and commits. `haiku-coder`
  (`.claude/agents/`) takes mechanical edits the brief spells out; `sonnet-coder` takes unit tests and bounded
  changes. Don't delegate what is quicker to do than to brief. A brief names the files, the change, the check to run
  and what not to touch. Parallel agents only on files that don't overlap. Review every result.

## Architecture

- Android modules (ADR-0012): `:app`; `:core:model` (JVM); `:core:pdf` (PDFium JNI); `:core:database` (Room, schema
  v22); `:core:datastore`; `:core:epub` (parsing); `:core:reflow` (EPUB pagination and drawing, ADR-0019);
  `:core:voice` (narrator text, `PackFetch`, OCR's `OrtBridge`); `:core:ocr` (Tesseract); `:core:data`
  (repositories, import, Dynamic Flow in `core/data/flow/`); `:core:designsystem`; `:core:pagecurl` (vendored);
  `:core:conversion` (PDF to EPUB, plain JVM, ADR-0044); `:core:extract` (yt-dlp on Chaquopy, ADR-0047);
  `:feature:library` (library and settings); `:feature:reader` (+ `:riffle`, ADR-0022); `:tools:convert` (desktop
  converter and corpus harness, development only).
- Kotlin 2.4, AGP 9, Compose + Material 3, single activity, MVVM, Hilt; minSdk 29, target 37. Build config in
  `android/build-logic` convention plugins; versions only in `android/gradle/libs.versions.toml`.
- Narrator Mode uses the phone's `TextToSpeech` (ADR-0059), on its default engine (ADR-0060). OCR: PaddleOCR on
  ONNX Runtime, Tesseract for Arabic (ADR-0054, ADR-0055).
- Licensing: MIT; no GPL/LGPL/AGPL code or model weights anywhere (`docs/licenses.md`).
- EPUB places are locators `chapter:offset` (ADR-0040). A Dynamic Flow book's marks with a locator belong to the
  reflowed view, those without to the PDF.
- Conversion output contract: `docs/conversion-spec.md`, `docs/schemas/flowfolio.schema.json`. Bump
  `SidecarBuilder.ENGINE_VERSION` whenever output changes (bundles then convert again on open).

## Design

The reference is the Quiet Library mock (ADR-0052; `docs/ux-review/`, local only). Everything visual lives in
`:core:designsystem`: use its tokens (`ink`, `ink2`, `ink3`...), never raw Material colours; every new token needs a
value in every theme. Component catalog: `adb shell am start -n com.flowfolio.dev/com.flowfolio.MainActivity --ez
catalog true`. Never draw repeated or animated blurs with `BlurMaskFilter` on the GPU; use `softShadow` /
`blurredShape` (known issue 21).

## Conventions

- Kotlin: ktlint `android_studio` style via Spotless (no trailing commas); detekt (`android/config/detekt/detekt.yml`).
  Packages `com.flowfolio.<layer>.<feature>`.
- Python: standard-library scripts in `tools/`, run with `python -I`; ruff through pre-commit.
- Corpus PDFs are never committed; only manifest, hashes and baselines.

## Commands (from `android/`, Windows)

```powershell
.\gradlew.bat assembleDebug          # Essential debug APK -> app/build/outputs/apk/essential/debug/
.\gradlew.bat testDebugUnitTest      # JVM and Robolectric tests (app module: testEssentialDebugUnitTest)
.\gradlew.bat spotlessCheck detekt lintDebug   # spotlessApply to fix format
.\gradlew.bat :feature:reader:riffle:verifyRoborazziDebug   # screenshots; recordRoborazziDebug after a deliberate change
.\gradlew.bat :core:conversion:test :tools:convert:test     # converter and corpus (python -I tools/corpus/fetch_corpus.py first)
```

Run only the modules you touched where you can: a whole-project task can build Tesseract. More commands (benchmarks,
baseline profile, device tests, the desktop converter) are in `docs/project-history.md`, "Commands".

## Testing on devices

- Test changes on the `fold8_api37` emulator, folded and unfolded (`emulator -avd fold8_api37 -port 5560`;
  `adb -s emulator-5560 emu fold|unfold`). Then hand over the debug APK, signed with the fixed dev key (ADR-0036), so
  it updates the phone in place; give each handover APK a new name.
- On the owner's phone: check FlowFolio is the resumed activity before any adb input or dump, and stop if it is not.
  Read any setting before changing it and restore it afterwards; keep reader visits short (they add reading time).
- Never run `adb shell monkey` on the owner's phone, not even to launch the app; it sends random input. Launch with
  `adb shell am start -n com.flowfolio.dev/com.flowfolio.MainActivity`.
- In Git Bash, `export MSYS_NO_PATHCONV=1` before adb commands with device paths.

## Known issues still worth knowing

Numbers match `docs/project-history.md`, which has the details.

- **1, 2** Robolectric is pinned to API 36 and needs `--add-opens` on JDK 21 (set in the convention plugin).
- **4, 23** The debug `importPath` hook is ignored while the reader is open. The reader's bars hide 5 s after use:
  over adb, show them and act in the same command.
- **6, 7** `main` is protected (`ci-gate` required; the owner can still push). Git identity is set per checkout.
- **10** OpenStax *University Physics* is CC BY-NC-SA: local testing only.
- **11** DataStore unit tests write once per store (Windows rename).
- **14, 30** Reader memory target (ADR-0013): at most 110 MB over the floor. Measure smoothness on a non-debuggable
  build.
- **17, 18, 20** Two-finger gestures need UiAutomator tests. Install test APKs with `adb install -r -t` (not
  `connectedDebugAndroidTest`, which uninstalls the library). Sheets and dialogs are separate windows: find by text.
  `uiautomator dump` fails on screens that never go idle (details cover, islands drawing): tap by coordinates.
- **25** Reader panels are drawn in the reader's window (`ReaderPanels`), so their tags are resource ids.
- **29** Vendored pagecurl: never key composables on the moving edge; never add fields to
  `PageCurlState.InternalState`.
- **33** EPUB islands: `EpubSession.revision` is part of every `PageKey`; bump `IslandStore.VERSION` whenever islands
  could be numbered differently.
- **36** Code fonts: never `Typeface.MONOSPACE` (proportional under Samsung font styles); use `CodeFace`. Git Bash
  heredocs drop backslashes: write edit scripts to files.
- **38, 40** The Fold emulator keeps both panels alive (SurfaceFlinger ids for `screencap -d`, logical ids for
  `input -d`). Recording crashes the emulator.
- **42** The first release key is lost and retired; never sign a release with the dev key.
- **43** Tour screenshots are real and go stale: retake them when the screens change.
- **46** Some PDFs report a font size of 1: suspect it when one book misbehaves.
- **47** A new entry in an actions data class defaults to `{}`: tap it on a device before believing it.
- **49** The launcher icon is generated (`docs/brand/icon-concepts/make_vector.py`); don't edit the XML.
- **50** `ReaderViewModel` launches collectors in `init`: an `init` block must come after every property it reads.
- **53** OCR goes through `OrtBridge`, never ONNX Runtime's Java API.
- **55** OCR speed on the Fold: 4.4 s a page English, 7.0 s Arabic. The OCR gate needs absolute paths
  (`FLOWFOLIO_OCR_PAGES`, `FLOWFOLIO_OCR_MODELS`, `FLOWFOLIO_TESSDATA`).
- **56** Big EPUBs (ADR-0061): spine XHTML over 8 MB parses chapters on demand. Keep `serial-large.epub` out of
  `/data/local/tmp/flowfolio` while running the device test corpus.
- The repository is public. Never `git push --all` (stale local `dependabot/*` branches), and never write personal
  email addresses into the repo.

## Decisions

ADRs are in `docs/adr/` (the folder is the index); the summarised list is in `docs/project-history.md`.
