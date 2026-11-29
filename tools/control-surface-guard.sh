#!/usr/bin/env bash
# Fails if a second control-surface implementation appears in the sources.
#
# The uid gate, the constant-time token, the reply grammar and the
# content-call extras parser belong to io.github.mbanucu:android-control-surface
# 0.4.0. The app keeps only its method switch, its log lines and its token-store
# path (src-control/ControlSurfaceImpl.java). A copied token class, a local
# MessageDigest.isEqual, a SecureRandom/hex codec or a local --extra parser is
# the migration growing back, so this check is device-free and wired into
# tools/result-contract.sh and therefore `./gradlew probe`.
#
#   bash tools/control-surface-guard.sh
set -uo pipefail

ROOT=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd) || exit 1
failures=0

ok() {
    printf 'ok   %s\n' "$1"
}

bad() {
    printf 'FAIL %s: %s\n' "$1" "$2"
    failures=$((failures + 1))
}

matches() {
    grep -RInE -- "$1" "$ROOT/src" "$ROOT/src-control" 2>/dev/null || true
}

# 1. No local token implementation: the class file and its mint/verify helpers.
token_file=$(find "$ROOT/src" "$ROOT/src-control" -name 'ControlToken.java' -print 2>/dev/null || true)
if [ -z "$token_file" ]; then
    ok "no local ControlToken.java"
else
    bad "no local ControlToken.java" "$token_file"
fi

token_code=$(matches 'class[[:space:]]+ControlToken|MessageDigest\.isEqual|decodeHex\(|toHex\(')
if [ -z "$token_code" ]; then
    ok "no local token verification or hex codec"
else
    bad "no local token verification or hex codec" "$token_code"
fi

# 2. No local uid allowlist. Binder.getCallingUid() is the provider's input to
#    the library gate, not a comparison, so it is deliberately allowed.
gate=$(matches 'UID_ROOT|UID_SYSTEM|UID_SHELL|class[[:space:]]+UidGate|uid[[:space:]]*==[[:space:]]*(0|1000|2000)[^0-9]')
if [ -z "$gate" ]; then
    ok "no local uid allowlist"
else
    bad "no local uid allowlist" "$gate"
fi

# 3. No local content-call extras parser.
extras=$(matches '\-\-extra|parseExtras|Extra\.parse|name:type:value')
if [ -z "$extras" ]; then
    ok "no local --extra parser"
else
    bad "no local --extra parser" "$extras"
fi

# 4. The library is what the Gradle-only dispatch actually uses.
for needle in 'ControlSurface.builder' 'ControlToken.atFile' 'UidGate.defaults'; do
    if grep -RInF -- "$needle" "$ROOT/src-control" >/dev/null 2>&1; then
        ok "src-control uses $needle"
    else
        bad "src-control uses $needle" "not found under $ROOT/src-control"
    fi
done

# 5. The always-compiled entry points stay a reflective seam, so build.sh can
#    compile src/ without the AAR and answer honestly.
if grep -q 'Class.forName' "$ROOT/src/io/github/mbanucu/wirelessadbkeeper/ControlSurfaceBridge.java" \
    && grep -q 'is not built into this APK' \
        "$ROOT/src/io/github/mbanucu/wirelessadbkeeper/ControlSurfaceBridge.java"; then
    ok "bootstrap control surface is an explicit not-built seam"
else
    bad "bootstrap control surface is an explicit not-built seam" \
        "ControlSurfaceBridge is missing its reflective loader or not-built reply"
fi

if [ "$failures" -ne 0 ]; then
    printf '%s control-surface guard failure(s)\n' "$failures" >&2
    exit 1
fi
printf 'control-surface guard: one implementation (android-control-surface 0.4.0)\n'
