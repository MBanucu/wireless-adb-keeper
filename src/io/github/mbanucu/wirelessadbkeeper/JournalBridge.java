package io.github.mbanucu.wirelessadbkeeper;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * The seam between the always-compiled Diagnostics page and the Gradle-only
 * read-only terminal panes.
 *
 * <p>{@code build.sh} compiles {@code src/} with javac and no dependency
 * resolution, and {@code tests/unit.sh} does the same. Neither can resolve
 * {@code io.github.mbanucu:android-accessible-terminal}, so the panes live in
 * {@code src-journal/} and only the Gradle build adds that directory. This
 * class names the implementation without a compile-time reference, which keeps
 * the bootstrap APK buildable and gives its Diag page a plain scrollable text
 * fallback instead of a {@link NoClassDefFoundError}.
 *
 * <p>The Gradle build compiles both, so the library API is still checked by
 * javac; only the bootstrap's link is loose. This is the same seam #113 used for
 * {@code blackview-autostart} and #131 uses for the journal.
 */
final class JournalBridge {

    /** The Gradle-only class; absent from the bootstrap APK by construction. */
    private static final String IMPLEMENTATION =
            "io.github.mbanucu.wirelessadbkeeper.JournalPanes";

    /** The library's view class, named rather than imported for the fallback path. */
    private static final String TERMINAL_CLASS =
            "io.github.mbanucu.terminal.TerminalView";

    private static final String CLIP_LABEL = "Wireless ADB Keeper journal";

    private static volatile Boolean available;

    private JournalBridge() {
    }

    /** Whether this APK was built with the library and its implementation. */
    static boolean available() {
        Boolean known = available;
        if (known == null) {
            try {
                Class.forName(IMPLEMENTATION, false, JournalBridge.class.getClassLoader());
                known = Boolean.TRUE;
            } catch (ClassNotFoundException | LinkageError missing) {
                known = Boolean.FALSE;
            }
            available = known;
        }
        return known;
    }

    /**
     * One read-only pane. The Gradle build returns a {@code TerminalView}; the
     * bootstrap returns a scrollable monospace fallback so the journal is still
     * readable without the dependency.
     */
    static View create(Context c) {
        if (available()) {
            try {
                Class<?> implementation = implementation();
                Method create = implementation.getMethod("create", Context.class);
                Object view = create.invoke(null, c);
                if (view instanceof View) {
                    return (View) view;
                }
            } catch (InvocationTargetException failed) {
                // A broken pane must not take the whole Diag page down. The
                // fallback keeps the journal text readable and copyable.
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException
                     | LinkageError broken) {
                // Same fallback: the seam is optional, the page is not.
            }
        }
        return fallback(c);
    }

    /**
     * Replaces a pane's text. The Gradle implementation appends only new lines
     * when the journal grew, so a reader who scrolled up keeps their place.
     */
    static void setText(View view, String text) {
        if (view == null) {
            return;
        }
        String value = text == null ? "" : text;
        if (TERMINAL_CLASS.equals(view.getClass().getName())) {
            try {
                Method setText = implementation().getMethod(
                        "setText", View.class, String.class);
                setText.invoke(null, view, value);
                return;
            } catch (InvocationTargetException failed) {
                throw rethrow(failed);
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException
                     | LinkageError broken) {
                throw new IllegalStateException(
                        "journal pane is present but unusable: " + broken);
            }
        }
        TextView fallback = fallbackText(view);
        if (fallback != null) {
            fallback.setText(value);
        }
    }

    /**
     * Copies the whole journal exactly as the file holds it. Selection copy
     * stays inside the terminal view; this is the app's copy-all action.
     */
    static boolean copyAll(View view) {
        if (view == null) {
            return false;
        }
        if (TERMINAL_CLASS.equals(view.getClass().getName())) {
            try {
                Method copyAll = implementation().getMethod("copyAll", View.class);
                return Boolean.TRUE.equals(copyAll.invoke(null, view));
            } catch (InvocationTargetException failed) {
                throw rethrow(failed);
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException
                     | LinkageError broken) {
                throw new IllegalStateException(
                        "journal pane is present but unusable: " + broken);
            }
        }
        TextView fallback = fallbackText(view);
        if (fallback == null) {
            return false;
        }
        CharSequence text = fallback.getText();
        return text != null && text.length() > 0
                && copy(view.getContext(), text.toString());
    }

    private static Class<?> implementation() throws ClassNotFoundException {
        return Class.forName(IMPLEMENTATION, true, JournalBridge.class.getClassLoader());
    }

    private static RuntimeException rethrow(InvocationTargetException failed) {
        Throwable cause = failed.getCause();
        if (cause instanceof RuntimeException) return (RuntimeException) cause;
        if (cause instanceof Error) throw (Error) cause;
        return new IllegalStateException(cause);
    }

    private static boolean copy(Context c, String text) {
        try {
            ClipboardManager clipboard = (ClipboardManager)
                    c.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) {
                return false;
            }
            clipboard.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * The dependency-free bootstrap's pane: a plain scrollable monospace block.
     * It has no keyboard and no editable node, so the bootstrap behaves like a
     * read-only log even though it cannot draw the library's grid.
     */
    private static View fallback(Context c) {
        ScrollView scroll = new ScrollView(c);
        TextView text = new TextView(c);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        text.setTextColor(0xFF111827);
        text.setLineSpacing(dp(c, 2), 1f);
        text.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        text.setBackgroundColor(0xFFF3F4F6);
        scroll.addView(text);
        return scroll;
    }

    private static TextView fallbackText(View view) {
        if (view instanceof TextView) {
            return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            if (group.getChildCount() == 1 && group.getChildAt(0) instanceof TextView) {
                return (TextView) group.getChildAt(0);
            }
        }
        return null;
    }

    private static int dp(Context c, int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                c.getResources().getDisplayMetrics());
    }
}
