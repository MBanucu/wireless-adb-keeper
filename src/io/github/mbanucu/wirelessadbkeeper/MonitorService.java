package io.github.mbanucu.wirelessadbkeeper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public class MonitorService extends Service {
    public static volatile boolean running = false;
    public static final String ACTION_CONNECT_LOCAL = "io.github.mbanucu.wirelessadbkeeper.CONNECT_LOCAL";
    public static final String ACTION_RELOAD_LOCAL = "io.github.mbanucu.wirelessadbkeeper.RELOAD_LOCAL";
    private static final String CHANNEL_ID = "monitor";
    private static final int NOTIFICATION_ID = 1;

    /**
     * 5555 is cheap to probe, so it is re-checked more often than the 15 min job.
     * 10 s keeps a port that closes with no network event inside #5's <= 30 s
     * target; Termux itself is still asked at most once per PinnedPort's 30 s
     * window, whatever this interval does.
     */
    private static final long PIN_CHECK_MS = 10_000L;

    private Handler handler;
    private ConnectivityManager.NetworkCallback networkCallback;
    private ContentObserver observer;
    private BroadcastReceiver unlockReceiver;
    private Runnable ensureRunnable;
    private Runnable pinTick;
    private Runnable pinRecheck;
    /** Whether the one-shot recheck is already queued; keeps ticks from stacking it. */
    private volatile boolean pinRecheckPending;
    /** The boot/Wi-Fi/unlock gate in front of the pin loop. */
    private PinGate pinGate;
    /** Keeps the waiting-for-Wi-Fi line out of every 10 s tick. */
    private volatile boolean pinWifiWaitLogged;
    private ExecutorService pinExecutor;
    private SharedPreferences prefs;
    private SharedPreferences.OnSharedPreferenceChangeListener prefsListener;
    private String pendingReason = "";
    private LocalWifi localWifi;
    /** The reboot/unlock decision, and whether the saved mode has been applied. */
    private BootFlow.Session boot;
    /** Last mode journal line, so a repeated start command does not repeat it. */
    private String lastBootJournal = "";
    /** A bounded retry when an unlock finds storage still locked. */
    private int unlockRetries = 0;
    private static final int UNLOCK_RETRY_MAX = 3;
    private static final long UNLOCK_RETRY_MS = 3000L;
    private Runnable unlockRetry;
    /** One line for diagnostics: what the saved Wi-Fi mode is doing. */
    private static volatile String lastModeSummary = "not applied";
    /** The last collapsed+expanded notification text; a repost needs a change. */
    private String lastNotificationText;
    /** The TLS port state and its one NsdManager discovery listener. */
    private TlsPort tlsPort;
    private TlsPortDiscovery tlsDiscovery;
    private ExecutorService tlsExecutor;
    /** The last rendered TLS value for the Status page and diagnostics. */
    private static volatile String tlsStatus = "unknown";

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        // First, so the journal reads start -> mode -> ensure in that order.
        Diag.info(this, "svc.start", "unlocked=" + userUnlocked());
        handler = new Handler(Looper.getMainLooper());
        tlsPort = new TlsPort(new TlsPort.Probe() {
            @Override
            public boolean listening(int port) {
                return PinnedPort.isListening(port);
            }
        });
        tlsPort.wirelessDebugging(Ensurer.isWirelessDebuggingOn(this));
        tlsExecutor = Executors.newSingleThreadExecutor();
        tlsDiscovery = new TlsPortDiscovery(this, handler, tlsExecutor, tlsPort,
                new TlsPortDiscovery.Listener() {
                    @Override
                    public void onTlsChanged() {
                        if (running) updateNotification();
                    }
                });
        // A start before the first unlock is the LOCKED_BOOT_COMPLETED path: it
        // waits for ConnectivityManager to report a Wi-Fi network before the
        // first pin attempt, because the association is not guaranteed at the
        // broadcast (ensure.no_wifi at 27 s, associated at ~28 s in #100).
        pinGate = PinGate.atServiceStart(userUnlocked());
        createChannel();
        Routes.Text initial = notificationContent();
        lastNotificationText = initial.key();
        // From targetSdk 34 the type has to be passed here as well as declared
        // in the manifest, or the start is refused outright.
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, buildNotification(initial),
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, buildNotification(initial));
        }
        tlsDiscovery.start();
        registerNetworkCallback();
        registerSettingObserver();
        registerUnlockReceiver();
        boot = new BootFlow.Session(new BootFlow.Applier() {
            @Override
            public String apply(String reason) {
                return applyMode(reason);
            }
        });
        // The pin loop and Ensurer read no credential-protected app storage, so
        // they can run at LOCKED_BOOT_COMPLETED. The mode comes from credential-
        // protected prefs and has to wait for the first unlock.
        if (userUnlocked()) {
            registerPrefsListener();
        }
        runBoot(BootFlow.Event.SERVICE_CREATED);
        scheduleEnsure("service created", 0);
        pinExecutor = Executors.newSingleThreadExecutor();
        pinRecheck = new Runnable() {
            @Override
            public void run() {
                pinRecheckPending = false;
                checkPin(true);
            }
        };
        if (pinGate.waitsForWifi()) {
            journalPinWifiWait();
        }
        startPinLoop(8000);
        Log.i(Ensurer.TAG, "MonitorService started"
                + (userUnlocked() ? "" : " (before unlock)"));
    }

    /** True once credential-encrypted storage and the Wi-Fi prefs are readable. */
    private boolean userUnlocked() {
        UserManager um = (UserManager) getSystemService(Context.USER_SERVICE);
        return um == null || um.isUserUnlocked();
    }

    private void registerUnlockReceiver() {
        unlockReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                Log.i(Ensurer.TAG, "user unlocked; applying saved Wi-Fi mode");
                Diag.info(MonitorService.this, "svc.unlocked", "applying saved mode");
                registerPrefsListener();
                // The SSID label was skipped before unlock; recompute now even
                // if the saved mode cannot be applied.
                updateNotification();
                // This is the authoritative post-boot event: apply the mode even
                // when an earlier start already claimed it, because the Keystore
                // and the suggestions are only usable from here.
                unlockRetries = 0;
                runBoot(BootFlow.Event.USER_UNLOCKED);
                scheduleEnsure("user unlocked", 0);
                // The fallback for an unpaired install: Termux may run now, so
                // do not spend up to 10 s reporting the port as blocked.
                // PinnedPort.force bypasses its 30 s ask window too. If the
                // boot is still waiting for Wi-Fi, the gate holds this attempt
                // until the network callback reports one.
                if (pinGate != null) {
                    pinGate.onUserUnlocked();
                    checkPin(true, true);
                }
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(unlockReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(unlockReceiver, filter);
            }
        } catch (Exception e) {
            Log.e(Ensurer.TAG, "could not register unlock receiver", e);
            Diag.error(this, "svc.unlock_receiver", "could not register for unlock: " + e);
        }
    }

    /**
     * Runs one boot-flow event and journals the stage when it is not a plain
     * successful apply (that one journals itself in {@link #applyMode}).
     *
     * <p>An unlock that still cannot read credential storage is retried a few
     * times rather than reported as success: it is the one state in which the
     * suggestion is definitely not registered.
     */
    private void runBoot(BootFlow.Event event) {
        if (boot == null) return;
        BootFlow.Decision decision = boot.onEvent(event, userUnlocked());
        lastModeSummary = boot.summary();
        String code = decision.code();
        if (!code.isEmpty()) {
            String key = code + " " + decision.detail();
            if (!key.equals(lastBootJournal)) {
                lastBootJournal = key;
                String level = decision.stage() == BootFlow.Stage.FAILED ? "warn" : "info";
                Diag.event(this, level, code, decision.detail());
            }
        } else if (decision.applied()) {
            lastBootJournal = "";
            unlockRetries = 0;
        }
        Log.i(Ensurer.TAG, "boot flow (" + event.label() + "): " + decision.stage()
                + (decision.detail().isEmpty() ? "" : ": " + decision.detail()));
        if ((event == BootFlow.Event.USER_UNLOCKED || event == BootFlow.Event.RETRY)
                && decision.retryable()) {
            scheduleUnlockRetry();
        }
    }

    /** Retries a post-unlock apply a few times, then leaves the reason in the journal. */
    private void scheduleUnlockRetry() {
        if (unlockRetries >= UNLOCK_RETRY_MAX) {
            Diag.warn(this, "svc.mode.failed", "user unlocked, but the saved Wi-Fi mode"
                    + " still could not be applied after " + UNLOCK_RETRY_MAX
                    + " retries; save the Wi-Fi password again");
            return;
        }
        unlockRetries++;
        unlockRetry = new Runnable() {
            @Override
            public void run() {
                unlockRetry = null;
                if (!running) return;
                runBoot(BootFlow.Event.RETRY);
            }
        };
        handler.postDelayed(unlockRetry, UNLOCK_RETRY_MS);
    }

    /**
     * Reloads the Wi-Fi mode when the saved settings change.
     *
     * This is the provider-safe path: `content call` can write SharedPreferences
     * but on Android 12+ cannot start this service, so a reload intent never
     * arrives. The provider bumps one revision key after its writes; watching
     * that key means a running monitor applies the change without a restart,
     * while a monitor that is not running reads the same prefs on its next
     * start. The prefs are credential-protected, so this waits for unlock.
     */
    private void registerPrefsListener() {
        if (prefsListener != null || !userUnlocked()) return;
        prefs = getSharedPreferences(LocalWifi.PREFS, Context.MODE_PRIVATE);
        prefsListener = new SharedPreferences.OnSharedPreferenceChangeListener() {
            @Override
            public void onSharedPreferenceChanged(SharedPreferences p, String key) {
                if (!LocalWifi.KEY_REVISION.equals(key)) return;
                // The callback runs on whichever thread wrote the pref; a
                // `content call` writes on a binder thread. applyMode touches
                // LocalWifi and its network callbacks, which belong to the
                // service's main thread, so hand it over rather than race them.
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!running || !userUnlocked()) return;
                        Log.i(Ensurer.TAG, "saved Wi-Fi settings changed; reloading");
                        runBoot(BootFlow.Event.SETTINGS_CHANGED);
                    }
                });
            }
        };
        prefs.registerOnSharedPreferenceChangeListener(prefsListener);
    }

    /**
     * Applies the saved Wi-Fi mode. Null means applied; otherwise the sentence
     * says what still blocks it, so {@link BootFlow} can journal the stage and
     * retry after an unlock instead of pretending the pass succeeded.
     */
    private String applyMode(String reason) {
        boolean auto;
        try {
            auto = LocalWifi.isAutoMode(this);
        } catch (Exception e) {
            Log.w(Ensurer.TAG, "mode (" + reason + "): saved mode is not readable yet: " + e);
            return reason + ": the saved mode is not readable yet (" + e + ")";
        }
        if (auto) {
            if (localWifi != null) {
                localWifi.stop();
                localWifi = null;
            }
            SuggestionRegistry.Outcome outcome;
            try {
                outcome = WifiSuggestion.addAll(this);
            } catch (Exception e) {
                Log.e(Ensurer.TAG, "mode auto (" + reason + "): suggestion pass failed", e);
                Diag.error(this, "wifi.suggest.failed", reason
                        + ": the suggestion pass failed: " + e);
                return reason + ": the suggestion pass failed (" + e + ")";
            }
            LocalWifi.state = "auto";
            LocalWifi.detail = outcome.detail();
            Log.i(Ensurer.TAG, "mode auto (" + reason + "): " + LocalWifi.detail);
            Diag.info(this, "svc.mode", reason + ": auto-connect, " + LocalWifi.detail
                    + " (status " + outcome.status() + ")");
            updateNotification();
            if (outcome.retryable()) {
                // Credential storage is still locked: do not claim the mode is
                // applied, or the unlock would skip the registration.
                return reason + ": " + outcome.detail();
            }
            return null;
        } else {
            WifiSuggestion.removeAll(this);
            if (localWifi == null) {
                startLocalWifi();
            } else {
                localWifi.restart();
            }
            Log.i(Ensurer.TAG, "mode local-only (" + reason + ")");
            Diag.info(this, "svc.mode", reason + ": local-only");
            updateNotification();
            return null;
        }
    }

    /** The diagnostics snapshot's line about the saved Wi-Fi mode. */
    static String modeSummary() {
        return lastModeSummary;
    }

    /** The last rendered TLS value: a port, {@code off}, {@code unknown} or {@code unverified}. */
    static String tlsStatus() {
        return tlsStatus;
    }

    private void startLocalWifi() {
        localWifi = new LocalWifi(this);
        localWifi.setListener(new LocalWifi.Listener() {
            @Override
            public void onConnected(String ssid) {
                scheduleEnsure("local wifi " + ssid, 300);
                updateNotification();
            }
        });
        localWifi.start();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                        "Wireless ADB monitor", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Keeps wireless debugging enabled");
                nm.createNotificationChannel(ch);
            }
        }
    }

    private Notification buildNotification(Routes.Text text) {
        Intent intent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle("Wireless ADB Keeper")
                .setContentText(text.collapsed())
                .setStyle(new Notification.BigTextStyle().bigText(text.expanded()))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentIntent(pi)
                .setOngoing(true);
        return b.build();
    }

    /**
     * The routes and the two ports: the pinned state from PinnedPort's existing
     * probe and the TLS port from the one NsdManager listener. Neither path
     * opens another socket here; the probe is refreshed by the 10 s tick.
     */
    private Routes.Text notificationContent() {
        boolean unlocked = userUnlocked();
        List<Routes.Address> addresses = RouteCollector.collect(this, unlocked);
        List<Routes.Route> routes = Routes.snapshot(addresses, unlocked);
        String pin = PinnedPort.state();
        Ports.Snapshot ports = tlsPort == null
                ? Ports.snapshot(pin, Ports.Tls.UNKNOWN, 0)
                : tlsPort.snapshot(pin);
        tlsStatus = ports.tlsValue();
        return Routes.text(routes, ports);
    }

    private void updateNotification() {
        Routes.Text text = notificationContent();
        String rendered = text.key();
        if (rendered.equals(lastNotificationText)) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        try {
            nm.notify(NOTIFICATION_ID, buildNotification(text));
            lastNotificationText = rendered;
            // One line in the journal: the exact new notification text, with
            // the expanded line breaks kept out of the event detail.
            Diag.verbose(this, VerboseLog.NOTIFICATION,
                    "notification updated: " + text.collapsed() + " | "
                            + text.expanded().replace('\n', ';'));
        } catch (Exception ignored) {
        }
    }

    private void registerNetworkCallback() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return;
        NetworkRequest.Builder builder = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET);
        if (Build.VERSION.SDK_INT >= 31) {
            builder.addTransportType(NetworkCapabilities.TRANSPORT_USB);
        }
        NetworkRequest req = builder.build();
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                boolean wifi = isWifi(network);
                Diag.verbose(MonitorService.this, VerboseLog.NETWORK,
                        (wifi ? "wifi" : "network") + " available: network=" + network);
                if (wifi) {
                    if (pinGate != null) pinGate.onWifiAvailable();
                    scheduleEnsure("wifi available", 500);
                    // A new network is when adbd comes back with a fresh random
                    // port, and when wireless debugging has to be switched on
                    // again before anything can be pinned. A locked boot had no
                    // pin attempt before this point.
                    startPinLoop(15000);
                    if (localWifi != null) localWifi.onWifiAvailable();
                }
                // Any route change is a reason to resolve again; the probe
                // decides whether the port is still live.
                if (tlsDiscovery != null) tlsDiscovery.networkChanged();
                updateNotification();
            }

            @Override
            public void onLost(Network network) {
                Diag.verbose(MonitorService.this, VerboseLog.NETWORK,
                        "network lost: network=" + network);
                if (tlsDiscovery != null) tlsDiscovery.networkChanged();
                updateNotification();
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties linkProperties) {
                Diag.verbose(MonitorService.this, VerboseLog.NETWORK,
                        "network link properties changed: network=" + network
                                + " iface=" + (linkProperties == null
                                        ? "" : linkProperties.getInterfaceName()));
                updateNotification();
            }
        };
        try {
            cm.registerNetworkCallback(req, networkCallback);
            Log.i(Ensurer.TAG, "network callback registered");
        } catch (Exception e) {
            Log.e(Ensurer.TAG, "registerNetworkCallback failed", e);
        }
    }

    /** True when the callback's network is the Wi-Fi link; Ethernet/USB are not. */
    private boolean isWifi(Network network) {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    private void registerSettingObserver() {
        observer = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
                onChange(selfChange, null);
            }

            @Override
            public void onChange(boolean selfChange, Uri uri) {
                if (selfChange) return;
                boolean quiet = android.os.SystemClock.elapsedRealtime() < Ensurer.quietUntil;
                Diag.verbose(MonitorService.this, VerboseLog.OBSERVER,
                        "settings change: uri=" + uri + " quiet=" + quiet);
                // Apply the toggle at once, even for the Ensurer's own write:
                // off becomes "TLS off", and turning wireless debugging on
                // retires the old port before adbd restarts. A stale record for
                // it can then never be shown while the new port is resolved.
                boolean wirelessOn = Ensurer.isWirelessDebuggingOn(MonitorService.this);
                if (tlsDiscovery != null) {
                    boolean wasOn = tlsPort != null && tlsPort.isOn();
                    if (!wirelessOn) {
                        tlsDiscovery.tick(false);
                    } else if (!wasOn) {
                        tlsDiscovery.reEnabled();
                    } else {
                        tlsDiscovery.tick(true);
                    }
                }
                updateNotification();
                if (quiet) return;
                if (!wirelessOn && Ensurer.isWifiConnected(MonitorService.this)) {
                    scheduleEnsure("setting turned off", 500);
                }
            }
        };
        getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Ensurer.KEY_ADB_WIFI), false, observer);
    }

    private void scheduleEnsure(String reason, long delayMs) {
        pendingReason = reason;
        if (ensureRunnable != null) {
            handler.removeCallbacks(ensureRunnable);
        }
        ensureRunnable = new Runnable() {
            @Override
            public void run() {
                ensureRunnable = null;
                String result = Ensurer.ensure(MonitorService.this, pendingReason);
                Log.i(Ensurer.TAG, "monitor ensure (" + pendingReason + "): " + result);
                if (result.startsWith("Enabled")) {
                    // adbd restarts with the new setting; give it time to listen
                    // before asking for the fixed port, and forget the old TLS
                    // port so its stale advertisement cannot reappear. The
                    // ContentObserver may already have applied the on state;
                    // re-enabling twice would retire the port it just resolved.
                    startPinLoop(15000);
                    if (tlsDiscovery != null
                            && Ensurer.isWirelessDebuggingOn(MonitorService.this)
                            && (tlsPort == null || !tlsPort.isOn())) {
                        tlsDiscovery.reEnabled();
                    }
                }
            }
        };
        handler.postDelayed(ensureRunnable, delayMs);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        boolean unlocked = userUnlocked();
        // BOOT_COMPLETED starts the service again after unlock; if the
        // ACTION_USER_UNLOCKED receiver was missed, do not leave the gate
        // reporting a locked user for the rest of this service's life.
        if (unlocked && pinGate != null) pinGate.onUserUnlocked();
        if (ACTION_RELOAD_LOCAL.equals(action) && unlocked) {
            runBoot(BootFlow.Event.SETTINGS_CHANGED);
        } else if (ACTION_CONNECT_LOCAL.equals(action) && unlocked) {
            if (LocalWifi.isAutoMode(this)) {
                SuggestionRegistry.Outcome outcome = WifiSuggestion.addAll(this);
                LocalWifi.state = "auto";
                LocalWifi.detail = outcome.detail();
                Log.i(Ensurer.TAG, "mode auto (connect now): " + LocalWifi.detail);
                Diag.info(this, "svc.connect", "auto-connect, " + LocalWifi.detail
                        + " (status " + outcome.status() + ")");
                updateNotification();
            } else if (localWifi != null) {
                localWifi.retryNow();
                updateNotification();
            }
        } else if (unlocked && localWifi != null && "no permission".equals(LocalWifi.state)
                && LocalWifi.hasLocationPermission(this)) {
            // Permission was granted after the service started.
            localWifi.retryNow();
            updateNotification();
        }
        // BOOT_COMPLETED starts the service again after unlock, which is the
        // fallback if the ACTION_USER_UNLOCKED receiver was missed. Before
        // unlock this journals that the mode is waiting instead of applying
        // an unreadable password.
        if (unlocked) registerPrefsListener();
        runBoot(BootFlow.Event.START_COMMAND);
        scheduleEnsure("start command", 0);
        return START_STICKY;
    }

    /**
     * Runs a pin attempt now (or soon) and keeps re-checking the fixed port while
     * the service lives. The port itself is probed and repaired by PinnedPort;
     * this only decides how often it is asked to look.
     *
     * Timing stays on the main handler and the probe runs on one worker thread.
     * A fresh Thread per tick with a 15 s sleep could outlive onDestroy; here
     * the recheck is just another delayed message and onDestroy removes both.
     */
    private void startPinLoop(long delayMs) {
        if (pinTick != null) {
            handler.removeCallbacks(pinTick);
        }
        // A network or ensure event makes a pending recheck redundant.
        handler.removeCallbacks(pinRecheck);
        pinRecheckPending = false;
        pinTick = new Runnable() {
            @Override
            public void run() {
                checkPin(false);
                handler.postDelayed(this, PIN_CHECK_MS);
            }
        };
        handler.postDelayed(pinTick, delayMs);
    }

    /** Probes the fixed port on the single pin worker, never on the main thread. */
    private void checkPin(final boolean recheck) {
        checkPin(recheck, false);
    }

    /**
     * As {@link #checkPin(boolean)}, optionally bypassing PinnedPort's 30 s ask
     * window. The unlock uses {@code force} so it does not wait for the tick.
     */
    private void checkPin(final boolean recheck, final boolean force) {
        final ExecutorService executor = pinExecutor;
        if (executor == null) return;
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    if (!running) return;
                    if (pinGate != null && !pinGate.allowsAttempt()) {
                        journalPinWifiWait();
                        refreshNotificationFromWorker();
                        return;
                    }
                    String state = force ? PinnedPort.force(MonitorService.this)
                            : PinnedPort.check(MonitorService.this);
                    // onDestroy may have run while the probe was in flight.
                    if (!running) return;
                    Log.i(Ensurer.TAG, "pin check: " + state);
                    if (!recheck && !state.startsWith("listening") && !pinRecheckPending) {
                        // The Termux script needs a few seconds; probe again
                        // before the next tick, so a pin that worked is not
                        // reported as closed for a whole interval. PinnedPort's
                        // quiet window keeps the recheck from asking twice.
                        pinRecheckPending = true;
                        handler.postDelayed(pinRecheck, 15_000L);
                    }
                    // The 10 s tick recomputes the routes after the probe, so
                    // the collapsed text can add or drop :5555 without waiting
                    // for another network callback.
                    refreshNotificationFromWorker();
                }
            });
        } catch (RejectedExecutionException ignored) {
            // onDestroy shut the worker down.
        }
    }

    /** The pin worker never touches notifications directly; the main handler does. */
    private void refreshNotificationFromWorker() {
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (!running) return;
                // The TLS port is re-checked on the same 10 s tick as 5555. It
                // resolves again only when it has no answer; a verified port is
                // re-probed so a killed adbd drops it.
                if (tlsDiscovery != null) {
                    tlsDiscovery.tick(Ensurer.isWirelessDebuggingOn(MonitorService.this));
                }
                updateNotification();
            }
        });
    }

    /** Journals the pre-unlock Wi-Fi wait once; the 10 s tick repeats it otherwise. */
    private void journalPinWifiWait() {
        if (pinWifiWaitLogged || pinGate == null) return;
        pinWifiWaitLogged = true;
        Diag.info(this, PinGate.WAIT_FOR_WIFI, pinGate.detail());
    }

    @Override
    public void onDestroy() {
        running = false;
        if (pinTick != null) {
            handler.removeCallbacks(pinTick);
            pinTick = null;
        }
        if (pinRecheck != null) {
            handler.removeCallbacks(pinRecheck);
            pinRecheckPending = false;
        }
        if (unlockRetry != null) {
            handler.removeCallbacks(unlockRetry);
            unlockRetry = null;
        }
        if (pinExecutor != null) {
            // Interrupts a scheduled task and refuses later submissions; an
            // in-flight probe is bounded by its 400 ms socket timeout.
            pinExecutor.shutdownNow();
            pinExecutor = null;
        }
        if (tlsDiscovery != null) {
            tlsDiscovery.stop();
            tlsDiscovery = null;
        }
        if (tlsExecutor != null) {
            tlsExecutor.shutdownNow();
            tlsExecutor = null;
        }
        tlsStatus = "unknown";
        if (localWifi != null) {
            localWifi.stop();
            localWifi = null;
        }
        if (ensureRunnable != null) {
            handler.removeCallbacks(ensureRunnable);
            ensureRunnable = null;
        }
        if (networkCallback != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {
            }
        }
        if (observer != null) {
            getContentResolver().unregisterContentObserver(observer);
        }
        if (unlockReceiver != null) {
            try {
                unregisterReceiver(unlockReceiver);
            } catch (Exception ignored) {
            }
            unlockReceiver = null;
        }
        if (prefs != null && prefsListener != null) {
            prefs.unregisterOnSharedPreferenceChangeListener(prefsListener);
            prefsListener = null;
            prefs = null;
        }
        Log.i(Ensurer.TAG, "MonitorService stopped");
        lastModeSummary = "not applied (service stopped)";
        Diag.info(this, "svc.stop", "monitor stopped; the saved Wi-Fi mode is applied again"
                + " when it next starts");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
