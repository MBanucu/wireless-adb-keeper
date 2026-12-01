package io.github.mbanucu.wirelessadbkeeper;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * Collects the IPv4 addresses adbd may be reachable at, for {@link Routes}.
 *
 * <p>{@link ConnectivityManager#getAllNetworks()} is the primary source, not
 * {@code getActiveNetwork()}: local-only Wi-Fi is deliberately not the default
 * network, and that is exactly the link wireless debugging listens on. Ethernet
 * and, on API 31+, USB are accepted too. Interfaces that hold an address but
 * are not reported as a {@link Network} (tethering and AP builds vary) are
 * picked up from {@link NetworkInterface}; down interfaces are ignored.
 *
 * <p>Only IPv4 is collected. The SSID label is read only after unlock and only
 * with Location, so a missing permission still leaves the interface-name row.
 */
final class RouteCollector {

    private RouteCollector() {
    }

    static List<Routes.Address> collect(Context context, boolean userUnlocked) {
        List<Routes.Address> addresses = new ArrayList<>();
        String ssid = null;
        if (userUnlocked && LocalWifi.hasLocationPermission(context)) {
            ssid = currentSsid(context);
        }

        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(
                Context.CONNECTIVITY_SERVICE);
        if (cm != null) {
            Network[] networks;
            try {
                networks = cm.getAllNetworks();
            } catch (Exception e) {
                networks = null;
            }
            if (networks != null) {
                for (int i = 0; i < networks.length; i++) {
                    collectNetwork(cm, networks[i], ssid, addresses);
                }
            }
        }

        boolean loopback = collectInterfaces(ssid, addresses);
        if (!loopback) {
            // Loopback is not a ConnectivityManager Network and some vendor
            // kernels hide it from NetworkInterface; it is still the route
            // Termux and PinnedPort use on the phone itself.
            addresses.add(new Routes.Address("lo", "127.0.0.1", null));
        }
        return addresses;
    }

    private static void collectNetwork(ConnectivityManager cm, Network network,
                                       String ssid, List<Routes.Address> out) {
        if (network == null) return;
        NetworkCapabilities caps;
        LinkProperties link;
        try {
            caps = cm.getNetworkCapabilities(network);
            if (!wanted(caps)) return;
            link = cm.getLinkProperties(network);
        } catch (Exception e) {
            return;
        }
        if (link == null) return;
        String iface = Routes.clean(link.getInterfaceName());
        if (iface.isEmpty()) return;
        List<LinkAddress> linkAddresses = link.getLinkAddresses();
        for (int i = 0; i < linkAddresses.size(); i++) {
            add(out, iface, linkAddresses.get(i).getAddress(), ssid);
        }
    }

    private static boolean wanted(NetworkCapabilities caps) {
        if (caps == null) return false;
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            return true;
        }
        return Build.VERSION.SDK_INT >= 31
                && caps.hasTransport(NetworkCapabilities.TRANSPORT_USB);
    }

    /** Returns true when an IPv4 row for lo was added, so no synthetic row is needed. */
    private static boolean collectInterfaces(String ssid, List<Routes.Address> out) {
        boolean loopback = false;
        Enumeration<NetworkInterface> interfaces;
        try {
            interfaces = NetworkInterface.getNetworkInterfaces();
        } catch (Exception e) {
            return false;
        }
        while (interfaces != null && interfaces.hasMoreElements()) {
            NetworkInterface ni = interfaces.nextElement();
            if (ni == null) continue;
            try {
                if (!ni.isUp()) continue;
            } catch (Exception e) {
                continue;
            }
            String iface = Routes.clean(ni.getName());
            Routes.Kind kind = Routes.kindOf(iface);
            if (kind == Routes.Kind.NONE) continue;
            Enumeration<InetAddress> inetAddresses = ni.getInetAddresses();
            while (inetAddresses.hasMoreElements()) {
                if (add(out, iface, inetAddresses.nextElement(), ssid)
                        && kind == Routes.Kind.LOOPBACK) {
                    loopback = true;
                }
            }
        }
        return loopback;
    }

    private static boolean add(List<Routes.Address> out, String iface,
                               InetAddress address, String ssid) {
        if (!(address instanceof Inet4Address)) return false;
        out.add(new Routes.Address(iface, address.getHostAddress(), ssid));
        return true;
    }

    @SuppressWarnings("deprecation")
    private static String currentSsid(Context context) {
        try {
            WifiManager wm = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return null;
            WifiInfo info = wm.getConnectionInfo();
            if (info == null) return null;
            String ssid = Routes.clean(info.getSSID());
            if (ssid.isEmpty() || "<unknown ssid>".equals(ssid)) return null;
            return ssid;
        } catch (Exception e) {
            return null;
        }
    }
}
