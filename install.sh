#!/usr/bin/env bash
# Builds Papote, installs it on the phone plugged in over adb (USB debugging
# on), copies the OpenAI API key from OPENAI_API_KEY into the app's private
# storage (never baked into the APK), and grants once what Android would
# otherwise make you grant by hand:
# - the microphone;
# - WRITE_SECURE_SETTINGS, so the app switches its accessibility service back
#   on by itself whenever Android turns it off;
# - the accessibility service itself, switched on here;
# - no battery optimisation, so OEM battery managers don't kill it.
# Rerun it after changing the code; the settings in the app survive.
set -euo pipefail
cd "$(dirname "$0")"

# sha256sum on Linux, shasum on macOS.
sha256() { if command -v sha256sum >/dev/null; then sha256sum; else shasum -a 256; fi; }

PKG=com.zorzi.papote
SERVICE="$PKG/$PKG.DictationService"
APK=app/build/outputs/apk/debug/app-debug.apk

# Needs a JDK 17+ and the Android SDK (sdk.dir in local.properties, or
# ANDROID_HOME). On Nix, shell.nix provides them: nix-shell --run ./install.sh
./gradlew assembleDebug --console=plain -q

adb wait-for-device
adb install -r "$APK"

# Through stdin, so the key shows up neither in the APK nor on a command line.
# run-as works because the APK is a debug build.
key="${OPENAI_API_KEY:-}"
if [ -n "$key" ]; then
  printf '%s' "$key" | adb exec-in "run-as $PKG sh -c 'mkdir -p files && cat > files/openai_key'"
  # exec-in returns once stdin is sent and cuts the remote command short: wait
  # for this key to land (same hash, not just same length), then make it
  # private in separate commands. printf is a builtin: no key in argv.
  want=$(printf '%s' "$key" | sha256 | cut -d' ' -f1)
  landed=
  for _ in $(seq 50); do
    got=$(adb shell "run-as $PKG sha256sum files/openai_key 2>/dev/null" | tr -d '\r' | cut -d' ' -f1) || true
    [ "$got" = "$want" ] && landed=1 && break
    sleep 0.1
  done
  if [ -z "$landed" ]; then
    echo "The API key did not reach the phone in time: rerun install.sh." >&2
    exit 1
  fi
  adb shell "run-as $PKG chmod 700 files"
  adb shell "run-as $PKG chmod 600 files/openai_key"
else
  echo "No OPENAI_API_KEY in the environment: paste a key in the app." >&2
fi
adb shell pm grant "$PKG" android.permission.RECORD_AUDIO
adb shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS
adb shell dumpsys deviceidle whitelist "+$PKG" >/dev/null
# Android 13+ "restricted settings" for sideloaded apps; harmless elsewhere.
adb shell appops set "$PKG" ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null || true

enabled=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
case "$enabled" in
  *"$PKG/"*) ;; # either form: short (.DictationService) or long
  "" | null) adb shell settings put secure enabled_accessibility_services "$SERVICE" ;;
  *) adb shell settings put secure enabled_accessibility_services "$enabled:$SERVICE" ;;
esac
adb shell settings put secure accessibility_enabled 1

adb shell am start -n "$PKG/.MainActivity" >/dev/null
echo "Papote installed and switched on."
