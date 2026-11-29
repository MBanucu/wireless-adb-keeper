package io.github.mbanucu.wirelessadbkeeper;

/**
 * The exact replies this app has always printed for an {@code autostart}
 * control call.
 *
 * <p>The screen walk and its settled row state now come from
 * {@code io.github.mbanucu:blackview-autostart}; its {@code AutostartOutcome}
 * knows the fact. This class owns only the wording: the success shape and the
 * failure advice users and scripts already read. Keeping it here, free of
 * Android, is what makes the mapping testable on a plain JVM.
 */
final class AutostartReply {

    /** The vendor activity named in a failure, as the local walker named it. */
    static final String AUTOSTART_ACTIVITY =
            "com.blackview.systemmanager/com.freeme.freemanager.autoboot.AutoStartMainActivity";

    private AutostartReply() {
    }

    /** The service is off and this app may not turn it on. */
    static String cannotEnable(String problem, String component) {
        return "error=the accessibility service is off and cannot be enabled here"
                + " (" + problem + "); run install.sh, or enable "
                + component + " in Settings > Accessibility";
    }

    /** The service is enabled but did not answer in time. */
    static String notConnected() {
        return "error=the accessibility service is enabled but not connected;"
                + " reopen the keeper and retry";
    }

    /** The vendor list could not be opened. */
    static String screenDidNotOpen() {
        return "error=the autostart screen did not open; start "
                + AUTOSTART_ACTIVITY + " and retry";
    }

    /** The list opened, but this label has no row. */
    static String notOnScreen(String label) {
        return "error=" + label + " is not on the autostart screen; open "
                + AUTOSTART_ACTIVITY + " and retry";
    }

    /** The row exists but has no switch to click. */
    static String noSwitch(String label) {
        return "error=the " + label + " row has no switch";
    }

    /**
     * The dependency-free bootstrap APK: {@code build.sh} compiles {@code src/}
     * with no dependency resolution, so {@code blackview-autostart} is not in
     * that APK and the method is absent rather than half-working.
     */
    static String notBuilt() {
        return "error=autostart is not built into this APK; the dependency-free"
                + " bootstrap omits blackview-autostart. Use the pinned"
                + " autostart-allow.sh from the blackview-autostart v0.2.0 release.";
    }
}
