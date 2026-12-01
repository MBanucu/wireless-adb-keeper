#!/usr/bin/env bash
# Exercise tests/emulator.sh with a fake adb and a fake device runner. No
# emulator, no adb device and no Gradle: the point is the wrapper's fail-closed
# contract - no emulator is exit 3, a failed install is non-zero, the
# deterministic subset is the one the workflow runs, and a pending state
# snapshot is restored before the wrapper exits.
#
#   bash tools/emulator-tooling-test.sh
#
# Wired into `./gradlew probeEmulatorTooling` and therefore probeScripts, so CI
# verifies it on Ubuntu without an AVD.
set -u

ROOT=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd) || exit 1
WORK=$(mktemp -d "${TMPDIR:-/tmp}/emulator-tooling.XXXXXX") || exit 1
trap 'rm -rf "$WORK"' EXIT

BIN=$WORK/bin
STATE=$WORK/state
DEVSTATE=$WORK/emulator-state
OUT=$WORK/out
mkdir -p "$BIN" "$STATE"

failures=0
check() {
    local what=$1 ok=$2
    if [ "$ok" = 1 ]; then
        echo "ok   $what"
    else
        echo "FAIL $what"
        failures=$((failures + 1))
    fi
}

syntax() {
    local script=$1
    if bash -n "$ROOT/$script" 2>/dev/null; then
        check "bash -n $script" 1
    else
        check "bash -n $script" 0
    fi
}

syntax tests/emulator.sh
syntax tools/emulator-tooling-test.sh
syntax .github/scripts/emulator-e2e.sh

workflow=$ROOT/.github/workflows/emulator-e2e.yml
if [ -f "$workflow" ] \
        && grep -qF 'bash .github/scripts/emulator-e2e.sh' "$workflow"; then
    check "the workflow runs the emulator CI script" 1
else
    check "the workflow runs the emulator CI script" 0
fi

cat > "$BIN/adb" <<'FAKE_ADB'
#!/bin/sh
set -u
state=${FAKE_STATE:?}
printf '%s\n' "$*" >> "$state/calls.log"
if [ "${1:-}" = "-s" ]; then
    serial=${2:-}
    shift 2
else
    serial=
fi
cmd=${1:-}

case $cmd in
    devices)
        printf 'List of devices attached\n'
        [ -f "$state/devices" ] && cat "$state/devices"
        ;;
    get-state) printf 'device\n' ;;
    install)
        if [ "${FAKE_INSTALL_FAIL:-0}" = 1 ]; then
            printf 'Performing Streamed Install\n'
            printf 'adb: failed to install %s: Failure [INSTALL_FAILED_INVALID_APK]\n' \
                "${3:-the.apk}" >&2
            exit 1
        fi
        printf 'Performing Streamed Install\nSuccess\n'
        ;;
    reverse)
        case " $* " in
            *" --remove "*) rm -f "$state/reverse-5555" ;;
            *) : > "$state/reverse-5555"; printf '5555\n' ;;
        esac
        ;;
    shell)
        shift
        case "$*" in
            "pm path "*) printf 'package:/data/app/fake/base.apk\n' ;;
            "pm grant "*) ;;
            "am start-foreground-service "*) ;;
            "content call "*)
                printf 'Result: Bundle[{code=0, data=service=running\n'
                printf 'pinned_port=listening on 5555}]\n'
                ;;
            *"nc 127.0.0.1 5555"*)
                # A listener exists after our reverse, or when the case models
                # an AVD whose adbd already owns the guest port.
                if [ "${FAKE_GUEST_5555:-0}" = 1 ] || [ -f "$state/reverse-5555" ]; then
                    exit 0
                fi
                exit 1
                ;;
            *"/proc/net/tcp"*)
                if [ "${FAKE_GUEST_5555:-0}" = 1 ] || [ -f "$state/reverse-5555" ]; then
                    printf '  sl  local_address rem_address st\n'
                    printf '   0: 0100007F:15B3 00000000:0000 0A fake-listener\n'
                fi
                ;;
        esac
        ;;
esac
exit 0
FAKE_ADB
chmod +x "$BIN/adb"

# The real runner owns the snapshot/restore contract. This fake stands in for
# it only to prove the wrapper notices a remaining snapshot and calls the
# restore path; tests for the restore itself are in device-tooling-test.sh.
cat > "$BIN/runner" <<'FAKE_RUNNER'
#!/bin/sh
set -u
state=${FAKE_STATE:?}
printf '%s\n' "$*" >> "$state/runner.log"
case " $* " in
    *" --restore "*)
        printf 'restore: fake device runner restored the snapshot\n'
        [ "${FAKE_RESTORE_FAIL:-0}" = 1 ] && exit 1
        rm -rf "${DEVICE_STATE:?}"
        exit 0
        ;;
esac
mkdir -p "$DEVICE_STATE"
printf 'ready\n' > "$DEVICE_STATE/ready"
printf 'zz-test-fake\n' > "$DEVICE_STATE/temp-ssids"
exit "${FAKE_RUN_CODE:-0}"
FAKE_RUNNER
chmod +x "$BIN/runner"

touch "$WORK/app-debug.apk"

reset() {
    rm -rf "$STATE" "$DEVSTATE"
    mkdir -p "$STATE"
    : > "$STATE/calls.log"
    : > "$STATE/runner.log"
    : > "$STATE/devices"
    printf 'emulator-5554\tdevice\n' > "$STATE/devices"
}

# GNU timeout is not on a stock macOS. The fakes answer immediately, so a
# missing timeout is not a reason to skip the check; it only bounds a real hang.
with_timeout() {
    if command -v timeout >/dev/null 2>&1; then
        timeout 30 "$@"
    else
        "$@"
    fi
}

code=0
# run_case <name> <want> [env...] -- [emulator.sh arguments...]
run_case() {
    local name=$1 want=$2
    shift 2
    local -a envs=()
    while [ "${1:-}" != "--" ]; do
        envs+=("$1")
        shift
    done
    shift
    : > "$OUT"
    code=0
    ( cd "$WORK" && with_timeout env PATH="$BIN:$PATH" FAKE_STATE="$STATE" \
        ADB="$BIN/adb" EMULATOR_STATE="$DEVSTATE" \
        EMULATOR_DEVICE_RUNNER="$BIN/runner" \
        "${envs[@]}" bash "$ROOT/tests/emulator.sh" "$@" ) \
        > "$OUT" 2>&1 || code=$?
    if [ "$code" -eq "$want" ]; then
        check "$name: exit $code" 1
    else
        check "$name: expected exit $want, got $code" 0
        sed 's/^/     | /' "$OUT" | head -n 60
    fi
}

saw() {
    local what=$1 text=$2
    if grep -qF -- "$text" "$OUT"; then
        check "$what" 1
    else
        check "$what" 0
        sed 's/^/     | /' "$OUT" | head -n 40
    fi
}

logged() {
    local file=$1 what=$2 pattern=$3
    if grep -qE -- "$pattern" "$file" 2>/dev/null; then
        check "$what" 1
    else
        check "$what" 0
        sed 's/^/     | /' "$file" 2>/dev/null | tail -n 20
    fi
}

# 1. --help needs no adb and runs no install.
reset
run_case "help needs no device" 0 -- --help
saw "help prints the usage" "deterministic device suites"

# 2. No emulator is exit 3, never a pass, and nothing is installed.
reset
: > "$STATE/devices"
run_case "no emulator is blocked" 3 -- --apk "$WORK/app-debug.apk"
saw "no emulator says why" "no emulator"
saw "no emulator says no suite ran" "no suite ran"
if grep -q ' install ' "$STATE/calls.log" 2>/dev/null; then
    check "no emulator did not install" 0
else
    check "no emulator did not install" 1
fi
if [ -s "$STATE/runner.log" ]; then
    check "no emulator ran no suite" 0
else
    check "no emulator ran no suite" 1
fi

# 3. A physical phone is not an emulator target.
reset
printf 'R58M12345AB\tdevice\n' > "$STATE/devices"
run_case "a physical phone is blocked" 3 -- --apk "$WORK/app-debug.apk"
saw "a physical phone names the missing emulator" "no online emulator-* serial"

# 4. Two online emulators are ambiguous, not a guess.
reset
printf 'emulator-5554\tdevice\nemulator-5556\tdevice\n' > "$STATE/devices"
run_case "two emulators are ambiguous" 3 -- --apk "$WORK/app-debug.apk"
saw "the ambiguity is named" "more than one online emulator"

# 5. An explicit serial must still be an emulator and be online.
reset
run_case "a non-emulator serial is refused" 3 \
    -- --apk "$WORK/app-debug.apk" --serial R58M12345AB
saw "the non-emulator serial is named" "is not an emulator-* serial"

reset
printf 'emulator-5554\toffline\n' > "$STATE/devices"
run_case "an offline emulator is blocked" 3 \
    -- --apk "$WORK/app-debug.apk" --serial emulator-5554
saw "an offline emulator is not attached" "is not attached and online"

# 6. A missing APK fails before any install or suite.
reset
run_case "a missing APK fails" 1 -- --apk "$WORK/no-such.apk"
saw "the missing APK is named" "no debug APK"
if grep -q ' install ' "$STATE/calls.log" 2>/dev/null; then
    check "a missing APK did not install" 0
else
    check "a missing APK did not install" 1
fi

# 7. A failed install is non-zero and runs no suite.
reset
run_case "a failed install is non-zero" 1 \
    FAKE_INSTALL_FAIL=1 -- --apk "$WORK/app-debug.apk"
saw "the install failure is named" "the debug APK was not installed"
if [ -s "$STATE/runner.log" ]; then
    check "a failed install ran no suite" 0
else
    check "a failed install ran no suite" 1
fi

# 8. The happy path installs, exposes 5555, runs the deterministic subset,
#    restores the state the fake runner left, and cleans up the reverse.
reset
run_case "the deterministic subset runs" 0 -- --apk "$WORK/app-debug.apk"
saw "the APK was installed" "installing"
saw "5555 is exposed" "adb reverse"
logged "$STATE/calls.log" "the reverse avoids the emulator's host port" \
    '^-s emulator-5554 reverse tcp:5555 tcp:15555$'
saw "the suite runner ran" "restore: fake device runner restored the snapshot"
logged "$STATE/calls.log" "adb install ran" \
    '^-s emulator-5554 install -r '
logged "$STATE/calls.log" "the reverse was removed" \
    '^-s emulator-5554 reverse --remove tcp:5555'
logged "$STATE/runner.log" "the runner got --no-record" \
    '^--serial emulator-5554 --no-record --only status,diag,redaction,recovery,errors'
logged "$STATE/runner.log" "the runner was asked to restore" \
    '^--serial emulator-5554 --restore'
if grep -q 'cap' "$STATE/runner.log" 2>/dev/null; then
    check "cap is not in the default subset" 0
else
    check "cap is not in the default subset" 1
fi
if [ -e "$DEVSTATE/ready" ]; then
    check "a clean run removed the snapshot" 0
else
    check "a clean run removed the snapshot" 1
fi

# 8b. The API 35 image's adbd already owns the guest's 5555. That is the
#     independent listener the suites assert, so the wrapper reuses it and does
#     not try to bind a reverse of the same port (which fails on the AVD).
reset
run_case "an existing guest listener is reused" 0 \
    FAKE_GUEST_5555=1 -- --apk "$WORK/app-debug.apk"
saw "the existing listener is named" "already listens in the guest"
if grep -qE '^-s emulator-5554 reverse tcp:5555 tcp:15555$' "$STATE/calls.log"; then
    check "no reverse was added over the existing listener" 0
else
    check "no reverse was added over the existing listener" 1
fi
logged "$STATE/runner.log" "the reused-listener run still ran the suites" \
    '^--serial emulator-5554 --no-record --only status,diag,redaction,recovery,errors'

# 9. --slow adds cap and only cap.
reset
run_case "--slow adds cap" 0 -- --apk "$WORK/app-debug.apk" --slow
logged "$STATE/runner.log" "--slow ran the cap suite" \
    '^--serial emulator-5554 --no-record --only status,diag,redaction,recovery,errors,cap'

# 10. --quiet reaches the device runner.
reset
run_case "--quiet is passed through" 0 -- --apk "$WORK/app-debug.apk" --quiet
logged "$STATE/runner.log" "--quiet reached the runner" \
    '^--serial emulator-5554 --no-record --only .* --quiet'

# 11. A failing suite still restores; the wrapper keeps the non-zero code.
reset
run_case "a failed suite restores and fails" 1 \
    FAKE_RUN_CODE=1 -- --apk "$WORK/app-debug.apk"
if grep -q '^--serial emulator-5554 --restore' "$STATE/runner.log" 2>/dev/null; then
    check "a failed suite still asked for a restore" 1
else
    check "a failed suite still asked for a restore" 0
    sed 's/^/     | /' "$STATE/runner.log" | tail -n 20
fi

# 12. A failed restore is a failed run and keeps the snapshot for --restore.
reset
run_case "a failed restore is non-zero" 1 \
    FAKE_RUN_CODE=1 FAKE_RESTORE_FAIL=1 -- --apk "$WORK/app-debug.apk"
saw "the failed restore is named" "the emulator state was not restored"
saw "the kept snapshot is named" "snapshot kept in"
if [ -e "$DEVSTATE/ready" ]; then
    check "a failed restore kept the snapshot" 1
else
    check "a failed restore kept the snapshot" 0
fi

# 13. A missing adb is blocked with the same exit 3.
reset
run_case "no adb is blocked" 3 ADB=adb-does-not-exist -- --apk "$WORK/app-debug.apk"
saw "no adb is named" "is not on PATH"

# 14. An unknown option is a usage error.
reset
run_case "an unknown option is usage" 2 -- --wifi
saw "the unknown option is named" "unknown option"

echo "$failures failure(s)" >&2
[ "$failures" -eq 0 ]
