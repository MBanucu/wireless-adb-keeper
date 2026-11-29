#!/usr/bin/env bash
# build.sh -- the dependency-free bootstrap build.
#
# This is the on-phone path: no Gradle, no network and no src-pairing,
# src-autostart or src-control. It produces wifidebug.apk, which keeps the
# Termux-backed feature set and has no libadb-android, no pairing screen, no
# in-app DokeOS autostart grant and no control library. (Pre-0.2.0 builds
# carried the local autostart walker in src/; #113 moved it to
# io.github.mbanucu:blackview-autostart, which this build cannot resolve. Use
# the pinned CLI from that release instead. #68 moved the uid gate, control
# token and --extra parser to io.github.mbanucu:android-control-surface; the
# provider and receiver stay declared and answer an explicit not-built error.)
#
# The aapt2/javac/d8/package/sign pipeline is third_party/termux-apkbuild,
# vendored verbatim and pinned by its VERSION (the shared tool from
# MBanucu/termux-apkbuild, part of screenstream#7). This file keeps only what is
# this repository's: src/, Java 8, and the debug key.
#
# Gradle is the canonical, feature-complete build (src-pairing + libadb,
# src-autostart + blackview-autostart, src-control + android-control-surface):
#
#     tools/termux-build.sh
#     # -> build-gradle/outputs/apk/debug/wireless-adb-keeper-debug.apk
#
# The two APKs are signed with different keys, so one cannot update the other.
# docs/termux-build.md records the contract.
set -euo pipefail
cd "$(dirname "$0")"

apkbuild=$PWD/third_party/termux-apkbuild/bin/apkbuild
if [ ! -x "$apkbuild" ]; then
    echo "missing $apkbuild; restore it from third_party/termux-apkbuild/VERSION" >&2
    exit 1
fi
echo "== $("$apkbuild" version) =="

# Provisioning, not build: the tool signs with this keystore. Its path, alias and
# the conventional debug password go through the KEYSTORE* variables.
if [ ! -f debug.keystore ]; then
    if ! command -v keytool >/dev/null 2>&1; then
        echo "missing keytool; install openjdk-17 to create debug.keystore" >&2
        exit 1
    fi
    echo "== creating signing key =="
    keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US"
fi

# No --min-sdk: the tool reads android:minSdkVersion from the manifest, the same
# file aapt2 links, so a minSdk bump cannot leave the dex behind.
echo "== building =="
KEYSTORE=$PWD/debug.keystore KEYSTORE_PASSWORD=android \
    KEY_ALIAS=androiddebugkey KEY_PASSWORD=android \
    "$apkbuild" apk \
        --manifest "$PWD/AndroidManifest.xml" \
        --sources "$PWD/src" \
        --release 8 \
        --out "$PWD/wifidebug.apk"

echo "== verifying =="
"$("$apkbuild" tool apksigner)" verify --verbose "$PWD/wifidebug.apk" | head -10
ls -lh "$PWD/wifidebug.apk"

echo "== bootstrap APK: $PWD/wifidebug.apk =="
echo "   feature set: Termux-backed, no pairing, no in-app autostart, no control surface, no Gradle dependency"
echo "   canonical:   tools/termux-build.sh -> build-gradle/outputs/apk/debug/wireless-adb-keeper-debug.apk (adds pairing, blackview-autostart and android-control-surface)"
