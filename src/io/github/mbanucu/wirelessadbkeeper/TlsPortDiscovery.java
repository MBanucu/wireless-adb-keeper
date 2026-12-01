package io.github.mbanucu.wirelessadbkeeper;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

/**
 * Finds adbd's TLS port with the framework {@link NsdManager}, in {@code src/}
 * so the dependency-free {@code build.sh} APK has the feature too.
 *
 * <p>One discovery listener is registered for the service's lifetime and
 * resolves are serialized here: only one resolve is in flight, and none starts
 * while {@link MdnsGate} says the pairing screen owns mDNS. A resolve failure
 * with {@link NsdManager#FAILURE_ALREADY_ACTIVE} is not an error, just "next
 * tick". A resolved port is handed to {@link TlsPort#advertised(int)} and only
 * becomes visible after the loopback probe in {@link TlsPort#verify()}.
 *
 * <p>The Android object stays thin so the decisions live in {@link TlsPort}:
 * the probe is injected, and no static app state is read here.
 */
final class TlsPortDiscovery {
    static final String SERVICE_TYPE = "_adb-tls-connect._tcp";
    private static final String TAG = "TlsPortDiscovery";

    /** Called on the main thread when the port snapshot may have changed. */
    interface Listener {
        void onTlsChanged();
    }

    private final Context context;
    private final Handler handler;
    private final ExecutorService worker;
    private final TlsPort ports;
    private final Listener listener;
    private final NsdManager nsd;

    // NsdManager callbacks arrive on its own thread while the service and the
    // monitor's handler call in, so the shared fields are volatile.
    private volatile NsdManager.DiscoveryListener discovery;
    private volatile NsdServiceInfo service;
    private volatile boolean started;
    private volatile boolean discoveryActive;
    private volatile boolean registering;
    private volatile boolean resolving;
    private volatile boolean probing;
    private volatile String lastWarning = "";

    private final Runnable notifyTask = new Runnable() {
        @Override
        public void run() {
            if (started && listener != null) listener.onTlsChanged();
        }
    };

    TlsPortDiscovery(Context context, Handler handler, ExecutorService worker,
                     TlsPort ports, Listener listener) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.worker = worker;
        this.ports = ports;
        this.listener = listener;
        NsdManager manager;
        try {
            manager = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        } catch (Throwable t) {
            manager = null;
        }
        nsd = manager;
    }

    /** Registers the one discovery listener; call from the service's onCreate. */
    void start() {
        if (started) return;
        started = true;
        if (nsd == null) {
            warnOnce("tls.discovery_failed", "NsdManager is not available on this device");
            return;
        }
        discovery = new NsdManager.DiscoveryListener() {
            @Override
            public void onDiscoveryStarted(String serviceType) {
                registering = false;
                discoveryActive = true;
                Diag.verbose(context, VerboseLog.TLS,
                        "mDNS discovery started for " + serviceType);
            }

            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                registering = false;
                discoveryActive = false;
                if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) {
                    Diag.verbose(context, VerboseLog.TLS,
                            "mDNS discovery already active; retrying next tick");
                    return;
                }
                warnOnce("tls.discovery_failed", "could not start mDNS discovery for "
                        + serviceType + ": error=" + errorCode);
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {
                discoveryActive = false;
                Diag.verbose(context, VerboseLog.TLS, "mDNS discovery stop failed for "
                        + serviceType + ": error=" + errorCode);
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {
                discoveryActive = false;
                Diag.verbose(context, VerboseLog.TLS, "mDNS discovery stopped for "
                        + serviceType);
            }

            @Override
            public void onServiceFound(NsdServiceInfo info) {
                if (!started || info == null) return;
                service = info;
                Diag.verbose(context, VerboseLog.TLS, "found " + info.getServiceName()
                        + " (" + info.getServiceType() + ")");
                resolve();
            }

            @Override
            public void onServiceLost(NsdServiceInfo info) {
                if (!started || info == null) return;
                if (sameService(service, info)) {
                    service = null;
                    if (ports.invalidate()) notifyChanged();
                    Diag.verbose(context, VerboseLog.TLS,
                            "lost " + info.getServiceName() + "; dropped the TLS port");
                }
            }
        };
        registerDiscovery();
    }

    /** Unregisters the listener; call from the service's onDestroy. */
    void stop() {
        started = false;
        resolving = false;
        registering = false;
        discoveryActive = false;
        probing = false;
        service = null;
        handler.removeCallbacks(notifyTask);
        if (discovery != null && nsd != null) {
            try {
                nsd.stopServiceDiscovery(discovery);
            } catch (Exception e) {
                Log.i(TAG, "stopServiceDiscovery: " + e);
            }
        }
        discovery = null;
    }

    /**
     * One 10 s monitor tick. The setting is re-read by the caller: turning it
     * off becomes {@code TLS off}, turning it on waits for a resolve and probe.
     */
    void tick(boolean wirelessOn) {
        if (ports.wirelessDebugging(wirelessOn)) notifyChanged();
        if (!wirelessOn) return;
        if (!started) {
            start();
            return;
        }
        if (!discoveryActive && !registering && !MdnsGate.pairingScreenActive()) {
            registerDiscovery();
        }
        if (ports.needsResolve()) {
            resolve();
        } else {
            probe();
        }
    }

    /** A network appeared or went away: drop the answer and resolve again. */
    void networkChanged() {
        if (ports.invalidate()) notifyChanged();
        if (started) resolve();
    }

    /** Ensurer switched wireless debugging on; adbd restarts with a new port. */
    void reEnabled() {
        if (ports.wirelessDebugging(true) || ports.restart()) notifyChanged();
        if (started) resolve();
    }

    private void registerDiscovery() {
        if (nsdMissing() || discovery == null || discoveryActive || registering) return;
        if (MdnsGate.pairingScreenActive()) return;
        registering = true;
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
            Diag.verbose(context, VerboseLog.TLS,
                    "starting mDNS discovery for " + SERVICE_TYPE);
        } catch (Exception e) {
            registering = false;
            warnOnce("tls.discovery_failed",
                    "could not start mDNS discovery: " + message(e));
        }
    }

    /** One resolve in flight; FAILURE_ALREADY_ACTIVE means the next tick. */
    private void resolve() {
        if (!started || resolving || service == null || nsdMissing()) return;
        // Off means there is nothing to advertise; do not take the framework
        // resolver away from anything else in that state.
        if (ports.state() == Ports.Tls.OFF) return;
        if (MdnsGate.pairingScreenActive()) {
            Diag.verbose(context, VerboseLog.TLS,
                    "pairing screen is active; leaving mDNS to it");
            return;
        }
        resolving = true;
        try {
            nsd.resolveService(service, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo info, int errorCode) {
                    resolving = false;
                    if (!started) return;
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) {
                        Diag.verbose(context, VerboseLog.TLS,
                                "mDNS resolve already active; retrying next tick");
                        return;
                    }
                    warnOnce("tls.resolve_failed", "could not resolve "
                            + SERVICE_TYPE + ": error=" + errorCode);
                }

                @Override
                public void onServiceResolved(NsdServiceInfo info) {
                    resolving = false;
                    if (!started || info == null) return;
                    if (!Ports.validPort(info.getPort())) {
                        warnOnce("tls.resolve_failed",
                                "resolved " + SERVICE_TYPE + " without a valid port");
                        return;
                    }
                    lastWarning = "";
                    // The advertisement is only a candidate: the loopback
                    // probe decides whether adbd actually answers there.
                    if (ports.advertised(info.getPort())) notifyChanged();
                    probe();
                }
            });
        } catch (Exception e) {
            resolving = false;
            if (e instanceof IllegalArgumentException) {
                Diag.verbose(context, VerboseLog.TLS,
                        "mDNS resolve already active; retrying next tick");
            } else {
                warnOnce("tls.resolve_failed", "could not resolve "
                        + SERVICE_TYPE + ": " + message(e));
            }
        }
    }

    /** Probe off the main thread; a stale candidate drops instead of sticking. */
    private void probe() {
        if (!started || probing) return;
        final int target = ports.verifyTarget();
        if (target == 0) return;
        probing = true;
        try {
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    Ports.Tls before = ports.state();
                    int beforePort = ports.port();
                    try {
                        if (started) ports.verify();
                    } finally {
                        Ports.Tls after = ports.state();
                        int afterPort = ports.port();
                        if (after == Ports.Tls.PORT
                                && (before != Ports.Tls.PORT || beforePort != afterPort)) {
                            Diag.info(context, "tls.port",
                                    "adbd's TLS port " + afterPort
                                            + " answers on 127.0.0.1");
                        } else if (before == Ports.Tls.PORT && beforePort > 0
                                && (after != Ports.Tls.PORT || afterPort != beforePort)) {
                            Diag.info(context, "tls.dropped",
                                    "TLS port " + beforePort
                                            + " stopped answering; showing unknown");
                        }
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                probing = false;
                                if (started) notifyChanged();
                            }
                        });
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            probing = false;
        }
    }

    private boolean nsdMissing() {
        return nsd == null;
    }

    private void notifyChanged() {
        handler.removeCallbacks(notifyTask);
        handler.post(notifyTask);
    }

    /** Journals a failure once per distinct sentence, not once per tick. */
    private void warnOnce(String code, String detail) {
        String key = code + " " + detail;
        synchronized (this) {
            if (key.equals(lastWarning)) return;
            lastWarning = key;
        }
        Diag.warn(context, code, detail);
    }

    private static boolean sameService(NsdServiceInfo left, NsdServiceInfo right) {
        if (left == null || right == null) return false;
        String a = left.getServiceName();
        String b = right.getServiceName();
        return a != null && a.equals(b);
    }

    private static String message(Throwable t) {
        String text = t.getMessage();
        return text == null || text.isEmpty() ? t.getClass().getSimpleName() : text;
    }
}
