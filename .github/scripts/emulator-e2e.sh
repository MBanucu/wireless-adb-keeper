#!/usr/bin/env bash
# The multi-line half of .github/workflows/emulator-e2e.yml.
#
# reactivecircus/android-emulator-runner splits its `script:` input on newlines
# and runs each line with `sh -c`, so an inline script cannot keep a logcat PID
# or an exit code from one line to the next. The workflow calls this one
# command instead; it runs the L3a wrapper and collects the evidence while the
# AVD is still alive.
#
#   bash .github/scripts/emulator-e2e.sh [PATH/TO/app-debug.apk]
#
# Evidence goes to tests/out/emulator/. The workflow uploads that directory
# (and the runner's own tests/out/device/ artifacts) when the job fails.
set -u

here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd) || exit 1
root=$(CDPATH='' cd -- "$here/../.." && pwd) || exit 1
apk=${1:-}
adb=${ADB:-adb}
pkg=${EMULATOR_PACKAGE:-io.github.mbanucu.wirelessadbkeeper}
out=$root/tests/out/emulator

mkdir -p "$out" || exit 1

# The action has already booted the emulator, but select the serial explicitly
# so every command below, including logcat, names the same transport.
serial=
i=0
while [ "$i" -lt 60 ]; do
    serial=$("$adb" devices 2>/dev/null | tr -d '\r' | awk '
        /^List of devices attached$/ { seen = 1; next }
        seen && $2 == "device" && $1 ~ /^emulator-[0-9]+$/ { print $1; exit }
    ')
    [ -n "$serial" ] && break
    i=$((i + 1))
    sleep 2
done
if [ -z "$serial" ]; then
    echo "no online emulator-* serial; no suite ran" >&2
    "$adb" devices -l > "$out/devices.txt" 2>&1 || true
    exit 3
fi

if ! timeout 120 "$adb" -s "$serial" wait-for-device; then
    echo "the emulator did not attach" >&2
    exit 3
fi
if ! timeout 180 "$adb" -s "$serial" shell \
        'until [ "$(getprop sys.boot_completed)" = "1" ]; do sleep 1; done'; then
    echo "the emulator did not finish booting" >&2
    exit 3
fi

# A phone-shaped AVD still has a screen timeout, and a sleeping panel turns the
# UI checks into keyguard dumps. The AVD is disposable, so set this once.
"$adb" -s "$serial" shell settings put system screen_off_timeout 1800000 \
    >/dev/null 2>&1 || true
"$adb" -s "$serial" shell svc power stayon true >/dev/null 2>&1 || true

if [ -z "$apk" ]; then
    apk=$(ls -1 "$root"/build-gradle/outputs/apk/debug/*-debug.apk 2>/dev/null | head -n 1)
fi
if [ -z "$apk" ] || [ ! -f "$apk" ]; then
    echo "no debug APK at '${apk:-build-gradle/outputs/apk/debug/*-debug.apk}'" >&2
    exit 1
fi

"$adb" -s "$serial" logcat -c >/dev/null 2>&1 || true
"$adb" -s "$serial" logcat -v threadtime > "$out/logcat.txt" 2>&1 &
logcat_pid=$!

bash "$root/tests/emulator.sh" --serial "$serial" --apk "$apk" 2>&1 \
    | tee "$out/run.log"
code=${PIPESTATUS[0]}

# Flush the restore lines and stop logcat before the action kills the AVD.
sleep 1
kill "$logcat_pid" 2>/dev/null || true
wait "$logcat_pid" 2>/dev/null || true

"$adb" devices -l > "$out/devices.txt" 2>&1 || true
timeout 20 "$adb" -s "$serial" shell dumpsys package "$pkg" \
    > "$out/dumpsys-package.txt" 2>&1 || true
timeout 20 "$adb" -s "$serial" shell \
    "run-as $pkg cat /data/user_de/0/$pkg/files/diagnostics/events.log" \
    > "$out/journal.log" 2>&1 || true
timeout 20 "$adb" -s "$serial" shell content call \
    --uri "content://$pkg.control" --method status \
    > "$out/provider-status.txt" 2>&1 || true
timeout 20 "$adb" -s "$serial" shell content call \
    --uri "content://$pkg.control" --method diag \
    > "$out/provider-diag.txt" 2>&1 || true

exit "$code"
