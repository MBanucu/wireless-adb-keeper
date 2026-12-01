package io.github.mbanucu.wirelessadbkeeper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The route lines in the ongoing notification, decided without Android types.
 *
 * <p>One {@link Route} per IPv4 address adbd can be reached at, labelled by
 * interface: Wi-Fi with the SSID when it is readable and the interface name
 * otherwise, USB tether, hotspot, Ethernet and loopback. The order is fixed
 * (Wi-Fi, Ethernet, USB tether, hotspot, loopback), identical addresses are
 * deduplicated and the snapshot is capped at {@link #MAX_ROWS}. The collapsed
 * text names the first route a laptop can use; the expanded text lists the
 * routes and the ready-to-paste {@code adb connect <address>:<port>} line once
 * a port is known.
 *
 * <p>IPv6 is deliberately skipped for now, including link-local addresses and
 * their scope ids: the pinned port is plain TCP and the README's examples use
 * IPv4. Adding it later means deciding between scope-id and bracket forms, not
 * changing how a route is collected.
 *
 * <p>The SSID is only used when the caller says the user is unlocked. Route
 * addresses need no credential-protected storage; the label is the one part
 * that must not leak a pre-unlock read into the notification.
 */
public final class Routes {
    /** The expanded text stays a bounded list on a vendor with many interfaces. */
    public static final int MAX_ROWS = 4;
    /** The collapsed text when no route other than loopback is up. */
    public static final String NO_WIFI_ROUTE = "no Wi-Fi route";

    /** What an interface is, which decides its label and place in the list. */
    public enum Kind {
        WIFI(0),
        ETHERNET(1),
        USB(2),
        HOTSPOT(3),
        LOOPBACK(4),
        NONE(5);

        private final int rank;

        Kind(int rank) {
            this.rank = rank;
        }

        int rank() {
            return rank;
        }
    }

    /** One address as collected, before it is labelled or deduplicated. */
    public static final class Address {
        private final String iface;
        private final String address;
        private final String ssid;

        public Address(String iface, String address, String ssid) {
            this.iface = clean(iface);
            this.address = clean(address);
            this.ssid = clean(ssid);
        }

        public String interfaceName() {
            return iface;
        }

        public String address() {
            return address;
        }

        /** The current Wi-Fi SSID, or "" when it could not be read. */
        public String ssid() {
            return ssid;
        }
    }

    /** One immutable notification row. */
    public static final class Route {
        private final Kind kind;
        private final String iface;
        private final String address;
        private final String label;

        Route(Kind kind, String iface, String address, String label) {
            this.kind = kind;
            this.iface = iface;
            this.address = address;
            this.label = label;
        }

        public Kind kind() {
            return kind;
        }

        public String interfaceName() {
            return iface;
        }

        public String address() {
            return address;
        }

        /** Wi-Fi Home, Wi-Fi wlan0, USB tether (rndis0), ... */
        public String label() {
            return label;
        }

        public boolean loopback() {
            return kind == Kind.LOOPBACK;
        }

        /** The expanded notification's line, with the address first. */
        public String line() {
            return address + " - " + label;
        }
    }

    /** The two texts the notification needs, already rendered. */
    public static final class Text {
        private final String collapsed;
        private final String expanded;

        Text(String collapsed, String expanded) {
            this.collapsed = collapsed;
            this.expanded = expanded;
        }

        public String collapsed() {
            return collapsed;
        }

        public String expanded() {
            return expanded;
        }

        /** Equality key for the post-only-on-change check. */
        public String key() {
            return collapsed + "\n" + expanded;
        }
    }

    private static final Comparator<Route> ROUTE_ORDER = new Comparator<Route>() {
        @Override
        public int compare(Route left, Route right) {
            int kind = left.kind.rank() - right.kind.rank();
            if (kind != 0) return kind;
            int iface = left.iface.compareTo(right.iface);
            if (iface != 0) return iface;
            return left.address.compareTo(right.address);
        }
    };

    private Routes() {
    }

    /** Classifies an interface name; unknown names are not adb routes. */
    public static Kind kindOf(String interfaceName) {
        String name = clean(interfaceName).toLowerCase(Locale.US);
        if (name.isEmpty()) return Kind.NONE;
        if ("lo".equals(name)) return Kind.LOOPBACK;
        if ("wlan0".equals(name)) return Kind.WIFI;
        if ("wlan1".equals(name) || name.startsWith("ap")) return Kind.HOTSPOT;
        if (name.startsWith("rndis") || name.startsWith("usb")) return Kind.USB;
        if (name.startsWith("eth")) return Kind.ETHERNET;
        return Kind.NONE;
    }

    /**
     * Builds the bounded snapshot: known interfaces only, fixed order, first
     * address wins a duplicate, and SSIDs are dropped before unlock.
     */
    public static List<Route> snapshot(List<Address> addresses, boolean userUnlocked) {
        List<Route> candidates = new ArrayList<>();
        if (addresses != null) {
            for (int i = 0; i < addresses.size(); i++) {
                Address address = addresses.get(i);
                if (address == null) continue;
                Kind kind = kindOf(address.interfaceName());
                if (kind == Kind.NONE || address.address().isEmpty()) continue;
                String value = kind == Kind.LOOPBACK ? "127.0.0.1" : address.address();
                String ssid = userUnlocked ? address.ssid() : "";
                candidates.add(new Route(kind, address.interfaceName(), value,
                        label(kind, address.interfaceName(), ssid)));
            }
        }
        Collections.sort(candidates, ROUTE_ORDER);
        Map<String, Route> unique = new LinkedHashMap<>();
        for (int i = 0; i < candidates.size() && unique.size() < MAX_ROWS; i++) {
            Route route = candidates.get(i);
            if (!unique.containsKey(route.address())) {
                unique.put(route.address(), route);
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(unique.values()));
    }

    /**
     * Renders the collapsed and expanded text. The collapsed line names the
     * first non-loopback route (or {@link #NO_WIFI_ROUTE}); the expanded line
     * lists the bounded snapshot and adds the connect command when a port is
     * known. With only loopback up, the expanded connect line uses loopback,
     * which is what Termux on the phone connects to.
     *
     * @param port the pinned port when it is known to be listening, else 0
     */
    public static Text text(List<Route> routes, int port) {
        List<Route> rows = routes == null ? Collections.<Route>emptyList() : routes;
        Route firstRemote = null;
        boolean hasWifi = false;
        for (int i = 0; i < rows.size(); i++) {
            Route route = rows.get(i);
            if (route.kind() == Kind.WIFI) hasWifi = true;
            if (firstRemote == null && !route.loopback()) firstRemote = route;
        }
        String collapsed = firstRemote == null
                ? NO_WIFI_ROUTE
                : firstRemote.address() + portSuffix(port);

        StringBuilder expanded = new StringBuilder();
        if (!hasWifi) expanded.append(NO_WIFI_ROUTE);
        int count = Math.min(rows.size(), MAX_ROWS);
        for (int i = 0; i < count; i++) {
            if (expanded.length() > 0) expanded.append('\n');
            expanded.append(rows.get(i).line());
        }
        Route connect = firstRemote != null
                ? firstRemote : (rows.isEmpty() ? null : rows.get(0));
        if (port > 0 && connect != null) {
            expanded.append('\n').append("adb connect ")
                    .append(connect.address()).append(':').append(port);
        }
        return new Text(collapsed, expanded.toString());
    }

    /**
     * Renders the route text together with the two ports. The route half is
     * unchanged from {@link #text(List, int)}; the collapsed text gains the TLS
     * state and the expanded text gains one ports line before the connect line:
     * {@code 5555 listening · TLS 46015}. A closed pinned port's own reason
     * follows that line, so the script's explanation is visible without
     * replacing the probe's authoritative state.
     */
    public static Text text(List<Route> routes, Ports.Snapshot ports) {
        int port = ports != null && ports.pinnedListening() ? Ports.PINNED_PORT : 0;
        Text base = text(routes, port);
        if (ports == null) return base;

        String collapsed = base.collapsed() + Ports.SEPARATOR + ports.tlsText();
        StringBuilder extra = new StringBuilder(ports.line());
        if (!ports.pinnedDetail().isEmpty()) {
            extra.append('\n').append(ports.pinnedDetail());
        }

        String expanded = base.expanded();
        int connectAt = expanded.lastIndexOf("\nadb connect ");
        if (connectAt >= 0) {
            expanded = expanded.substring(0, connectAt) + '\n' + extra
                    + expanded.substring(connectAt);
        } else if (expanded.isEmpty()) {
            expanded = extra.toString();
        } else {
            expanded = expanded + '\n' + extra;
        }
        return new Text(collapsed, expanded);
    }

    private static String label(Kind kind, String iface, String ssid) {
        if (kind == Kind.WIFI) {
            return ssid.isEmpty() ? "Wi-Fi " + iface : "Wi-Fi " + ssid;
        }
        if (kind == Kind.USB) return "USB tether (" + iface + ")";
        if (kind == Kind.HOTSPOT) return "hotspot (" + iface + ")";
        if (kind == Kind.ETHERNET) return "Ethernet (" + iface + ")";
        if (kind == Kind.LOOPBACK) return "loopback";
        return iface;
    }

    private static String portSuffix(int port) {
        return port > 0 ? ":" + port : "";
    }

    static String clean(String value) {
        if (value == null) return "";
        String out = value.trim().replace('\n', ' ').replace('\r', ' ');
        if (out.length() >= 2 && out.startsWith("\"") && out.endsWith("\"")) {
            out = out.substring(1, out.length() - 1);
        }
        return out;
    }
}
