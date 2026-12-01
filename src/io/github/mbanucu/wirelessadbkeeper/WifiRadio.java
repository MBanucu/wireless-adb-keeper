package io.github.mbanucu.wirelessadbkeeper;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import io.github.mbanucu.termux.TermuxCommand;
import io.github.mbanucu.termux.TermuxContract;
import io.github.mbanucu.termux.TermuxIntentSpec;
import io.github.mbanucu.termux.TermuxResult;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Turns the Wi-Fi radio on.
 *
 * Apps lost the right to toggle Wi-Fi in Android 10. The canonical Gradle build
 * therefore opens the app's own trusted TLS connection and sends
 * {@code shell:svc wifi enable}, which works before Termux is paired or even
 * installed. Termux stays the fallback for an install whose app key is not
 * paired and for the dependency-free {@code build.sh} APK, and the Wi-Fi panel
 * remains the last resort for a tap by the user.
 *
 * <p>The journal names the client that took the request ({@link WifiRoute}),
 * so a failed Wi-Fi-on is not ambiguous between the app key and Termux.
 */
public final class WifiRadio {
    /** The Termux-side script name; the result parser lives in the library. */
    static final String SCRIPT_NAME = "wifi-on.sh";
    /** Copied next to pin-adb-port.sh by the checkout's install step. */
    private static final String SCRIPT =
            TermuxContract.DEFAULT_HOME + "/wireless-adb-keeper/" + SCRIPT_NAME;
    /** The Gradle-only transport, reached by name so build.sh still compiles. */
    private static final String TLS_WIFI_CLASS =
            "io.github.mbanucu.wirelessadbkeeper.TlsWifiTransport";

    /** Latest RESULT line Termux sent back for wifi-on.sh. */
    private static volatile TermuxResult lastResult;
    /** The last client that took a Wi-Fi-on request; "none" before one does. */
    private static volatile String lastClient = "none";
    /** Termux < 0.109 cannot report a result; log that once per process. */
    private static boolean oldTermuxLogged = false;
    /** Each pending intent needs its own request code or only the first result arrives. */
    private static final AtomicInteger RESULT_REQUEST = new AtomicInteger(
            (int) (SystemClock.elapsedRealtime() & 0x7fffffff));

    private WifiRadio() {}

    /** The script's own last RESULT line, or "none" before one arrives. */
    public static String result() {
        TermuxResult r = lastResult;
        return r == null ? "none" : r.uiLine();
    }

    /** The client that last took a Wi-Fi-on request, or "none". */
    public static String client() {
        return lastClient;
    }

    /** True when Termux is installed, whether or not it may run our script. */
    public static boolean hasTermux(Context c) {
        try {
            c.getPackageManager().getPackageInfo(TermuxContract.PACKAGE, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** True when Termux can run the optional wifi-on.sh helper. */
    public static boolean termuxUsable(Context c) {
        return hasTermux(c) && hasTermuxPermission(c);
    }

    private static boolean hasTermuxPermission(Context c) {
        return c.checkSelfPermission(TermuxContract.PERMISSION_RUN_COMMAND)
                == PackageManager.PERMISSION_GRANTED;
    }

    static void recordResult(TermuxResult r) {
        if (r == null || !r.isScript(SCRIPT_NAME)) return;
        lastResult = r;
    }

    /**
     * Asks for Wi-Fi to be switched on.
     *
     * @return a line to show the user, or {@code null} when the caller should
     *         open the Wi-Fi panel instead.
     */
    public static String enable(Context c) {
        WifiTransport tls = tlsTransport(c);
        boolean termux = termuxUsable(c);
        for (WifiRoute.Client route : WifiRoute.order(Build.VERSION.SDK_INT < 29,
                tls != null, termux)) {
            switch (route) {
                case WIFI_MANAGER:
                    if (enableWithManager(c)) {
                        took(c, route, "setWifiEnabled(true)");
                        return "Wi-Fi turning on";
                    }
                    break;
                case APP_TLS:
                    if (tls.enable()) {
                        took(c, route, "sent `svc wifi enable` over the app's trusted TLS key");
                        return "Asked the app's ADB key to turn Wi-Fi on";
                    }
                    // Pairing journals the specific reason (untrusted, timeout,
                    // or no endpoint); fall through to the Termux fallback.
                    break;
                case TERMUX:
                    if (askTermux(c, SCRIPT)) {
                        took(c, route, "asked Termux to run wifi-on.sh");
                        return "Asked Termux to turn Wi-Fi on";
                    }
                    String fix = "set allow-external-apps=true in ~/.termux/termux.properties; "
                            + PermissionAudit.grantCommand(c.getPackageName(),
                                    PermissionAudit.RUN_COMMAND);
                    Diag.warn(c, "wifi.on.run_refused",
                            "Termux RUN_COMMAND was refused; fix: " + fix);
                    return "Could not reach Termux; fix: " + fix;
                case PANEL:
                    lastClient = route.label();
                    Diag.verbose(c, VerboseLog.WIFI,
                            "wifi client=panel no transport took the request");
                    break;
            }
        }
        return null;
    }

    /** The settings screen that lets the user switch Wi-Fi on by hand. */
    public static Intent panel() {
        Intent intent;
        if (Build.VERSION.SDK_INT >= 29) {
            intent = new Intent(Settings.Panel.ACTION_WIFI);
        } else {
            intent = new Intent(Settings.ACTION_WIFI_SETTINGS);
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    @SuppressWarnings("deprecation")
    private static boolean enableWithManager(Context c) {
        WifiManager wifi = (WifiManager) c.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        return wifi != null && wifi.setWifiEnabled(true);
    }

    /**
     * Names the client in the journal and diagnostics. The request itself has
     * only left the app; whether the radio ends up on is still Android's job.
     */
    private static void took(Context c, WifiRoute.Client route, String detail) {
        lastClient = route.label();
        Diag.info(c, route.journalCode(), detail);
        Diag.verbose(c, VerboseLog.WIFI, "wifi client=" + route.label() + " " + detail);
    }

    private static boolean askTermux(Context c, String script) {
        // The published library owns the component, action and extras. The
        // pending intent stays here: it is this app's result service, and using
        // the command's callback overload would move delivery into the
        // library's own service.
        Intent intent = TermuxCommand.builder(c)
                .script(script)
                .workdir(TermuxContract.DEFAULT_HOME)
                .background(true)
                // 0 = do not touch sessions, the script runs without a terminal.
                .sessionAction(0)
                .build()
                .build();
        intent.putExtra(TermuxIntentSpec.EXTRA_PENDING_INTENT,
                resultPendingIntent(c, script));
        if (!supportsResult(c)) {
            logOldTermux(c);
        }
        try {
            c.startService(intent);
            Log.i(Ensurer.TAG, "asked Termux to run " + script);
            return true;
        } catch (Exception e) {
            // Android 8+ refuses a background service start; only the monitor
            // service (a foreground service) and the UI are allowed to ask.
            Log.w(Ensurer.TAG, "wifi: Termux not started from this state: " + e);
            return false;
        }
    }

    /**
     * One-shot pending intent for {@link TermuxResultService}. The request code
     * has to differ per execution: with the same code, Termux's second result
     * would land on a consumed one-shot intent. FLAG_MUTABLE is required so
     * Termux can attach the result bundle it builds.
     */
    private static PendingIntent resultPendingIntent(Context c, String script) {
        Intent result = new Intent(c, TermuxResultService.class);
        result.putExtra(TermuxResultService.EXTRA_SCRIPT, script);
        int flags = PendingIntent.FLAG_ONE_SHOT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        return PendingIntent.getService(c, RESULT_REQUEST.getAndIncrement(), result, flags);
    }

    /** Termux 0.109 added the result bundle; older builds ignore the extra. */
    private static boolean supportsResult(Context c) {
        return TermuxContract.supportsResult(termuxVersion(c));
    }

    private static void logOldTermux(Context c) {
        synchronized (WifiRadio.class) {
            if (oldTermuxLogged) return;
            oldTermuxLogged = true;
        }
        Diag.warn(c, "wifi.no_result", "Termux " + termuxVersion(c)
                + " predates RUN_COMMAND results; the Wi-Fi script result will not arrive");
    }

    private static String termuxVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(TermuxContract.PACKAGE, 0).versionName;
        } catch (Exception e) {
            return "unknown";
        }
    }

    /**
     * Loads the Gradle-only in-app transport. The dependency-free build has no
     * such class, so the optional Termux helper or the Wi-Fi panel is all that
     * remains there.
     */
    private static WifiTransport tlsTransport(Context c) {
        try {
            Class<?> cls = Class.forName(TLS_WIFI_CLASS);
            return (WifiTransport) cls.getConstructor(Context.class).newInstance(c);
        } catch (Throwable e) {
            Log.d(Ensurer.TAG, "no in-app Wi-Fi transport: " + e);
            return null;
        }
    }
}
