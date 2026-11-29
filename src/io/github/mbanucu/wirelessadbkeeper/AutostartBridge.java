package io.github.mbanucu.wirelessadbkeeper;

import android.content.Context;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * The seam between the always-compiled control surface and the Gradle-only
 * autostart implementation.
 *
 * <p>{@code build.sh} compiles {@code src/} with javac and no dependency
 * resolution, and {@code tests/unit.sh} does the same. Neither can resolve the
 * {@code blackview-autostart} AAR, so the real call lives in
 * {@code src-autostart/} and only the Gradle build adds that directory. This
 * class names the implementation without a compile-time reference, which keeps
 * the bootstrap APK buildable and makes its missing capability an explicit
 * reply instead of a {@link NoClassDefFoundError}.
 *
 * <p>The Gradle build compiles both, so the library API is still checked by
 * javac; only the bootstrap's link is loose.
 */
final class AutostartBridge {

    /** The Gradle-only class; absent from the bootstrap APK by construction. */
    private static final String IMPLEMENTATION =
            "io.github.mbanucu.wirelessadbkeeper.AutostartGrants";

    private static volatile Boolean available;

    private AutostartBridge() {
    }

    /** Whether this APK was built with the library and its implementation. */
    static boolean available() {
        Boolean known = available;
        if (known == null) {
            try {
                Class.forName(IMPLEMENTATION, false, AutostartBridge.class.getClassLoader());
                known = Boolean.TRUE;
            } catch (ClassNotFoundException | LinkageError missing) {
                known = Boolean.FALSE;
            }
            available = known;
        }
        return known;
    }

    /** Runs the Gradle-only implementation, or says the capability is absent. */
    static String ensureOn(Context c, String label) {
        if (!available()) {
            return AutostartReply.notBuilt();
        }
        try {
            Class<?> implementation = Class.forName(IMPLEMENTATION, true,
                    AutostartBridge.class.getClassLoader());
            Method ensureOn = implementation.getMethod("ensureOn", Context.class, String.class);
            return (String) ensureOn.invoke(null, c, label);
        } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException broken) {
            return "error=autostart support is present but unusable: " + broken;
        } catch (InvocationTargetException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException(cause);
        }
    }
}
