package io.github.mbanucu.wirelessadbkeeper;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.mbanucu.terminal.TerminalView;

/**
 * The Gradle-only implementation of the Diagnostics journal panes.
 *
 * <p>This is reached through {@link JournalBridge}; {@code src/} never names
 * {@link TerminalView} so the dependency-free {@code build.sh} keeps compiling.
 * The pane is read-only: no caret, no prompt node, no keyboard, but touch
 * scroll, long-press selection and the selection copy still work.
 *
 * <p>The journal remains the store. This class is given the string
 * {@code Diag.journal()} returns and only displays it; appending a new line is
 * the one change that reaches the view, and it never writes anything back.
 */
public final class JournalPanes {

    /** A pane keeps the whole 200-event journal even after a future cap grows. */
    private static final int HISTORY_LIMIT = 5000;

    private static final String CLIP_LABEL = "Wireless ADB Keeper journal";

    /**
     * What each pane was loaded from. {@link #setText} uses it to append only
     * the new lines, so refreshing while a reader is scrolled up does not move
     * their row. {@link #copyAll} uses it as the source of truth: the terminal
     * keeps rows that the 200-event ring has already dropped, and copy-all must
     * return the file the device suite reads through {@code run-as}. The keys
     * are weak: the activity owns the panes.
     */
    private static final Map<TerminalView, String> LOADED = new WeakHashMap<>();

    private JournalPanes() {
    }

    /**
     * One pane. The terminal must not hand vertical swipes to the page's
     * ScrollView: its own scrollback is the point of the pane. Other parts of
     * the Diag page still scroll normally.
     */
    @SuppressLint("ClickableViewAccessibility")
    public static View create(Context c) {
        TerminalView view = new TerminalView(c);
        view.setReadOnly(true);
        view.setHistoryLimit(HISTORY_LIMIT);
        // The journal is reread on refresh; announcing every appended row would
        // make TalkBack repeat the whole block instead of leaving the reader to
        // move through the rows.
        view.setAnnounceOutput(false);
        view.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        if (v.getParent() != null) {
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (v.getParent() != null) {
                            v.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        break;
                    default:
                        break;
                }
                // False keeps the terminal's own onTouchEvent in charge.
                return false;
            }
        });
        return view;
    }

    /**
     * Shows the journal text. A source that only grew appends its new lines, so
     * a reader who scrolled up keeps their row; a rewrite (the previous build,
     * a retention change) reloads and returns to the newest line.
     */
    public static void setText(View view, String text) {
        if (!(view instanceof TerminalView)) {
            return;
        }
        TerminalView terminal = (TerminalView) view;
        String value = text == null ? "" : text;
        String shown = LOADED.get(terminal);
        String[] next = lines(value);
        String[] old = shown == null ? new String[0] : lines(shown);
        int keep = overlap(old, next);
        if (shown != null && value.equals(shown)) {
            return;
        }
        if (shown == null || keep == 0 || next.length < old.length) {
            terminal.clear();
            append(terminal, next, 0);
            terminal.scrollToBottom();
        } else if (keep < next.length) {
            append(terminal, next, keep);
        }
        LOADED.put(terminal, value);
    }

    /**
     * Puts the journal on the clipboard exactly as the file holds it. The
     * terminal can keep older rows after the ring trims, so {@code screenText()}
     * is not the source here. Selection copy is separate and stays inside the
     * terminal view.
     */
    public static boolean copyAll(View view) {
        if (!(view instanceof TerminalView)) {
            return false;
        }
        TerminalView terminal = (TerminalView) view;
        String text = LOADED.containsKey(terminal)
                ? LOADED.get(terminal) : terminal.screenText();
        if (text == null) {
            text = "";
        }
        try {
            ClipboardManager clipboard = (ClipboardManager)
                    view.getContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) {
                return false;
            }
            clipboard.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text));
            int count = text.isEmpty() ? 0 : text.split("\n", -1).length;
            Log.i(Ensurer.TAG, "journal copied: " + count + " lines, "
                    + text.length() + " chars, sha256=" + sha256(text));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** A stable fingerprint for the device suite; the text itself is not logged. */
    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            char[] hex = "0123456789abcdef".toCharArray();
            StringBuilder out = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                out.append(hex[(b >> 4) & 0x0f]).append(hex[b & 0x0f]);
            }
            return out.toString();
        } catch (Exception unavailable) {
            return "unavailable";
        }
    }

    /**
     * The lines of a journal string, in file order. The split keeps empty
     * entries so {@link #overlap} compares the same shape; {@link #append}
     * skips them before they reach the terminal.
     */
    private static String[] lines(String text) {
        if (text.isEmpty()) {
            return new String[0];
        }
        return text.split("\n", -1);
    }

    /**
     * How many trailing lines of {@code old} are the leading lines of
     * {@code next}. A full prefix match means the journal only grew; a partial
     * match means the ring dropped old lines and the pane can still append.
     */
    private static int overlap(String[] old, String[] next) {
        int most = Math.min(old.length, next.length);
        for (int count = most; count > 0; count--) {
            boolean same = true;
            for (int i = 0; i < count; i++) {
                if (!old[old.length - count + i].equals(next[i])) {
                    same = false;
                    break;
                }
            }
            if (same) {
                return count;
            }
        }
        return 0;
    }

    private static void append(TerminalView terminal, String[] lines, int from) {
        for (int i = from; i < lines.length; i++) {
            // DiagJournal.read() drops blank lines; do the same here so the
            // rendered rows match the file the device suite reads through
            // run-as.
            if (!lines[i].isEmpty()) {
                terminal.appendLine(lines[i]);
            }
        }
    }
}
