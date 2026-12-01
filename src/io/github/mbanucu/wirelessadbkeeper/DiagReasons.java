package io.github.mbanucu.wirelessadbkeeper;

/**
 * The coded reasons a Keeper action can fail, without Android.
 *
 * <p>Every path in {@link Keeper} that returns {@code error=...} goes through
 * {@link #fail}, which journals exactly one event and returns the same sentence
 * as the reply. The sentence already carries the fix, so a toast and the
 * diagnostics page cannot disagree about what to do next.
 */
public final class DiagReasons {

    /** Where one journal event goes; {@link Diag} is the app's real sink. */
    @FunctionalInterface
    public interface Sink {
        void event(String level, String code, String detail);
    }

    /** Keeper's action failures, each with a stable code and level. */
    public enum Failure {
        WIFI_ON_NO_TRANSPORT("warn", "wifi.on.no_transport"),
        SERVICE_START_REFUSED("warn", "svc.start_refused"),
        SERVICE_START_FAILED("error", "svc.start_failed"),
        LOCAL_UNSUPPORTED("warn", "local.unsupported"),
        LOCAL_NO_PERMISSION("warn", "local.no_permission"),
        LOCAL_SERVICE_REFUSED("warn", "local.service_refused"),
        MODE_INVALID("warn", "mode.invalid"),
        SSID_MISSING("warn", "wifi.ssid.missing"),
        PROFILE_FULL("warn", "wifi.profile.full"),
        PROFILE_SAVE_FAILED("warn", "wifi.profile.save_failed"),
        PROFILE_UNKNOWN("warn", "profile.unknown"),
        PROFILE_PRIORITY("warn", "profile.priority.invalid"),
        PASSPHRASE_UNSEALABLE("error", "wifi.secret.unsealable"),
        KEY_LOAD_FAILED("error", "key.load_failed"),
        PAIRING_UNAVAILABLE("warn", "key.pair_unavailable"),
        PAIRING_FAILED("error", "key.pair_bridge_failed");

        private final String level;
        private final String code;

        Failure(String level, String code) {
            this.level = level;
            this.code = code;
        }

        public String level() {
            return level;
        }

        public String code() {
            return code;
        }
    }

    /** One profile-store change, journalled under a stable code. */
    public enum ProfileChange {
        ADDED("info", "profile.added"),
        UPDATED("info", "profile.updated"),
        REMOVED("info", "profile.removed");

        private final String level;
        private final String code;

        ProfileChange(String level, String code) {
            this.level = level;
            this.code = code;
        }

        public String level() {
            return level;
        }

        public String code() {
            return code;
        }
    }

    private DiagReasons() {
    }

    /** Journals one event and returns the same reason as the error reply. */
    public static String fail(Sink sink, Failure failure, String detail) {
        sink.event(failure.level(), failure.code(), detail);
        return "error=" + detail;
    }

    /** Journals one profile change; the detail carries id and SSID, never a secret. */
    public static void changed(Sink sink, ProfileChange change, String detail) {
        sink.event(change.level(), change.code(), detail);
    }

    /** Maps a profile-store refusal to the same codes the snapshot uses. */
    public static Failure profileFailure(String error) {
        if (ProfileTable.ERROR_SECRET.equals(error)) return Failure.PASSPHRASE_UNSEALABLE;
        if (ProfileTable.ERROR_FULL.equals(error)) return Failure.PROFILE_FULL;
        if (ProfileTable.ERROR_UNKNOWN.equals(error)) return Failure.PROFILE_UNKNOWN;
        if (ProfileTable.ERROR_PRIORITY.equals(error)) return Failure.PROFILE_PRIORITY;
        return Failure.PROFILE_SAVE_FAILED;
    }

    /** One sentence for a profile-store refusal, with the fix where there is one. */
    public static String profileDetail(String error) {
        if (ProfileTable.ERROR_SECRET.equals(error)) {
            return "could not encrypt the passphrase; the Keystore key may be gone;"
                    + " save the password again";
        }
        if (ProfileTable.ERROR_FULL.equals(error)) {
            return "profile limit is " + ProfileTable.CAPACITY
                    + "; remove a saved network first";
        }
        if (ProfileTable.ERROR_UNKNOWN.equals(error)) {
            return "no such profile; fix: run ./keeper.sh profiles and use the id=... it lists";
        }
        if (ProfileTable.ERROR_PRIORITY.equals(error)) {
            return "priority is out of range; fix: run ./keeper.sh profiles to see the order";
        }
        return "could not save the network: " + error;
    }

}
