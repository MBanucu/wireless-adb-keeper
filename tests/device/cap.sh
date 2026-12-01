#!/data/data/com.termux/files/usr/bin/bash
# cap.sh - flap the mode until the 200-event ring is full, then assert exactly
# 200 lines and that the newest event survived. The 210 provider calls are real;
# they run in device-side parallel batches because each host-side `keeper` call
# starts a new adb shell and `content` process (about 1.1 s each).
#
# device-slow: 1
set -euo pipefail
if [ -z "${DEVICE_STATE:-}" ]; then
    echo "run through: bash tests/device.sh --slow --only cap" >&2
    exit 2
fi
# shellcheck disable=SC1091
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

prev_mode=$(keeper status | field mode)
case $prev_mode in
    auto-connect) restore_mode=auto ;;
    local-only)   restore_mode=local ;;
    *)
        echo "cannot read the current mode: <$prev_mode>" >&2
        exit 1
        ;;
esac

if [ "$(keeper status | field service)" != running ]; then
    keeper start >/dev/null
fi
assert_eq "the monitor service is running" 1 \
    "$(wait_for_service 20 && echo 1 || echo 0)"

# 210 mode writes guarantee more than the 200-event cap. One device-side
# shell starts the calls concurrently, so the provider still handles every
# write but the test does not pay for 210 host-to-device round trips. The final
# sequential write makes the newest event deterministic.
mode_burst() {
    local mode=$1 count=$2
    _last "content call --method set_mode --arg $mode (${count} parallel)"
    # content call's --arg is the provider's one string argument, which
    # ControlArgs reads as the mode. `--arg mode local` made every call print
    # the usage and return without touching the provider, so the burst left the
    # journal at its old size while the suite still waited for 200 lines.
    dev_adb shell "for i in \$(seq 1 $count); do content call --uri '$AUTH' \
        --method set_mode --arg '$mode' >/dev/null & done; wait"
}
mode_burst local 105
mode_burst auto 105
keeper mode auto >/dev/null

deadline=$(( $(date +%s) + 30 ))
while [ "$(date +%s)" -lt "$deadline" ]; do
    lines=$(journal | wc -l | tr -d ' ')
    newest=$(journal | tail -n 1)
    if [ "$lines" -ge 200 ] \
        && printf '%s' "$newest" | grep -q 'svc\.mode' \
        && printf '%s' "$newest" | grep -q 'auto-connect'; then
        break
    fi
    sleep 1
done
lines=$(journal | wc -l | tr -d ' ')
newest=$(journal | tail -n 1)
assert_eq "the journal is capped at exactly 200 lines" 200 "$lines"
assert_contains "the newest journal event is a mode change" 'svc.mode' "$newest"
assert_contains "the newest mode change is the last one written" 'auto-connect' "$newest"

# ------------------------------------------------------------------ UI at 200
# cap.sh is the natural long-journal fixture: 200 rows, so the pane has real
# scrollback and copy-all has a fixed line count to prove against.
newest_prefix=$(printf '%s' "$newest" | cut -c1-35)

# Clear the task so a Diag page left scrolled by an earlier run cannot start
# the scroll checks in the middle of its content. The fallback keeps older `am`
# builds working; the suite then relies on the page starting at the top.
_last "am start --activity-clear-task -n $PKG/.MainActivity"
dev_adb shell am start --activity-clear-task -n "$PKG/.MainActivity" >/dev/null 2>&1 \
    || dev_adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
if ui_tap_until "Diag" "Diagnostics" 10000; then
    ok_line "the Diagnostics page opens for the 200-event journal"
else
    _assert_fail "the Diagnostics page opens for the 200-event journal" \
        "the Diagnostics page title" "$(ui_dump | ui_text)"
fi
if ui_scroll_to 'class="io.github.mbanucu.terminal.TerminalView"' 12; then
    ok_line "the 200-event journal renders in a TerminalView"
else
    _assert_fail "the 200-event journal renders in a TerminalView" \
        "a read-only terminal pane" "$(ui_dump | ui_text)"
fi
ui_expect_contains "the newest row follows the bottom of the 200-event journal" \
    "$newest_prefix"
assert_dump_absent "the 200-event journal exposes no editable field" \
    'class="android.widget.EditText"'

# Read the oldest line only now: the pane is loaded and keeps everything from
# that load. The ring may have trimmed its oldest line between the 200-line
# check and the page opening, but the line named here is necessarily in the
# pane (newer than the trimmed row) or retained above it.
oldest=$(journal | head -n 1)
oldest_prefix=$(printf '%s' "$oldest" | cut -c1-35)

found=0
for _ in $(seq 1 30); do
    if ui_find "$oldest_prefix" >/dev/null 2>&1; then
        found=1
        break
    fi
    ui_journal_swipe down || break
    sleep 1
done
assert_eq "the oldest of the 200 events is reachable by scrolling back" 1 "$found"

found=0
for _ in $(seq 1 30); do
    if ui_find "$newest_prefix" >/dev/null 2>&1; then
        found=1
        break
    fi
    ui_journal_swipe up || break
    sleep 1
done
assert_eq "swiping back to the bottom reaches the newest event" 1 "$found"

if ui_scroll_to 'text="Copy journal"' 14; then
    ok_line "the 200-event journal has a reachable Copy journal action"
else
    _assert_fail "the 200-event journal has a reachable Copy journal action" \
        "the Copy journal button" "$(ui_dump | ui_text)"
fi
# Read the file before and after the tap: if the service writes between the
# read and the copy, the copied bytes still equal one of the two snapshots.
# The hash proves copy-all returns the file, not the pane's older scrollback.
copy_before=$(journal | tr -d '\r')
expected_before=$(printf '%s' "$copy_before" | sha256sum | cut -d' ' -f1)
dev_adb logcat -c >/dev/null 2>&1 || true
ui_tap "Copy journal"
copied=
deadline=$(( $(date +%s) + 10 ))
while [ "$(date +%s)" -lt "$deadline" ]; do
    copied=$(dev_adb logcat -d 2>/dev/null | tr -d '\r' \
        | grep -F 'journal copied:' | tail -n 1 || true)
    [ -n "$copied" ] && break
    sleep 1
done
copy_after=$(journal | tr -d '\r')
expected_after=$(printf '%s' "$copy_after" | sha256sum | cut -d' ' -f1)
copied_lines=$(printf '%s\n' "$copied" \
    | sed -n 's/.*journal copied: \([0-9][0-9]*\) lines.*/\1/p')
copied_hash=$(printf '%s\n' "$copied" \
    | sed -n 's/.*sha256=\([0-9a-f][0-9a-f]*\).*/\1/p')
assert_eq "copy-all returns all 200 events, not the retained history" 200 \
    "$copied_lines"
if [ "$copied_hash" = "$expected_before" ] || [ "$copied_hash" = "$expected_after" ]; then
    ok_line "copy-all is byte-identical to the run-as journal"
else
    _assert_fail "copy-all is byte-identical to the run-as journal" \
        "sha256 $expected_before (before) or $expected_after (after)" \
        "sha256 ${copied_hash:-unavailable} ($copied)"
fi

keeper mode "$restore_mode" >/dev/null
assert_eq "the previous mode is back" "$prev_mode" "$(keeper status | field mode)"
