package io.github.mbanucu.wirelessadbkeeper;

import android.content.Context;
import android.os.SystemClock;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Keeps adbd listening on a fixed TCP port, so `adb connect <phone>:5555` keeps
 * working across adbd restarts.
 *
 * `adb tcpip 5555` is an adb service request: it needs an adb client and a key
 * adbd accepts. The Gradle build has both in-process: it opens the trusted TLS
 * connection with the app's device-protected key and asks for `tcpip:5555`
 * directly, including before the first unlock. Every decision — when to ask,
 * how often, whether a transport exists — stays here.
 * {@link PinTransport} is the seam. The dependency-free {@code build.sh} APK
 * has no client and therefore does not pin; it reports that instead of falling
 * back to a Termux script.
 */
public final class PinnedPort {
    public static final int PORT = 5555;

    /** Asked again only after this long, so a stuck adbd is not hammered. */
    private static final long MIN_INTERVAL_MS = 30_000L;
    /** The Gradle-only transport, reached by name so build.sh still compiles. */
    private static final String TLS_PIN_CLASS =
            "io.github.mbanucu.wirelessadbkeeper.TlsPinTransport";

    /**
     * Guards {@link #lastTlsAsk} and {@link #state}. Never held across a socket
     * probe or a TLS request: the lock only claims the interval after the probe
     * has already shown the port closed.
     */
    private static final Object LOCK = new Object();

    /** The in-app TLS attempt has its own interval. */
    private static long lastTlsAsk = 0L;
    /** Volatile so {@link #state()} reads it without taking the lock. */
    private static volatile String state = "not checked";
    /** Last pin event, so the 10 s probe does not repeat an unchanged reason. */
    private static String lastJournal = "";

    private PinnedPort() {}

    public static String state() {
        return state;
    }

    /** True when anything on the phone accepts a TCP connection on the port. */
    public static boolean isListening() {
        return isListening(PORT);
    }

    /**
     * The same short loopback probe for another port. adbd's TLS port is only
     * shown after this answers, exactly like the pinned port.
     */
    static boolean isListening(int port) {
        if (port < 1 || port > 65535) return false;
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 400);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** Probe, and ask the app's TLS client when the port is closed. Safe from any thread. */
    public static String check(Context c) {
        return check(c, false);
    }

    /** As {@link #check(Context)}, ignoring the minimum interval. */
    public static String force(Context c) {
        return check(c, true);
    }

    private static String check(Context c, boolean force) {
        if (isListening()) {
            noteVerbose(c, "tick port=open action=listen");
            String state = setState("listening on " + PORT);
            journal(c, "info", "pin.state", state);
            return state;
        }
        // The in-app TLS transport can run while the user is still locked;
        // its key lives in device-protected storage. The pairing screen owns
        // mDNS while it is open, so leave the port alone until it closes.
        if (MdnsGate.pairingScreenActive()) {
            noteVerbose(c, "tick port=closed action=pairing");
            String state = setState("closed (pairing screen active)");
            journal(c, "info", "pin.pairing", "pairing screen active;"
                    + " the pin retries after it closes");
            return state;
        }
        tryInAppPin(c, force);
        return state;
    }

    /** The verbose counterpart of {@link #journal}: every tick, never deduplicated. */
    private static void noteVerbose(Context c, String detail) {
        Diag.verbose(c, VerboseLog.PIN, detail);
    }

    /** Journals a pin event once per distinct reason; the probe runs every 10 s. */
    private static void journal(Context c, String level, String code, String detail) {
        String key = level + " " + code + " " + detail;
        synchronized (LOCK) {
            if (key.equals(lastJournal)) return;
            lastJournal = key;
        }
        Diag.event(c, level, code, detail);
    }

    private static String setState(String value) {
        synchronized (LOCK) {
            state = value;
            return value;
        }
    }

    /**
     * Tries the Gradle-only in-app TLS transport. It is allowed while locked,
     * unlike a Termux script, because its key and certificate live in
     * device-protected storage. A missing class means the dependency-free
     * build, which has no pin transport at all.
     *
     * @return whether a pin request left the process
     */
    private static boolean tryInAppPin(Context c, boolean force) {
        PinTransport tls = tlsTransport(c);
        if (tls == null) {
            String state = setState(
                    "closed (this build has no in-app pin; install the Gradle APK)");
            journal(c, "warn", "pin.no_transport", state);
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            if (!force && lastTlsAsk > 0 && now - lastTlsAsk < MIN_INTERVAL_MS) {
                return false;
            }
            lastTlsAsk = now;
        }
        boolean asked = tls.request(PORT);
        if (asked) {
            setState("closed (asked the app's TLS client)");
            journal(c, "info", "pin.waiting",
                    "asked the app's TLS client to pin port " + PORT
                            + "; waiting for the port");
        } else {
            setState("closed (the app's TLS client could not pin)");
            journal(c, "warn", "pin.tls_failed",
                    "the in-app TLS client could not pin port " + PORT);
        }
        return asked;
    }

    private static PinTransport tlsTransport(Context c) {
        try {
            Class<?> cls = Class.forName(TLS_PIN_CLASS);
            return (PinTransport) cls.getConstructor(Context.class).newInstance(c);
        } catch (Throwable ignored) {
            // build.sh has no src-pairing/libadb; that build cannot pin.
            return null;
        }
    }
}
