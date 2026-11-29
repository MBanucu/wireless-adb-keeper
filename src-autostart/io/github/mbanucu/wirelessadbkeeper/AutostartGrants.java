package io.github.mbanucu.wirelessadbkeeper;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.util.concurrent.atomic.AtomicReference;

import io.github.mbanucu.blackviewautostart.AutostartOutcome;
import io.github.mbanucu.blackviewautostart.AutostartService;
import io.github.mbanucu.blackviewautostart.BlackviewAutostart;

/**
 * The keeper's policy around one DokeOS autostart request.
 *
 * <p>The screen walk, row matching and settled state come from
 * {@code io.github.mbanucu:blackview-autostart}. This class keeps only what is
 * this app's: deciding when the request is asked, enabling the library's
 * accessibility service through {@code WRITE_SECURE_SETTINGS} when the app
 * holds it, resolving the app's own display label, and translating a failure
 * into the wording users and scripts already read.
 *
 * <p>This file lives in {@code src-autostart/}, which only the Gradle build
 * compiles. The dependency-free {@code build.sh} and the unit harness never see
 * the AAR; {@link AutostartBridge} is their explicit seam.
 */
public final class AutostartGrants {

    private static final String TAG = Ensurer.TAG;

    /** How long to wait for Android to report the service as enabled. */
    private static final long SERVICE_TIMEOUT_MS = 4000;

    /** How long the library may spend on the screen walk and settle the row. */
    private static final long WALK_TIMEOUT_MS = 30_000;

    /** The worker join is longer than the library's own timeout, never shorter. */
    private static final long JOIN_TIMEOUT_MS = WALK_TIMEOUT_MS + 5000;

    private AutostartGrants() {
    }

    /**
     * Ensures the row is on. Returns the control reply: {@code result=allowed}
     * or {@code result=blocked} with what was seen, or {@code error=...}.
     *
     * <p>The library owns the settled reply ({@code AutostartOutcome.format()});
     * the failures keep the app's old advice, which names {@code install.sh},
     * the component and the vendor screen. This is the same text the local
     * walker produced, so keeper.sh, install.sh and the docs do not change.
     */
    public static String ensureOn(Context c, String label) {
        String target = label == null || label.isEmpty() ? selfLabel(c) : label;

        if (!enabled(c)) {
            String problem = enableSelf(c);
            if (problem != null) {
                return AutostartReply.cannotEnable(problem, component(c));
            }
            Log.i(TAG, "autostart: enabled the accessibility service from the app");
        }

        // The settings write is accepted before AccessibilityManager sees it.
        // The old walker spent this window waiting for the service to bind; the
        // library queues a request that arrives before it is connected, so only
        // the manager check has to settle here.
        if (!awaitEnabled(c, SERVICE_TIMEOUT_MS)) {
            return AutostartReply.notConnected();
        }

        AutostartOutcome outcome = applyOnWorker(c, target);
        if (outcome == null) {
            return AutostartReply.notConnected();
        }
        Log.i(TAG, "autostart: " + outcome.format().replace('\n', ' '));
        return reply(outcome);
    }

    /**
     * The library refuses a call made on the main looper, and
     * {@link ControlReceiver} runs there while {@link ControlProvider} runs on a
     * binder thread. One worker makes both callers behave the same.
     */
    private static AutostartOutcome applyOnWorker(Context c, String label) {
        final AtomicReference<AutostartOutcome> result = new AtomicReference<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    result.set(BlackviewAutostart.apply(c, label,
                            BlackviewAutostart.MODE_ON, WALK_TIMEOUT_MS));
                } catch (Throwable thrown) {
                    failure.set(thrown);
                }
            }
        }, "keeper-autostart");
        worker.start();
        try {
            worker.join(JOIN_TIMEOUT_MS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
        Throwable thrown = failure.get();
        if (thrown != null) {
            Log.w(TAG, "autostart: apply() threw", thrown);
        }
        return result.get();
    }

    /**
     * The app's reply mapping. A settled row is the library's text, byte for
     * byte; the failures this app already had keep their old advice. The two
     * states the local walker never named, {@code UNSUPPORTED} and
     * {@code REFUSED}, keep the library's more specific message instead of
     * inventing one.
     */
    private static String reply(AutostartOutcome outcome) {
        switch (outcome.state()) {
            case ALLOWED:
            case BLOCKED:
                return outcome.format();
            case SERVICE_OFF:
            case TIMEOUT:
                return AutostartReply.notConnected();
            case NOT_FOUND:
                return AutostartReply.notOnScreen(outcome.label());
            case NO_SWITCH:
                return AutostartReply.noSwitch(outcome.label());
            case ERROR:
                // The one ERROR the old walker had a sentence for is the list
                // not opening. A walk that throws inside the library keeps its
                // own message: the old walker's wording ("the switch refused
                // the click") described a node action the library no longer
                // performs, so pretending it happened would be worse.
                if (outcome.message() != null
                        && outcome.message().contains("list not reachable")) {
                    return AutostartReply.screenDidNotOpen();
                }
                return outcome.format();
            case UNSUPPORTED:
            case REFUSED:
            default:
                return outcome.format();
        }
    }

    /** The component the secure setting has to name. */
    static String component(Context c) {
        return new ComponentName(c, AutostartService.class).flattenToString();
    }

    /** Whether the system currently has the library's service enabled. */
    static boolean enabled(Context c) {
        try {
            if (Settings.Secure.getInt(c.getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                return false;
            }
            String list = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return list != null && list.contains(component(c));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Adds the library's service to the enabled list when the app may write
     * secure settings. Returns null on success, or why the write did not take.
     *
     * <p>This is the half of the setup that usually needs adb: the app holds
     * WRITE_SECURE_SETTINGS only because install.sh granted it, so on a stock
     * build this returns the SecurityException and install.sh does the write.
     */
    static String enableSelf(Context c) {
        ContentResolver cr = c.getContentResolver();
        String self = component(c);
        try {
            String list = Settings.Secure.getString(cr,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (list == null || !list.contains(self)) {
                String joined = list == null || list.isEmpty() ? self : list + ":" + self;
                Settings.Secure.putString(cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, joined);
            }
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
        } catch (Throwable t) {
            return t.toString();
        }
        // The write can be accepted and then reverted by the accessibility
        // manager, so the answer comes from reading it back, not from the call.
        if (!enabled(c)) return "the system kept the previous accessibility setting";
        return null;
    }

    /** Waits for AccessibilityManager to agree that the service is enabled. */
    private static boolean awaitEnabled(Context c, long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < deadline) {
            if (BlackviewAutostart.isAccessibilityEnabled(c)) return true;
            sleep(100);
        }
        return false;
    }

    /** The label the vendor list shows for this app. */
    static String selfLabel(Context c) {
        try {
            PackageManager pm = c.getPackageManager();
            CharSequence label = pm.getApplicationLabel(
                    pm.getApplicationInfo(c.getPackageName(), 0));
            if (label != null && label.length() > 0) return label.toString();
        } catch (Throwable ignored) {
            // The manifest label is what the list shows; a lookup failure is not
            // a reason to skip the setup, only to use the default.
        }
        return "Wireless ADB Keeper";
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
