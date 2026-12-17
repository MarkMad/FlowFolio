# ADR-0060: Read with the phone's default speech engine

- **Status:** Proposed (2026-12-14). Would supersede the engine choice in ADR-0059, decision 1 ("It prefers
  Google's engine where it is installed"). The rest of ADR-0059 would stand.
- **Date:** 2026-12-14
- **Deciders:** product owner, lead engineer
- **Phase:** maintenance after sign-off

## Context

ADR-0059 moved Narrator Mode to Android's `TextToSpeech` and asked it for Google's engine (`com.google.android.tts`)
by name whenever the phone had it, so FlowFolio read with the voices ReadEra reads with. Only a phone without
Google's engine got the engine chosen in the phone's text-to-speech settings.

That overrides a choice the reader has made on purpose. On a contributor's test phone the default engine is another
installed engine, yet FlowFolio read with Google's, and nothing in FlowFolio said why or offered a way round it.

## Options considered

1. **Keep preferring Google's engine.** Same voices on every phone that has it, but the phone's setting is ignored.
2. **Always use the phone's default engine.** One line: `TextToSpeech` without an engine name binds to the default.
   On most phones the default is Google's anyway, so nothing changes for them.
3. **An engine picker in Settings**, defaulting to the phone's engine. More control, but a new setting, a screen and
   rebuilding the narrator when it changes, for something the phone's own settings already do.

## Decision

Option 2. `Narrator` creates `TextToSpeech` with no engine name, so it reads with the engine chosen in the phone's
text-to-speech settings. `preferredEngine` and `GOOGLE_ENGINE` are removed. The manifest keeps its `TTS_SERVICE`
query: on Android 11+ `TextToSpeech` needs it to see any engine, the default included. The panel's "More voices"
already opens the phone's speech settings, which is where the engine is changed.

When the reader changes the phone's engine while a book is open, the narrator bound to the old one is rebuilt on the
new engine the next time the reader screen comes to the front (and narration resumes if it was reading), so the new
engine and its voice list are used without reopening the book.

## Consequences

- Positive: FlowFolio follows the reader's choice of engine. Phones whose default is Google's read as before.
- Negative / accepted risks:
  - With another engine, the qualities ADR-0059 chose Google's for (numbers, acronyms, words read from context,
    online voices) are that engine's to provide.
  - Highlighting by word needs the engine to report word ranges (`onRangeStart`); where it does not, only the
    sentence is highlighted (as ADR-0059 already says).
  - A voice saved under another engine is not found in the new one; the narrator then uses the new engine's default
    voice (`ReaderViewModel.loadVoices`), and the saved setting is kept until another voice is chosen.
  - The online-to-offline fallback matches Google's `-network`/`-local` voice names first, then any offline voice in
    the same language, so it still works, more loosely, on other engines that have online voices.
- Follow-ups: none planned. Option 3 can be revisited if readers ask for a FlowFolio-only engine choice.
