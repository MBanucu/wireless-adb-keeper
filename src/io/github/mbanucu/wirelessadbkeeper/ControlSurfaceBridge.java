package io.github.mbanucu.wirelessadbkeeper;

import android.content.Context;
import android.os.Bundle;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * The seam between the always-compiled provider/receiver and the Gradle-only
 * control surface.
 *
 * <p>{@code build.sh} compiles {@code src/} with javac and no dependency
 * resolution, and {@code tests/unit.sh} does the same. Neither can resolve
 * {@code io.github.mbanucu:android-control-surface}, so the dispatch lives in
 * {@code src-control/} and only the Gradle build adds that directory. This
 * class names the implementation without a compile-time reference, which keeps
 * the bootstrap APK buildable and makes its missing capability an explicit
 * reply instead of a {@link NoClassDefFoundError}.
 *
 * <p>The Gradle build compiles both, so the library API is still checked by
 * javac; only the bootstrap's link is loose. This is the same seam #113 used
 * for {@code blackview-autostart}.
 */
final class ControlSurfaceBridge {

    /** The Gradle-only class; absent from the bootstrap APK by construction. */
    private static final String IMPLEMENTATION =
            "io.github.mbanucu.wirelessadbkeeper.ControlSurfaceImpl";

    private static volatile Boolean available;

    private ControlSurfaceBridge() {
    }

    /** Whether this APK was built with the library and its implementation. */
    static boolean available() {
        Boolean known = available;
        if (known == null) {
            try {
                Class.forName(IMPLEMENTATION, false, ControlSurfaceBridge.class.getClassLoader());
                known = Boolean.TRUE;
            } catch (ClassNotFoundException | LinkageError missing) {
                known = Boolean.FALSE;
            }
            available = known;
        }
        return known;
    }

    /**
     * Runs one method through the library, or says the capability is absent.
     *
     * <p>The returned Bundle is already the provider's {@code code}/{@code data}
     * shape, so the receiver can read the same two keys it would set from a
     * synchronous dispatch.
     */
    static Bundle call(Context c, int sender, String method, String arg, Bundle extras) {
        if (!available()) {
            return notBuilt(method);
        }
        try {
            Class<?> implementation = Class.forName(IMPLEMENTATION, true,
                    ControlSurfaceBridge.class.getClassLoader());
            Method call = implementation.getMethod("call", Context.class, int.class,
                    String.class, String.class, Bundle.class);
            return (Bundle) call.invoke(null, c, sender, method, arg, extras);
        } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException
                 | LinkageError broken) {
            return failed("control surface is present but unusable: " + broken);
        } catch (InvocationTargetException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            if (cause instanceof Error) throw (Error) cause;
            return failed("control surface failed: " + cause);
        }
    }

    /**
     * The dependency-free bootstrap's answer. The method names are still
     * recognized, but no gate or dispatch exists without the library, so every
     * call says so instead of pretending or crashing.
     */
    static Bundle notBuilt(String method) {
        if ("autostart".equals(method)) {
            // The bootstrap already has this wording from the blackview seam.
            return reply(400, AutostartReply.notBuilt());
        }
        String name = method == null || method.isEmpty() ? "control" : method;
        return reply(400, "error=" + name + " is not built into this APK;"
                + " the dependency-free bootstrap omits android-control-surface."
                + " Use the Gradle build (tools/termux-build.sh) for the control surface.");
    }

    private static Bundle failed(String detail) {
        return reply(500, "error=" + detail);
    }

    private static Bundle reply(int code, String data) {
        Bundle out = new Bundle();
        out.putInt("code", code);
        out.putString("data", data);
        return out;
    }
}
