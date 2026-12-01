#!/data/data/com.termux/files/usr/bin/bash
# journal.sh - the Diag journal as a screen: read-only rows, no editable field,
# the newest line reachable without a keyboard, and copy-all logging the line
# count of the same journal `run-as` reads.
#
# The 200-event scrollback check lives in cap.sh, where the ring is already full.
# device-slow: 0
set -euo pipefail
if [ -z "${DEVICE_STATE:-}" ]; then
    echo "run through: bash tests/device.sh --only journal" >&2
    exit 2
fi
# shellcheck disable=SC1091
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

# A cold start is the one deterministic way to have svc.start and svc.mode at
# the end of a short journal, and it leaves the service in a known state.
force_stop_app
keeper start >/dev/null
assert_eq "the monitor service is running" 1 \
    "$(wait_for_service 20 && echo 1 || echo 0)"
sleep 1

journal_text=$(journal)
assert_eq "the journal is not empty" 1 \
    "$([ -n "$journal_text" ] && echo 1 || echo 0)"
newest=$(printf '%s\n' "$journal_text" | tail -n 1)
prefix=$(printf '%s' "$newest" | cut -c1-35)

_last "am start -n $PKG/.MainActivity"
dev_adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
if ui_tap_until "Diag" "Diagnostics" 10000; then
    ok_line "the journal page opens"
else
    _assert_fail "the journal page opens" \
        "the Diagnostics page title" "$(ui_dump | ui_text)"
fi
if ui_scroll_to 'text="RECENT EVENTS"' 12; then
    ok_line "the Diag page reaches the Recent events section"
else
    _assert_fail "the Diag page reaches the Recent events section" \
        "the RECENT EVENTS label" "$(ui_dump | ui_text)"
fi
if ui_scroll_to 'class="io.github.mbanucu.terminal.TerminalView"' 12; then
    ok_line "the journal renders in a TerminalView"
else
    _assert_fail "the journal renders in a TerminalView" \
        "a read-only terminal pane" "$(ui_dump | ui_text)"
fi

ui_expect_contains "the newest journal line is a row node" "$prefix"
row=$(ui_find "$prefix" || true)
assert_contains "the journal row is a TextView, not an input" \
    'class="android.widget.TextView"' "$row"
assert_dump_absent "the journal exposes no editable field" \
    'class="android.widget.EditText"'

# Tap the row: a read-only pane must not open the IME. The point comes from the
# row's own bounds, so this stays a selector check, not a hard-coded coordinate.
_ui_tap_point "$prefix" >/dev/null 2>&1 || true
sleep 1
ime=$(dev_adb shell dumpsys input_method 2>/dev/null | tr -d '\r' | grep -c 'mInputShown=true' || true)
assert_eq "tapping a journal row opens no keyboard" 0 "$ime"

# Copy-all is on the page below the pane; scroll the gutter until the button is
# fully visible, then compare the line count it logged with the file.
if ui_scroll_to 'text="Copy journal"' 14; then
    ok_line "the Copy journal action is reachable"
else
    _assert_fail "the Copy journal action is reachable" \
        "the Copy journal button" "$(ui_dump | ui_text)"
fi
before=$(journal | grep -c . || true)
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
after=$(journal | grep -c . || true)
copied_lines=$(printf '%s\n' "$copied" \
    | sed -n 's/.*journal copied: \([0-9][0-9]*\) lines.*/\1/p')
assert_eq "copy-all logs a line count" 1 \
    "$([ -n "$copied_lines" ] && echo 1 || echo 0)"
assert_eq "copy-all covers the journal file's lines" 1 \
    "$([ -n "$copied_lines" ] && [ "$copied_lines" -ge "$before" ] \
        && [ "$copied_lines" -le "$after" ] && echo 1 || echo 0)"
