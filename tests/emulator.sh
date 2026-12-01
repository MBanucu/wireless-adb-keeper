#!/usr/bin/env bash
# L3a: run the deterministic device suites on a hosted Android emulator.
#
# This is a thin door in front of tests/device.sh, not a second harness. It
# selects an attached `emulator-*` serial, installs the debuggable Gradle APK,
# starts the monitor, exposes the port the deterministic suites expect, and
# then runs the same runner with the same snapshot/restore contract:
#
#   bash tests/emulator.sh --apk build-gradle/outputs/apk/debug/*-debug.apk
#   bash tests/emulator.sh --apk ... --slow   # add cap.sh (210 mode changes)
#
# The default set is status, diag, redaction, recovery and errors. `cap` is
# slow and stays behind --slow. The wireless, mDNS, pairing and vendor checks
# are L3b and run only in tests/device.sh against the phone.
#
# A hosted AVD has no Termux and no paired adb key, so it cannot pin 5555 the
# way the phone does. The suites only need an independent listener on 5555: the
# API 35 image's adbd already listens there inside the guest, and when it does
# the wrapper reuses it. On an image where the guest port is free, the wrapper
# exposes it with `adb reverse tcp:5555 tcp:15555` instead; the host side cannot
# be 5555 because the emulator's adb transport already owns that port on the
# runner. The pin path itself remains L3b.
#
# Exit codes follow tests/device.sh: 0 all selected checks passed; 1 install,
# setup or a suite/restore failed; 2 usage; 3 blocked (no adb, no emulator, an
# ambiguous target, or a selected suite skipped itself). A missing emulator is
# 3 and is never a pass.
#
# The runner is tests/device.sh by default. EMULATOR_DEVICE_RUNNER exists so
# tools/emulator-tooling-test.sh can exercise this wrapper's fail-closed paths
# with a fake runner and fake adb; it is not another way to run the suites.
set -u

here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd) || exit 1
root=$(CDPATH='' cd -- "$here/.." && pwd) || exit 1

adb=${ADB:-adb}
runner=${EMULATOR_DEVICE_RUNNER:-$here/device.sh}
apk=${EMULATOR_APK:-}
serial=${EMULATOR_SERIAL:-}
state=${EMULATOR_STATE:-$root/tests/out/emulator-state}
pkg=${EMULATOR_PACKAGE:-io.github.mbanucu.wirelessadbkeeper}
reverse_port=5555
# The guest keeps 5555 because that is the port the app and suites assert. The
# host side must avoid 5555: emulator-5554's adb transport listens there.
reverse_host_port=15555
slow=0
quiet=0
reverse_set=0

usage() {
    cat <<'USAGE'
Run the deterministic device suites on an attached Android emulator.

  bash tests/emulator.sh --apk PATH          # status, diag, redaction, recovery, errors
  bash tests/emulator.sh --apk PATH --slow   # add cap (210 mode changes)
  bash tests/emulator.sh --apk PATH --serial emulator-5554
  bash tests/emulator.sh --apk PATH --quiet

The APK must be the debuggable Gradle build: the suites read the journal and
prefs with run-as. The serial must match emulator-*; no emulator is exit 3,
never a pass. The script installs the APK, runs tests/device.sh with the same
snapshot/restore trap, and deletes any zz-test profile it leaves behind.
tests/device.sh still needs phone-prepare from phone-tools and a PHONE_PIN (or
PHONE_SECRETS); the AVD itself has no secure keyguard, so the dummy PIN is not
typed while the keyguard is already dismissed.

The default state directory is tests/out/emulator-state, separate from a
phone run's tests/out/device-state. On the way out the wrapper calls
tests/device.sh --restore for a snapshot a killed run left behind, then removes
the adb-reverse port. A restore failure is a failed run, not a note.

Exit codes: 0 every selected check passed; 1 install, setup, a suite or the
restore failed; 2 usage; 3 blocked (no adb, no emulator, an ambiguous target,
or a selected suite skipped itself).
USAGE
    exit "${1:-0}"
}

while [ "$#" -gt 0 ]; do
    case $1 in
        --apk)
            [ "$#" -ge 2 ] || { echo "--apk needs a path" >&2; exit 2; }
            apk=$2
            shift 2
            ;;
        --apk=*)
            apk=${1#*=}
            shift
            ;;
        --serial)
            [ "$#" -ge 2 ] || { echo "--serial needs a value" >&2; exit 2; }
            serial=$2
            shift 2
            ;;
        --serial=*)
            serial=${1#*=}
            shift
            ;;
        --slow)
            slow=1
            shift
            ;;
        --quiet)
            quiet=1
            shift
            ;;
        -h|--help|help)
            usage 0
            ;;
        *)
            echo "unknown option: $1" >&2
            usage 2
            ;;
    esac
done

if ! command -v "$adb" >/dev/null 2>&1; then
    echo "skip: no emulator: '$adb' is not on PATH; no suite ran" >&2
    exit 3
fi

# Device selection is deliberately strict: exactly one attached serial of the
# shape `emulator-*`, or the serial named on the command line. A physical phone
# in the list is not a substitute, and two emulators are not guessed between.
devices_out=$("$adb" devices 2>&1) || {
    echo "skip: no emulator: adb devices failed: $devices_out" >&2
    exit 3
}
list=$(printf '%s\n' "$devices_out" | tr -d '\r' \
    | awk '/^List of devices attached$/ { seen = 1; next } seen')

emulator_serials() {
    printf '%s\n' "$list" \
        | awk '$2 == "device" && $1 ~ /^emulator-[0-9]+$/ { print $1 }'
}

if [ -n "$serial" ]; then
    case $serial in
        emulator-*) ;;
        *)
            echo "skip: no emulator: '$serial' is not an emulator-* serial" >&2
            exit 3
            ;;
    esac
    if ! printf '%s\n' "$list" | awk -v s="$serial" '$1 == s && $2 == "device" { found = 1 } END { exit(found ? 0 : 1) }'; then
        echo "skip: no emulator: '$serial' is not attached and online" >&2
        printf '%s\n' "$devices_out" | sed 's/^/  /' >&2
        exit 3
    fi
else
    matches=$(emulator_serials)
    count=$(printf '%s\n' "$matches" | grep -c . || true)
    if [ "$count" -eq 0 ]; then
        echo "skip: no emulator: adb lists no online emulator-* serial; no suite ran" >&2
        printf '%s\n' "$devices_out" | sed 's/^/  /' >&2
        exit 3
    fi
    if [ "$count" -gt 1 ]; then
        echo "skip: more than one online emulator; pass --serial" >&2
        printf '%s\n' "$matches" | sed 's/^/  /' >&2
        exit 3
    fi
    serial=$matches
fi

adb_state=$("$adb" -s "$serial" get-state 2>&1 | tr -d '\r' | tail -n 1) || true
if [ "$adb_state" != device ]; then
    echo "skip: no emulator: adb get-state for $serial returned '${adb_state:-no output}'" >&2
    exit 3
fi

if [ -z "$apk" ]; then
    candidate=$root/build-gradle/outputs/apk/debug/wireless-adb-keeper-debug.apk
    if [ -f "$candidate" ]; then
        apk=$candidate
    else
        set -- "$root"/build-gradle/outputs/apk/debug/*.apk
        if [ "$#" -eq 1 ] && [ -f "$1" ]; then
            apk=$1
        fi
    fi
fi
if [ -z "$apk" ] || [ ! -f "$apk" ]; then
    echo "cannot install: no debug APK at '${apk:-build-gradle/outputs/apk/debug/}'" >&2
    exit 1
fi
if [ ! -f "$runner" ]; then
    echo "cannot run: no device runner at $runner" >&2
    exit 1
fi

# This is the emulator's own state directory, never a phone run's. Keeping it
# fixed (rather than per-run) is what lets the next run repair a killed one.
export DEVICE_STATE=$state
export DEVICE_STATE_DIR=$state

cleanup() {
    local code=$?
    trap - EXIT INT TERM
    if [ -f "$DEVICE_STATE/ready" ]; then
        printf 'emulator: restoring the state a killed or failed run left behind\n' >&2
        if bash "$runner" --serial "$serial" --restore; then
            printf 'emulator: restore complete; temp profiles are gone\n'
        else
            printf 'FAIL the emulator state was not restored; snapshot kept in %s\n' \
                "$DEVICE_STATE" >&2
            code=1
        fi
    fi
    if [ -f "$DEVICE_STATE/ready" ]; then
        printf 'FAIL the emulator still has a pending state snapshot in %s\n' \
            "$DEVICE_STATE" >&2
        code=1
    fi
    if [ "$reverse_set" = 1 ]; then
        "$adb" -s "$serial" reverse --remove "tcp:$reverse_port" >/dev/null 2>&1 \
            || printf 'emulator: could not remove the adb-reverse port %s (the AVD is disposable)\n' \
                "$reverse_port" >&2
    fi
    exit "$code"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

install_apk() {
    local out rc
    printf 'emulator: installing %s on %s\n' "$apk" "$serial"
    out=$("$adb" -s "$serial" install -r "$apk" 2>&1)
    rc=$?
    printf '%s\n' "$out"
    if [ "$rc" -ne 0 ] || ! printf '%s\n' "$out" | grep -q 'Success'; then
        echo "FAIL the debug APK was not installed (adb install exit $rc)" >&2
        return 1
    fi
    if ! "$adb" -s "$serial" shell pm path "$pkg" 2>/dev/null | grep -q '^package:'; then
        echo "FAIL $pkg is not installed after adb install" >&2
        return 1
    fi
    return 0
}

# The suites snapshot and restore permissions. These grants only make the
# installed app usable in the same way scripts/install.sh does on a phone. A
# grant that fails is a setup failure: the app would not be the build the
# suites think they are testing.
grant_usable_permissions() {
    local perm out
    for perm in \
        android.permission.WRITE_SECURE_SETTINGS \
        android.permission.ACCESS_FINE_LOCATION \
        android.permission.POST_NOTIFICATIONS \
        ; do
        if out=$("$adb" -s "$serial" shell pm grant "$pkg" "$perm" 2>&1); then
            printf 'emulator: granted %s\n' "$perm"
        else
            printf 'FAIL could not grant %s: %s\n' "$perm" "$out" >&2
            return 1
        fi
    done
    return 0
}

# status.sh and recovery.sh assert an independent listener on 5555. A hosted
# AVD has neither Termux nor the phone's paired key, so the wrapper only needs
# some listener there, not the app's pin: the image's adbd usually owns 5555
# already, and adb reverse is the fallback when it does not. L3b still owns the
# real pin path.
listening() {
    local net
    net=$("$adb" -s "$serial" shell \
        'cat /proc/net/tcp /proc/net/tcp6 2>/dev/null' 2>/dev/null || true)
    if [ -n "$net" ] && printf '%s\n' "$net" | grep -q ':15B3 '; then
        printf '%s\n' "$net" \
            | awk '$2 ~ /:15B3$/ && $4 == "0A" { found = 1 } END { exit(found ? 0 : 1) }'
        return
    fi
    # Some builds restrict /proc/net. The app's own check is just a TCP
    # connect, so use the same shape as a fallback instead of failing an
    # otherwise usable AVD.
    "$adb" -s "$serial" shell "timeout 2 nc 127.0.0.1 $reverse_port </dev/null" \
        >/dev/null 2>&1
}

diagnose_port_owner() {
    local out
    printf 'emulator: guest port %s before reverse:\n' "$reverse_port" >&2
    out=$("$adb" -s "$serial" shell \
        'getprop service.adb.tcp.port; getprop persist.adb.tcp.port; \
         grep -i ":15B3 " /proc/net/tcp /proc/net/tcp6 2>/dev/null; \
         ss -ltn 2>/dev/null | grep -i ":5555 "' 2>&1 || true)
    printf '%s\n' "$out" | sed 's/^/emulator:   /' >&2
}

prepare_port() {
    local out i
    diagnose_port_owner
    # A killed wrapper may have left its reverse in place. Removing the mapping
    # is idempotent and does not touch a listener the image owns, so do it
    # before deciding which kind of listener this run has.
    "$adb" -s "$serial" reverse --remove "tcp:$reverse_port" >/dev/null 2>&1 || true
    if listening; then
        # The API 35 image's adbd listens on the guest's 5555. That is the same
        # independent listener the suites assert, and a pin of the same port
        # would fail on top of it.
        printf 'emulator: 127.0.0.1:%s already listens in the guest (the AVD adbd); no reverse added\n' \
            "$reverse_port"
        return 0
    fi
    if ! out=$("$adb" -s "$serial" reverse \
            "tcp:$reverse_port" "tcp:$reverse_host_port" 2>&1); then
        echo "cannot run: adb reverse tcp:$reverse_port to host tcp:$reverse_host_port failed: $out" >&2
        diagnose_port_owner
        return 1
    fi
    reverse_set=1
    i=0
    while [ "$i" -lt 20 ]; do
        if listening; then
            printf 'emulator: 127.0.0.1:%s is exposed inside the guest (adb reverse; the pin path is L3b)\n' \
                "$reverse_port"
            return 0
        fi
        i=$((i + 1))
        sleep 1
    done
    echo "cannot run: adb reverse did not produce a listener on 127.0.0.1:$reverse_port" >&2
    return 1
}

# phone-tools' unlock reads the keyguard state from the SystemUI service dump.
# An AVD that does not expose the field it looks for reports "unknown" and
# phone-prepare refuses to claim the device. Print what the dump says before
# the runner turns that into an exit code, so the next red run is diagnosable
# without a local emulator.
diagnose_keyguard() {
    local out
    out=$("$adb" -s "$serial" shell \
        'dumpsys activity service com.android.systemui 2>&1 \
            | grep -iE "keyguard|bouncer|lockout|showing" | head -40' 2>&1 || true)
    if [ -n "$out" ]; then
        printf 'emulator: SystemUI keyguard lines:\n%s\n' "$out" \
            | sed 's/^/emulator:   /'
    else
        printf 'emulator: the SystemUI service dump has no keyguard/bouncer/showing lines\n'
        "$adb" -s "$serial" shell \
            'dumpsys activity service com.android.systemui 2>&1 | head -5' \
            2>&1 | sed 's/^/emulator:   /' || true
    fi
}

# A fresh install has no monitor running. The suites assume the app is already
# up (as it is on the phone), and the monitor's first pin tick is 8 s after the
# service starts. Start it explicitly and wait until the app itself reports the
# reverse listener, not merely until the process exists.
start_app() {
    local out i
    # The AVD boots to a swipe keyguard. Dismissing it is best effort here so
    # the service starts with the user unlocked; tests/device.sh repeats the
    # unlock through phone-prepare.
    "$adb" -s "$serial" shell wm dismiss-keyguard >/dev/null 2>&1 || true
    if ! out=$("$adb" -s "$serial" shell am start-foreground-service \
            -n "$pkg/.MonitorService" 2>&1); then
        echo "FAIL the monitor service did not start: $out" >&2
        return 1
    fi
    i=0
    while [ "$i" -lt 30 ]; do
        out=$("$adb" -s "$serial" shell content call \
            --uri "content://$pkg.control" --method status 2>&1 || true)
        case $out in
            *service=running*) break ;;
        esac
        i=$((i + 1))
        sleep 1
    done
    if [ "$i" -ge 30 ]; then
        echo "FAIL the monitor service did not report running within 30s" >&2
        return 1
    fi
    printf 'emulator: the monitor service is running\n'
    i=0
    while [ "$i" -lt 30 ]; do
        case $out in
            *"pinned_port=listening on 5555"*)
                printf 'emulator: the app sees 5555 (the reverse listener)\n'
                return 0
                ;;
        esac
        out=$("$adb" -s "$serial" shell content call \
            --uri "content://$pkg.control" --method status 2>&1 || true)
        i=$((i + 1))
        sleep 1
    done
    echo "FAIL the app did not report a listener on 5555 within 30s" >&2
    return 1
}

install_apk || exit 1
grant_usable_permissions || exit 1
prepare_port || exit 1
start_app || exit 1
diagnose_keyguard

suites=status,diag,redaction,recovery,errors
[ "$slow" = 1 ] && suites=$suites,cap

printf 'emulator: %s (%s)\n' "$serial" "$pkg"
printf 'emulator suites: %s\n' "$suites"
runner_args=(--serial "$serial" --no-record --only "$suites")
[ "$quiet" = 1 ] && runner_args+=(--quiet)
bash "$runner" "${runner_args[@]}"
