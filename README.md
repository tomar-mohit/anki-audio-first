# Anki Audio First

**AnkiDroid, but hands-free.**

Anki Audio First turns your existing AnkiDroid decks into a completely
hands-free audio review loop — the phone can stay in your pocket, screen off.

## How it works

1. Fetches the next due card from AnkiDroid.
2. Speaks the question aloud (TTS, sanitized of HTML/cloze/media refs).
3. Listens for your spoken answer (STT).
4. Listens for your rating command — "again", "hard", "good", "easy"
   (or "skip"/"repeat"/"stop").
5. Writes the rating back into AnkiDroid's scheduler.
6. Repeats for the next due card.

Critically, it does **not** reimplement spaced repetition — it is a remote
control for AnkiDroid's own reviewer.

## Features

- Hands-free voice-driven review (TTS + STT + voice rating).
- Volume-rocker control + voice commands, screen-off capable
  (foreground service, partial wake lock, silent playback for key routing).
- AnkiDroid integration via the official ContentProvider (read ease
  write-back).
- HTML/cloze/media sanitization before TTS.
- Privacy-first: on-device, no analytics, no tracking.

## Screenshots

See [`fastlane/metadata/android/en-US/images/`](fastlane/metadata/android/en-US/images/).

## F-Droid

Available via F-Droid.

## Development

See [`AGENTS.md`](AGENTS.md) for the internal agent/dev brief, milestones,
and build notes.

## License

MIT — see [`LICENSE`](LICENSE).
