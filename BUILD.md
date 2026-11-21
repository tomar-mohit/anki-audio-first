# Build Instructions — Anki Audio First

## Prerequisites

- Android Studio (or command-line SDK tools) with the Android SDK installed.
- This project targets **compileSdk 35**, **minSdk 24**, **targetSdk 35**.
- Build tools: 36.1.0 (also 34.0.0 and 37.0.0 are installed).
- Gradle wrapper: 8.7 (included).
- JDK: Android Studio's bundled JBR at `C:\Program Files\Android\Android Studio\jbr`.

A Pixel_7 AVD (api-33) is configured at `D:\Android\avd\Pixel_7.avd`.

## SDK location

Create a `local.properties` file in the project root pointing at the SDK:

```
sdk.dir=D:\\Android\\SDK
```

## Dependencies that need verification

### 1. AnkiDroid API artifact (JitPack)

`app/build.gradle` currently declares:

```
implementation 'com.github.ichi2.anki:AnkiDroid:2.18.0'
```

**This is a placeholder.** You must confirm the exact JitPack coordinates and version
against AnkiDroid's own docs (GitHub wiki: "AnkiDroid API") and the version of
AnkiDroid installed on your test device. The API artifact exposes
`com.ichi2.anki.api.FlashCardsContract` and the `com.ichi2.anki.api.Ease` enum.

### 2. ContentProvider URIs

`anki/AnkiContract.java` contains best-guess URI paths for `ReviewInfo` and the
Card table. These **must** be confirmed against the live AnkiDroid source
(`FlashCardsContract.kt` and the ContentProvider implementation in
`AnkiDroid/src/main/java/com/ichi2/anki/provider/`) before the M0 round-trip
will work on a real device.

## Building

```powershell
# From the project root
.\gradlew assembleDebug
```

## Installing & running

```powershell
.\gradlew installDebug
```

Then launch the app from the launcher, or via adb:

```powershell
adb shell am start -n com.example.ankiaudiofirst/.ui.MainActivity
```

## M0 verification steps (per README §3.5)

1. Install AnkiDroid on the device/emulator and open it at least once.
2. Grant the `READ_WRITE_DATABASE` permission when prompted (the app will show
   "AnkiDroid not installed or permission not granted" if this hasn't happened).
3. Tap "Check AnkiDroid" — should report installed.
4. Tap "Query Due Card" — should print note ID, card ord, button count, and
   next-review-time previews. Also prints question/answer text.
5. Tap "Write Ease (Good)" — should write `EASE_2` back. Then open AnkiDroid's
   own UI and confirm the card's due date moved.

Do not proceed to voice/TTS/STT work until this round-trip is proven on a real
device.

## Permissions

At runtime (Android M+), the app must be granted the AnkiDroid
`READ_WRITE_DATABASE` permission. The manifest declares it, but AnkiDroid shows
its own permission dialog the first time the provider is touched. The app fails
loudly in the UI if the permission isn't granted.

## AVD

The Pixel_7 AVD targets android-33. Launch it from Android Studio's Device
Manager or via the emulator command line:

```powershell
D:\Android\SDK\emulator\emulator.exe -avd Pixel_7
```

## License

MIT — see `LICENSE`.
