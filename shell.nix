# Optional, for Nix users: JDK 17 and adb, then `nix-shell --run ./install.sh`.
{ pkgs ? import <nixpkgs> { config.allowUnfree = true; } }:
pkgs.mkShell {
  buildInputs = [ pkgs.temurin-bin-17 pkgs.android-tools ];
  shellHook = ''
    # Android Studio's default; set ANDROID_HOME (or sdk.dir in local.properties) to use another SDK.
    export ANDROID_HOME="''${ANDROID_HOME:-$HOME/Android/Sdk}"
    export ANDROID_SDK_ROOT="$ANDROID_HOME"
    export JAVA_HOME="${pkgs.temurin-bin-17}"
  '';
}
