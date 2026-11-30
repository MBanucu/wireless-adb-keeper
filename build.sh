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
# MBanucu/termux-apkbuild, part of screenstream#7). The Termux RUN_COMMAND
# intent and result parsing come from the published termux-run-command /
# termux-result 0.1.0, vendored byte-for-byte under third_party/termux-libs so
# this build runs the same library code as Gradle without resolving anything.
# The Diag journal's read-only TerminalView comes from the published
# android-accessible-terminal 0.3.0 AAR, read from the byte-identical
# classes.jar pin under third_party/aat-libs for the same reason: this build has
# no Maven resolution, and a second hand-written log pane would be the copy the
# library exists to remove. This file keeps only what is this repository's:
# src/, Java 8, and the debug key.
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

# The bootstrap uses the same published Termux and AAT classes as Gradle, but
# reads them from pinned copies: no network, no Maven, no AAR manifest merge.
# Each VERSION names the release; SHA256SUMS and the matching *-libs-test.sh
# scripts prove the bytes.
termux_libs=$PWD/third_party/termux-libs
termux_version=$(cat "$termux_libs/VERSION")
termux_result=$termux_libs/termux-result-$termux_version.jar
termux_command=$termux_libs/termux-run-command-$termux_version-classes.jar
aat_libs=$PWD/third_party/aat-libs
aat_version=$(cat "$aat_libs/VERSION")
aat_classes=$aat_libs/android-accessible-terminal-$aat_version-classes.jar
for jar in "$termux_result" "$termux_command" "$aat_classes"; do
    if [ ! -f "$jar" ]; then
        echo "missing $jar; restore it from its VERSION file" >&2
        exit 1
    fi
done
if ! command -v jar >/dev/null 2>&1; then
    echo "missing jar; install openjdk-17 or run inside the JDK's bin" >&2
    exit 1
fi

# apkbuild 1.2.1 joins repeated --classpath entries with ':', which d8 8.6
# treats as one input file instead of two classpath entries. Unpack every pinned
# jar into one throwaway jar so javac and d8 each get a single path. The pinned
# files themselves are untouched.
vendor_work=$(mktemp -d "${TMPDIR:-/tmp}/vendor-libs.XXXXXX")
trap 'rm -rf "$vendor_work"' EXIT
vendor_unpack=$vendor_work/classes
vendor_bundle=$vendor_work/libs.jar
mkdir -p "$vendor_unpack"
( cd "$vendor_unpack" \
    && jar xf "$termux_result" \
    && jar xf "$termux_command" \
    && jar xf "$aat_classes" ) \
    || { echo "could not unpack the vendored jars" >&2; exit 1; }
( cd "$vendor_unpack" && jar cf "$vendor_bundle" . ) \
    || { echo "could not bundle the vendored jars" >&2; exit 1; }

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
        --classpath "$vendor_bundle" \
        --include "$vendor_bundle" \
        --release 8 \
        --out "$PWD/wifidebug.apk"

echo "== verifying =="
"$("$apkbuild" tool apksigner)" verify --verbose "$PWD/wifidebug.apk" | head -10
ls -lh "$PWD/wifidebug.apk"

echo "== bootstrap APK: $PWD/wifidebug.apk =="
echo "   feature set: Termux-backed, no pairing, no in-app autostart, no control surface, no dependency resolution (the Termux 0.1.0 and AAT 0.3.0 jars are vendored pins)"
echo "   canonical:   tools/termux-build.sh -> build-gradle/outputs/apk/debug/wireless-adb-keeper-debug.apk (adds pairing, blackview-autostart and android-control-surface)"
