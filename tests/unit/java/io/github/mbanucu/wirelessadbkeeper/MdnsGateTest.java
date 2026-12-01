package io.github.mbanucu.wirelessadbkeeper;

import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.check;
import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.report;

/**
 * The shared mDNS gate: the pairing screen owns resolves while it is visible,
 * and the monitor gets the gate back when it closes.
 */
public final class MdnsGateTest {

    private MdnsGateTest() {
    }

    public static void main(String[] args) {
        MdnsGate.pairingScreen(false);
        check("the monitor may resolve by default", false, MdnsGate.pairingScreenActive());

        MdnsGate.pairingScreen(true);
        check("the pairing screen closes the gate", true, MdnsGate.pairingScreenActive());
        MdnsGate.pairingScreen(true);
        check("a repeated onStart keeps it closed", true, MdnsGate.pairingScreenActive());

        MdnsGate.pairingScreen(false);
        check("closing the pairing screen opens the gate", false,
                MdnsGate.pairingScreenActive());
        MdnsGate.pairingScreen(false);
        check("a repeated onStop leaves it open", false, MdnsGate.pairingScreenActive());
        report("MdnsGateTest");
    }
}
