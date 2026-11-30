#!/data/data/com.termux/files/usr/bin/bash
# diagui.sh - the long Diag journal as the read-only AAT pane: row nodes,
# scrollback, copy-all, selection copy and no keyboard.
#
# cap.sh fills the 200-event ring first under --slow. With a shorter journal the
# long-pane checks cannot run, so this suite says so and exits green only as an
# explicit skip; it never turns a missing fixture into a pass.
#
# device-slow: 1
set -euo pipefail
if [ -z "${DEVICE_STATE:-}" ]; then
    echo "run through: bash tests/device.sh --slow (or --slow --only cap,diagui)" >&2
    exit 2
fi
# shellcheck disable=SC1091
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

# `adb shell` can translate NL to CRLF on its PTY; the app and the clipboard
# hold bare LF, so the test compares the run-as text with the PTY noise removed.
read_journal() {
    journal | tr -d '\r'
}

journal_text=$(read_journal)
journal_lines=$(printf '%s\n' "$journal_text" | grep -c . || true)
if [ "$journal_lines" -lt 200 ]; then
    # The runner reads a suite that did nothing as blocked (exit 3); exit 0
    # here would turn a missing fixture into a pass, which the header promises
    # it never does.
    blocked "long journal" "the 200-event fixture is missing (${journal_lines} lines); run --slow (or --slow --only cap,diagui) so cap.sh runs first"
fi

# --------------------------------------------------------------- tree helpers
# ui_tree is the recorder's XML while screenstream is active and uiautomator
# otherwise; both spell one node per line with the same bounds attribute, so
# these helpers do not care which tier is running.
screen_size() {
    local size
    if [ -n "${SCREEN_DIMS:-}" ]; then
        printf '%s\n' "$SCREEN_DIMS"
        return 0
    fi
    size=$(dev_adb shell wm size 2>/dev/null | tr -d '\r' | tail -n 1) || return 1
    size=${size##*: }
    size=${size##* }
    case $size in
        *x*) SCREEN_DIMS=$size ;;
        *) return 1 ;;
    esac
    printf '%s\n' "$SCREEN_DIMS"
}

rect_of() {
    printf '%s\n' "$1" \
        | sed -n 's/.*bounds="\[\([-0-9]*\),\([-0-9]*\)\]\[\([-0-9]*\),\([-0-9]*\)\]".*/\1 \2 \3 \4/p' \
        | head -n 1
}

rect_on_screen() {
    local rect=$1 size width height x1 y1 x2 y2
    read -r x1 y1 x2 y2 <<< "$rect"
    size=$(screen_size) || return 1
    width=${size%x*}
    height=${size#*x}
    [ "$x2" -gt "$x1" ] && [ "$y2" -gt "$y1" ] \
        && [ "$x1" -ge 0 ] && [ "$y1" -ge 0 ] \
        && [ "$x2" -le "$width" ] && [ "$y2" -le "$height" ]
}

rect_within() {
    local outer=$1 inner=$2 ox1 oy1 ox2 oy2 ix1 iy1 ix2 iy2
    read -r ox1 oy1 ox2 oy2 <<< "$outer"
    read -r ix1 iy1 ix2 iy2 <<< "$inner"
    [ "$ix1" -ge "$ox1" ] && [ "$iy1" -ge "$oy1" ] \
        && [ "$ix2" -le "$ox2" ] && [ "$iy2" -le "$oy2" ]
}

# For a page drag, a label partially in the viewport is enough as long as its
# centre is on screen: that point is inside the label and the ScrollView.
rect_centre_on_screen() {
    local rect=$1 size width height x1 y1 x2 y2
    read -r x1 y1 x2 y2 <<< "$rect"
    size=$(screen_size) || return 1
    width=${size%x*}
    height=${size#*x}
    [ "$(( (x1 + x2) / 2 ))" -ge 0 ] \
        && [ "$(( (x1 + x2) / 2 ))" -lt "$width" ] \
        && [ "$(( (y1 + y2) / 2 ))" -ge 0 ] \
        && [ "$(( (y1 + y2) / 2 ))" -lt "$height" ]
}

find_touchable() {
    local needle=$1 xml=$2 node rect
    while IFS= read -r node; do
        [ -n "$node" ] || continue
        rect=$(rect_of "$node")
        [ -n "$rect" ] || continue
        if rect_centre_on_screen "$rect"; then
            printf '%s\n' "$node"
            return 0
        fi
    done < <(ui_find "$needle" "$xml")
    return 1
}

tap_xy() {
    local x=$1 y=$2
    if stream_is_active; then
        ui_sequence "tap $x $y"
    else
        _last "input tap $x $y"
        dev_adb shell input tap "$x" "$y"
    fi
}

swipe_xy() {
    local x1=$1 y1=$2 x2=$3 y2=$4 ms=$5
    if stream_is_active; then
        ui_sequence "swipe $x1 $y1 $x2 $y2 $ms"
    else
        _last "input swipe $x1 $y1 $x2 $y2 $ms"
        dev_adb shell input swipe "$x1" "$y1" "$x2" "$y2" "$ms"
    fi
}

tap_node() {
    local node=$1 rect x1 y1 x2 y2
    rect=$(rect_of "$node")
    [ -n "$rect" ] || return 1
    read -r x1 y1 x2 y2 <<< "$rect"
    tap_xy $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 ))
}

long_press_node() {
    local node=$1 rect x1 y1 x2 y2 x y
    rect=$(rect_of "$node")
    [ -n "$rect" ] || return 1
    read -r x1 y1 x2 y2 <<< "$rect"
    x=$(( (x1 + x2) / 2 ))
    y=$(( (y1 + y2) / 2 ))
    # AAT's long press is a still gesture; the one-pixel move keeps it a
    # MotionEvent without turning it into a drag.
    swipe_xy "$x" "$y" "$((x + 1))" "$y" 800
}

# A page swipe must start outside the journal pane, whose own touch handling
# disallows the parent ScrollView from intercepting. Section labels are the
# safe handles; they are plain TextViews, so the page gets the drag.
page_scroll_from() {
    local node=$1 rect x1 y1 x2 y2 cx cy size height target
    rect=$(rect_of "$node")
    [ -n "$rect" ] || return 1
    read -r x1 y1 x2 y2 <<< "$rect"
    cx=$(( (x1 + x2) / 2 ))
    cy=$(( (y1 + y2) / 2 ))
    size=$(screen_size) || return 1
    height=${size#*x}
    target=$(( cy - height / 3 ))
    [ "$target" -lt 40 ] && target=40
    swipe_xy "$cx" "$cy" "$cx" "$target" 300
}

page_scroll() {
    local xml node label
    xml=$(ui_tree) || return 1
    # Labels below the fold first: each drag then has the most room before the
    # top edge, and "Snapshot" is the last handle when the page is at the end.
    for label in "Newest last." "Previous build" "Actions" "Recent events" \
                 "Journal length" "Verbose logging" "Snapshot"; do
        node=$(find_touchable "$label" "$xml") || continue
        page_scroll_from "$node"
        return $?
    done
    return 1
}

# An action button by its exact text: the hint under a nearby button may quote
# the same words, and a substring hit must never turn a tap into a no-op.
find_visible_button() {
    local wanted=$1 xml=$2 node rect
    while IFS= read -r node; do
        [ -n "$node" ] || continue
        rect=$(rect_of "$node")
        [ -n "$rect" ] || continue
        if rect_on_screen "$rect"; then
            printf '%s\n' "$node"
            return 0
        fi
    done < <(printf '%s' "$xml" | ui_nodes | grep -F -- "text=\"$wanted\"")
    return 1
}

reveal_button() {
    local wanted=$1 i=0 xml node
    while [ "$i" -lt 12 ]; do
        xml=$(ui_tree) || return 1
        node=$(find_visible_button "$wanted" "$xml") || node=
        if [ -n "$node" ]; then
            printf '%s\n' "$node"
            return 0
        fi
        page_scroll || return 1
        i=$((i + 1))
    done
    return 1
}

# The pane may start below the fold even though its row nodes are in the tree.
# Scroll the page until the host itself is on screen, then its row bounds are
# usable as gesture coordinates. A pane partly above the viewport needs the page
# dragged down, a pane partly below it needs the page dragged up; using the
# generic down-only page_scroll here would push it further off the top. Returns
# the tree that shows it.
reveal_pane() {
    local i=0 xml pane rect size height x1 y1 x2 y2 cx start target
    size=$(screen_size) || return 1
    height=${size#*x}
    while [ "$i" -lt 24 ]; do
        xml=$(ui_tree) || return 1
        pane=$(pane_node "$xml") || pane=
        if [ -z "$pane" ]; then
            page_scroll || return 1
            i=$((i + 1))
            continue
        fi
        rect=$(rect_of "$pane")
        if [ -n "$rect" ]; then
            read -r x1 y1 x2 y2 <<< "$rect"
            if rect_on_screen "$rect"; then
                printf '%s\n' "$xml"
                return 0
            fi
            cx=$(( (x1 + x2) / 2 ))
            if [ "$y1" -lt 0 ]; then
                # Top above the viewport: drag the page content down.
                start=$(( y2 + 20 ))
                [ "$start" -gt "$(( height - 160 ))" ] && start=$(( height - 160 ))
                [ "$start" -lt 120 ] && start=120
                target=$(( start - height / 3 ))
                [ "$target" -lt 60 ] && target=60
            else
                # Bottom below the viewport: drag the page content up.
                start=$(( y1 - 20 ))
                [ "$start" -lt 120 ] && start=120
                target=$(( start + height / 3 ))
                [ "$target" -gt "$(( height - 60 ))" ] && target=$(( height - 60 ))
            fi
            swipe_xy "$cx" "$start" "$cx" "$target" 300
        else
            page_scroll || return 1
        fi
        i=$((i + 1))
    done
    return 1
}

journal_row_nodes() {
    printf '%s' "$1" | ui_nodes \
        | grep -E 'text="[0-9]{4}-[0-9]{2}-[0-9]{2}T' || true
}

row_text() {
    printf '%s\n' "$1" \
        | sed -n 's/.*text="\([^"]*\)".*/\1/p' \
        | sed -e 's/&lt;/</g' -e 's/&gt;/>/g' -e 's/&quot;/"/g' \
              -e "s/&apos;/'/g" -e 's/&amp;/\&/g'
}

# Where a row's text starts in the journal, 1-based. A physical row may be a
# wrapped prefix of one journal line, so the match is a prefix, not equality.
# The fixed strings avoid awk's -v escape processing for details with backslashes.
line_index() {
    ROW=$1 JOURNAL=$2 awk '
        index($0, ENVIRON["ROW"]) == 1 { print NR; exit }
    ' <<< "$JOURNAL"
}

# The current journal pane is the first TerminalView node, in page order. The
# kept previous-build pane, when present, comes after it and its rows are not
# part of the journal checks.
pane_node() {
    printf '%s' "$1" | ui_nodes \
        | grep -m 1 'class="io.github.mbanucu.terminal.TerminalView"' || true
}

pane_rows() {
    local xml=$1 pane_rect=$2 node rect
    while IFS= read -r node; do
        [ -n "$node" ] || continue
        rect=$(rect_of "$node")
        [ -n "$rect" ] || continue
        if rect_within "$pane_rect" "$rect" && rect_on_screen "$rect"; then
            printf '%s\n' "$node"
        fi
    done < <(journal_row_nodes "$xml")
}

# A drag over the pane's visible rows in the direction that reveals older
# lines: downward, which AAT counts as a positive history offset.
pane_swipe_back() {
    local xml=$1 pane_rect=$2 ms=$3 first last x fx1 fy1 fx2 fy2 lx1 ly1 lx2 ly2
    first=$(pane_rows "$xml" "$pane_rect" | head -n 1)
    last=$(pane_rows "$xml" "$pane_rect" | tail -n 1)
    [ -n "$first" ] && [ -n "$last" ] || return 1
    read -r fx1 fy1 fx2 fy2 <<< "$(rect_of "$first")"
    read -r lx1 ly1 lx2 ly2 <<< "$(rect_of "$last")"
    x=$(( (fx1 + fx2) / 2 ))
    [ "$(( ly2 - 10 ))" -gt "$(( fy1 + 10 ))" ] || return 1
    swipe_xy "$x" "$((fy1 + 10))" "$x" "$((ly2 - 10))" "$ms"
}

wait_for_note() {
    local pattern=$1 timeout_ms=${2:-5000} deadline xml text
    deadline=$(( $(date +%s) + timeout_ms / 1000 ))
    while :; do
        if xml=$(ui_tree 2>/dev/null) \
                && text=$(ui_text "$xml") \
                && printf '%s\n' "$text" | grep -Eq -- "$pattern"; then
            printf '%s\n' "$text"
            return 0
        fi
        [ "$(date +%s)" -ge "$deadline" ] && return 1
        sleep 1
    done
}

# The clipboard is read back where Android lets a shell do that. Otherwise the
# app's own read-back note is still checked, and the missing platform read is a
# named skip rather than a quiet pass.
read_clipboard() {
    local clip
    clip=$(dev_adb shell cmd clipboard get-text 2>/dev/null | tr -d '\r' || true)
    # Only the shell's own failure shapes count as unavailable. A journal line
    # may legitimately contain "Error" or "not found", so those words are not a
    # reason to skip the comparison.
    case $clip in
        ''|Unknown\ command*|*"No shell command"*|*"Permission Denial"*|\
        "ClipData {"*)
            return 1
            ;;
        *)
            printf '%s' "$clip"
            return 0
            ;;
    esac
}

ime_shown() {
    dev_adb shell dumpsys input_method 2>/dev/null \
        | tr -d '\r' \
        | sed -n 's/.*mInputShown=\(true\|false\).*/\1/p' \
        | head -n 1
}

# ------------------------------------------------------------------- the page
# A fresh activity process starts the Diag page at the top and has no keyboard
# left over from another suite. The journal is on disk, so force-stop does not
# lose the fixture.
_last "am force-stop $PKG"
dev_adb shell am force-stop "$PKG" >/dev/null 2>&1 || true
_last "am start -n $PKG/.MainActivity"
dev_adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
# The snapshot is longer than one screen on the phone, so the Recent events
# label is below the fold. Gate on the page title; reveal_pane scrolls to the
# pane from there.
if ui_tap_until "Diag" "Diagnostics" 15000; then
    ok_line "the long journal opens on the Diag page"
else
    _assert_fail "the long journal opens on the Diag page" \
        "the Diagnostics title" "$(ui_tree | ui_text)"
fi

if ! xml=$(reveal_pane); then
    _assert_fail "the journal pane scrolls into view" \
        "the read-only TerminalView on screen" "$(ui_tree | ui_text)"
fi
pane=$(pane_node "$xml")
pane_rect=$(rect_of "$pane")
rows=0
deadline=$(( $(date +%s) + 10 ))
while :; do
    if [ -n "$pane_rect" ]; then
        rows=$(pane_rows "$xml" "$pane_rect" | grep -c . || true)
    fi
    [ "$rows" -ge 5 ] && break
    [ "$(date +%s)" -ge "$deadline" ] && break
    sleep 1
    xml=$(ui_tree 2>/dev/null) || continue
    pane=$(pane_node "$xml")
    pane_rect=$(rect_of "$pane")
done
assert_eq "the 200-event journal renders as AAT row nodes" 1 \
    "$([ "$rows" -ge 5 ] && echo 1 || echo 0)"
assert_eq "the read-only journal has no editable node" 0 \
    "$(printf '%s' "$xml" | grep -c 'class="android.widget.EditText"' || true)"

first_row=$(pane_rows "$xml" "$pane_rect" | head -n 1)
last_row=$(pane_rows "$xml" "$pane_rect" | tail -n 1)
if [ -z "$first_row" ] || [ -z "$last_row" ]; then
    _assert_fail "the visible journal has rows to scroll" \
        "at least one row node" "$(journal_row_nodes "$xml" | head -n 3)"
fi

# A tap on a journal row is a tap on a log line, not a focus request. Compare
# the IME state before and after so a keyboard another suite left up cannot
# fail this check, and an IME that the tap opens still does.
ime_before=$(ime_shown)
tap_node "$first_row" >/dev/null 2>&1 || true
ime_after=$(ime_shown)
case ${ime_before:-unknown}:${ime_after:-unknown} in
    false:false)
        ok_line "tapping a journal row opens no keyboard"
        ;;
    true:true)
        skip "keyboard state" \
            "the IME was already shown before the tap; the read-only pane did not change it"
        ;;
    unknown:*|*:unknown)
        skip "keyboard state" "dumpsys input_method has no mInputShown field"
        ;;
    *)
        _assert_fail "tapping a journal row opens no keyboard" \
            "the IME stays hidden (before=${ime_before:-unknown})" \
            "$(ime_shown)"
        ;;
esac

# Scrollback: a drag that starts in the pane must move the pane's rows, not the
# page. The pane's own screen bounds stay where they were, and the top row moves
# to an older timestamp (an append would move it to a newer one). AAT counts a
# downward finger move as +offset, so the drag goes from the top row towards the
# bottom to reveal the older lines above.
xml=$(ui_tree)
before_top=$(row_text "$(pane_rows "$xml" "$pane_rect" | head -n 1)")
journal_drag=$(read_journal)
before_index=$(line_index "$before_top" "$journal_drag")
if ! pane_swipe_back "$xml" "$pane_rect" 500; then
    _assert_fail "the journal pane has room to scroll" \
        "a viewport taller than one row" "$(pane_rows "$xml" "$pane_rect" | head -n 2)"
fi
scrolled=
after_top=
deadline=$(( $(date +%s) + 10 ))
while :; do
    if scrolled=$(ui_tree 2>/dev/null); then
        after_top=$(row_text "$(pane_rows "$scrolled" "$pane_rect" | head -n 1)")
        [ -n "$after_top" ] && [ "$after_top" != "$before_top" ] && break
    fi
    scrolled=
    [ "$(date +%s)" -ge "$deadline" ] && break
    sleep 1
done
assert_eq "dragging inside the pane scrolls the journal back" 1 \
    "$([ -n "$scrolled" ] && echo 1 || echo 0)"
# The top row is a prefix of a journal line, so its 1-based position says
# whether the drag went back. Timestamps alone cannot: cap.sh writes hundreds of
# events inside the same second and uptime second.
after_index=$(line_index "$after_top" "$journal_drag")
if [ -n "$before_index" ] && [ -n "$after_index" ]; then
    assert_eq "the drag moved the pane to older rows" 1 \
        "$([ "$after_index" -lt "$before_index" ] && echo 1 || echo 0)"
else
    skip "older row ordering" \
        "the journal rotated during the drag; the top row still changed"
fi
# The host view's screen bounds do not move when its rows scroll. If the page
# ScrollView had taken the drag, these bounds would have shifted instead.
pane_after=$(pane_node "${scrolled:-}")
pane_rect_after=$(rect_of "$pane_after")
assert_eq "the page did not take the pane's drag" \
    "$pane_rect" "${pane_rect_after:-missing}"

# Scrollback reaches the oldest retained event, not just the rows next to the
# bottom: keep dragging until the pane stops moving, then the top row must be
# the first line `Diag` would read now. This is the 200-event ring, so it also
# proves the pane keeps more history than one viewport. A late event write can
# rebuild the pane at the bottom in the middle; 30 drags is well over the ~15 a
# full 200-line ring needs, and the row comparison is pane-scoped so the kept
# previous journal cannot look like a new top.
scroll_to_top() {
    local i=0 prev cur xml rect
    while [ "$i" -lt 30 ]; do
        xml=$(ui_tree) || return 1
        rect=$(rect_of "$(pane_node "$xml")") || return 1
        [ -n "$rect" ] || return 1
        prev=$(pane_rows "$xml" "$rect")
        pane_swipe_back "$xml" "$rect" 400 || return 1
        sleep 0.5
        xml=$(ui_tree) || return 1
        cur=$(pane_rows "$xml" "$rect")
        if [ "$cur" = "$prev" ]; then
            printf '%s\n' "$xml"
            return 0
        fi
        i=$((i + 1))
    done
    return 1
}
journal_before_scroll=$(read_journal)
top_xml=$(scroll_to_top) || top_xml=
if [ -z "$top_xml" ]; then
    _assert_fail "the pane scrolls back through the retained journal" \
        "a stable top after at most 30 drags" "$(ui_tree | ui_text | head -n 8)"
fi
journal_now=$(read_journal)
# A physical row is a prefix of one journal line. Comparing the whole prefix,
# not only its timestamp, keeps two events in the same second distinct. A write
# can land between the reads, so accept either first line: a rotation rebuilds
# the pane at the new oldest row, and an append leaves the old one in place.
first_line=${journal_now%%$'\n'*}
first_line_before=${journal_before_scroll%%$'\n'*}
if [ -z "$first_line" ] || [ -z "$first_line_before" ]; then
    _assert_fail "the journal is readable while the pane is open" \
        "a first journal line" "run-as returned no lines"
fi
top_pane=$(pane_node "$top_xml")
top_rect=$(rect_of "$top_pane")
top_row=$(pane_rows "$top_xml" "$top_rect" | head -n 1)
top_text=$(row_text "$top_row")
oldest_match=0
case $first_line in
    "$top_text"*) oldest_match=1 ;;
esac
case $first_line_before in
    "$top_text"*) oldest_match=1 ;;
esac
if [ -n "$top_text" ] && [ "$oldest_match" = 1 ]; then
    ok_line "the top row is the oldest retained journal line"
else
    _assert_fail "the top row is the oldest retained journal line" \
        "the start of ${first_line}" "${top_text:-no row}"
fi

# Selection: a still touch selects a word in the current pane. Copy-all runs
# first because its button is the first action and the page only scrolls down;
# the pane's selection is buffer state, so the button outside the pane does not
# clear it.
selected_row=$(pane_rows "$top_xml" "$top_rect" | sed -n '3p')
[ -n "$selected_row" ] || selected_row=$(pane_rows "$top_xml" "$top_rect" | head -n 1)
long_press_node "$selected_row" >/dev/null 2>&1 || true

# Copy-all: the note is based on the clipboard the app read back, and the exact
# clipboard text must be a snapshot of `Diag` taken around the tap. A journal
# can rotate between two reads, so accept the before or the after read.
journal_before=$(read_journal)
journal_before_lines=$(printf '%s\n' "$journal_before" | grep -c . || true)
copy_all=$(reveal_button "Copy journal") || copy_all=
if [ -z "$copy_all" ]; then
    _assert_fail "the copy-all action is reachable" \
        "the Copy journal button" "$(ui_tree | ui_text)"
fi
tap_node "$copy_all" >/dev/null 2>&1 || true
copy_note=$(wait_for_note '^Copied [0-9]+ journal lines \([0-9]+ characters\)' 8000) \
    || copy_note=
if [ -z "$copy_note" ]; then
    _assert_fail "copy-all reports the lines it read back" \
        "a Copied N journal lines note" "$(ui_tree | ui_text)"
fi
ok_line "copy-all reports the lines it read back"
copied_lines=$(printf '%s\n' "$copy_note" \
    | sed -n 's/^Copied \([0-9][0-9]*\) journal lines ([0-9][0-9]* characters)$/\1/p' \
    | head -n 1)
journal_after=$(read_journal)
journal_after_lines=$(printf '%s\n' "$journal_after" | grep -c . || true)
assert_eq "copy-all counted every journal line" 1 \
    "$([ "${copied_lines:-0}" -ge "$journal_before_lines" ] \
        && [ "${copied_lines:-0}" -le "$journal_after_lines" ] \
        && echo 1 || echo 0)"
if copied=$(read_clipboard); then
    assert_eq "the clipboard holds the journal the app counted" \
        "$copied_lines" "$(printf '%s' "$copied" | grep -c . || true)"
    if [ "$copied" = "$journal_before" ] || [ "$copied" = "$journal_after" ]; then
        ok_line "the clipboard holds exactly the run-as journal"
    else
        _assert_fail "the clipboard holds exactly the run-as journal" \
            "the text run-as read before or after the tap" \
            "$(printf '%s' "$copied" | head -c 400)"
    fi
else
    skip "journal clipboard readback" \
        "cmd clipboard get-text is unavailable on this build"
fi

# Selection copy: the long press above still owns a word; the button copies
# that range, and the note is the app's clipboard readback.
copy_node=$(reveal_button "Copy selected text") || copy_node=
if [ -z "$copy_node" ]; then
    _assert_fail "the selection copy action is reachable" \
        "the Copy selected text button" "$(ui_tree | ui_text)"
fi
tap_node "$copy_node" >/dev/null 2>&1 || true
selection_note=$(wait_for_note '^Copied selection \([0-9]+ characters\)' 8000) \
    || selection_note=
if [ -z "$selection_note" ]; then
    _assert_fail "selection copy reports the clipboard it read back" \
        "a Copied selection note" "$(ui_tree | ui_text)"
fi
ok_line "selection copy reports the clipboard it read back"
selection_chars=$(printf '%s\n' "$selection_note" \
    | sed -n 's/^Copied selection (\([0-9][0-9]*\) characters)$/\1/p' | head -n 1)
assert_eq "selection copy read a non-empty selection" 1 \
    "$([ "${selection_chars:-0}" -gt 0 ] && echo 1 || echo 0)"
if selected=$(read_clipboard); then
    # A write during the copy can rotate the oldest row out; the selection was
    # taken from the journal read before that, so both reads are valid sources.
    assert_contains "the selection clipboard holds journal text" \
        "$selected" "$journal_before"$'\n'"$journal_after"
else
    skip "selection clipboard readback" \
        "cmd clipboard get-text is unavailable on this build"
fi
