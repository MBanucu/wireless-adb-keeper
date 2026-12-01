#!/data/data/com.termux/files/usr/bin/bash
# status.sh - the Status page as text and as a screen: every documented field,
# the port state against an independent listening check, two calls that agree,
# and the rendered Status page plus the mode switch driven by selectors.
#
# device-slow: 0
set -euo pipefail
if [ -z "${DEVICE_STATE:-}" ]; then
    echo "run through: bash tests/device.sh --only status" >&2
    exit 2
fi
# shellcheck disable=SC1091
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

first=$(keeper status)

# The unconditional fields of Keeper.status(): permission and location are
# separate because location needs Android 10+, which is the app's floor.
for key in \
    permission location wifi wireless service pinned_port tls_port mode job termux ssid sdk \
    profiles profile_active \
    ; do
    count=$(printf '%s\n' "$first" | grep -c "^$key=" || true)
    assert_eq "status has the '$key' field once" 1 "$count"
done
mode=$(printf '%s\n' "$first" | field mode)
if [ "$mode" = local-only ]; then
    count=$(printf '%s\n' "$first" | grep -c '^local_link=' || true)
    assert_eq "local-only status has the 'local_link' field once" 1 "$count"
fi

diag=$(keeper diag)
port=$(printf '%s\n' "$diag" | field port_5555)
status_port=$(printf '%s\n' "$first" | field pinned_port)
assert_eq "diag has a port_5555 field" 1 "$([ -n "$port" ] && echo 1 || echo 0)"
assert_eq "status pinned_port matches diag port_5555" "$port" "$status_port"
tls=$(printf '%s\n' "$diag" | field tls_port)
assert_eq "diag has a tls_port field" 1 "$([ -n "$tls" ] && echo 1 || echo 0)"

# PinnedPort.state() is refreshed by the monitor's tick, so it can lag the
# socket by one interval after adbd comes back. Wait for the cached value and
# the independent probe to agree instead of sampling one instant.
port_expected() {
    case $1 in
        'listening on 5555'*) printf '1\n' ;;
        *) printf '0\n' ;;
    esac
}
expected=0
deadline=$(( $(date +%s) + 15 ))
while :; do
    diag=$(keeper diag)
    port=$(printf '%s\n' "$diag" | field port_5555)
    expected=$(port_expected "$port")
    listening=0
    if port_listening; then
        listening=1
    fi
    if [ "$listening" -eq "$expected" ]; then
        break
    fi
    if [ "$(date +%s)" -ge "$deadline" ]; then
        break
    fi
    sleep 1
done
case $port in
    'listening on 5555'*)
        assert_eq "port_5555 says listening and 5555 accepts" 1 "$listening"
        ;;
    *)
        assert_eq "port_5555 says not listening and 5555 is closed" 0 "$listening"
        ;;
esac

first=$(keeper status)
second=$(keeper status)
# last_result is the last connect outcome, local_link is a live network state,
# and pinned_port/tls_port follow the monitor's tick; all may legitimately
# change between two calls. Everything else is saved configuration and must agree.
normalize() {
    grep -v -E '^(last_result|local_link|pinned_port|tls_port)=' || true
}
diff_out=$(diff -u \
    <(printf '%s\n' "$first" | normalize) \
    <(printf '%s\n' "$second" | normalize) || true)
assert_eq "two status calls agree (ignoring last_result/local_link/pinned_port/tls_port)" "" "$diff_out"

# ---------------------------------------------------------- semantic UI
# The Status page and the mode switch are the two rendered checks. Each one
# names the text it expects; with the recorder that is one ui_sequence call
# (tap-text/wait/expect), and without it the same selector is found in a
# uiautomator dump. Neither path writes a coordinate in this file.
mode=$(keeper status | field mode)
case $mode in
    auto-connect) other=local-only ;;
    local-only)   other=auto-connect ;;
    *) _assert_fail "the mode is readable" "auto-connect or local-only" "$mode" ;;
esac
caption="Live state of the keeper. Green means healthy."

_last "am start -n $PKG/.MainActivity"
dev_adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
if ui_tap_until "Status" "$caption" 15000; then
    ok_line "the app opens on the Status page"
else
    _assert_fail "the app opens on the Status page" \
        "the Status caption" "$(ui_dump | ui_text)"
fi

ui_expect_text "the rendered page names the keeper" "WIRELESS ADB KEEPER"
ui_expect_text "the rendered page shows the service row" "Service"
ui_expect_text "the rendered page shows the mode row" "Mode"
ui_expect_text "the rendered page shows $mode" "$mode"

if ui_tap_until "Connect" "Connect mode: $mode" 15000; then
    ok_line "the Connect tab shows the mode switch"
else
    _assert_fail "the Connect tab shows the mode switch" \
        "Connect mode: $mode" "$(ui_dump | ui_text)"
fi

if ui_tap_until "Connect mode: $mode" "Connect mode: $other" 15000; then
    ok_line "the mode switch renders $other"
else
    _assert_fail "the mode switch renders $other" \
        "Connect mode: $other" "$(ui_dump | ui_text)"
fi

deadline=$(( $(date +%s) + 10 ))
while [ "$(keeper status | field mode)" != "$other" ] \
        && [ "$(date +%s)" -lt "$deadline" ]; do
    sleep 1
done
assert_eq "the mode switch changes the provider mode" "$other" \
    "$(keeper status | field mode)"

if ui_tap_until "Connect mode: $other" "Connect mode: $mode" 15000; then
    ok_line "the mode switch renders $mode again"
else
    _assert_fail "the mode switch renders $mode again" \
        "Connect mode: $mode" "$(ui_dump | ui_text)"
fi

deadline=$(( $(date +%s) + 10 ))
while [ "$(keeper status | field mode)" != "$mode" ] \
        && [ "$(date +%s)" -lt "$deadline" ]; do
    sleep 1
done
assert_eq "the saved mode is back after the switch" "$mode" \
    "$(keeper status | field mode)"

if ui_tap_until "Status" "$caption" 10000; then
    ok_line "the Status tab comes back"
else
    _assert_fail "the Status tab comes back" \
        "the Status caption" "$(ui_dump | ui_text)"
fi
ui_expect_text "the restored page shows $mode" "$mode"
