# Android toolchain for the Linux demo host (scripts/demo/toi-demo.sh).
#
# Builds a patched Android SDK (platforms, build-tools, emulator, API 36 Google
# APIs x86_64 system image) and JDK 17 from nixpkgs, so the emulator and the
# Gradle build run on NixOS without an FHS environment. Building this file
# downloads Android SDK packages and therefore accepts the Android SDK license.
#
#   nix build --impure --file scripts/demo/android-sdk.nix --out-link <dir>
#
# Result: <dir>/android-sdk (ANDROID_HOME), <dir>/jdk (JAVA_HOME) and
# <dir>/xdotool (window layout under niri).
{
  nixpkgs ? (builtins.getFlake "nixpkgs").outPath,
}:
let
  pkgs = import nixpkgs {
    config = {
      allowUnfree = true;
      android_sdk.accept_license = true;
    };
  };

  common = {
    # 37.0.0 provides zipalign/apksigner; 36.0.0 matches CI.
    buildToolsVersions = [
      "36.0.0"
      "37.0.0"
    ];
    includeEmulator = true;
    includeNDK = false;
    includeCmake = false;
    includeSources = false;
  };

  # compileSdk 37 (Compose 1.12 artifacts), targetSdk 36.
  build = pkgs.androidenv.composeAndroidPackages (
    common
    // {
      platformVersions = [
        "36"
        "37.0"
      ];
    }
  );

  # androidenv fetches one image per listed platform; compose the image for
  # API 36 (the app's targetSdk) on its own so API 37 adds no second image.
  image = pkgs.androidenv.composeAndroidPackages (
    common
    // {
      platformVersions = [ "36" ];
      includeSystemImages = true;
      systemImageTypes = [ "google_apis" ];
      abiVersions = [ "x86_64" ];
    }
  );

  # The image composition comes first: its wrapped avdmanager pins
  # ANDROID_SDK_ROOT to its own root, which is the one holding the image.
  sdk = pkgs.symlinkJoin {
    name = "toi-demo-android-sdk";
    paths = [
      "${image.androidsdk}/libexec/android-sdk"
      "${build.androidsdk}/libexec/android-sdk"
    ];
  };
in
pkgs.linkFarm "toi-demo-android-toolchain" [
  {
    name = "android-sdk";
    path = sdk;
  }
  {
    name = "jdk";
    path = pkgs.jdk17.home;
  }
  # Hides the emulator's detached X11 toolbar windows when the demo windows
  # are laid out under niri (scripts/demo/arrange-windows.py).
  {
    name = "xdotool";
    path = pkgs.xdotool;
  }
]
