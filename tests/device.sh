#!/data/data/com.termux/files/usr/bin/bash
# Run the on-phone suites over scripts/keeper.sh, with a state snapshot and a restore
# trap. This is the L3b phone runner: it needs an installed debug build and a
# phone with wireless debugging already working. The deterministic half can run
# on a hosted emulator through tests/emulator.sh (L3a), which calls this file.
#
#   bash tests/device.sh                 # every suite, recorded with screenstream
#   bash tests/device.sh --only diag     # one suite, or --only diag,status
#   bash tests/device.sh --list          # the suite names, no device needed
#   bash tests/device.sh --quiet         # failures and the summary only
#   bash tests/device.sh --no-record     # tier 1 only: no screenstream session
#   bash tests/device.sh --connect       # opt in to setup auto-reconnect
#   bash tests/device.sh --restore       # put back a dead run's state
#   bash tests/device.sh --slow          # include the ring-buffer flap
#   bash tests/device.sh --allow-reboot  # opt in to the #39 reboot scenario
#   DEVICE_WIFI_PASSPHRASE=... bash tests/device.sh --only wifi
#                                        # opt-in real Wi-Fi check
#
# The default tier needs adb, bash, coreutils and the sibling phone-tools
# (`pip install phone-tools`): its `phone-prepare` is the one preflight that
# selects, wakes, sets stay-on and unlocks the phone. It also records every run
# through screenstream (`pip install screenstream-client` plus the pinned APK at
# $SCREENSTREAM_APK, default tests/out/screenstream-0.6.2.apk): one MP4, the UI
# events, actions.jsonl and run.json. --no-record is the only opt-out. A
# recorder that cannot start falls back to tier 1 (uiautomator dumps), prints
# why, and the report names the tier that ran.
#
# shellcheck disable=SC2329
# Exit codes: 0 all selected checks passed; 1 a suite or the restore failed;
# 2 usage or an unknown --only name; 3 blocked (no adb, no device, missing
# required tool, or a suite that skipped as a whole). A skip is never 0.
#
# A suite is a shell file in tests/device/*.sh, sourced in a subshell after
# lib.sh was sourced here once. It inherits the helpers and the runner's PID,
# and cannot leave a trap behind in the parent.
set -u

here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd) || exit 1
root=$(CDPATH='' cd -- "$here/.." && pwd) || exit 1
suite_dir=${DEVICE_SUITE_DIR:-$here/device}
adb=${ADB:-adb}
serial=${PHONE_SERIAL:-}
only=
only_set=0
slow=0
allow_reboot=0
record=1
tier=1
tier_note=
quiet=0
connect=0
restore_only=0
list_only=0

# The fixed state directory is what makes --restore possible: a run killed
# outright leaves its snapshot here, and the next run repairs the phone before
# taking a new one. Artifacts are per-run and never removed by the runner.
DEVICE_STATE=${DEVICE_STATE:-${DEVICE_STATE_DIR:-$root/tests/out/device-state}}
DEVICE_ARTIFACTS=${DEVICE_ARTIFACTS:-}
SCREENSTREAM_APK=${SCREENSTREAM_APK:-$root/tests/out/screenstream-0.6.2.apk}
SCREENSTREAM_VERSION=${SCREENSTREAM_VERSION:-0.6.2}
SCREENSTREAM_SHA256=${SCREENSTREAM_SHA256:-7e579d9e6e14ba20e5ab898544121322529c95bf87b9eb1f74a2e9064e10f3f7}
DEVICE_SCREENSTREAM_CMD=${DEVICE_SCREENSTREAM_CMD:-$suite_dir/screenstream_session.py}
DEVICE_SCREENSTREAM_TIMEOUT=${DEVICE_SCREENSTREAM_TIMEOUT:-30}
DEVICE_STREAM_START_TIMEOUT=${DEVICE_STREAM_START_TIMEOUT:-180}
DEVICE_STREAM_REQUEST_TIMEOUT=${DEVICE_STREAM_REQUEST_TIMEOUT:-60}
DEVICE_STREAM_DIR=${DEVICE_STREAM_DIR:-}
DEVICE_STREAM_REQ_FIFO=
DEVICE_STREAM_REP_FIFO=
DEVICE_STREAM_REQ_FD=
DEVICE_STREAM_REP_FD=
DEVICE_STREAM_ACTIVE=0
DEVICE_STREAM_CLOSE_TIMEOUT=${DEVICE_STREAM_CLOSE_TIMEOUT:-30}
STREAM_PID=
STREAM_REPLY=

usage() {
    cat <<'USAGE'
Run the on-phone suites over scripts/keeper.sh, with a state snapshot and a restore
trap. This is the L3b phone runner: it needs an installed debug build and a
phone with wireless debugging already working. tests/emulator.sh runs the
deterministic subset on a hosted emulator (L3a).

  bash tests/device.sh                 # everything except slow suites, recorded
  bash tests/device.sh --only diag     # one suite, or --only diag,status
  bash tests/device.sh --list          # the suite names, no device needed
  bash tests/device.sh --quiet         # failures and the summary only
  bash tests/device.sh --no-record     # tier 1 only: no screenstream session
  bash tests/device.sh --record        # explicit alias for the default
  bash tests/device.sh --connect       # opt in to setup auto-reconnect
  bash tests/device.sh --restore       # put back a dead run's state
  bash tests/device.sh --slow          # include the ring-buffer flap
  bash tests/device.sh --allow-reboot  # opt in to the #39 reboot scenario
  DEVICE_WIFI_PASSPHRASE=... bash tests/device.sh --only wifi
                                       # opt-in real Wi-Fi check

Before any suite it calls phone-prepare --json --stay-on (phone-tools) once; a
non-zero exit stops the run with that code, and phone-prepare --restore puts
stay-on back on the way out. The PIN never appears here.

The default records the whole run with screenstream. Install the client
(`pip install screenstream-client`) and put the 0.6.2 APK at
$SCREENSTREAM_APK (or set SCREENSTREAM_APK). --no-record is the only opt-out;
when the recorder cannot start the run falls back to tier 1 and says why.

Exit codes: 0 all selected checks passed; 1 a suite or the restore failed;
2 usage or an unknown --only name; 3 blocked (no adb, no device, missing
required tool, or a suite that skipped as a whole).
USAGE
    exit "${1:-0}"
}

while [ "$#" -gt 0 ]; do
    case $1 in
        --only)
            [ "$#" -ge 2 ] || { echo "--only needs a suite name" >&2; exit 2; }
            only="$only ${2//,/ }"
            only_set=1
            shift 2
            ;;
        --only=*)
            only="$only ${1#*=}"
            only=${only//,/ }
            only_set=1
            shift
            ;;
        --slow)
            slow=1
            shift
            ;;
        --allow-reboot)
            allow_reboot=1
            shift
            ;;
        --record)
            record=1
            shift
            ;;
        --no-record)
            record=0
            shift
            ;;
        --quiet)
            quiet=1
            shift
            ;;
        --connect|--auto-connect)
            connect=1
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
        --restore)
            restore_only=1
            shift
            ;;
        --list)
            list_only=1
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
PHONE_SERIAL=$serial
export PHONE_SERIAL

# Normalise the --only list once: names only, no paths, and no empty tokens.
if [ "$only_set" = 1 ]; then
    normalized=
    for token in $only; do
        case $token in
            */*|.*) echo "--only takes a suite name, not a path: $token" >&2; exit 2 ;;
        esac
        token=${token%.sh}
        [ -n "$token" ] || { echo "--only needs a suite name" >&2; exit 2; }
        normalized="$normalized $token"
    done
    only=${normalized# }
fi

discover_suites() {
    (
        shopt -s nullglob
        cd "$suite_dir" || exit 1
        printf '%s\n' *.sh
    )
}

if [ ! -d "$suite_dir" ]; then
    echo "no suite directory at $suite_dir" >&2
    exit 3
fi
mapfile -t discovered < <(discover_suites)
if [ "${#discovered[@]}" -eq 0 ]; then
    echo "no device suites under $suite_dir" >&2
    exit 3
fi

if [ "$list_only" = 1 ]; then
    for file in "${discovered[@]}"; do
        base=${file%.sh}
        [ "$base" = lib ] && continue
        printf '%s\n' "$base"
    done
    exit 0
fi

suites=()
for file in "${discovered[@]}"; do
    base=${file%.sh}
    [ "$base" = lib ] && continue
    if [ "$only_set" = 1 ]; then
        case " $only " in
            *" $base "*) ;;
            *) continue ;;
        esac
    fi
    # The real-network check needs a credential and is skipped in the default
    # run; an explicit --only wifi still runs it so a missing credential is a
    # visible skip, never a silent pass.
    if [ "$base" = wifi ] && [ -z "${DEVICE_WIFI_PASSPHRASE:-}" ] \
            && [ "$only_set" = 0 ]; then
        [ "$quiet" = 1 ] || printf 'skip wifi (set DEVICE_WIFI_PASSPHRASE to include the real-network check)\n'
        continue
    fi
    suites+=("$suite_dir/$file")
done
if [ "$only_set" = 1 ] && [ "${#suites[@]}" -eq 0 ]; then
    echo "no suite named '$only' under $suite_dir" >&2
    exit 2
fi
if [ "${#suites[@]}" -eq 0 ]; then
    echo "no device suites selected under $suite_dir" >&2
    exit 3
fi

if ! command -v "$adb" >/dev/null 2>&1; then
    echo "skip: no device: '$adb' is not on PATH; no suite ran" >&2
    exit 3
fi

# The snapshot directory is also where lib.sh keeps the last command. Nothing
# creates it yet; --restore reads it, the normal path takes a fresh snapshot.
if [ "$connect" = 1 ]; then
    DEVICE_AUTOHEAL=1
fi
DEVICE_AUTOHEAL=${DEVICE_AUTOHEAL:-0}
export DEVICE_STATE DEVICE_ROOT=$root DEVICE_PID=$$ DEVICE_ALLOW_REBOOT=$allow_reboot
export DEVICE_SLOW=$slow DEVICE_QUIET=$quiet DEVICE_AUTOHEAL
if [ ! -f "$suite_dir/lib.sh" ]; then
    echo "no $suite_dir/lib.sh; run from the repository" >&2
    exit 3
fi
# shellcheck disable=SC1091
. "$suite_dir/lib.sh" || exit 3

if [ "$restore_only" = 1 ]; then
    if [ ! -f "$DEVICE_STATE/ready" ]; then
        echo "nothing to restore: no saved device state in $DEVICE_STATE"
        exit 0
    fi
    if ! adb_online; then
        echo "skip: no device: adb get-state was not device; nothing was restored" >&2
        exit 3
    fi
    if state_restore; then
        rm -rf "$DEVICE_STATE"
        echo "restore: the saved device state is back"
        exit 0
    fi
    echo "FAIL the saved device state was not fully restored; retry with --restore" >&2
    exit 1
fi

run_id=$(date -u +%Y%m%dT%H%M%SZ)-$$
DEVICE_ARTIFACTS=${DEVICE_ARTIFACTS:-$root/tests/out/device/$run_id}
export DEVICE_ARTIFACTS
DEVICE_RECONNECT_LOG=${DEVICE_RECONNECT_LOG:-$DEVICE_ARTIFACTS/reconnect.log}
export DEVICE_RECONNECT_LOG
# The screenstream run is one directory under the runner's artifacts: run.json,
# screen.mp4, screen.frames.csv, the UI recording and the failure frames.
DEVICE_STREAM_DIR=${DEVICE_STREAM_DIR:-$DEVICE_ARTIFACTS/screenstream}
export DEVICE_STREAM_DIR
mkdir -p "$DEVICE_ARTIFACTS" || exit 3

suite_pid=
STATE_OWNED=0
PREPARED=0

# The shared toolkit is the one preflight: it selects the transport, wakes the
# panel, applies stay-on and clears the keyguard. A suite never hand-drives the
# keyguard and never sees the PIN. The toolkit's exit code is the runner's.
preflight() {
    local out code chosen
    if ! command -v phone-prepare >/dev/null 2>&1; then
        echo "skip: no device: phone-prepare is not on PATH; install phone-tools" >&2
        echo "no suite ran" >&2
        exit 3
    fi
    local -a args=(--json --stay-on --adb "$adb")
    [ -n "$serial" ] && args+=(--serial "$serial")
    out=$(phone-prepare "${args[@]}") && code=0 || code=$?
    printf '%s\n' "$out"
    if [ "$code" -ne 0 ]; then
        case $code in
            3)
                echo "skip: no device: phone-prepare could not choose a usable phone; no suite ran" >&2
                ;;
            *)
                echo "device: phone-prepare exited $code; no suite ran" >&2
                ;;
        esac
        exit "$code"
    fi
    chosen=$(printf '%s\n' "$out" | sed -n 's/.*"serial":"\([^"]*\)".*/\1/p')
    if [ -z "$chosen" ]; then
        echo "cannot run: phone-prepare printed no serial: $out" >&2
        exit 3
    fi
    # Every dev_adb call now names the transport the toolkit chose, even when
    # only one is attached: two transports to the same phone are normal.
    serial=$chosen
    PHONE_SERIAL=$serial
    export PHONE_SERIAL
    PREPARED=1
    printf 'preflight: phone-prepare chose %s\n' "$serial"
}

# The stay-on value the preflight recorded goes back even when a suite fails or
# the run is interrupted. Failure to write it back is a failed run, not a note.
restore_stay_on() {
    [ "$PREPARED" = 1 ] || return 0
    local -a args=(--restore --json --adb "$adb")
    [ -n "$serial" ] && args+=(--serial "$serial")
    if phone-prepare "${args[@]}" >/dev/null 2>&1; then
        printf 'restore: stay_on_while_plugged_in is back\n'
        return 0
    fi
    printf 'FAIL the stay-on setting was not restored\n' >&2
    return 1
}

stop_suite() {
    [ -n "$suite_pid" ] || return 0
    kill -TERM "$suite_pid" 2>/dev/null || true
    wait "$suite_pid" 2>/dev/null || true
    suite_pid=
}

interrupted() {
    local code=$1
    stop_suite
    exit "$code"
}

# Close the transport and reap the session. Closing the request side first gives
# a session still reading it EOF, so it runs its own restore path; the reply side
# stays open until the session has had time to finish and write its last line.
# A watchdog makes the wait bounded because a session stuck in adb must not hold
# the runner.
_screenstream_close() {
    local req_fd=${DEVICE_STREAM_REQ_FD:-} rep_fd=${DEVICE_STREAM_REP_FD:-}
    local watchdog
    DEVICE_STREAM_ACTIVE=0
    if [ -n "$req_fd" ]; then
        eval "exec $req_fd>&-" 2>/dev/null || true
    fi
    if [ -n "${STREAM_PID:-}" ]; then
        ( sleep "$DEVICE_STREAM_CLOSE_TIMEOUT"
          kill -TERM "$STREAM_PID" 2>/dev/null || true ) &
        watchdog=$!
        wait "$STREAM_PID" 2>/dev/null || true
        kill "$watchdog" 2>/dev/null || true
        wait "$watchdog" 2>/dev/null || true
    fi
    if [ -n "$rep_fd" ]; then
        eval "exec $rep_fd>&-" 2>/dev/null || true
    fi
    if [ -n "${DEVICE_STREAM_REQ_FIFO:-}" ]; then
        rm -f "$DEVICE_STREAM_REQ_FIFO" "$DEVICE_STREAM_REP_FIFO" 2>/dev/null || true
    fi
    DEVICE_STREAM_REQ_FD=
    DEVICE_STREAM_REP_FD=
    DEVICE_STREAM_REQ_FIFO=
    DEVICE_STREAM_REP_FIFO=
    STREAM_PID=
}

# The default tier: one screenstream run for the whole suite pass. The helper
# installs the pinned APK, starts the MP4 and opens the UI recorder; every suite
# then marks itself and uses ui_sequence. A recorder that is not installed, has
# no APK, or cannot start is a printed reason and tier 1, never a silent skip.
screenstream_start() {
    local line status detail
    if [ "$record" != 1 ]; then
        printf 'recording: off (--no-record); tier 1 (uiautomator)\n'
        tier=1
        tier_note=' (--no-record)'
        return 0
    fi
    if ! command -v "$DEVICE_SCREENSTREAM_CMD" >/dev/null 2>&1; then
        printf 'recording: screenstream unavailable: %s is not executable; tier 1 (uiautomator)\n' \
            "$DEVICE_SCREENSTREAM_CMD"
        tier=1
        tier_note=' (screenstream unavailable)'
        return 0
    fi
    if [ ! -f "$SCREENSTREAM_APK" ]; then
        printf 'recording: screenstream unavailable: no APK at %s; tier 1 (uiautomator)\n' \
            "$SCREENSTREAM_APK"
        tier=1
        tier_note=' (screenstream unavailable)'
        return 0
    fi
    mkdir -p "$DEVICE_STREAM_DIR" || {
        printf 'recording: screenstream unavailable: cannot create %s; tier 1 (uiautomator)\n' \
            "$DEVICE_STREAM_DIR"
        tier=1
        tier_note=' (screenstream unavailable)'
        return 0
    }
    local ipc=$DEVICE_STREAM_DIR/ipc
    mkdir -p "$ipc" || {
        printf 'recording: screenstream unavailable: cannot create %s; tier 1 (uiautomator)\n' \
            "$ipc"
        tier=1
        tier_note=' (screenstream unavailable)'
        return 0
    }
    DEVICE_STREAM_REQ_FIFO=$ipc/requests
    DEVICE_STREAM_REP_FIFO=$ipc/replies
    rm -f "$DEVICE_STREAM_REQ_FIFO" "$DEVICE_STREAM_REP_FIFO" 2>/dev/null || true
    if ! mkfifo "$DEVICE_STREAM_REQ_FIFO" "$DEVICE_STREAM_REP_FIFO" 2>/dev/null; then
        printf 'recording: screenstream unavailable: cannot create the FIFOs in %s; tier 1 (uiautomator)\n' \
            "$ipc"
        _screenstream_close
        tier=1
        tier_note=' (screenstream unavailable)'
        return 0
    fi
    # O_RDWR keeps the FIFOs from blocking at open and keeps a write end in this
    # shell, so a dead session never turns a suite's write into SIGPIPE. The
    # session opens the request side read-only and the reply side write-only, so
    # closing our request descriptor is still an EOF for it.
    if ! exec {DEVICE_STREAM_REQ_FD}<>"$DEVICE_STREAM_REQ_FIFO" 2>/dev/null \
        || ! exec {DEVICE_STREAM_REP_FD}<>"$DEVICE_STREAM_REP_FIFO" 2>/dev/null; then
        printf 'recording: screenstream unavailable: cannot open the FIFOs in %s; tier 1 (uiautomator)\n' \
            "$ipc"
        _screenstream_close
        tier=1
        tier_note=' (screenstream unavailable)'
        return 0
    fi
    export DEVICE_STREAM_REQ_FD DEVICE_STREAM_REP_FD
    local -a args=(--out "$DEVICE_STREAM_DIR"
        --requests "$DEVICE_STREAM_REQ_FIFO" --replies "$DEVICE_STREAM_REP_FIFO"
        --adb "$adb"
        --version "$SCREENSTREAM_VERSION" --sha256 "$SCREENSTREAM_SHA256"
        --apk "$SCREENSTREAM_APK" --timeout "$DEVICE_SCREENSTREAM_TIMEOUT")
    [ -n "$serial" ] && args+=(--serial "$serial")
    # The session gets the paths, not the shell's descriptors. Close the copies
    # it inherited so closing the request FD in the parent is a real EOF.
    (
        eval "exec ${DEVICE_STREAM_REQ_FD}>&- ${DEVICE_STREAM_REP_FD}>&-" \
            2>/dev/null || true
        exec "$DEVICE_SCREENSTREAM_CMD" "${args[@]}"
    ) &
    STREAM_PID=$!
    export STREAM_PID
    if ! IFS= read -r -t "$DEVICE_STREAM_START_TIMEOUT" \
            -u "$DEVICE_STREAM_REP_FD" line; then
        printf 'recording: screenstream unavailable: no start reply; tier 1 (uiautomator)\n'
        _screenstream_close
        tier=1
        tier_note=' (screenstream unavailable)'
        return 0
    fi
    status=${line%% *}
    detail=
    case $line in
        *' '*) detail=${line#* } ;;
    esac
    if [ "$status" != OK ]; then
        printf 'recording: screenstream unavailable: %s; tier 1 (uiautomator)\n' \
            "${detail:-no reason}"
        _screenstream_close
        tier=1
        tier_note=' (screenstream unavailable)'
        return 0
    fi
    DEVICE_STREAM_ACTIVE=1
    tier=recorded
    tier_note=
    printf 'recording: screenstream %s\n' "$detail"
    printf 'tier: recorded (screenstream; MP4, UI events and run.json in %s)\n' \
        "$DEVICE_STREAM_DIR"
    ui_mark "run:start"
}

# Finalise the MP4 and pull it with the UI files. Failure frames are extracted
# by the session after the MP4 is local; the runner only names the checks that
# failed. The checks' verdict is already decided, so a stop problem is a note.
screenstream_stop() {
    local detail
    if ! stream_is_active; then
        if [ -n "${STREAM_PID:-}" ] && [ "$tier" = recorded ]; then
            printf 'recording: screenstream session was lost; the report names tier 1\n'
            tier=1
            tier_note=' (screenstream session lost)'
        fi
        _screenstream_close
        return 0
    fi
    if stream_request STOP; then
        detail=$STREAM_REPLY
        case " $detail " in
            *" restored=true "*) ;;
            *) printf 'recording: the screenstream restore did not report success: %s\n' \
                "$detail" ;;
        esac
    else
        printf 'recording: screenstream did not stop cleanly (the checks are unaffected): %s\n' \
            "${STREAM_REPLY:-no reply}"
    fi
    _screenstream_close
    printf 'recording: %s\n' "$DEVICE_STREAM_DIR"
}

cleanup() {
    local code=$?
    trap - EXIT INT TERM
    stop_suite
    screenstream_stop
    if [ "$STATE_OWNED" = 1 ] && [ -f "$DEVICE_STATE/ready" ]; then
        if state_restore; then
            rm -rf "$DEVICE_STATE"
        else
            printf 'FAIL the device state was not fully restored\n' >&2
            printf '  saved state kept in %s; rerun bash tests/device.sh --restore\n' \
                "$DEVICE_STATE" >&2
            [ "$code" -eq 0 ] && code=1
        fi
    elif [ "$STATE_OWNED" = 1 ]; then
        rm -rf "$DEVICE_STATE"
    fi
    restore_stay_on || { [ "$code" -eq 0 ] && code=1; }
    exit "$code"
}
trap cleanup EXIT
trap 'interrupted 130' INT
trap 'interrupted 143' TERM

# A previous run that was killed never reached its trap. Repair what it left
# before changing more; its snapshot is still the truth about the phone.
if [ -f "$DEVICE_STATE/ready" ]; then
    printf 'a previous run left the device changed; restoring it first\n' >&2
    if ! state_restore; then
        printf 'FAIL the previous run could not be restored; not starting\n' >&2
        exit 1
    fi
    rm -rf "$DEVICE_STATE"
    # state_restore() clears every trap while it works; the normal run that
    # follows still needs its own cleanup, or a killed suite would leave the
    # fresh snapshot and the phone changed.
    trap cleanup EXIT
    trap 'interrupted 130' INT
    trap 'interrupted 143' TERM
fi

# Setup may heal an empty device list, but only with --connect, and every
# attempt is timestamped. A reachability suite reads the same log and fails when
# the time to a working target exceeded its bound, so a reconnect cannot hide.
: > "$DEVICE_RECONNECT_LOG" 2>/dev/null || true
setup_start=$(now_ms)
reconnect_ensure "$DEVICE_RECONNECT_MAX" || true
DEVICE_SETUP_RECONNECT_MS=$(( $(now_ms) - setup_start ))
DEVICE_RECONNECT_ATTEMPTS=$(grep -c '^attempt ' "$DEVICE_RECONNECT_LOG" 2>/dev/null || true)
DEVICE_RECONNECT_ATTEMPTS=${DEVICE_RECONNECT_ATTEMPTS:-0}
export DEVICE_SETUP_RECONNECT_MS DEVICE_RECONNECT_ATTEMPTS

# Select, wake, stay-on and unlock before anything reads the phone; this is
# where a locked phone stops the run with the toolkit's own exit code.
preflight

# The device check comes before anything that could look like a test result.
if [ -n "$serial" ]; then
    state=$("$adb" -s "$serial" get-state 2>&1) || true
else
    state=$("$adb" get-state 2>&1) || true
fi
state=$(printf '%s\n' "$state" | tr -d '\r' | tail -n 1)
if [ "$state" != device ]; then
    echo "skip: no device: adb get-state returned '${state:-no output}'; no suite ran" >&2
    exit 3
fi

# A debuggable install is what makes run-as work for the journal and prefs.
# build.sh's APK is not debuggable, so name the reason instead of guessing.
if ! dev_adb shell pm path "$PKG" 2>/dev/null | grep -q '^package:'; then
    echo "cannot run: $PKG is not installed on the device" >&2
    exit 3
fi
if ! dev_adb shell "run-as $PKG sh -c 'true'" >/dev/null 2>&1; then
    echo "cannot run: run-as $PKG was refused; install the debuggable Gradle build" >&2
    exit 3
fi

unlocked=$(keeper diag 2>/dev/null | field unlocked || true)
if [ "$unlocked" != true ]; then
    echo "cannot run: the user is not unlocked (the Wi-Fi prefs are unreadable)" >&2
    exit 3
fi

STATE_OWNED=1
if ! state_snapshot; then
    echo "cannot run: the state snapshot failed; nothing was changed" >&2
    exit 3
fi

printf 'device suite: %s\n' "${serial:-the only attached device}"
printf 'artifacts: %s\n' "$DEVICE_ARTIFACTS"
printf 'state: mode=%s ssid=%s passphrase=%s service=%s\n' \
    "$(cat "$DEVICE_STATE/mode")" \
    "$(cat "$DEVICE_STATE/ssid")" \
    "$(cat "$DEVICE_STATE/passphrase")" \
    "$(cat "$DEVICE_STATE/service")"
if [ "$DEVICE_SETUP_RECONNECT_MS" -gt 0 ]; then
    printf 'reconnect: setup took %sms in %s attempt(s)\n' \
        "$DEVICE_SETUP_RECONNECT_MS" "$DEVICE_RECONNECT_ATTEMPTS"
fi

screenstream_start

suite_is_slow() {
    grep -q '^# device-slow: 1$' "$1"
}

# The ERR trap is for an unexpected non-zero command. Assertions exit
# deliberately, so they are not reported twice.
device_suite_abort() {
    local name=$1 line=$2 rc=$3 tail
    printf 'FAIL %s aborted at line %s: %s (exit %s)\n' \
        "$name" "$line" "${BASH_COMMAND:-unknown}" "$rc"
    tail=$(journal | tail -n 20 || true)
    printf '  journal (last 20):\n'
    if [ -n "$tail" ]; then
        printf '%s\n' "$tail" | sed 's/^/    /'
    else
        printf '    (empty or unavailable)\n'
    fi
    artifact_failure "$name-abort"
    exit 1
}

failures=0
skips=0
passed=0
ran=0
for suite in "${suites[@]}"; do
    name=$(basename "$suite" .sh)
    # --only is an explicit request for that suite, even a slow one.
    if [ "$slow" -eq 0 ] && [ "$only_set" -eq 0 ] && suite_is_slow "$suite"; then
        [ "$quiet" = 1 ] || printf 'skip %s (slow: pass --slow to include it)\n' "$name"
        continue
    fi

    export DEVICE_SUITE_NAME=$name
    ui_mark "suite:$name:start"
    start=$(now_ms)
    ( set -Eeuo pipefail
      trap 'device_suite_abort "$name" "$LINENO" "$?"' ERR
      # shellcheck disable=SC1090
      . "$suite"
    ) &
    suite_pid=$!
    wait "$suite_pid"
    rc=$?
    suite_pid=
    elapsed=$(( $(now_ms) - start ))
    ran=$((ran + 1))
    case $rc in
        0)
            passed=$((passed + 1))
            ui_mark "suite:$name:end"
            [ "$quiet" = 1 ] || printf 'PASS %s\n' "$name"
            timing "$name" "$elapsed" passed
            ;;
        3)
            skips=$((skips + 1))
            ui_mark "suite:$name:blocked"
            [ "$quiet" = 1 ] || printf 'SKIP %s\n' "$name"
            timing "$name" "$elapsed" failed
            ;;
        *)
            failures=$((failures + 1))
            ui_mark "suite:$name:failed"
            printf 'FAIL %s (exit %s)\n' "$name" "$rc"
            artifact_failure "$name"
            timing "$name" "$elapsed" failed
            ;;
    esac
done

screenstream_stop

printf '\n'
printf 'report: tier=%s%s\n' "$tier" "$tier_note"
if [ "$ran" -eq 0 ]; then
    echo "no suite ran (slow suites need --slow)" >&2
    exit 3
fi
if [ "$failures" -ne 0 ]; then
    printf 'FAIL %s of %s suite(s), %s skipped\n' \
        "$failures" "$((passed + failures + skips))" "$skips"
    exit 1
fi
if [ "$skips" -ne 0 ]; then
    printf 'SKIP %s suite(s), %s passed: no suite reported a pass on a skip\n' \
        "$skips" "$passed"
    exit 3
fi
printf 'PASS %s suite(s)\n' "$passed"
exit 0
