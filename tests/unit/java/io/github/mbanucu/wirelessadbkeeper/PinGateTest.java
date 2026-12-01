package io.github.mbanucu.wirelessadbkeeper;

import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.check;
import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.checkTrue;
import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.report;

/**
 * The boot/Wi-Fi gate for the fixed-port pin, without Android.
 *
 * <p>The regression this covers is #100: a service started at
 * {@code LOCKED_BOOT_COMPLETED} must not probe before a Wi-Fi network exists.
 * The in-app TLS key is device-protected, so the unlock itself is not a gate and
 * no longer has an event to replay.
 */
public final class PinGateTest {

    private PinGateTest() {
    }

    public static void main(String[] args) {
        aLockedBootWaitsForWifiBeforeTheFirstAttempt();
        wifiWhileLockedOpensTheGate();
        anUnlockedStartProbesWithoutWaiting();
        repeatedWifiEventsLeaveTheGateOpen();
        report("PinGateTest");
    }

    private static void aLockedBootWaitsForWifiBeforeTheFirstAttempt() {
        PinGate gate = PinGate.atServiceStart(false);

        check("a locked boot waits for Wi-Fi", PinGate.State.WAITING_FOR_WIFI,
                gate.state());
        check("it journals the Wi-Fi wait", PinGate.WAIT_FOR_WIFI, gate.state().code());
        check("it does not probe before a network exists", false, gate.allowsAttempt());
        checkTrue("it is waiting for a network", gate.waitsForWifi());
        checkTrue("the detail names ConnectivityManager",
                gate.detail().contains("ConnectivityManager"));
        checkTrue("the detail does not claim a pin happened",
                !gate.detail().contains("pinned"));
    }

    private static void wifiWhileLockedOpensTheGate() {
        PinGate gate = PinGate.atServiceStart(false);
        gate.onWifiAvailable();

        check("Wi-Fi lets the probe run", true, gate.allowsAttempt());
        check("the gate is ready without an unlock", PinGate.State.READY,
                gate.state());
        check("a ready gate journals nothing", "", gate.state().code());
        check("it no longer waits for Wi-Fi", false, gate.waitsForWifi());
        check("the detail is empty when ready", "", gate.detail());
    }

    private static void anUnlockedStartProbesWithoutWaiting() {
        PinGate gate = PinGate.atServiceStart(true);

        // An already-running monitor has always probed immediately; only the
        // LOCKED_BOOT_COMPLETED start gained the Wi-Fi wait.
        check("an unlocked start is ready", PinGate.State.READY, gate.state());
        check("it does not wait for Wi-Fi", false, gate.waitsForWifi());
        check("it may probe", true, gate.allowsAttempt());
    }

    private static void repeatedWifiEventsLeaveTheGateOpen() {
        PinGate gate = PinGate.atServiceStart(false);
        gate.onWifiAvailable();
        gate.onWifiAvailable();
        check("a repeated network event does not close the gate",
                PinGate.State.READY, gate.state());
        check("the ready state has no journal code", "", gate.state().code());
    }
}
