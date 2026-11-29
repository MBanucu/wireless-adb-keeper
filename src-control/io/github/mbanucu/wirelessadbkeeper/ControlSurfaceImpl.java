package io.github.mbanucu.wirelessadbkeeper;

import android.content.Context;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;

import java.io.File;

import io.github.mbanucu.control.Args;
import io.github.mbanucu.control.ControlProvider;
import io.github.mbanucu.control.ControlSurface;
import io.github.mbanucu.control.ControlToken;
import io.github.mbanucu.control.Reply;
import io.github.mbanucu.control.UidGate;

/**
 * The Gradle-only control dispatch, on {@code android-control-surface}.
 *
 * <p>The library owns the gate, the token, the reply grammar and the content
 * call extras parser. This class keeps only what is this app's: the method
 * switch, the existing log lines and the token store path. The manifest entry
 * is the always-compiled {@link io.github.mbanucu.wirelessadbkeeper.ControlProvider},
 * which reaches this class through {@link ControlSurfaceBridge}; the
 * dependency-free bootstrap has no library and answers with a not-built error.
 *
 * <p>The library is composed rather than subclassed because its
 * {@code ControlProvider.call} and {@code ControlReceiver.onReceive} are final
 * and it emits no logs. Subclassing would silently drop the refusal, accepted
 * and result lines this app has always written, including the shell-only
 * refusal wording. {@link ControlSurface} is the same object those bases build,
 * so the reply bytes still come from one implementation.
 */
public final class ControlSurfaceImpl {

    private static final String TAG = Ensurer.TAG;

    /** The exact missing-method hint; the library appends {@code "; use "}. */
    private static final String USAGE = "status, enable, wifi_on, pubkey, ...";

    /**
     * A token method name that no real method can have. The library mints
     * tokens inside dispatch, before the handler; this app's mint reply is
     * byte-for-byte the old one, including its broken-file error, so the
     * handler owns {@code token} while the same {@link ControlSurface} still
     * verifies a presented token in constant time.
     */
    private static final String TOKEN_IN_HANDLER = "__app_owns_token_reply__";

    private ControlSurfaceImpl() {
    }

    /** The Bundle {@code content call} prints, or the receiver's two result keys. */
    public static Bundle call(Context c, int sender, String method, String arg, Bundle extras) {
        Args in = args(extras, arg);
        ControlSurface surface = surface(c);
        String presented = in.string("token");
        boolean privileged = surface.gate().privileged(sender);
        boolean tokenOk = !privileged && surface.token().accept(presented);

        if (!privileged && !tokenOk) {
            Log.w(TAG, "control: refused " + caller(sender)
                    + " token=" + presented(presented) + " for " + method);
            return ControlProvider.bundle(surface.dispatch(sender, method, in));
        }
        if (method == null) {
            return ControlProvider.bundle(surface.dispatch(sender, method, in));
        }
        if (!privileged && surface.shellOnlyMethods().contains(method)) {
            // These mint, reveal or trust identity material. A token holder is
            // trusted to control the keeper, not to bootstrap another copy.
            Log.w(TAG, "control: refused " + caller(sender)
                    + " token=" + presented(presented)
                    + " for shell-only " + method);
            return ControlProvider.bundle(surface.dispatch(sender, method, in));
        }
        Log.i(TAG, "control: accepted " + caller(sender)
                + " token=" + presented(presented)
                + " via " + (privileged ? "uid" : "token") + " for " + method);

        Reply reply = surface.dispatch(sender, method, in);
        if ("token".equals(method)) {
            // The one reply that is the secret. Keep it out of logcat even
            // though the accept/refuse lines above are useful.
            Log.i(TAG, "control token: "
                    + (reply.code == 0 ? "minted (not logged)" : ControlText.oneLine(reply.data)));
        } else {
            Log.i(TAG, "control " + method + ": " + ControlText.oneLine(reply.data));
        }
        return ControlProvider.bundle(reply);
    }

    /** The library surface with this app's gate, token, shell-only set and hint. */
    private static ControlSurface surface(Context c) {
        return ControlSurface.builder((method, args) -> handle(c, method, args))
                .gate(UidGate.defaults(Process.myUid()))
                .token(token(c))
                .tokenMethod(TOKEN_IN_HANDLER)
                .shellOnly("token", "pubkey", "pair", "pair_verify")
                .usage(USAGE)
                .refusal(ControlSurface.DEFAULT_REFUSAL)
                .build();
    }

    /** The token file: device-protected storage beside the ADB key. */
    private static ControlToken token(Context c) {
        return ControlToken.atFile(new File(AdbIdentity.dir(c), ControlToken.DEFAULT_FILE));
    }

    /**
     * A caller's Bundle as the library's typed Args, with the positional value
     * available exactly as before. An explicit {@code arg} wins over an
     * {@code arg} extra, which is the old provider/receiver rule.
     */
    private static Args args(Bundle extras, String arg) {
        Args.Builder builder = Args.builder();
        if (extras != null) {
            for (String key : extras.keySet()) {
                builder.put(key, extras.get(key));
            }
        }
        if (arg != null) {
            builder.put(Args.ARG, arg);
        }
        return builder.build();
    }

    private static Reply handle(Context c, String method, Args in) {
        // The positional value is the SSID for save_wifi and the mode for
        // set_mode; the password only travels as a named extra. ControlArgs is
        // where the fallback lives, so `keeper.sh mode local` cannot silently
        // become a toggle again.
        ControlArgs args = ControlArgs.of(method, in.string(Args.ARG), in::string);
        try {
            switch (args.method) {
                case STATUS:
                    return reply(ControlText.lines(Keeper.status(c)));
                case ENABLE:
                    return reply("result=" + Keeper.enable(c));
                case WIFI_ON:
                    return reply(Keeper.wifiOn(c));
                case SERVICE_START:
                    return reply(Keeper.service(c, true));
                case SERVICE_STOP:
                    return reply(Keeper.service(c, false));
                case CONNECT:
                    return reply(Keeper.connectNow(c));
                case SET_MODE:
                    return reply(Keeper.setMode(c, args.mode));
                case SAVE_WIFI:
                    return args.id == null || args.id.isEmpty()
                            ? reply(Keeper.saveNetwork(c, args.ssid, args.passphrase))
                            : reply(Keeper.saveProfile(c, args.id, args.ssid, args.passphrase));
                case PROFILES:
                    return reply(Keeper.profiles(c));
                case REMOVE_PROFILE:
                    return reply(Keeper.removeProfile(c, args.id));
                case SET_PRIORITY:
                    return reply(Keeper.setPriority(c, args.id, args.priority));
                case PIN_PORT:
                    return reply(Keeper.pinPort(c));
                case PUBKEY:
                    return reply(Keeper.pubkey(c));
                case PAIR:
                    // The code is the one input a person has to read off the
                    // screen; it travels as an extra and is never logged.
                    return reply(Keeper.pair(c, args.code));
                case PAIR_VERIFY:
                    return reply(Keeper.pairVerify(c));
                case DIAG:
                    return reply(Diag.report(c));
                case SCHEDULE:
                    return reply(Keeper.schedule(c));
                case AUTOSTART:
                    // Switches this app's own row in the DokeOS autostart list,
                    // so the boot broadcasts stop waiting for a manual launch.
                    // It is idempotent: an already-allowed row is reported, not
                    // clicked. The Gradle build resolves the library; the
                    // bootstrap APK answers with AutostartReply.notBuilt().
                    return reply(AutostartBridge.ensureOn(c, args.label));
                case TOKEN:
                    try {
                        ControlToken token = token(c);
                        return Reply.of(0, "token=" + token.issue() + "\npath=" + token.describe());
                    } catch (Exception e) {
                        return Reply.of(400, "error=" + e.getMessage());
                    }
                default:
                    return Reply.of(400, "error=unknown method " + args.name);
            }
        } catch (Throwable t) {
            Log.e(TAG, "control failed", t);
            return Reply.of(500, "error=" + t);
        }
    }

    /** The old code rule: an {@code error=} body is a 400, everything else 0. */
    private static Reply reply(String data) {
        return Reply.of(data.startsWith("error=") ? 400 : 0, data);
    }

    /** The provider has a uid; the broadcast path passes -1 and uses the token. */
    private static String caller(int sender) {
        return sender < 0 ? "broadcast sender" : "uid " + sender;
    }

    /**
     * Whether a token was presented, for the log. Not even a prefix: a valid
     * token's characters are the one thing that must not reach logcat.
     */
    private static String presented(String token) {
        return token == null || token.isEmpty() ? "none" : "present";
    }
}
