# Papote

A personal dictation bubble for Android, in the spirit of Wispr Flow. A mic
bubble sits above the keyboard in every app. Speak, and the text is
transcribed by OpenAI's `gpt-transcribe` (or another model set in the app) and
typed into the focused field.

It transcribes French, English or both mixed in one sentence, never
translating, and can be given a vocabulary of names and jargon to spell right.

<p align="center">
  <img src="docs/screenshots/bubble.png" width="260" alt="The mic bubble above the keyboard">
  <img src="docs/screenshots/recording.png" width="260" alt="Recording: ✕ to cancel, the voice waves, ✓ to type, and ⚙ above">
  <img src="docs/screenshots/settings.png" width="260" alt="The settings screen: setup checks and how to use">
</p>

## Install

You need bash, a JDK 17 or newer, the Android SDK (found through `sdk.dir` in
`local.properties`, else `ANDROID_HOME`), `adb` and an OpenAI API key. Plug
the phone in with USB debugging on, then:

```sh
./install.sh
```

On Nix, `shell.nix` provides the JDK and `adb`:
`nix-shell --run ./install.sh`.

The script builds a debug APK with Gradle, installs it, and then:

- copies `OPENAI_API_KEY` from the environment into the app's private
  storage. The key is never built into the APK. Without it, paste a key in
  the app;
- grants the microphone, plus `WRITE_SECURE_SETTINGS` for self-healing (below);
- turns the accessibility service on and exempts the app from battery
  optimisation.

Rerun it after any code change. The settings saved in the app survive.

## Use

| Gesture | Effect |
| --- | --- |
| Tap the bubble | Records. The bubble becomes a pill: ✓ types the text, ✕ cancels. |
| Hold the bubble | Records while held, types on release. Slide onto ✕ to cancel. |
| ⚙ above the pill | Shown for the first 3 s of a recording. Tap it, or slide up to it, to cancel and open the settings. |
| Drag the bubble | Moves it. It snaps to the nearer screen edge; on the left edge the pill is mirrored. |

The text is typed at the cursor the way the keyboard types, so the app sees an
ordinary edit (Android 13+). When no text field is focused as the transcription
arrives, it is pasted into the field focused when the recording started, if
that field is still there, and otherwise goes to the clipboard. A recording
shorter than 0.4 s, such as an accidental double tap, is discarded.

The settings screen (the Papote app) shows the setup checks, a button to
restart the bubble, a "How to use"
card with these gestures, the API key in use (masked), the transcription model,
the vocabulary, and a field to try dictation in. A key pasted and saved there
overrides the one from install.sh. The model is any ID OpenAI's transcription
endpoint accepts, `gpt-transcribe` by default. The vocabulary starts empty: one
term per line, `#` for comments.

## Why the permissions stay on

Wispr Flow keeps losing its permission to draw over other apps. Papote never
asks for that permission: the bubble is an accessibility overlay, drawn by the
accessibility service itself.

Android still turns accessibility services off after updates, crashes or OEM
battery cleanups. With `WRITE_SECURE_SETTINGS`, Papote turns itself back on
at boot, after an update, every 15 minutes and whenever the app is opened. It
is also exempt from battery optimisation, though OxygenOS still kills the
process now and then.

Android sometimes keeps the service listed as on while the bubble no longer
shows. Papote can't tell: open it and tap "Restart the bubble".

## Limits

- Personal use only: debug-signed, tested only on a OnePlus Nord 2
  (Android 13).
- The whole recording is sent when you stop, so the text only appears after
  you finish. A recording stops itself at 10 minutes.
- On near-silent recordings, the model sometimes invents text from the
  vocabulary or from the text already in the field.

## Licence

MIT, see [LICENSE](LICENSE).
