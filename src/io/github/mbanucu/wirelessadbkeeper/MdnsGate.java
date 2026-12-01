package io.github.mbanucu.wirelessadbkeeper;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The one mDNS rule shared by {@code src/} and {@code src-pairing/}.
 *
 * <p>Android's {@code NsdManager} allows one resolve at a time in practice. The
 * pairing screen resolves {@code _adb-tls-pairing._tcp}; if the monitor resolves
 * {@code _adb-tls-connect._tcp} at the same moment, {@code adb pair} can fail
 * with {@code FAILURE_ALREADY_ACTIVE}. The monitor therefore skips its resolve
 * while the pairing screen is active. {@code src-pairing/} only sets this flag,
 * so the dependency-free {@code build.sh} APK carries the class with no libadb.
 *
 * <p>The flag is process state, not a permission: it is set in
 * {@code PairActivity.onStart()} and cleared in {@code onStop()}, so a dialog,
 * a rotation or the pairing thread keeps it closed for as long as the screen is.
 */
public final class MdnsGate {
    private static final AtomicBoolean PAIRING = new AtomicBoolean(false);

    private MdnsGate() {
    }

    /** Marks the pairing screen (and its resolve) as active. */
    public static void pairingScreen(boolean active) {
        PAIRING.set(active);
    }

    /** True while the monitor must leave mDNS resolves to the pairing screen. */
    public static boolean pairingScreenActive() {
        return PAIRING.get();
    }
}
