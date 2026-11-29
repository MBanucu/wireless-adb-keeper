package io.github.mbanucu.wirelessadbkeeper;

import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.check;
import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.checkTrue;
import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.report;

/**
 * The autostart reply wording is this repo's decision, not the library's. The
 * walk and the {@code result=allowed|blocked} text come from
 * {@code blackview-autostart}; these checks keep the failure advice users and
 * scripts already read, and the bootstrap's explicit "not built" answer, from
 * drifting.
 */
public final class AutostartReplyTest {

    private AutostartReplyTest() {
    }

    public static void main(String[] args) {
        check("a write the system kept names the old component and install.sh",
                "error=the accessibility service is off and cannot be enabled here"
                        + " (SecurityException); run install.sh, or enable "
                        + "io.github.mbanucu.wirelessadbkeeper/io.github.mbanucu.blackviewautostart.AutostartService"
                        + " in Settings > Accessibility",
                AutostartReply.cannotEnable("SecurityException",
                        "io.github.mbanucu.wirelessadbkeeper/"
                                + "io.github.mbanucu.blackviewautostart.AutostartService"));

        check("a service that never settles keeps the old retry advice",
                "error=the accessibility service is enabled but not connected;"
                        + " reopen the keeper and retry",
                AutostartReply.notConnected());

        check("an unopened list names the vendor activity",
                "error=the autostart screen did not open; start "
                        + "com.blackview.systemmanager/"
                        + "com.freeme.freemanager.autoboot.AutoStartMainActivity and retry",
                AutostartReply.screenDidNotOpen());

        check("a missing row names the label and the screen",
                "error=Phone link proxy is not on the autostart screen; open "
                        + "com.blackview.systemmanager/"
                        + "com.freeme.freemanager.autoboot.AutoStartMainActivity and retry",
                AutostartReply.notOnScreen("Phone link proxy"));

        check("a row without a switch says so",
                "error=the Phone link proxy row has no switch",
                AutostartReply.noSwitch("Phone link proxy"));

        // The bootstrap compiles src/ without the AAR, so the method must be
        // visibly absent, not a NoClassDefFoundError or a silent no-op.
        String notBuilt = AutostartReply.notBuilt();
        checkTrue("the bootstrap reply is an error", notBuilt.startsWith("error="));
        checkTrue("the bootstrap reply says the APK is reduced",
                notBuilt.contains("dependency-free bootstrap"));
        checkTrue("the bootstrap reply names the pinned CLI release",
                notBuilt.contains("blackview-autostart v0.2.0"));

        check("the activity constant is the one the old walker named",
                "com.blackview.systemmanager/"
                        + "com.freeme.freemanager.autoboot.AutoStartMainActivity",
                AutostartReply.AUTOSTART_ACTIVITY);

        report("AutostartReplyTest");
    }
}
