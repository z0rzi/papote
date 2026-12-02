# Papote

Personal Android dictation bubble; `README.md` covers what it does and how it is installed. Kotlin, no
tests: every change is verified on the phone.

## Build and install

- `./install.sh` builds, installs and sets everything up; rerun it after every change. With no JDK
  on the PATH, run it inside `shell.nix`: `nix-shell --run ./install.sh`. `install.sh` stays plain
  bash, usable without Nix. To only check that it compiles: `./gradlew assembleDebug --console=plain
  -q` (prints nothing on success), inside `nix-shell --run "…"` likewise.
- The API key stays out of the APK and out of git. `install.sh` writes it to the app's
  `files/openai_key` with `adb exec-in` + `run-as`, through stdin so it never appears on a command
  line. `exec-in` returns once stdin is sent and cuts the remote command short, so each follow-up
  (`chmod`) runs as its own `adb shell`.

## Driving the phone (tested on a OnePlus Nord 2, OxygenOS 13)

- Gestures: `adb shell input tap`, and `input motionevent DOWN/MOVE/UP x y` for holds and slides.
  Find bounds with `uiautomator dump`. Tap a text field only while the keyboard is down: with it up,
  the tap types a letter.
- Audio: generate speech with `espeak-ng -w out.wav "…"` and play it from the computer's speakers
  while recording. The phone hears it only when close to them; silence comes back as invented text
  (vocabulary terms, or the field's preceding text echoed).
- Animations: the tested phone has no `screenrecord`. Slow animations with
  `settings put global animator_duration_scale 10`, take rapid `screencap`s, and restore with
  `settings put global animator_duration_scale 1.0`; `settings delete` leaves the system at 10×.

## Gotchas behind the code

- OxygenOS animates every position change of an overlay window, so the bubble's windows set
  `PRIVATE_FLAG_NO_MOVE_ANIMATION` through reflection (`Bubble.noMoveAnimation`) and stay docked to
  their screen edge (gravity END/START, x = 0). Any new overlay window needs both, or it flicks when
  resized or moved. A window that never resizes may sit at a fixed x from its edge (the ⚙, centred
  above ✓).
- Text is typed through the service's input connection (`flagInputMethodEditor`, Android 13+),
  like a keyboard, never with `ACTION_SET_TEXT`: setting a field's text from outside bypasses the
  app and the keyboard. Keep saved its own copy without the dictation, Gboard kept typing at the
  old cursor, and Obsidian (a WebView, which reports the text its page draws) rewrote the whole
  note. Read the text around the cursor through the connection too (`getSurroundingText`).
- Compose apps report their host view as the input-focused node; the editable field is a focused
  descendant (`TextInserter.focusedFieldUnder`), used by the paste fallback.
- An exception escaping `DictationService` makes Android turn the service off: callbacks run inside
  `guarded`.
- When removing an overlay view, remove it before resetting its state (`hideGear`): a reset drawn
  before removal flashes on screen.
