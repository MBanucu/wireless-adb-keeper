package io.github.mbanucu.wirelessadbkeeper;

/**
 * The port words in the ongoing notification, decided without Android types.
 *
 * <p>Two ports matter and they are different things. The pinned port is plain
 * TCP on 5555 and is reported from {@link PinnedPort}'s existing probe only; the
 * TLS port is the random port adbd itself advertises over mDNS and is reported
 * only after a loopback connection answers. This class never probes anything:
 * it renders the snapshot it is given.
 *
 * <p>The collapsed text stays short and adds the TLS state to the route text
 * from #111. The expanded text keeps the route list and connect line and adds
 * the two ports as one line ({@code 5555 listening · TLS 46015}) before the
 * connect command. When the pinned port is closed, its own reason (including
 * the script's RESULT line) follows on the next line; the probe, not an old
 * script result, decides whether it says listening or closed.
 */
public final class Ports {
    /** The fixed port {@link PinnedPort} probes; kept out of Android here. */
    public static final int PINNED_PORT = 5555;
    /** Between the pinned and TLS words, and between route and TLS text. */
    public static final String SEPARATOR = " \u00b7 ";

    /** What the existing pinned-port probe says. */
    public enum Pinned {
        LISTENING,
        CLOSED,
        UNKNOWN
    }

    /** What mDNS and the loopback probe say about adbd's TLS port. */
    public enum Tls {
        /** A port was advertised and the loopback connection answered. */
        PORT,
        /** Wireless debugging is off, so there is no TLS port to show. */
        OFF,
        /** Nothing has been advertised yet. */
        UNKNOWN,
        /** An advertised port is being checked; do not show it as live yet. */
        UNVERIFIED
    }

    /** One immutable rendering input. */
    public static final class Snapshot {
        private final Pinned pinned;
        private final String pinnedReason;
        private final Tls tls;
        private final int tlsPort;

        Snapshot(Pinned pinned, String pinnedReason, Tls tls, int tlsPort) {
            this.pinned = pinned == null ? Pinned.UNKNOWN : pinned;
            this.pinnedReason = pinned == Pinned.CLOSED ? clean(pinnedReason) : "";
            this.tls = tls == null ? Tls.UNKNOWN : tls;
            this.tlsPort = tls == Tls.PORT && validPort(tlsPort) ? tlsPort : 0;
        }

        public Pinned pinned() {
            return pinned;
        }

        public Tls tls() {
            return tls;
        }

        public int tlsPort() {
            return tlsPort;
        }

        /** {@code 5555 listening}, {@code 5555 closed} or {@code 5555 unknown}. */
        public String pinnedText() {
            if (pinned == Pinned.LISTENING) return PINNED_PORT + " listening";
            if (pinned == Pinned.CLOSED) return PINNED_PORT + " closed";
            return PINNED_PORT + " unknown";
        }

        /** The probe state's own sentence when closed, else "". */
        public String pinnedReason() {
            return pinnedReason;
        }

        public boolean pinnedListening() {
            return pinned == Pinned.LISTENING;
        }

        /** {@code 46015}, {@code off}, {@code unknown} or {@code unverified}. */
        public String tlsValue() {
            if (tls == Tls.PORT && tlsPort > 0) return String.valueOf(tlsPort);
            if (tls == Tls.OFF) return "off";
            if (tls == Tls.UNVERIFIED) return "unverified";
            return "unknown";
        }

        /** {@code TLS 46015}, {@code TLS off}, {@code TLS unknown}, ... */
        public String tlsText() {
            return "TLS " + tlsValue();
        }

        /** The expanded text's single ports line. */
        public String line() {
            return pinnedText() + SEPARATOR + tlsText();
        }

        /**
         * The closed port's reason, prefixed so it cannot be mistaken for a
         * route. It is the PinnedPort state itself, which already carries the
         * script's RESULT line when there is a fresh one.
         */
        public String pinnedDetail() {
            if (pinned != Pinned.CLOSED || pinnedReason.isEmpty()
                    || "closed".equalsIgnoreCase(pinnedReason)) {
                return "";
            }
            return "pin: " + pinnedReason;
        }
    }

    private Ports() {
    }

    /** Reads the pinned probe state without trusting anything else. */
    public static Pinned pinned(String state) {
        String value = clean(state);
        if (value.startsWith("listening on " + PINNED_PORT)) return Pinned.LISTENING;
        if (value.startsWith("closed")) return Pinned.CLOSED;
        return Pinned.UNKNOWN;
    }

    /** Builds the rendering input from the two probes' current answers. */
    public static Snapshot snapshot(String pinnedState, Tls tls, int tlsPort) {
        String value = clean(pinnedState);
        Pinned state = pinned(value);
        return new Snapshot(state, value, tls, tlsPort);
    }

    static boolean validPort(int port) {
        return port > 0 && port <= 65535;
    }

    static String clean(String value) {
        if (value == null) return "";
        return value.trim().replace('\n', ' ').replace('\r', ' ');
    }
}
