package io.github.mbanucu.wirelessadbkeeper;

/**
 * The boot and Wi-Fi gate in front of the fixed-port pin, decided without
 * Android.
 *
 * <p>A service started at {@code LOCKED_BOOT_COMPLETED} runs before Wi-Fi is
 * guaranteed to be associated: the boot journal shows {@code ensure.no_wifi}
 * at 27 s and the association at ~28 s, so a fixed delay is either too early or
 * too late. The first attempt therefore waits for {@code ConnectivityManager} to
 * report a Wi-Fi network, and the existing 10 s tick continues after that.
 *
 * <p>The in-app TLS transport keeps its key in device-protected storage, so the
 * unlock is not a gate: a locked start can pin as soon as a network exists. The
 * unlock only forces one immediate retry in case the first attempt raced the
 * association.
 *
 * <p>Events arrive on the main thread and the pin worker reads the gate, so the
 * state field is volatile. The gate is a plain object otherwise, so a JVM test
 * can replay a locked boot and a Wi-Fi association in either order.
 */
public final class PinGate {
    /** No Wi-Fi network has been reported since this service started. */
    public static final String WAIT_FOR_WIFI = "pin.wait_for_wifi";

    /** What the gate currently waits for. */
    public enum State {
        /** Started before unlock and no Wi-Fi network yet; do not probe. */
        WAITING_FOR_WIFI(WAIT_FOR_WIFI),
        /** A network exists; probe and ask the in-app transport. */
        READY("");

        private final String code;

        State(String code) {
            this.code = code;
        }

        /** The journal code for this state; empty when nothing waits. */
        public String code() {
            return code;
        }
    }

    private volatile boolean wifiReady;

    private PinGate(boolean wifiReady) {
        this.wifiReady = wifiReady;
    }

    /**
     * The gate for a monitor service starting now. An unlocked start has always
     * probed immediately; a locked start waits for the first Wi-Fi network
     * because the boot broadcast is not a network event.
     */
    public static PinGate atServiceStart(boolean unlocked) {
        return new PinGate(unlocked);
    }

    /**
     * ConnectivityManager reported a Wi-Fi network. The gate stays open from
     * here: the 10 s tick keeps probing even if the network goes away, and a
     * later {@code tcpip} can still be attempted.
     */
    public void onWifiAvailable() {
        wifiReady = true;
    }

    /** Whether no Wi-Fi network has been reported since a locked start. */
    public boolean waitsForWifi() {
        return !wifiReady;
    }

    /** Whether the port probe may run at all; a locked boot waits for Wi-Fi first. */
    public boolean allowsAttempt() {
        return wifiReady;
    }

    public State state() {
        return wifiReady ? State.READY : State.WAITING_FOR_WIFI;
    }

    /** One sentence for the journal, or empty when the gate is open. */
    public String detail() {
        if (state() == State.WAITING_FOR_WIFI) {
            return "started before unlock and no Wi-Fi network is up yet;"
                    + " the first pin attempt waits for ConnectivityManager";
        }
        return "";
    }
}
