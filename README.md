# Project Brief: Voice-Driven Hands-Free Review for AnkiDroid

Hand this document to your coding agent as the spec. It describes a **new, original
open-source Android app** — do not copy code from any existing third-party
Anki-voice project. Everything needed is either AnkiDroid's own public,
documented `FlashCardsContract` API (part of AnkiDroid, GPL, safe to build
against) or standard Android/voice APIs.

## 1. Goal

A companion Android app that lets the user review their **existing AnkiDroid
deck** completely hands-free: phone can stay in a pocket, screen off.

Flow per card:
1. App fetches the next due card from AnkiDroid.
2. App speaks the question aloud (TTS).
3. App listens for the spoken answer (STT).
4. App decides whether the answer was correct (and can speak out the correct
   answer if wrong).
5. App asks the user to choose a response — "again", "hard", "good", "easy"
   (or however many buttons this specific card actually has — see §3) —
   either by voice command or, as a fallback build target, a hardware
   button (volume rocker).
6. App writes that rating back into AnkiDroid via its API, so AnkiDroid's own
   scheduler reschedules the card and it stays in normal sync with AnkiWeb.
7. Repeat with the next due card.

Critically: **this app does not reimplement spaced repetition.** It is a
remote control for AnkiDroid's own reviewer. AnkiDroid keeps owning the
collection, the scheduling algorithm, and AnkiWeb sync. This app only reads
the due card's text and writes back a single ease value per card.

## 2. Non-goals (explicitly out of scope for v1)

- No custom scheduling algorithm (FSRS, SM-2, etc.) — AnkiDroid already does this.
- No deck/card creation or editing.
- No multi-profile support.
- No iOS version (AnkiDroid's ContentProvider API is Android-only; iOS Anki
  has no equivalent public API).
- No cloud backend — everything runs on-device.

## 3. How this talks to AnkiDroid (the actual API)

AnkiDroid exposes a `ContentProvider` (`FlashCardsContract`) that any app can
query, given the user explicitly grants the permission. This is the same API
AnkiDroid-adjacent apps (AnkiDroid-Wear, various third-party tools) use. Full
source of truth: AnkiDroid's own repo,
`api/src/main/java/com/ichi2/anki/FlashCardsContract.kt`, and the ContentProvider
implementation in `AnkiDroid/src/main/java/com/ichi2/anki/provider/`. **Read
both of those files directly from the AnkiDroid repo before implementing**,
since this brief summarizes but does not replace them, and exact URI paths
for ReviewInfo / Deck / schedule may need confirming against the current
source (some constants were not fully visible when this brief was written).

### 3.1 Dependency & permission setup

- Add the AnkiDroid API artifact via JitPack per AnkiDroid's own docs
  (GitHub wiki: "AnkiDroid API"), which merges the required permission
  `com.ichi2.anki.permission.READ_WRITE_DATABASE` into your manifest.
- On Android 11+ (SDK 30+), declare a `<queries>` entry for package
  `com.ichi2.anki` so your app can see AnkiDroid is installed.
- At runtime (Android M+), explicitly request the permission and handle
  denial gracefully — AnkiDroid must be installed and the user must approve
  the permission dialog AnkiDroid shows the first time you touch its
  provider.
- Fail loudly and clearly in the UI if AnkiDroid isn't installed, or the
  permission isn't granted — don't silently no-op.

### 3.2 Provider base

```
AUTHORITY = "com.ichi2.anki.flashcards"   // confirm against BuildConfig.AUTHORITY in current AnkiDroid source
AUTHORITY_URI = content://com.ichi2.anki.flashcards
```

### 3.3 Reading the next due card (ReviewInfo / schedule)

The `ReviewInfo` table is queried with a `limit` (default 1) and `deckID`
(defaults to AnkiDroid's last-selected deck) passed as query selection
args, returning the due card's note ID, card ord, question/answer text,
button count, and the next-review-time preview for each possible ease
(this is where your "10 minutes / 1 day / 2 days" style options come from
— AnkiDroid tells you what each button would actually schedule, you don't
compute it yourself). Columns you'll see on this query include:

- `NOTE_ID`, `CARD_ORD`
- `BUTTON_COUNT` — how many ease buttons this card has (can be 2–4 depending
  on card state: new / learning / review / relearning)
- `NEXT_REVIEW_TIMES` — human-readable preview per button, e.g. `<1m`, `<10m`, `4d`
- `MEDIA_FILES`
- `EASE` — write-only, used only when answering (§3.4)

Use the `Card` table (`cards/<note_id>/cards/<ord>` style URI, confirm exact
path in source) to pull the actual question/answer text via the `QUESTION`,
`ANSWER`, `QUESTION_SIMPLE`, `ANSWER_SIMPLE`, `ANSWER_PURE` columns.
`ANSWER_PURE` is likely the cleanest one to feed to TTS (fewest HTML/cloze
artifacts) — verify by testing against a real card.

**Important real-world gotcha** (seen in other AnkiDroid-API projects building
this same thing): AnkiDroid's v3 scheduler only accepts an answer for the
card currently at the top of its internal review queue. If your app pulls a
card and the user takes a while to answer, or AnkiDroid's own queue has
moved on, writing the ease back can silently fail. Mitigations to build in:
- Re-fetch the current due card immediately before writing the answer, and
  confirm it's still the same note/card you asked about.
- Log/surface it clearly to the user if a write is rejected, rather than
  silently losing the review.

### 3.4 Writing the answer back (grading the card)

Update the `ReviewInfo`/schedule URI with the note ID, card ord, and
`EASE` value from `com.ichi2.anki.api.Ease` (`EASE_1` through `EASE_4`,
roughly Again/Hard/Good/Easy — but remember `BUTTON_COUNT` tells you how
many actually apply to *this* card, don't assume 4 always exist).

This single write is what reschedules the card — AnkiDroid does the
spaced-repetition math, not your app.

### 3.5 Minimal manual verification before writing a line of app code

Before building the full app, your agent should write a tiny throwaway
script/activity that:
1. Confirms AnkiDroid is installed and the permission is grantable.
2. Queries `ReviewInfo` for one due card and prints note ID, question,
   answer, button count, and next-review-time previews.
3. Writes back ease=2 ("Good") for that exact card and confirms AnkiDroid's
   own UI reflects the new due date.

Do not proceed to voice/TTS/STT work until this round-trip is proven to work
on a real device with a real AnkiDroid install — this is the part most
likely to have surprises (exact URI paths, provider quirks across AnkiDroid
versions), and it's cheapest to debug in isolation.

## 4. Voice pipeline

### 4.1 Text-to-speech (speaking the question)

- Use Android's built-in `TextToSpeech` API (on-device, no network
  dependency, works offline) for v1. No need for a cloud TTS service unless
  voice quality becomes a real complaint later.
- Strip HTML/cloze markup from the card text before speaking it — Anki
  fields often contain `<b>`, `{{c1::...}}`, images, etc. Write a small
  sanitizer: strip tags, resolve cloze deletions sensibly (e.g. read the
  cloze answer separately, or omit it on the question side and read the
  full text on the answer side), and skip or describe (don't crash on)
  embedded images/audio refs.

### 4.2 Speech-to-text (hearing the answer)

- Use Android's `SpeechRecognizer` (`RecognitionListener`) with
  `ACTION_RECOGNIZE_SPEECH` or the newer on-device recognition APIs where
  available, to avoid a hard network dependency for a vocab app that should
  work on a commute/underground/gym with spotty signal.
- For vocab specifically: do **not** require exact string match against the
  "correct" answer field. Use fuzzy matching (e.g. Levenshtein distance /
  normalized edit distance, case- and punctuation-insensitive) as a
  baseline, and treat it as a *signal to show the user*, not an automatic
  grade — the user still gives the final verbal rating (again/hard/good/easy)
  themselves, same as they would pressing a button in real Anki. The app's
  job is to surface "here's what I heard, here's the correct answer," not to
  silently auto-grade correctness.

### 4.3 Voice commands for rating

After the answer is read out, listen for a small fixed vocabulary:
`"again"`, `"hard"`, `"good"`, `"easy"`, `"repeat"` (repeat the card),
`"skip"` / `"pause"` (stop session). Keep this command set small and
constrained — don't do open-ended NLU for this part, it just needs to be
reliable with the phone in a pocket and background noise present.

As a fallback/alternative input path (and good for noisy environments),
also wire up **volume-rocker button handling** via a foreground
`MediaSessionService` — e.g. volume-up = next/good, volume-down = again,
long-press = repeat. This also gives you screen-off, pocket-friendly control
without relying on voice recognition picking up correctly every time.

### 4.4 Screen-off operation

- Run the review loop in a **foreground Service** (required on modern
  Android for any long-running background audio/mic work), with a
  persistent notification so Android doesn't kill it.
- Acquire a partial wake lock only for the duration of active mic listening
  if needed — don't hold the screen on; this is meant to run with the
  screen off and phone in a pocket.
- Request `RECORD_AUDIO` and foreground service permissions appropriately
  for the target Android version; test on a recent Android version since mic
  access rules around background services have tightened in recent releases.

## 5. Suggested build order (milestones)

Build and manually test each milestone on a real device before moving to
the next — don't try to build the full voice loop in one shot.

**M0 — Provider round-trip (no UI, no voice)**
Confirm the read/write to AnkiDroid's ContentProvider works end to end, per
§3.5. This is the riskiest unknown; de-risk it first.

**M1 — Silent manual loop**
A plain on-screen (not yet voice) loop: show due card, user taps a button to
reveal the answer, taps again/hard/good/easy, moves to next card. Proves
the full read → display → write → advance cycle works reliably across many
cards in a row, including edge cases (deck finished, no due cards, card with
only 2 buttons instead of 4).

**M2 — TTS, screen still on**
Add TTS for question/answer. Still tap-to-advance. Proves TTS + card-text
sanitization works.

**M3 — Foreground service, screen off, volume-button control**
Move the loop into a foreground service, test with the screen off and
volume-rocker control instead of taps.

**M4 — STT + voice command grading**
Add the mic listening loop for both the spoken vocab answer and the spoken
rating command. This is the most failure-prone milestone (background noise,
false positives) — build in a "didn't catch that, repeat?" fallback path
rather than assuming it always works.

**M5 — Polish**
Per-deck settings, handling multiple due decks, a settings screen for
TTS voice/rate, graceful handling of AnkiDroid not running / permission
revoked mid-session, etc.

## 6. License

Since the goal is for this to be genuinely open-source and distributable,
pick a license up front (MIT or Apache-2.0 are simplest) and add a LICENSE
file in the first commit — don't leave it unlicensed like the project that
prompted this rebuild.

## 7. Suggested repo structure

```
/app                    # the Android app module
  /src/main
    /java/.../anki       # AnkiDroid ContentProvider wrapper (query/answer)
    /java/.../voice       # TTS + STT + command grammar
    /java/.../service     # foreground service, media session / volume handling
    /java/.../ui          # minimal settings/status UI
  /src/test              # unit tests for the sanitizer, fuzzy matcher, etc.
LICENSE
README.md               # what it does, how it talks to AnkiDroid, how to build
BUILD.md                # SDK version, how to sideload, how to grant AnkiDroid permission
```

## 8. Open questions for the agent to resolve against live AnkiDroid source

Flag these explicitly rather than guessing silently:
- Exact current `AUTHORITY` string and full URI paths for `ReviewInfo`,
  `Deck`, "selected deck", in case they've changed since this brief was
  written.
- Whether `BUTTON_COUNT` / `EASE` enum values are stable across the
  AnkiDroid version the user has installed — check against the user's
  actual installed AnkiDroid version, not just the latest source.
- Whether there's a documented way to get *all* due decks' counts at once
  vs. needing to iterate by deck ID.