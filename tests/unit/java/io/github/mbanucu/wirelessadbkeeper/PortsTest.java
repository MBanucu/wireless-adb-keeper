package io.github.mbanucu.wirelessadbkeeper;

import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.check;
import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.checkTrue;
import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.report;

import java.util.ArrayList;
import java.util.List;

/**
 * The ports in the notification: pinned and TLS text states, the combined
 * ordering with the #111 routes, the fake resolver/probe seam and stale-port
 * drops.
 */
public final class PortsTest {

    private PortsTest() {
    }

    public static void main(String[] args) {
        pinnedStatesComeFromTheProbeString();
        tlsStatesFollowTheSettingAndTheProbe();
        aFakeResolverIsNotTrustedUntilTheFakeProbeAnswers();
        aStalePortIsDroppedAndNeverShownLive();
        aNetworkChangeCanAcceptTheSamePortAgain();
        aReEnableRetiresTheOldPort();
        thePortsLineSitsBetweenTheRoutesAndTheConnectCommand();
        aClosedPinAppendsItsReasonToTheExpandedText();
        report("PortsTest");
    }

    private static List<Routes.Address> addresses(Routes.Address... values) {
        List<Routes.Address> out = new ArrayList<>();
        for (Routes.Address value : values) {
            out.add(value);
        }
        return out;
    }

    private static List<Routes.Route> routes(Routes.Address... values) {
        return Routes.snapshot(addresses(values), true);
    }

    private static void pinnedStatesComeFromTheProbeString() {
        Ports.Snapshot listening = Ports.snapshot(
                "listening on 5555; script pinned=5555", Ports.Tls.PORT, 46015);
        check("the probe's listening state is the pinned word", "5555 listening",
                listening.pinnedText());
        check("listening is a live pinned port", true, listening.pinnedListening());
        check("a listening port has no closed reason", "", listening.pinnedReason());
        check("the expanded ports line joins both ports",
                "5555 listening · TLS 46015", listening.line());

        Ports.Snapshot closed = Ports.snapshot(
                "closed (asked Termux, waiting); script RESULT error=no-adbd",
                Ports.Tls.OFF, 0);
        check("the probe's closed state is the pinned word", "5555 closed",
                closed.pinnedText());
        check("closed is not a live pinned port", false, closed.pinnedListening());
        checkTrue("the script's reason is kept", closed.pinnedReason()
                .contains("script RESULT error=no-adbd"));
        check("the reason is on its own expanded line",
                "pin: closed (asked Termux, waiting); script RESULT error=no-adbd",
                closed.pinnedDetail());
        check("a closed pinned port still shows the TLS state",
                "5555 closed · TLS off", closed.line());

        Ports.Snapshot unchecked = Ports.snapshot("not checked", Ports.Tls.UNKNOWN, 0);
        check("an unprobed pinned port is not called closed", "5555 unknown",
                unchecked.pinnedText());
        check("an unprobed pinned port has no reason", "", unchecked.pinnedDetail());
    }

    private static void tlsStatesFollowTheSettingAndTheProbe() {
        FakeProbe probe = new FakeProbe(true);
        TlsPort tls = new TlsPort(probe);

        check("nothing is shown before the setting is read", "TLS unknown",
                tls.snapshot("closed").tlsText());
        checkTrue("wireless debugging on changes the state", tls.wirelessDebugging(true));
        check("the on setting is remembered", true, tls.isOn());
        check("on with no advertisement is unknown",
                "TLS unknown", tls.snapshot("closed").tlsText());
        checkTrue("an unknown port wants a resolve", tls.needsResolve());

        checkTrue("a resolver answer is accepted as a candidate",
                tls.advertised(46015));
        check("an advertised port is not live yet", Ports.Tls.UNVERIFIED, tls.state());
        check("the unverified word is used while probing",
                "TLS unverified", tls.snapshot("closed").tlsText());
        check("the candidate is the probe target", 46015, tls.verifyTarget());
        checkTrue("an unverified port does not resolve again", !tls.needsResolve());

        tls.verify();
        check("a successful probe makes the port visible", Ports.Tls.PORT, tls.state());
        check("the verified port is the advertised one", 46015, tls.port());
        check("the port text is TLS and the port number", "TLS 46015",
                tls.snapshot("closed").tlsText());
        check("the value alone is the port number", "46015",
                tls.snapshot("closed").tlsValue());

        checkTrue("wireless debugging off changes the state",
                tls.wirelessDebugging(false));
        check("off drops the old port", 0, tls.port());
        check("the off setting is remembered", false, tls.isOn());
        check("off says so", "TLS off", tls.snapshot("closed").tlsText());
        check("off has nothing to probe", 0, tls.verifyTarget());
    }

    private static void aFakeResolverIsNotTrustedUntilTheFakeProbeAnswers() {
        FakeProbe probe = new FakeProbe(false);
        TlsPort tls = new TlsPort(probe);
        tls.wirelessDebugging(true);
        FakeResolver resolver = new FakeResolver(tls);

        resolver.advertise(46015);
        check("the fake resolver's answer is unverified",
                Ports.Tls.UNVERIFIED, tls.state());
        tls.verify();
        check("a refused probe drops the advertised port",
                Ports.Tls.UNKNOWN, tls.state());
        check("a refused probe leaves no port", 0, tls.port());
        check("the stale advertisement is not shown", "TLS unknown",
                tls.snapshot("closed").tlsText());
    }

    private static void aStalePortIsDroppedAndNeverShownLive() {
        FakeProbe probe = new FakeProbe(true);
        TlsPort tls = new TlsPort(probe);
        tls.wirelessDebugging(true);
        tls.advertised(46015);
        tls.verify();
        check("the port is live first", 46015, tls.port());

        probe.answers = false;
        tls.verify();
        check("a later failed probe drops the port", Ports.Tls.UNKNOWN, tls.state());
        check("the dropped port is no longer shown", 0, tls.port());

        // adbd is gone but its mDNS record is still advertised: the next
        // resolve may hand the same port back, and it must stay unverified.
        tls.advertised(46015);
        check("the stale record is only a candidate again",
                Ports.Tls.UNVERIFIED, tls.state());
        tls.verify();
        check("the stale record never becomes a live port",
                Ports.Tls.UNKNOWN, tls.state());
    }

    private static void aNetworkChangeCanAcceptTheSamePortAgain() {
        FakeProbe probe = new FakeProbe(true);
        TlsPort tls = new TlsPort(probe);
        tls.wirelessDebugging(true);
        tls.advertised(46015);
        tls.verify();

        tls.invalidate();
        check("a network change drops the visible port", 0, tls.port());
        check("a network change asks for a resolve", Ports.Tls.UNKNOWN, tls.state());
        checkTrue("the same port is allowed after a network change",
                tls.advertised(46015));
        tls.verify();
        check("the same port can be verified again", 46015, tls.port());
    }

    private static void aReEnableRetiresTheOldPort() {
        FakeProbe probe = new FakeProbe(true);
        TlsPort tls = new TlsPort(probe);
        tls.wirelessDebugging(true);
        tls.advertised(46015);
        tls.verify();
        check("the old port is live before the re-enable", 46015, tls.port());

        tls.restart();
        check("restarting adbd drops the old port", 0, tls.port());
        check("a stale record for the old port is ignored", false, tls.advertised(46015));
        check("the old port stays unknown", Ports.Tls.UNKNOWN, tls.state());
        checkTrue("a different port is the new adbd", tls.advertised(47000));
        tls.verify();
        check("the new port becomes visible", 47000, tls.port());

        // The notification's off -> on path goes through the setting, not
        // restart(): the old port is retired on the way off and stays hidden
        // when wireless debugging comes back.
        tls.wirelessDebugging(false);
        check("off retires the port it was showing", Ports.Tls.OFF, tls.state());
        tls.wirelessDebugging(true);
        check("on starts from unknown", Ports.Tls.UNKNOWN, tls.state());
        check("the port from before the toggle cannot come back", false,
                tls.advertised(47000));
        checkTrue("a port adbd chose after the toggle is accepted",
                tls.advertised(48000));
        tls.verify();
        check("the post-toggle port becomes visible", 48000, tls.port());
    }

    private static void thePortsLineSitsBetweenTheRoutesAndTheConnectCommand() {
        List<Routes.Route> rows = routes(
                new Routes.Address("wlan0", "192.168.77.232", "Home"),
                new Routes.Address("lo", "127.0.0.1", null));
        Ports.Snapshot ports = Ports.snapshot(
                "listening on 5555", Ports.Tls.PORT, 46015);
        Routes.Text text = Routes.text(rows, ports);

        check("the collapsed text keeps the route and adds TLS",
                "192.168.77.232:5555 · TLS 46015", text.collapsed());
        String[] lines = text.expanded().split("\n");
        check("the expanded text has both routes, the ports and the connect line",
                4, lines.length);
        check("the Wi-Fi route comes first", "192.168.77.232 - Wi-Fi Home", lines[0]);
        check("the loopback route follows", "127.0.0.1 - loopback", lines[1]);
        check("the ports line is after the routes",
                "5555 listening · TLS 46015", lines[2]);
        check("the connect line stays last",
                "adb connect 192.168.77.232:5555", lines[3]);

        Ports.Snapshot unknown = Ports.snapshot("not checked", Ports.Tls.UNKNOWN, 0);
        check("the collapsed text names the unknown TLS state",
                "192.168.77.232 · TLS unknown", Routes.text(rows, unknown).collapsed());
    }

    private static void aClosedPinAppendsItsReasonToTheExpandedText() {
        List<Routes.Route> rows = routes(
                new Routes.Address("wlan0", "192.168.77.232", "Home"));
        Ports.Snapshot ports = Ports.snapshot(
                "closed; script RESULT error=no-adbd port=5555", Ports.Tls.OFF, 0);
        Routes.Text text = Routes.text(rows, ports);

        check("the closed state keeps the route address without :5555",
                "192.168.77.232 · TLS off", text.collapsed());
        checkTrue("the ports line says closed", text.expanded()
                .contains("5555 closed · TLS off"));
        checkTrue("the expanded text carries the script reason", text.expanded()
                .contains("pin: closed; script RESULT error=no-adbd port=5555"));
        check("a closed pinned port has no connect command", false,
                text.expanded().contains("adb connect"));

        List<Routes.Route> empty = routes();
        Ports.Snapshot noRoute = Ports.snapshot("closed", Ports.Tls.OFF, 0);
        Routes.Text withoutRoute = Routes.text(empty, noRoute);
        check("the empty route text is still named", Routes.NO_WIFI_ROUTE
                + " · TLS off", withoutRoute.collapsed());
        check("the ports line follows the empty route sentence",
                Routes.NO_WIFI_ROUTE + "\n5555 closed · TLS off",
                withoutRoute.expanded());
    }

    /** Stand-in for the NsdManager callback: it only advertises a candidate. */
    private static final class FakeResolver {
        private final TlsPort ports;

        FakeResolver(TlsPort ports) {
            this.ports = ports;
        }

        void advertise(int port) {
            ports.advertised(port);
        }
    }

    /** Stand-in for the loopback socket; tests flip it to simulate a killed adbd. */
    private static final class FakeProbe implements TlsPort.Probe {
        boolean answers;

        FakeProbe(boolean answers) {
            this.answers = answers;
        }

        @Override
        public boolean listening(int port) {
            return answers;
        }
    }
}
