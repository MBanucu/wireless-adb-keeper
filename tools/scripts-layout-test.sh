#!/data/data/com.termux/files/usr/bin/bash
# Check the scripts/ layout and the deprecated root shims (#116).
#
# The runtime scripts moved under scripts/; the old root paths stay as thin
# shims for one release. This suite proves the move did not lose a script or an
# executable bit, that every shim still reaches its target, and that no shell
# file or doc calls a root path as an entry point. discover.sh is the one
# sourcing-compatible shim, so it is checked by sourcing it, not by exec'ing it.
#
# No device, no adb and no Termux paths: a fake adb is the only dependency.
# Wired into tools/result-contract.sh and therefore `./gradlew probeScripts`.
set -u

ROOT=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd) || exit 1
WORK=$(mktemp -d "${TMPDIR:-/tmp}/scripts-layout.XXXXXX") || exit 1
trap 'rm -rf "$WORK"' EXIT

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

# The runtime scripts that moved. build.sh stays at the root: it is the
# dependency-free bootstrap and the CI job runs `bash build.sh` there.
MOVED="keeper.sh keeperctl.sh adb-keepalive.sh autostart-allow.sh
discover.sh pair-local.sh pin-adb-port.sh prelock-eval.sh reconnect.sh
wait_adb.sh wifi-on.sh install.sh scan_ports.py"

# 1. Every moved script exists, is executable and still starts with a shebang.
for s in $MOVED; do
    target=$ROOT/scripts/$s
    if [ -f "$target" ] && [ -x "$target" ] && head -n 1 "$target" | grep -q '^#!'; then
        check "scripts/$s exists, executable, shebang" 1
    else
        check "scripts/$s exists, executable, shebang" 0
    fi
done

# 2. Every old root path is a thin shim: deprecated marker, target exists, and
#    the exec (or, for discover.sh, the source) names scripts/<name>.
for s in $MOVED; do
    shim=$ROOT/$s
    target=$ROOT/scripts/$s
    ok=1
    [ -f "$shim" ] && [ -x "$shim" ] || ok=0
    grep -q 'Deprecated:' "$shim" 2>/dev/null || ok=0
    grep -q "scripts/$s" "$shim" 2>/dev/null || ok=0
    [ -f "$target" ] && [ -x "$target" ] || ok=0
    if [ "$s" = discover.sh ]; then
        # Sourced helper: exec would replace the caller instead of defining
        # discover_ports there.
        if grep -q '^\. ' "$shim" 2>/dev/null && ! grep -q 'exec ' "$shim" 2>/dev/null; then
            :
        else
            ok=0
        fi
    else
        grep -q 'exec ' "$shim" 2>/dev/null || ok=0
    fi
    check "$s is a deprecated shim for scripts/$s" "$ok"
done

# A copy of the layout, so a shim run cannot leave a log or pid in the checkout.
mkdir -p "$WORK/repo" "$WORK/bin"
cp -a "$ROOT/scripts" "$WORK/repo/scripts" || exit 1
for s in $MOVED; do
    cp "$ROOT/$s" "$WORK/repo/$s" || exit 1
    chmod +x "$WORK/repo/$s"
done

# The only adb these shims may reach. It never reports a device unless
# FAKE_DEVICE=1, so a script that falls through to discovery still exits
# without touching a phone.
cat > "$WORK/bin/adb" <<'FAKE'
#!/bin/sh
if [ "$1" = "-s" ]; then
    shift 2
fi
case "$1" in
    devices)
        if [ "${FAKE_DEVICE:-0}" = 1 ]; then
            printf 'List of devices attached\n127.0.0.1:5555\tdevice\n'
        else
            printf 'List of devices attached\n'
        fi
        ;;
    shell)
        case "$*" in
            *"settings get global wifi_on"*) echo 1 ;;
        esac
        ;;
esac
exit 0
FAKE
chmod +x "$WORK/bin/adb"

# The checkout's shebangs name Termux's interpreter. Point the copied targets at
# this host's bash so the same suite runs on Ubuntu and inside Termux; the
# scripts' bodies and the shims are unchanged. `/usr/bin/env` is a Linux FHS
# path and does not exist in Termux, so the interpreter is resolved here instead
# of hard-coded. Every executable under scripts/ is rewritten, because
# `pin-adb-port` has no .sh suffix.
host_bash=$(command -v bash) || host_bash=/bin/bash
for f in "$WORK/repo"/scripts/*; do
    [ -f "$f" ] || continue
    sed -i "1s|^#!.*bash$|#!$host_bash|" "$f"
done

# run_shim <name> <timeout> <stdout-must-match> [args...]
run_shim() {
    local name=$1 limit=$2 want=$3
    shift 3
    local out code ok
    out=$(cd "$WORK/repo" && env -i HOME="$WORK/home" TMPDIR="$WORK/tmp" \
        PATH="$WORK/bin:$PATH" ADB_CONNECT= PORT_START=1 PORT_END=1 \
        FAKE_DEVICE="${FAKE_DEVICE:-0}" \
        timeout "$limit" sh "./$name" "$@" 2>&1)
    code=$?
    if [ -z "$want" ]; then
        [ -z "$out" ] && ok=1 || ok=0
    elif printf '%s' "$out" | grep -q -- "$want"; then
        ok=1
    else
        ok=0
    fi
    if [ "$ok" = 1 ]; then
        check "$name shim reaches scripts/$name" 1
    else
        check "$name shim reaches scripts/$name (exit $code, wanted '$want')" 0
        printf '%s\n' "$out" | sed 's/^/     | /'
    fi
}

mkdir -p "$WORK/home" "$WORK/tmp"

run_shim keeper.sh 20 'status' --help
run_shim keeperctl.sh 20 'Drive the keeper from Termux' --help
run_shim install.sh 20 'install.sh -- install' --help
run_shim autostart-allow.sh 20 'autostart-allow.sh -- allowlist' --help
run_shim pair-local.sh 20 'usage:' 
run_shim pin-adb-port.sh 20 'RESULT error=no-adbd' fake-no-device
run_shim wait_adb.sh 15 'round 1: no adbd yet'
run_shim reconnect.sh 20 'no working port found'
run_shim prelock-eval.sh 20 'unknown argument' --help
FAKE_DEVICE=1 run_shim wifi-on.sh 20 'RESULT wifi=on'
# The watchdog never exits by design: its first log line proves the shim reached
# the real loop, and timeout stops it.
run_shim adb-keepalive.sh 3 'watching for wireless debugging'
# scan_ports.py with an empty range prints nothing and exits 0.
run_shim scan_ports.py 20 '' 1 1

# discover.sh is sourced. Assert that the sourced shim defines the shared
# helpers in the caller's shell, which an exec shim could not do.
if bash -c '. "$1/discover.sh"; declare -F discover_ports >/dev/null' _ "$WORK/repo" 2>/dev/null; then
    check "discover.sh shim sources scripts/discover.sh" 1
else
    check "discover.sh shim sources scripts/discover.sh" 0
fi

# 4. No shell file or doc may call a root path as an entry point. Bare script
#    names in prose and the app's RESULT basenames are fine; an executable path
#    is not. A line that explains a shim or the deprecation is exempt.
ROOT_NAMES=$(printf '%s\n' $MOVED | sed 's/\./\\./g' | paste -sd'|' -)
scan_reference_hits() {
    local file=$1
    grep -nE \
        -e "(^|[^[:alnum:]_./-])\\./($ROOT_NAMES)([^[:alnum:]_]|$)" \
        -e "\\\$[A-Za-z_][A-Za-z0-9_]*/($ROOT_NAMES)([^[:alnum:]_]|$)" \
        -e "wireless-adb-keeper/($ROOT_NAMES)([^[:alnum:]_]|$)" \
        -e "(^|[[:space:]])(bash|sh|python3|python)[[:space:]]+(($ROOT_NAMES))([[:space:]]|$)" \
        "$file" 2>/dev/null | grep -viE 'shim|deprecated' \
        | grep -vE '[$](SCRIPT_DIR|DISCOVER_DIR|here|TMP|WORK|STATE_DIR)/'
}

bad_refs=0
while IFS= read -r file; do
    [ "$file" = "$ROOT/discover.sh" ] && continue
    [ "$file" = "$ROOT/tools/scripts-layout-test.sh" ] && continue
    case "$file" in
        "$ROOT"/scripts/*) ;;  # the new location is the entry point
        "$ROOT"/keeper.sh|"$ROOT"/keeperctl.sh|"$ROOT"/adb-keepalive.sh|\
        "$ROOT"/autostart-allow.sh|"$ROOT"/pair-local.sh|"$ROOT"/pin-adb-port.sh|\
        "$ROOT"/prelock-eval.sh|"$ROOT"/reconnect.sh|"$ROOT"/wait_adb.sh|\
        "$ROOT"/wifi-on.sh|"$ROOT"/install.sh|"$ROOT"/scan_ports.py)
            continue  # the shim itself
            ;;
    esac
    hits=$(scan_reference_hits "$file")
    if [ -n "$hits" ]; then
        bad_refs=1
        printf '%s\n' "$hits" | sed "s#^#$file:#"
    fi
done < <(find "$ROOT" \
    \( -name .git -o -name .worktrees -o -name .venv -o -name venv \
       -o -name __pycache__ \
       -o -path "$ROOT/tests/out" -o -path "$ROOT/build" \
       -o -path "$ROOT/build-gradle" -o -path "$ROOT/third_party" \) -prune -o \
    -type f \( -name '*.sh' -o -name '*.md' -o -name '*.yml' -o -name '*.yaml' \
       -o -name '*.py' \) -print)

check "no root script path is used as an entry point" "$([ "$bad_refs" -eq 0 ] && echo 1 || echo 0)"

echo "$failures failure(s)" >&2
[ "$failures" -eq 0 ]
