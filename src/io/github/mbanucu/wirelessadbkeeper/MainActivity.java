package io.github.mbanucu.wirelessadbkeeper;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import io.github.mbanucu.terminal.TerminalView;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {
    // A small fixed palette so the screen reads the same on every device theme.
    private static final int ACCENT = 0xFF3B5BDB;
    private static final int TEXT = 0xFF111827;
    private static final int MUTED = 0xFF6B7280;
    private static final int OK = 0xFF15803D;
    private static final int BAD = 0xFFB91C1C;
    private static final int CARD_BG = 0xFFF3F4F6;
    private static final int HAIRLINE = 0xFFD1D5DB;

    private static final String[] PAGE_TITLES = {"Status", "Connect", "Network", "Diag", "Help"};
    /** Index of the profile list; it re-reads the store whenever it is shown. */
    private static final int PAGE_NETWORK = 2;
    /** Index of the diagnostics page; the Help page keeps the last slot. */
    private static final int PAGE_DIAG = 3;
    private static final String STATE_PAGE = "page";

    private LinearLayout statusBox;
    private TextView diagStatus;
    private TerminalView diagJournal;
    private TextView diagJournalEmpty;
    /** Exactly the text {@link #diagJournal} was last given, for append-only updates. */
    private String diagJournalRendered = "";
    private Switch verboseToggle;
    private TextView verboseNote;
    private CompoundButton.OnCheckedChangeListener verboseListener;
    private RadioGroup retentionGroup;
    private RadioGroup.OnCheckedChangeListener retentionListener;
    private TextView diagPreviousNote;
    private TerminalView diagPrevious;
    private TextView diagCopyNote;
    private Button serviceButton;
    private Button localButton;
    private TextView networkSummary;
    private LinearLayout networkRowsBox;
    private LinearLayout networkAddBox;
    private Button networkAddButton;
    /** The expanded row's id, or null; the whole list is rebuilt after a change. */
    private String networkOpenId;
    private boolean networkAdding;
    private View[] pages;
    private View[] navIndicators;
    private TextView[] navLabels;
    private int page = 0;
    private String lastStatusKey = "";
    private final Set<String> openHints = new HashSet<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean reEnabling = false;
    private ContentObserver observer;
    private Runnable statusTick;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // No platform action bar: the window is edge to edge, so we keep our own
        // header and pad it past the status bar.
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setContentView(buildUi());
        // Android 15 ignores status bar colours, so ask for dark icons instead:
        // the page background is light all the way to the top. This needs the
        // decor view, which only exists once the content is set.
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().getInsetsController().setSystemBarsAppearance(
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
        if (savedInstanceState != null) showPage(savedInstanceState.getInt(STATE_PAGE, 0));
        startMonitorService();
        scheduleJobs(this);
        requestNotificationPermission();
        requestLocationPermission();
        ensureAndRefresh();
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }

    private View buildUi() {
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                v.setPadding(0, insets.getSystemWindowInsetTop(), 0, 0);
                return insets;
            }
        });

        FrameLayout content = new FrameLayout(this);
        shell.addView(content, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        pages = new View[] {pageStatus(), pageConnect(), pageNetwork(), pageDiagnostics(), pageHelp()};
        for (View p : pages) {
            p.setVisibility(View.GONE);
            content.addView(p, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }

        shell.addView(navBar(), new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        showPage(0);
        return shell;
    }

    private LinearLayout column() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(24));
        return root;
    }

    private ScrollView scrollOf(View content) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(content);
        return scroll;
    }

    private void pageHeader(LinearLayout root, String title, String caption) {
        TextView overline = text("WIRELESS ADB KEEPER", 10, MUTED);
        overline.setTypeface(Typeface.DEFAULT_BOLD);
        overline.setLetterSpacing(0.12f);
        root.addView(overline);

        TextView t = text(title, 24, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLayoutParams(spaced(matchWrap(), 2));
        root.addView(t);
        TextView c = text(caption, 14, MUTED);
        c.setLineSpacing(dp(2), 1f);
        c.setLayoutParams(spaced(matchWrap(), 4));
        root.addView(c);
    }

    private View pageStatus() {
        LinearLayout root = column();
        pageHeader(root, "Status", "Live state of the keeper. Green means healthy.");

        root.addView(sectionLabel("Overview"));
        statusBox = new LinearLayout(this);
        statusBox.setOrientation(LinearLayout.VERTICAL);
        statusBox.setBackground(rounded(CARD_BG, dp(14), 0, 0));
        statusBox.setPadding(dp(16), dp(6), dp(16), dp(6));
        root.addView(statusBox, matchWrap());

        root.addView(sectionLabel("Actions"));
        action(root, "Enable now",
                "Re-applies wireless debugging right away when Wi-Fi is connected. Safe to "
                        + "press at any time; it only sets the switch, it changes no other setting.",
                true, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        ensureAndRefresh();
                    }
                });

        action(root, "Turn Wi-Fi on",
                "Android 10+ will not let an app switch Wi-Fi itself, so this asks the app's "
                        + "paired ADB key to run `svc wifi enable` over its trusted TLS connection. "
                        + "If the key is not paired, Termux's adb is tried; if neither can help, "
                        + "the Wi-Fi panel opens for a tap instead.",
                false, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        turnWifiOn();
                    }
                });

        serviceButton = action(root, "Stop monitor service",
                "Stops or restarts the foreground service that watches Wi-Fi and keeps "
                        + "wireless debugging on. The 15-minute fallback job stays scheduled.",
                false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (MonitorService.running) {
                    stopService(new Intent(MainActivity.this, MonitorService.class));
                    toast("Monitor service stopped");
                } else {
                    startMonitorService();
                    toast("Monitor service started");
                }
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refreshStatus();
                    }
                }, 500);
            }
        });
        return scrollOf(root);
    }

    private View pageConnect() {
        LinearLayout root = column();
        pageHeader(root, "Connect",
                "Choose how this phone rejoins Wi-Fi and keep the adb port stable.");

        root.addView(sectionLabel("Reconnect"));
        action(root, "Connect now",
                "Asks Android to join the saved network now: a Wi-Fi suggestion in auto mode, "
                        + "or a local link in local-only mode. In auto mode approve the system "
                        + "notification once and later reconnects happen silently.",
                true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!LocalWifi.isAutoMode(MainActivity.this) && !LocalWifi.supported()) {
                    toast("Needs Android 10 or newer");
                    return;
                }
                if (!LocalWifi.hasLocationPermission(MainActivity.this) && !LocalWifi.isAutoMode(MainActivity.this)) {
                    requestLocationPermission();
                    toast("Grant Location, then try again");
                    return;
                }
                sendServiceAction(MonitorService.ACTION_CONNECT_LOCAL);
                toast(LocalWifi.isAutoMode(MainActivity.this)
                        ? "Suggestion added - approve the Wi-Fi notification once"
                        : "Requesting local-only link");
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refreshStatus();
                    }
                }, 1500);
            }
        });

        localButton = action(root, "Connect mode: auto-connect",
                "Switches how the phone rejoins the network. auto-connect registers a Wi-Fi "
                        + "suggestion Android applies silently, even after reboot, using the saved "
                        + "password. local-only holds a local link that can never carry internet, but "
                        + "needs a tap on every reconnect.",
                false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean toLocal = LocalWifi.isAutoMode(MainActivity.this);
                LocalWifi.setMode(MainActivity.this,
                        toLocal ? LocalWifi.MODE_LOCAL : LocalWifi.MODE_AUTO);
                sendServiceAction(MonitorService.ACTION_RELOAD_LOCAL);
                toast(toLocal
                        ? "Local-only mode: needs a tap each reconnect"
                        : "Auto-connect mode: system reconnects silently");
                refreshStatus();
            }
        });

        root.addView(sectionLabel("ADB port"));
        action(root, "Pin adb port " + PinnedPort.PORT + " now",
                "Sends `adb tcpip 5555` through the app's paired key (or Termux when the key "
                        + "is not paired) right now, so adbd listens on the fixed port even after "
                        + "it restarts. The monitor service otherwise does this automatically when "
                        + "the port closes.",
                false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final String state = PinnedPort.force(MainActivity.this);
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                toast("Pinned port: " + state);
                                refreshStatus();
                            }
                        });
                    }
                }).start();
            }
        });

        return scrollOf(root);
    }

    private View pageNetwork() {
        LinearLayout root = column();
        pageHeader(root, "Network",
                "Saved Wi-Fi networks, in the order the phone tries them.");

        root.addView(sectionLabel("Saved networks"));
        networkSummary = text("", 12, MUTED);
        networkSummary.setLineSpacing(dp(2), 1f);
        root.addView(networkSummary, matchWrap());

        networkRowsBox = new LinearLayout(this);
        networkRowsBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(networkRowsBox, spaced(matchWrap(), 6));

        networkAddButton = action(root, "Add network",
                "Opens an empty editor. Adding a network never changes another saved one.",
                true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                networkAdding = !networkAdding;
                networkOpenId = null;
                refreshNetwork();
            }
        });

        networkAddBox = new LinearLayout(this);
        networkAddBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(networkAddBox, matchWrap());

        TextView note = text("Empty password keeps the saved one. Tap a network to edit it;"
                + " use Clear saved password to remove a secret.", 12, MUTED);
        note.setLineSpacing(dp(2), 1f);
        note.setLayoutParams(spaced(matchWrap(), 6));
        root.addView(note);

        refreshNetwork();
        return scrollOf(root);
    }

    /**
     * Rebuilds the list from {@link Profiles}. Every change goes through
     * {@link Keeper} and then here, so the rows cannot keep a value the store
     * no longer has.
     */
    private void refreshNetwork() {
        if (networkRowsBox == null) return;
        networkRowsBox.removeAllViews();
        if (networkAddBox != null) networkAddBox.removeAllViews();

        List<Profile> profiles = Profiles.list(this);
        Map<String, NetworkRows.PasswordState> passwordStates = new LinkedHashMap<>();
        boolean unreadable = false;
        for (Profile profile : profiles) {
            NetworkRows.PasswordState state =
                    NetworkRows.passwordState(Profiles.secret(this, profile.id()));
            passwordStates.put(profile.id(), state);
            if (state == NetworkRows.PasswordState.UNREADABLE) unreadable = true;
        }
        Map<String, String> statuses = NetworkRows.parseStatuses(LocalWifi.detail);
        List<NetworkRows.Row> rows = NetworkRows.rows(profiles, passwordStates, statuses);

        if (networkSummary != null) {
            String summary = NetworkRows.summary(rows);
            if (!rows.isEmpty() && unreadable) {
                summary += " A saved password cannot be decrypted; open that network"
                        + " and save it again.";
            }
            networkSummary.setText(rows.isEmpty() ? summary + ". Add one below." : summary);
        }
        if (networkAddButton != null) {
            networkAddButton.setText(networkAdding ? "Cancel add" : "Add network");
        }

        boolean openFound = false;
        for (int i = 0; i < rows.size(); i++) {
            NetworkRows.Row row = rows.get(i);
            networkRowsBox.addView(networkRow(row, i, rows.size()),
                    spaced(matchWrap(), 8));
            if (row.id().equals(networkOpenId)) {
                openFound = true;
                Profile profile = findProfile(profiles, row.id());
                if (profile != null) {
                    networkRowsBox.addView(networkEditor(profile), spaced(matchWrap(), 8));
                }
            }
        }
        if (!openFound) networkOpenId = null;
        if (networkAdding && networkAddBox != null) {
            networkAddBox.addView(networkEditor(null), spaced(matchWrap(), 8));
        }
    }

    private static Profile findProfile(List<Profile> profiles, String id) {
        for (Profile profile : profiles) {
            if (profile.id().equals(id)) return profile;
        }
        return null;
    }

    /** One tappable profile card: SSID, badge, password state, status and order. */
    private View networkRow(final NetworkRows.Row row, final int index, final int count) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(CARD_BG, dp(12), 0, 0));
        card.setPadding(dp(14), dp(10), dp(10), dp(10));
        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                networkOpenId = row.id().equals(networkOpenId) ? null : row.id();
                networkAdding = false;
                refreshNetwork();
            }
        });

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);

        TextView title = text(row.ssid(), 16, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        labels.addView(title);

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        TextView badge = text(row.badge(), 11, ACCENT);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setBackground(rounded(0xFFE0E7FF, dp(4), 0, 0));
        badge.setPadding(dp(6), dp(1), dp(6), dp(1));
        meta.addView(badge);
        TextView pass = text(row.passwordLabel(), 12, MUTED);
        pass.setPadding(dp(8), 0, 0, 0);
        meta.addView(pass);
        labels.addView(meta, spaced(matchWrap(), 4));

        labels.addView(text(row.statusLabel(), 12, MUTED), spaced(matchWrap(), 3));

        String marker = row.marker();
        if (!marker.isEmpty()) {
            TextView active = text(marker, 10, ACCENT);
            active.setTypeface(Typeface.DEFAULT_BOLD);
            active.setLetterSpacing(0.06f);
            labels.addView(active, spaced(matchWrap(), 4));
        }
        header.addView(labels, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        header.addView(moveButton("\u2191", "Move " + row.ssid() + " up", index > 0,
                new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                moveNetwork(row, index);
            }
        }));
        header.addView(moveButton("\u2193", "Move " + row.ssid() + " down", index + 1 < count,
                new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                moveNetwork(row, index + 2);
            }
        }));
        card.addView(header, matchWrap());
        return card;
    }

    private Button moveButton(String label, String description, boolean enabled,
                              View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(18);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setContentDescription(description);
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.3f);
        button.setBackgroundTintList(ColorStateList.valueOf(0xFFE5E7EB));
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(42), dp(42));
        lp.leftMargin = dp(6);
        button.setLayoutParams(lp);
        return button;
    }

    /** Moves one profile to a 1-based try position, through the CLI's own path. */
    private void moveNetwork(NetworkRows.Row row, int priority) {
        String result = Keeper.setPriority(this, row.id(), String.valueOf(priority));
        if (showFailure(result)) return;
        toast("Try order updated");
        refreshNetwork();
    }

    /**
     * The inline editor. The password field is always empty; only the hint says
     * whether a secret is stored. Saving with it empty keeps that secret, and
     * clearing it is the separate button that calls {@link Profiles#update}
     * with an explicit empty value.
     */
    private View networkEditor(final Profile profile) {
        NetworkRows.PasswordState saved = profile == null
                ? NetworkRows.PasswordState.MISSING
                : NetworkRows.passwordState(Profiles.secret(this, profile.id()));
        boolean hasStoredPassword = saved != NetworkRows.PasswordState.MISSING;
        boolean unreadable = saved == NetworkRows.PasswordState.UNREADABLE;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(0xFFFFFFFF, dp(12), dp(1), HAIRLINE));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        TextView label = text(profile == null ? "NEW NETWORK" : "EDIT NETWORK", 10, MUTED);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setLetterSpacing(0.08f);
        card.addView(label);

        final EditText ssid = field("SSID", InputType.TYPE_CLASS_TEXT);
        if (profile != null) ssid.setText(profile.ssid());
        card.addView(ssid, spaced(matchWrap(), 8));

        final EditText pass = field(NetworkRows.passwordHint(saved),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        card.addView(pass, spaced(matchWrap(), 8));

        TextView hint = text(unreadable
                        ? "The saved password cannot be decrypted. Type it again to save"
                                + " it; auto-connect cannot use it until you do."
                        : "Empty leaves the saved password alone. It is never shown here.",
                12, unreadable ? BAD : MUTED);
        hint.setLineSpacing(dp(2), 1f);
        card.addView(hint, spaced(matchWrap(), 4));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);

        Button save = primary(profile == null ? "Add" : "Save",
                new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String name = ssid.getText().toString().trim();
                String typed = pass.getText().toString();
                // An empty field keeps the stored secret; only a typed value
                // replaces it. Clearing is the button below, deliberately.
                String secret = typed.isEmpty() ? null : typed;
                String result = profile == null
                        ? Keeper.saveNetwork(MainActivity.this, name, secret)
                        : Keeper.saveProfile(MainActivity.this, profile.id(), name, secret);
                if (showFailure(result)) return;
                networkOpenId = null;
                networkAdding = false;
                toast("Saved: " + name);
                refreshNetwork();
            }
        });
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        saveLp.topMargin = dp(8);
        saveLp.rightMargin = dp(4);
        save.setLayoutParams(saveLp);
        buttons.addView(save);

        if (profile != null) {
            Button delete = button("Delete", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDelete(profile);
                }
            });
            LinearLayout.LayoutParams deleteLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            deleteLp.topMargin = dp(8);
            deleteLp.leftMargin = dp(4);
            delete.setLayoutParams(deleteLp);
            buttons.addView(delete);
        }
        card.addView(buttons, matchWrap());

        if (hasStoredPassword && profile != null) {
            card.addView(button("Clear saved password", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    String result = Keeper.saveProfile(MainActivity.this, profile.id(),
                            profile.ssid(), "");
                    if (showFailure(result)) return;
                    networkOpenId = profile.id();
                    networkAdding = false;
                    toast("Password cleared: " + profile.ssid());
                    refreshNetwork();
                }
            }), matchWrap());
        }
        return card;
    }

    /** The confirmation names the SSID and says the password goes with it. */
    private void confirmDelete(final Profile profile) {
        new AlertDialog.Builder(this)
                .setTitle("Delete network")
                .setMessage(NetworkRows.deleteConfirmation(profile.ssid()))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String result = Keeper.removeProfile(MainActivity.this, profile.id());
                        if (showFailure(result)) return;
                        networkOpenId = null;
                        toast("Deleted: " + profile.ssid());
                        refreshNetwork();
                    }
                })
                .show();
    }

    /** True, with the sentence toasted, when a Keeper reply is an error. */
    private boolean showFailure(String result) {
        if (result == null || !result.startsWith("error=")) return false;
        toast(result.substring("error=".length()));
        return true;
    }

    private View pageDiagnostics() {
        LinearLayout root = column();
        pageHeader(root, "Diagnostics", "What the keeper did, and what it is missing. "
                + "The password, the pairing code and the control token are never recorded.");

        root.addView(sectionLabel("Snapshot"));
        diagStatus = monospace("");
        root.addView(diagStatus, matchWrap());
        TextView where = text("Also available over adb: content call --uri "
                + "content://io.github.mbanucu.wirelessadbkeeper.control --method diag", 12, MUTED);
        where.setTextIsSelectable(true);
        where.setLineSpacing(dp(2), 1f);
        where.setLayoutParams(spaced(matchWrap(), 6));
        root.addView(where);

        root.addView(sectionLabel("Verbose logging"));
        verboseToggle = new Switch(this);
        verboseToggle.setText("Enable verbose logging");
        verboseToggle.setTextSize(15);
        verboseToggle.setTextColor(TEXT);
        verboseToggle.setChecked(VerboseLog.isEnabled(VerboseLogStore.of(this)));
        verboseListener = new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                setVerbose(isChecked);
            }
        };
        verboseToggle.setOnCheckedChangeListener(verboseListener);
        root.addView(verboseToggle, matchWrap());

        verboseNote = text("", 12, BAD);
        verboseNote.setLineSpacing(dp(2), 1f);
        verboseNote.setLayoutParams(spaced(matchWrap(), 6));
        root.addView(verboseNote);

        TextView verboseHelp = text("Off by default. While on, the journal also records "
                + "every pin tick, settings change, network transition and notification "
                + "update, so it is much noisier than usual. It turns itself off after one "
                + "hour or " + VerboseLog.MAX_EVENTS + " events.", 12, MUTED);
        verboseHelp.setLineSpacing(dp(2), 1f);
        verboseHelp.setLayoutParams(spaced(matchWrap(), 6));
        root.addView(verboseHelp);
        updateVerboseUi();

        root.addView(sectionLabel("Journal length"));
        retentionGroup = new RadioGroup(this);
        retentionGroup.setOrientation(RadioGroup.VERTICAL);
        for (DiagRetention.Mode mode : DiagRetention.Mode.values()) {
            RadioButton button = new RadioButton(this);
            button.setText(mode.label());
            button.setTextSize(14);
            button.setTextColor(TEXT);
            button.setTag(mode);
            button.setId(View.generateViewId());
            retentionGroup.addView(button, matchWrap());
        }
        retentionListener = new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                View checked = group.findViewById(checkedId);
                if (checked != null && checked.getTag() instanceof DiagRetention.Mode) {
                    setRetention((DiagRetention.Mode) checked.getTag());
                }
            }
        };
        retentionGroup.setOnCheckedChangeListener(retentionListener);
        root.addView(retentionGroup, matchWrap());
        TextView retentionHelp = text("The default keeps the newest 200 events, or 32 KiB. "
                + "\"Last day\" keeps events from the last 24 hours, still bounded by 32 KiB so "
                + "verbose logging cannot fill the disk. Off stops every journal write; the "
                + "existing file is left as it is.", 12, MUTED);
        retentionHelp.setLineSpacing(dp(2), 1f);
        retentionHelp.setLayoutParams(spaced(matchWrap(), 6));
        root.addView(retentionHelp);
        updateRetentionUi();

        root.addView(sectionLabel("Recent events"));
        diagJournal = logPane(280);
        diagJournal.setVisibility(View.GONE);
        // addView without params keeps the fixed viewport logPane set; the
        // page's matchWrap() would make WRAP_CONTENT override it.
        root.addView(diagJournal);
        diagJournalEmpty = text("No events yet. The monitor writes here at boot and whenever "
                + "a state changes.", 12, MUTED);
        diagJournalEmpty.setLineSpacing(dp(2), 1f);
        diagJournalEmpty.setLayoutParams(spaced(matchWrap(), 6));
        root.addView(diagJournalEmpty);
        TextView keep = text("Newest last. Drag the pane to scroll back; it follows new "
                + "events until you do. The file lives in device-protected storage, so a boot "
                + "before the first unlock is recorded too.", 12, MUTED);
        keep.setLineSpacing(dp(2), 1f);
        keep.setLayoutParams(spaced(matchWrap(), 6));
        root.addView(keep);

        root.addView(sectionLabel("Previous build"));
        diagPreviousNote = text("", 12, MUTED);
        diagPreviousNote.setLineSpacing(dp(2), 1f);
        diagPreviousNote.setLayoutParams(spaced(matchWrap(), 6));
        diagPreviousNote.setVisibility(View.GONE);
        root.addView(diagPreviousNote);
        diagPrevious = logPane(200);
        diagPrevious.setVisibility(View.GONE);
        root.addView(diagPrevious);

        root.addView(sectionLabel("Actions"));
        action(root, "Copy journal",
                "Copies every line in the recent-events pane, from the same text `run-as` "
                        + "reads. Touch and hold a line, then Copy selected text, for a range.",
                true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyJournal(false);
            }
        });
        action(root, "Copy selected text",
                "Copies the line or range selected by a touch-and-hold in either journal pane.",
                false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copySelectedJournal();
            }
        });
        action(root, "Copy previous journal",
                "Copies the kept journal from before the last app update, when there is one.",
                false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyJournal(true);
            }
        });
        diagCopyNote = text("", 12, MUTED);
        diagCopyNote.setLineSpacing(dp(2), 1f);
        diagCopyNote.setLayoutParams(spaced(matchWrap(), 6));
        root.addView(diagCopyNote);
        action(root, "Copy diagnostics",
                "Copies the snapshot, the current journal and any kept previous journal as text, "
                        + "ready to paste into a report.",
                false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyDiagnostics();
            }
        });
        action(root, "Share diagnostics",
                "Sends the snapshot and the events as one text block, for a GitHub issue.",
                false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareDiagnostics();
            }
        });
        action(root, "Refresh",
                "Reads the snapshot and the journal again, and returns the pane to the newest line.",
                false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshDiag();
                toast("Diagnostics refreshed");
            }
        });
        return scrollOf(root);
    }

    /**
     * One journal pane: the published read-only {@link TerminalView}.
     *
     * <p>The fixed height is the view's own viewport; its history holds the whole
     * retained journal (the page caps at 200 events and 32 KiB), so scrolling up
     * never loses the oldest line. A touch that starts on the pane belongs to the
     * pane: without this the surrounding page ScrollView would intercept the
     * drag before the terminal saw it, and the pane would have no scrollback.
     */
    @SuppressLint("ClickableViewAccessibility")
    private TerminalView logPane(int heightDp) {
        final TerminalView pane = new TerminalView(this);
        pane.setReadOnly(true);
        pane.setHistoryLimit(2000);
        pane.setFollowOutput(true);
        pane.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(heightDp)));
        pane.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    ViewParent parent = v.getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                }
                // False lets TerminalView handle the scroll and the long press.
                return false;
            }
        });
        return pane;
    }

    /** A small selectable monospace block, for key=value output. */
    private TextView monospace(String value) {
        TextView view = text(value, 12, TEXT);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextIsSelectable(true);
        view.setLineSpacing(dp(2), 1f);
        view.setBackground(rounded(CARD_BG, dp(14), 0, 0));
        view.setPadding(dp(14), dp(12), dp(14), dp(12));
        return view;
    }

    private void refreshDiag() {
        updateVerboseUi();
        updateRetentionUi();
        if (diagStatus == null || diagJournal == null) return;
        try {
            diagStatus.setText(Diag.status(this));
        } catch (Throwable t) {
            diagStatus.setText("snapshot unavailable: " + t);
        }
        if (diagCopyNote != null) diagCopyNote.setText("");
        try {
            String journal = Diag.journal(this);
            renderJournal(journal);
            diagJournalRendered = journal;
        } catch (Throwable t) {
            renderJournal("journal unavailable: " + t);
            diagJournalRendered = "";
        }
        try {
            String marker = Diag.previousMarker(this);
            boolean hasPrevious = !marker.isEmpty();
            diagPreviousNote.setText(marker);
            diagPreviousNote.setVisibility(hasPrevious ? View.VISIBLE : View.GONE);
            renderPreviousJournal(hasPrevious ? Diag.previousJournal(this) : "", hasPrevious);
        } catch (Throwable t) {
            diagPreviousNote.setText("previous build unavailable: " + t);
            diagPreviousNote.setVisibility(View.VISIBLE);
            renderPreviousJournal("", false);
        }
    }

    /** Replaces one pane with exactly the given text, one line at a time. */
    private void renderJournal(String text) {
        if (diagJournal == null) return;
        diagJournal.clear();
        if (text.isEmpty()) {
            diagJournal.setVisibility(View.GONE);
            if (diagJournalEmpty != null) diagJournalEmpty.setVisibility(View.VISIBLE);
            return;
        }
        if (diagJournalEmpty != null) diagJournalEmpty.setVisibility(View.GONE);
        diagJournal.setVisibility(View.VISIBLE);
        for (String line : text.split("\n")) {
            if (!line.isEmpty()) diagJournal.appendLine(line);
        }
        diagJournal.scrollToBottom();
    }

    private void renderPreviousJournal(String text, boolean hasPrevious) {
        if (diagPrevious == null) return;
        diagPrevious.clear();
        if (!hasPrevious || text.isEmpty()) {
            diagPrevious.setVisibility(View.GONE);
            return;
        }
        diagPrevious.setVisibility(View.VISIBLE);
        for (String line : text.split("\n")) {
            if (!line.isEmpty()) diagPrevious.appendLine(line);
        }
        diagPrevious.scrollToBottom();
    }

    /**
     * Appends journal lines that arrived since the last render, without
     * rebuilding the pane: a reader who scrolled back stays on their row, which
     * is the follow-unless-scrolled contract. Only a strict prefix is appended.
     * A rotation at the 200-event cap drops the oldest line while it adds the
     * newest, so the previous text is not a prefix even though the last line
     * moved; that case and any rewritten line rebuild the pane instead of
     * leaving stale rows above the current journal.
     */
    private void appendDiagJournal() {
        if (diagJournal == null) return;
        String journal;
        try {
            journal = Diag.journal(this);
        } catch (Throwable t) {
            return;
        }
        if (journal.equals(diagJournalRendered)) return;
        if (diagJournal.getVisibility() == View.VISIBLE
                && journal.startsWith(diagJournalRendered)) {
            String tail = journal.substring(diagJournalRendered.length());
            if (tail.startsWith("\n")) {
                for (String line : tail.substring(1).split("\n")) {
                    if (!line.isEmpty()) diagJournal.appendLine(line);
                }
                diagJournalRendered = journal;
                return;
            }
        }
        renderJournal(journal);
        diagJournalRendered = journal;
    }

    /** Copies the current or previous journal exactly as the file holds it. */
    private void copyJournal(boolean previous) {
        String label = previous ? "previous journal" : "journal";
        String text;
        try {
            text = previous ? Diag.previousJournal(this) : Diag.journal(this);
        } catch (Throwable t) {
            toast("Could not read the " + label + ": " + t);
            return;
        }
        if (text.isEmpty()) {
            toast("The " + label + " is empty");
            return;
        }
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null) {
                toast("No clipboard service");
                return;
            }
            cm.setPrimaryClip(android.content.ClipData.newPlainText(
                    "Wireless ADB Keeper " + label, text));
            int lines = text.split("\n").length;
            int chars = clipboardChars(cm);
            if (diagCopyNote != null) {
                diagCopyNote.setText("Copied " + lines + " " + label
                        + (lines == 1 ? " line" : " lines")
                        + " (" + chars + " characters)");
            }
            toast("Journal copied");
        } catch (Throwable t) {
            toast("Could not copy: " + t);
        }
    }

    /** Copies whichever journal pane holds a selection. */
    private void copySelectedJournal() {
        TerminalView pane = null;
        if (diagJournal != null && diagJournal.hasSelection()) {
            pane = diagJournal;
        } else if (diagPrevious != null && diagPrevious.hasSelection()) {
            pane = diagPrevious;
        }
        if (pane == null) {
            toast("Touch and hold a journal line to select it first");
            return;
        }
        if (!pane.copySelection()) {
            toast("Could not copy the selection");
            return;
        }
        int chars = clipboardChars(
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE));
        if (diagCopyNote != null) {
            diagCopyNote.setText("Copied selection (" + chars + " characters)");
        }
        toast("Selection copied");
    }

    /** What the clipboard really holds now, so the copy note is readback, not a claim. */
    private static int clipboardChars(android.content.ClipboardManager cm) {
        if (cm == null) return 0;
        android.content.ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return 0;
        CharSequence text = clip.getItemAt(0).getText();
        return text == null ? 0 : text.length();
    }

    private void copyDiagnostics() {
        String all = Diag.report(this);
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);
            if (cm == null) {
                toast("No clipboard service");
                return;
            }
            cm.setPrimaryClip(android.content.ClipData.newPlainText(
                    "Wireless ADB Keeper diagnostics", all));
            toast("Diagnostics copied");
        } catch (Throwable t) {
            toast("Could not copy: " + t);
        }
    }

    /** One text block, so the paste into a GitHub issue keeps the snapshot and journal together. */
    private void shareDiagnostics() {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "Wireless ADB Keeper diagnostics");
            send.putExtra(Intent.EXTRA_TEXT, Diag.report(this));
            startActivity(Intent.createChooser(send, "Share diagnostics"));
        } catch (Throwable t) {
            toast("Could not share: " + t);
        }
    }

    /** Applies a journal-length choice; the next append trims to it. */
    private void setRetention(DiagRetention.Mode mode) {
        DiagRetention.Mode before = DiagRetentionStore.mode(this);
        if (before == mode) return;
        if (mode == DiagRetention.Mode.OFF) {
            // Record the change before off takes effect, then stop all writes.
            Diag.info(this, "diag.retention.off", "journal writing off; "
                    + Diag.count(this) + " events kept on disk");
            DiagRetentionStore.setMode(this, mode);
        } else {
            DiagRetentionStore.setMode(this, mode);
            Diag.info(this, "diag.retention." + mode.value(),
                    "journal length set to " + mode.label());
        }
        toast("Journal length: " + mode.label());
        updateRetentionUi();
        refreshDiag();
    }

    /** Syncs the radio buttons with the stored mode without re-firing the listener. */
    private void updateRetentionUi() {
        if (retentionGroup == null) return;
        DiagRetention.Mode mode = DiagRetentionStore.mode(this);
        retentionGroup.setOnCheckedChangeListener(null);
        for (int i = 0; i < retentionGroup.getChildCount(); i++) {
            View child = retentionGroup.getChildAt(i);
            if (child instanceof RadioButton && mode == child.getTag()) {
                if (retentionGroup.getCheckedRadioButtonId() != child.getId()) {
                    retentionGroup.check(child.getId());
                }
            }
        }
        retentionGroup.setOnCheckedChangeListener(retentionListener);
    }

    /**
     * Applies the toggle: a fresh window when on, closed immediately when off.
     *
     * <p>The on/off events are written here rather than through
     * {@link Diag#verbose}: they are one-per-toggle, not per tick, and the
     * journal should say why the noisy lines that follow are there.
     */
    private void setVerbose(boolean on) {
        VerboseLog.Store store = VerboseLogStore.of(this);
        if (on) {
            VerboseLog.enable(store, System.currentTimeMillis());
            Diag.info(this, "diag.verbose.on", "verbose per-tick logging on for at most"
                    + " one hour or " + VerboseLog.MAX_EVENTS + " events");
            toast("Verbose logging on for one hour");
        } else {
            VerboseLog.disable(store);
            Diag.info(this, "diag.verbose.off", "verbose per-tick logging off");
            toast("Verbose logging off");
        }
        updateVerboseUi();
        refreshDiag();
    }

    /** Syncs the switch and its note with the stored window; never re-fires the toggle. */
    private void updateVerboseUi() {
        if (verboseToggle == null || verboseNote == null) return;
        VerboseLog.Store store = VerboseLogStore.of(this);
        boolean on = VerboseLog.isEnabled(store);
        if (verboseToggle.isChecked() != on) {
            verboseToggle.setOnCheckedChangeListener(null);
            verboseToggle.setChecked(on);
            verboseToggle.setOnCheckedChangeListener(verboseListener);
        }
        verboseNote.setText(on ? "Verbose logging is on ("
                + VerboseLog.status(store, System.currentTimeMillis())
                + "). Every pin tick, settings change, network transition and notification"
                + " update is being recorded. It turns off by itself." : "");
        verboseNote.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private View pageHelp() {
        LinearLayout root = column();
        pageHeader(root, "Help", "One-time setup, background behaviour, and options.");

        // Pairing lives in src-pairing, which only the Gradle build compiles, so
        // the button appears only where it can work.
        if (hasPairing()) {
            root.addView(sectionLabel("App key"));
            action(root, "Pair this phone",
                    "One-time setup: gives the app its own ADB key, trusted by this phone, "
                            + "so pinning the port no longer needs Termux. Opens Developer "
                            + "options' pairing dialog instructions; the 6-digit code goes in "
                            + "there.",
                    true, new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            try {
                                startActivity(new Intent().setClassName(MainActivity.this,
                                        "io.github.mbanucu.wirelessadbkeeper.PairActivity"));
                            } catch (Exception e) {
                                toast("Could not open pairing: " + e);
                            }
                        }
                    });
        }

        root.addView(sectionLabel("Keep-alive"));
        action(root, "Schedule keep-alive (every 15 min)",
                "Registers the periodic JobScheduler fallback that re-applies wireless "
                        + "debugging every 15 minutes. It is registered automatically at boot; "
                        + "this button is for doing it by hand.",
                false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scheduleJobs(MainActivity.this);
                toast("Keep-alive scheduled");
                refreshStatus();
            }
        });

        action(root, "Open Developer options",
                "Opens Android's Developer options, where Wireless debugging and its pairing "
                        + "codes live. Nothing is changed by opening it.",
                false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
                } catch (Exception e) {
                    toast("Could not open settings: " + e);
                }
            }
        });

        root.addView(sectionLabel("How it works"));
        TextView help = text("One-time setup (already done if the status shows permission granted):\n\n"
                + "adb shell pm grant io.github.mbanucu.wirelessadbkeeper android.permission.WRITE_SECURE_SETTINGS\n\n"
                + "How it works:\n"
                + "- A foreground service watches for new Wi-Fi connections and re-enables wireless debugging immediately.\n"
                + "- It also notices if wireless debugging is turned off while Wi-Fi is connected.\n"
                + "- A periodic job and boot receiver re-apply the setting as a fallback.\n"
                + "- Auto-connect mode registers a Wi-Fi suggestion with the saved password (none for an open "
                + "network): approve the system notification once, then Android reconnects silently, even after "
                + "reboots. It is marked metered so mobile data stays the default route.\n"
                + "- Local-only mode instead holds the network as a local link that can never carry internet, but "
                + "Android makes you approve a dialog on every reconnect.\n"
                + "- The fixed port 5555 is kept by the app's own ADB key: when the port is closed, "
                + "the app sends 'tcpip:5555' over its trusted TLS connection. If the key is not "
                + "paired, it falls back to Termux running wireless-adb-keeper/pin-adb-port.sh. "
                + "The dependency-free build.sh APK always uses the Termux fallback. One-time "
                + "grant (Termux fallback only): pm grant io.github.mbanucu.wirelessadbkeeper "
                + "com.termux.permission.RUN_COMMAND\n"
                + "- Only devices already paired with this phone can connect. "
                + "Revoke pairings in Developer options if needed.", 12, MUTED);
        help.setTextIsSelectable(true);
        help.setLineSpacing(dp(3), 1f);
        root.addView(help);
        return scrollOf(root);
    }

    private View navBar() {
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setBackgroundColor(0xFFFBFBFD);

        View hairline = new View(this);
        hairline.setBackgroundColor(HAIRLINE);
        wrapper.addView(hairline, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        // targetSdk 35 draws edge to edge, so keep the bar above the system gesture area.
        wrapper.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                v.setPadding(0, 0, 0, insets.getSystemWindowInsetBottom());
                return insets;
            }
        });

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        wrapper.addView(bar, matchWrap());

        navIndicators = new View[PAGE_TITLES.length];
        navLabels = new TextView[PAGE_TITLES.length];
        for (int i = 0; i < PAGE_TITLES.length; i++) {
            final int index = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(0, dp(9), 0, dp(8));
            item.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            View indicator = new View(this);
            indicator.setBackground(rounded(ACCENT, dp(2), 0, 0));
            indicator.setVisibility(View.INVISIBLE);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(24), dp(3));
            ilp.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(indicator, ilp);

            TextView label = text(PAGE_TITLES[i], 12, MUTED);
            label.setGravity(Gravity.CENTER);
            label.setPadding(0, dp(7), 0, 0);
            item.addView(label, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));

            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showPage(index);
                }
            });
            bar.addView(item);
            navIndicators[i] = indicator;
            navLabels[i] = label;
        }
        return wrapper;
    }

    private void showPage(int index) {
        if (pages == null || index < 0 || index >= pages.length) return;
        page = index;
        for (int i = 0; i < pages.length; i++) {
            boolean active = i == index;
            pages[i].setVisibility(active ? View.VISIBLE : View.GONE);
            if (navIndicators != null) {
                navIndicators[i].setVisibility(active ? View.VISIBLE : View.INVISIBLE);
            }
            if (navLabels != null) {
                navLabels[i].setTextColor(active ? ACCENT : MUTED);
                navLabels[i].setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            }
        }
        if (index == PAGE_NETWORK) {
            refreshNetwork();
        }
        if (index == PAGE_DIAG) {
            refreshDiag();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_PAGE, page);
    }

    // Back returns to Status first; only then does it leave the app.
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (page != 0) {
            showPage(0);
            return;
        }
        super.onBackPressed();
    }

    private TextView text(String value, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView sectionLabel(String label) {
        TextView t = text(label.toUpperCase(), 11, MUTED);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams lp = matchWrap();
        lp.topMargin = dp(26);
        lp.bottomMargin = dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    private GradientDrawable rounded(int color, int radius, int strokeWidth, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        if (strokeWidth > 0) d.setStroke(strokeWidth, strokeColor);
        return d;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams spaced(LinearLayout.LayoutParams lp, int topDp) {
        lp.topMargin = dp(topDp);
        return lp;
    }

    private EditText field(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(15);
        e.setSingleLine(true);
        e.setInputType(inputType);
        e.setBackgroundTintList(ColorStateList.valueOf(HAIRLINE));
        e.setLayoutParams(matchWrap());
        return e;
    }

    /** Adds a full-width action with its own "i" note underneath. */
    private Button action(LinearLayout root, String label, String help, boolean primary,
                          View.OnClickListener listener) {
        Button b = primary ? primary(label, listener) : button(label, listener);
        root.addView(infoRow(b, help, 8));
        return b;
    }

    // One filled button for the thing people came to do, flat ones for the rest.
    private Button primary(String label, View.OnClickListener listener) {
        Button b = button(label, listener);
        b.setBackgroundTintList(ColorStateList.valueOf(ACCENT));
        b.setTextColor(Color.WHITE);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        return b;
    }

    private Button button(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(TEXT);
        b.setMinHeight(dp(46));
        b.setBackgroundTintList(ColorStateList.valueOf(0xFFE5E7EB));
        b.setOnClickListener(listener);
        b.setLayoutParams(spaced(matchWrap(), 8));
        return b;
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    /** Whether this APK carries the libadb-backed pairing screen. */
    private static boolean hasPairing() {
        try {
            Class.forName("io.github.mbanucu.wirelessadbkeeper.Pairing");
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private void startMonitorService() {
        Intent intent = new Intent(this, MonitorService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (Exception e) {
            toast("Could not start monitor service: " + e);
        }
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
            }
        }
    }

    private void requestLocationPermission() {
        if (!LocalWifi.supported()) return;
        if (!LocalWifi.hasLocationPermission(this)) {
            requestPermissions(new String[]{LocalWifi.PERM_LOCATION}, 2);
        }
    }

    private void sendServiceAction(String action) {
        Intent intent = new Intent(this, MonitorService.class);
        intent.setAction(action);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (Exception e) {
            toast("Could not reach monitor service: " + e);
        }
    }

    private void turnWifiOn() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String result = WifiRadio.enable(MainActivity.this);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (result == null) {
                            toast("Turn Wi-Fi on in the panel that opens");
                            try {
                                startActivity(WifiRadio.panel());
                            } catch (Exception e) {
                                toast("Could not open Wi-Fi settings: " + e);
                            }
                            return;
                        }
                        toast(result);
                        handler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                refreshStatus();
                            }
                        }, 2500);
                    }
                });
            }
        }).start();
    }

    private void ensureAndRefresh() {
        final Context ctx = this;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String result = Ensurer.ensure(ctx);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        refreshStatus();
                        toast(result);
                    }
                });
            }
        }).start();
    }

    private void refreshStatus() {
        if (statusBox == null) return;

        boolean permission = Ensurer.hasPermission(this);
        boolean wifi = Ensurer.isWifiConnected(this);
        boolean wireless = Ensurer.isWirelessDebuggingOn(this);
        boolean running = MonitorService.running;
        boolean autoMode = LocalWifi.isAutoMode(this);
        boolean job = isJobScheduled();
        String location = LocalWifi.supported()
                ? (LocalWifi.hasLocationPermission(this) ? "granted" : "not granted") : null;
        String port = PinnedPort.state();
        String pinResult = PinnedPort.result();
        String wifiResult = WifiRadio.result();
        String link = running ? LocalWifi.state : "off";
        String detail = running ? LocalWifi.detail : null;

        // Rebuild only on a real change, so an expanded note is not thrown away
        // and the two-second tick does not churn views.
        StringBuilder key = new StringBuilder()
                .append(permission).append('|').append(location).append('|').append(wifi)
                .append('|').append(wireless).append('|').append(running).append('|')
                .append(port).append('|').append(pinResult).append('|')
                .append(wifiResult).append('|').append(autoMode).append('|').append(link)
                .append('|').append(detail).append('|').append(job);
        if (key.toString().equals(lastStatusKey)) return;
        lastStatusKey = key.toString();

        statusBox.removeAllViews();
        addRow("Permission", permission ? "granted" : "not granted", permission ? OK : BAD);
        if (location != null) {
            addRow("Location", location, "granted".equals(location) ? OK : BAD);
        }
        addRow("Wi-Fi", wifi ? "connected" : "not connected", wifi ? OK : null);
        addRow("Wireless", wireless ? "on" : "off", wireless ? OK : BAD);
        addRow("Service", running ? "running" : "stopped", running ? OK : BAD);
        addRow("Pinned port", port);
        addRow("Pin result", pinResult, resultColor(pinResult));
        if (!"none".equals(wifiResult)) {
            addRow("Wi-Fi script", wifiResult, resultColor(wifiResult));
        }
        addRow("Mode", autoMode ? "auto-connect" : "local-only");
        if (!autoMode) {
            addRow("Local link", link);
        }
        if (detail != null && !detail.isEmpty()) {
            addRow("Last result", detail);
        }
        addRow("Job", job ? "scheduled" : "not scheduled");

        if (serviceButton != null) {
            serviceButton.setText(MonitorService.running ? "Stop monitor service" : "Start monitor service");
        }
        if (localButton != null) {
            localButton.setText("Connect mode: "
                    + (LocalWifi.isAutoMode(this) ? "auto-connect" : "local-only"));
        }
    }

    private void addRow(String label, String value) {
        addRow(label, value, null);
    }

    /** Green for a script that said it worked, red for a script error. */
    private Integer resultColor(String value) {
        if (value == null || "none".equals(value)) return null;
        if (value.startsWith("error=") || value.startsWith("no RESULT")) return BAD;
        if (value.contains("(exit 0)")) return OK;
        return null;
    }

    // A label column of fixed width keeps every value lined up without monospace.
    private void addRow(String label, String value, Integer color) {
        if (statusBox == null) return;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, dp(7));

        TextView name = text(label, 13, MUTED);
        name.setLayoutParams(new LinearLayout.LayoutParams(
                dp(112), LinearLayout.LayoutParams.WRAP_CONTENT));
        row.addView(name);

        TextView val = text(value, 14, color == null ? TEXT : color);
        val.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(val);

        statusBox.addView(infoRow(row, statusHint(label), 0), matchWrap());
    }

    /**
     * Wraps one row of content with a circled "i" that expands a plain-language
     * note underneath. Expanding in place keeps the page still, and every note
     * stays readable instead of sitting behind a dialog.
     */
    private View infoRow(View content, String hint, int topDp) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(content, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final boolean wasOpen = openHints.contains(hint);
        final TextView detail = text(hint, 12, MUTED);
        detail.setLineSpacing(dp(2), 1f);
        detail.setPadding(0, dp(6), dp(6), dp(2));
        detail.setVisibility(wasOpen ? View.VISIBLE : View.GONE);

        final TextView icon = text("i", 14, wasOpen ? ACCENT : MUTED);
        icon.setTypeface(Typeface.DEFAULT_BOLD);
        icon.setGravity(Gravity.CENTER);
        icon.setContentDescription("Explain this");
        icon.setBackground(rounded(0x00000000, dp(18), dp(1),
                wasOpen ? ACCENT : 0xFFC3C8D2));
        icon.setOnClickListener(new View.OnClickListener() {
            private boolean open = wasOpen;

            @Override
            public void onClick(View v) {
                open = !open;
                if (open) {
                    openHints.add(hint);
                } else {
                    openHints.remove(hint);
                }
                detail.setVisibility(open ? View.VISIBLE : View.GONE);
                icon.setTextColor(open ? ACCENT : MUTED);
                ((GradientDrawable) icon.getBackground()).setStroke(
                        dp(1), open ? ACCENT : 0xFFC3C8D2);
            }
        });
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        iconLp.leftMargin = dp(8);
        row.addView(icon, iconLp);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutParams(spaced(matchWrap(), topDp));
        box.addView(row, matchWrap());
        box.addView(detail, matchWrap());
        return box;
    }

    private String statusHint(String label) {
        if ("Permission".equals(label)) {
            return "WRITE_SECURE_SETTINGS, granted once over adb with pm grant. Without it the "
                    + "app cannot change wireless debugging at all, so every other row reads off.";
        }
        if ("Location".equals(label)) {
            return "Android 10+ requires Location before an app may read or change Wi-Fi "
                    + "networks. It is used for Wi-Fi only, never to track where you are.";
        }
        if ("Wi-Fi".equals(label)) {
            return "Whether the phone is on a Wi-Fi network right now. The keeper only "
                    + "re-enables wireless debugging while this is connected.";
        }
        if ("Wireless".equals(label)) {
            return "Android's Wireless debugging switch in Developer options. This is the "
                    + "setting the app exists to keep on.";
        }
        if ("Service".equals(label)) {
            return "The foreground service that watches Wi-Fi and re-applies wireless "
                    + "debugging the moment it is needed. Stopping it leaves only the job.";
        }
        if ("Pinned port".equals(label)) {
            return "Whether adbd answers on 127.0.0.1:5555, the fixed port a laptop connects "
                    + "to. It is kept open by the app's paired key when available, with Termux "
                    + "as the fallback.";
        }
        if ("Pin result".equals(label)) {
            return "The last line Termux's pin-adb-port.sh printed when Termux took the "
                    + "fallback, plus its exit code and the first stderr line. Termux 0.109+ "
                    + "sends this back through RUN_COMMAND_PENDING_INTENT; older builds show "
                    + "'none' and only the port probe is available, which is journalled as "
                    + "pin.fallback.";
        }
        if ("Wi-Fi script".equals(label)) {
            return "The last RESULT line from wifi-on.sh when Termux took the Wi-Fi-on "
                    + "fallback. The app-key path journals wifi.tls_ok and sets "
                    + "wifi_client=app_tls instead.";
        }
        if ("Mode".equals(label)) {
            return "How the phone rejoins the network. auto-connect registers a Wi-Fi "
                    + "suggestion Android applies silently; local-only holds a local link and "
                    + "needs a tap each time. Both use the saved password, or none for an open "
                    + "network.";
        }
        if ("Local link".equals(label)) {
            return "The state of the last local-only connection request.";
        }
        if ("Last result".equals(label)) {
            return "The most recent thing the app did, or was told by Android, during a "
                    + "connection attempt.";
        }
        if ("Job".equals(label)) {
            return "A 15-minute JobScheduler task that re-applies wireless debugging as a "
                    + "fallback, including after a reboot.";
        }
        return "No description for this row yet.";
    }

    private boolean isJobScheduled() {
        JobScheduler js = (JobScheduler) getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return false;
        for (JobInfo info : js.getAllPendingJobs()) {
            if (info.getId() == BootReceiver.PERIODIC_JOB) return true;
        }
        return false;
    }

    public static void scheduleJobs(Context context) {
        JobScheduler js = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        try {
            JobInfo periodic = new JobInfo.Builder(BootReceiver.PERIODIC_JOB,
                    new ComponentName(context, EnsureJobService.class))
                    .setPeriodic(15 * 60 * 1000L)
                    .setPersisted(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .build();
            js.schedule(periodic);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        observer = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
                onChange(selfChange, null);
            }

            @Override
            public void onChange(boolean selfChange, Uri uri) {
                refreshStatus();
                if (selfChange || reEnabling) return;
                if (android.os.SystemClock.elapsedRealtime() < Ensurer.quietUntil) return;
                if (!Ensurer.isWirelessDebuggingOn(MainActivity.this)
                        && Ensurer.isWifiConnected(MainActivity.this)
                        && Ensurer.hasPermission(MainActivity.this)) {
                    reEnabling = true;
                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            Ensurer.ensure(MainActivity.this);
                            reEnabling = false;
                            refreshStatus();
                        }
                    }, 800);
                }
            }
        };
        getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Ensurer.KEY_ADB_WIFI), false, observer);
        refreshStatus();
        statusTick = new Runnable() {
            @Override
            public void run() {
                refreshStatus();
                // The journal is the one page that is also live while open:
                // append only new lines so a reader's scroll position survives.
                if (page == PAGE_DIAG) appendDiagJournal();
                handler.postDelayed(this, 2000);
            }
        };
        handler.postDelayed(statusTick, 2000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (statusTick != null) {
            handler.removeCallbacks(statusTick);
            statusTick = null;
        }
        if (observer != null) {
            getContentResolver().unregisterContentObserver(observer);
            observer = null;
        }
    }
}
