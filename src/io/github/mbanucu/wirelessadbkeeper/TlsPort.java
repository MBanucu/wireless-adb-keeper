package io.github.mbanucu.wirelessadbkeeper;

/**
 * adbd's advertised TLS port, without Android types.
 *
 * <p>The mDNS resolver's only job is to hand a port to {@link #advertised(int)}.
 * That does not make the port live: it becomes {@link Ports.Tls#UNVERIFIED}
 * until the injected {@link Probe} opens a loopback connection, exactly like
 * {@code PinnedPort}'s socket probe. A failed probe drops the advertisement, so
 * an mDNS record that outlives adbd is never shown as a working port.
 *
 * <p>After wireless debugging is switched off or re-enabled, adbd restarts with
 * a new port. The old one is retired so a stale advertisement cannot make the
 * notification show it again while the restart is in progress; a genuinely
 * different port clears that guard.
 *
 * <p>This class is the fake-resolver/fake-probe seam the JVM suite uses: no
 * Android type is referenced, and both calls are ordinary methods.
 */
public final class TlsPort {
    /** True when something on the phone accepts TCP on 127.0.0.1:port. */
    public interface Probe {
        boolean listening(int port);
    }

    private final Probe probe;
    private boolean wirelessOn;
    private Ports.Tls state = Ports.Tls.UNKNOWN;
    private int port;
    private int candidate;
    /** The pre-restart port that must not be published again by a stale record. */
    private int retired;

    public TlsPort(Probe probe) {
        this.probe = probe;
    }

    /**
     * Applies the wireless-debugging setting. Turning it off drops the port and
     * retires it; turning it on starts from unknown and waits for a new resolve.
     * Returns true when the visible state changed.
     */
    public synchronized boolean wirelessDebugging(boolean on) {
        if (!on) {
            boolean changed = wirelessOn || state != Ports.Tls.OFF;
            retireCurrent();
            wirelessOn = false;
            state = Ports.Tls.OFF;
            port = 0;
            candidate = 0;
            return changed;
        }
        boolean changed = !wirelessOn || state == Ports.Tls.OFF;
        wirelessOn = true;
        if (state == Ports.Tls.OFF) {
            state = Ports.Tls.UNKNOWN;
            port = 0;
            candidate = 0;
        }
        return changed;
    }

    /**
     * Drops the current answer for a network change. The port is not retired:
     * adbd can keep the same TLS port across a Wi-Fi re-association, and the
     * new resolve plus probe decides whether it is still live.
     */
    public synchronized boolean invalidate() {
        if (!wirelessOn) return false;
        boolean changed = state != Ports.Tls.UNKNOWN || port != 0 || candidate != 0;
        state = Ports.Tls.UNKNOWN;
        port = 0;
        candidate = 0;
        return changed;
    }

    /**
     * Drops the current answer because wireless debugging was re-enabled and
     * adbd is about to restart. Unlike {@link #invalidate()}, the old port is
     * retired and a stale advertisement for it is ignored.
     */
    public synchronized boolean restart() {
        if (!wirelessOn) return false;
        boolean changed = state != Ports.Tls.UNKNOWN || port != 0 || candidate != 0;
        retireCurrent();
        state = Ports.Tls.UNKNOWN;
        port = 0;
        candidate = 0;
        return changed;
    }

    /** A resolver answered; the port is not live until {@link #verify()}. */
    public synchronized boolean advertised(int value) {
        if (!wirelessOn || !Ports.validPort(value)) return false;
        if (value == retired) return false;
        // A genuinely different port is the restart we were waiting for.
        retired = 0;
        if (state == Ports.Tls.PORT && port == value) {
            candidate = value;
            return false;
        }
        if (state == Ports.Tls.UNVERIFIED && candidate == value) return false;
        candidate = value;
        port = 0;
        state = Ports.Tls.UNVERIFIED;
        return true;
    }

    /** True when the next tick should ask the resolver for a candidate. */
    public synchronized boolean needsResolve() {
        return wirelessOn && state == Ports.Tls.UNKNOWN;
    }

    /** The port that should be probed now, or 0 when there is nothing to check. */
    public synchronized int verifyTarget() {
        if (!wirelessOn) return 0;
        if (state == Ports.Tls.UNVERIFIED) return candidate;
        if (state == Ports.Tls.PORT) return port;
        return 0;
    }

    /**
     * Runs one probe for the current target. Safe to call from a worker; the
     * socket is not opened while the lock is held.
     */
    public void verify() {
        int target = verifyTarget();
        if (target == 0) return;
        boolean answers = probe != null && probe.listening(target);
        synchronized (this) {
            if (!wirelessOn) return;
            if (state == Ports.Tls.UNVERIFIED && candidate == target) {
                if (answers) {
                    port = target;
                    candidate = target;
                    state = Ports.Tls.PORT;
                } else {
                    port = 0;
                    candidate = 0;
                    state = Ports.Tls.UNKNOWN;
                }
            } else if (state == Ports.Tls.PORT && port == target) {
                if (answers) {
                    candidate = target;
                } else {
                    port = 0;
                    candidate = 0;
                    state = Ports.Tls.UNKNOWN;
                }
            }
        }
    }

    /** True after the setting was applied on, false after it was applied off. */
    public synchronized boolean isOn() {
        return wirelessOn;
    }

    public synchronized Ports.Tls state() {
        return state;
    }

    public synchronized int port() {
        return port;
    }

    public synchronized Ports.Snapshot snapshot(String pinnedState) {
        return Ports.snapshot(pinnedState, state, port);
    }

    private void retireCurrent() {
        if (Ports.validPort(port)) retired = port;
        else if (Ports.validPort(candidate)) retired = candidate;
    }
}
