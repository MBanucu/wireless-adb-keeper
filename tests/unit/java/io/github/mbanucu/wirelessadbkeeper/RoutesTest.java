package io.github.mbanucu.wirelessadbkeeper;

import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.check;
import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.checkTrue;
import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.report;

import java.util.ArrayList;
import java.util.List;

/**
 * The notification's route words without Android: ordering, labels, dedupe,
 * the bounded snapshot, the collapsed/expanded text and the pre-unlock guard.
 */
public final class RoutesTest {

    private RoutesTest() {
    }

    public static void main(String[] args) {
        noRoutesHasANamedEmptyState();
        oneWifiRouteNamesTheAddress();
        severalRoutesKeepTheFixedOrder();
        aDuplicateAddressBecomesOneRow();
        labelsCoverEveryKnownInterface();
        theSsidIsDroppedBeforeUnlock();
        unknownInterfacesAreNotRoutes();
        onlyLoopbackStillSaysNoWifiRoute();
        usbOnlyNamesTheRouteAndTheMissingWifi();
        theSnapshotIsBoundedAtFourRows();
        report("RoutesTest");
    }

    private static List<Routes.Address> addresses(Routes.Address... values) {
        List<Routes.Address> out = new ArrayList<>();
        for (Routes.Address value : values) {
            out.add(value);
        }
        return out;
    }

    private static List<Routes.Route> snapshot(List<Routes.Address> addresses, boolean unlocked) {
        return Routes.snapshot(addresses, unlocked);
    }

    private static String labels(List<Routes.Route> routes) {
        StringBuilder out = new StringBuilder();
        for (Routes.Route route : routes) {
            if (out.length() > 0) out.append(',');
            out.append(route.label());
        }
        return out.toString();
    }

    private static String addressesOf(List<Routes.Route> routes) {
        StringBuilder out = new StringBuilder();
        for (Routes.Route route : routes) {
            if (out.length() > 0) out.append(',');
            out.append(route.address());
        }
        return out.toString();
    }

    private static void noRoutesHasANamedEmptyState() {
        List<Routes.Route> routes = snapshot(addresses(), true);
        Routes.Text text = Routes.text(routes, 0);

        check("no addresses make no routes", 0, routes.size());
        check("the collapsed empty text names Wi-Fi", Routes.NO_WIFI_ROUTE,
                text.collapsed());
        check("the expanded empty text is the same sentence", Routes.NO_WIFI_ROUTE,
                text.expanded());
        check("no routes means no connect command", false,
                text.expanded().contains("adb connect"));
        check("a null address list is the empty state", 0,
                snapshot(null, true).size());
    }

    private static void oneWifiRouteNamesTheAddress() {
        List<Routes.Route> routes = snapshot(addresses(
                new Routes.Address("wlan0", "192.168.77.232", "Home")), true);
        Routes.Route route = routes.get(0);

        check("one address makes one route", 1, routes.size());
        check("wlan0 is Wi-Fi", Routes.Kind.WIFI, route.kind());
        check("Wi-Fi uses the SSID when it is readable", "Wi-Fi Home", route.label());
        check("the expanded line puts the address first",
                "192.168.77.232 - Wi-Fi Home", route.line());

        Routes.Text withoutPort = Routes.text(routes, 0);
        check("the collapsed text names the address", "192.168.77.232",
                withoutPort.collapsed());
        check("the expanded text lists the route", "192.168.77.232 - Wi-Fi Home",
                withoutPort.expanded());

        Routes.Text withPort = Routes.text(routes, 5555);
        check("a known port is appended to the collapsed address",
                "192.168.77.232:5555", withPort.collapsed());
        check("the expanded text ends with the ready-to-paste connect line", true,
                withPort.expanded().endsWith("adb connect 192.168.77.232:5555"));
    }

    private static void severalRoutesKeepTheFixedOrder() {
        List<Routes.Route> routes = snapshot(addresses(
                new Routes.Address("lo", "127.0.0.1", null),
                new Routes.Address("wlan1", "192.168.77.10", null),
                new Routes.Address("rndis0", "192.168.42.129", null),
                new Routes.Address("wlan0", "192.168.77.232", "Home")), true);

        check("all distinct routes are kept", 4, routes.size());
        check("Wi-Fi, USB tether, hotspot, then loopback",
                "Wi-Fi Home,USB tether (rndis0),hotspot (wlan1),loopback",
                labels(routes));
        check("the order is deterministic", "192.168.77.232,192.168.42.129,"
                + "192.168.77.10,127.0.0.1", addressesOf(routes));
        check("the collapsed text uses the first remote route",
                "192.168.77.232:5555", Routes.text(routes, 5555).collapsed());
    }

    private static void aDuplicateAddressBecomesOneRow() {
        List<Routes.Route> routes = snapshot(addresses(
                new Routes.Address("wlan1", "192.168.77.232", null),
                new Routes.Address("wlan0", "192.168.77.232", "Home"),
                new Routes.Address("lo", "127.0.0.1", null)), true);

        check("the duplicate address is one route", 2, routes.size());
        check("the Wi-Fi row wins the duplicate", "Wi-Fi Home", routes.get(0).label());
        check("the loopback row is still there", "loopback", routes.get(1).label());
        check("the duplicate address appears once", "192.168.77.232,127.0.0.1",
                addressesOf(routes));
    }

    private static void labelsCoverEveryKnownInterface() {
        check("wlan0 without an SSID uses the interface", "Wi-Fi wlan0",
                firstLabel(new Routes.Address("wlan0", "192.168.1.2", null)));
        check("wlan0 with an SSID uses it", "Wi-Fi Home",
                firstLabel(new Routes.Address("wlan0", "192.168.1.2", "Home")));
        check("usb0 is a USB tether", "USB tether (usb0)",
                firstLabel(new Routes.Address("usb0", "192.168.42.2", null)));
        check("rndis0 is a USB tether", "USB tether (rndis0)",
                firstLabel(new Routes.Address("rndis0", "192.168.42.2", null)));
        check("wlan1 is a hotspot", "hotspot (wlan1)",
                firstLabel(new Routes.Address("wlan1", "192.168.43.1", null)));
        check("ap0 is a hotspot", "hotspot (ap0)",
                firstLabel(new Routes.Address("ap0", "192.168.43.1", null)));
        check("eth0 is Ethernet", "Ethernet (eth0)",
                firstLabel(new Routes.Address("eth0", "10.0.0.2", null)));
        check("lo is loopback", "loopback",
                firstLabel(new Routes.Address("lo", "127.0.0.1", null)));
        check("a quoted SSID is unquoted", "Wi-Fi Home",
                firstLabel(new Routes.Address("wlan0", "192.168.1.2", "\"Home\"")));
    }

    private static void theSsidIsDroppedBeforeUnlock() {
        List<Routes.Address> collected = addresses(
                new Routes.Address("wlan0", "192.168.77.232", "Home"));

        List<Routes.Route> locked = snapshot(collected, false);
        check("the address survives before unlock", 1, locked.size());
        check("the SSID is not read before unlock", "Wi-Fi wlan0",
                locked.get(0).label());
        check("the collapsed text still names the address", "192.168.77.232",
                Routes.text(locked, 0).collapsed());

        List<Routes.Route> unlocked = snapshot(collected, true);
        check("the SSID appears after unlock", "Wi-Fi Home",
                unlocked.get(0).label());
    }

    private static void unknownInterfacesAreNotRoutes() {
        List<Routes.Route> routes = snapshot(addresses(
                new Routes.Address("rmnet_data0", "10.1.2.3", null),
                new Routes.Address("tun0", "10.8.0.2", null),
                new Routes.Address("wlan0", "192.168.77.232", null)), true);

        check("mobile and VPN interfaces are not adb routes", 1, routes.size());
        check("the known Wi-Fi interface remains", "wlan0",
                routes.get(0).interfaceName());
        check("an unknown name classifies as none", Routes.Kind.NONE,
                Routes.kindOf("rmnet_data0"));
        check("a null interface classifies as none", Routes.Kind.NONE,
                Routes.kindOf(null));
    }

    private static void onlyLoopbackStillSaysNoWifiRoute() {
        List<Routes.Route> routes = snapshot(addresses(
                new Routes.Address("lo", "127.0.0.1", null)), true);

        check("loopback is a route", 1, routes.size());
        check("the collapsed text still names the missing Wi-Fi route",
                Routes.NO_WIFI_ROUTE, Routes.text(routes, 5555).collapsed());
        Routes.Text text = Routes.text(routes, 5555);
        check("the expanded text starts with the missing route", true,
                text.expanded().startsWith(Routes.NO_WIFI_ROUTE + "\n"));
        check("the loopback row is listed", true,
                text.expanded().contains("127.0.0.1 - loopback"));
        check("the connect line can use loopback on the phone", true,
                text.expanded().endsWith("adb connect 127.0.0.1:5555"));
    }

    private static void usbOnlyNamesTheRouteAndTheMissingWifi() {
        List<Routes.Route> routes = snapshot(addresses(
                new Routes.Address("usb0", "192.168.42.129", null)), true);
        Routes.Text text = Routes.text(routes, 5555);

        check("USB alone still collapses to its address", "192.168.42.129:5555",
                text.collapsed());
        check("the expanded text names the missing Wi-Fi route", true,
                text.expanded().startsWith(Routes.NO_WIFI_ROUTE + "\n"));
        check("the USB row is listed", true,
                text.expanded().contains("192.168.42.129 - USB tether (usb0)"));
        check("the connect line uses the USB address", true,
                text.expanded().endsWith("adb connect 192.168.42.129:5555"));
    }

    private static void theSnapshotIsBoundedAtFourRows() {
        List<Routes.Route> routes = snapshot(addresses(
                new Routes.Address("wlan1", "192.168.43.1", null),
                new Routes.Address("rndis0", "192.168.42.2", null),
                new Routes.Address("eth0", "10.0.0.2", null),
                new Routes.Address("wlan0", "192.168.77.232", "Home"),
                new Routes.Address("lo", "127.0.0.1", null)), true);

        check("the snapshot is capped at four rows", Routes.MAX_ROWS, routes.size());
        check("the cap keeps the highest-priority four", "192.168.77.232,10.0.0.2,"
                + "192.168.42.2,192.168.43.1", addressesOf(routes));
        check("the expanded text is bounded too", Routes.MAX_ROWS + 1,
                Routes.text(routes, 5555).expanded().split("\n").length);
        checkTrue("the loopback row falls outside the cap",
                !Routes.text(routes, 0).expanded().contains("loopback"));
    }

    private static String firstLabel(Routes.Address address) {
        List<Routes.Route> routes = snapshot(addresses(address), true);
        return routes.isEmpty() ? "" : routes.get(0).label();
    }
}
