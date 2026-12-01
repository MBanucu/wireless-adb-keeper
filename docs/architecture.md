# Architecture

```bash
./scripts/adb-keepalive.sh     # the Termux watchdog, one of the components below
```

## Components

**App (`src/`)** — `io.github.mbanucu.wirelessadbkeeper`, targetSdk 35, compiled by
both the canonical Gradle build and the on-device bootstrap.
The name says whose app it is: `com.example` is the placeholder the docs reserve for
samples and cannot be published, so it is the GitHub-handle form instead.

- `MonitorService` — foreground service; watches Wi-Fi via `NetworkCallback`, watches the
  secure setting via `ContentObserver`, and re-enables wireless debugging when needed.
  Its ongoing notification is rebuilt when a network's available/lost/link-properties
  state or the 10 s pin tick changes the text, but only reposted when the rendered
  text differs. That tick also re-probes adbd's TLS port; a network change or an
  `Ensurer` re-enable drops the old TLS answer and resolves again.
- `Routes` — the notification's route text without Android types: Wi-Fi/SSID,
  Ethernet, USB tether, hotspot and loopback rows in a fixed order, deduplicated
  and capped at four, with the collapsed address and expanded `adb connect` line.
  `RouteCollector` is the Android adapter: `ConnectivityManager.getAllNetworks()`
  plus `NetworkInterface` for interfaces the framework does not report, IPv4 only,
  and the SSID label only after unlock with Location.
- `Ports` / `TlsPort` — the notification's port text without Android types.
  `Ports` reads `PinnedPort.state()` (never a second probe) into `5555 listening`,
  `5555 closed` or `5555 unknown`, keeps the script's reason for the expanded
  text, and renders the TLS state `TLS 46015`, `TLS off`, `TLS unknown` or
  `TLS unverified`. `TlsPort` is the state machine behind the resolver: an
  advertisement is only a candidate until the injected loopback probe answers,
  every tick re-probes a live port, and a failed probe drops it. Re-enabling
  wireless debugging retires the old port so a stale advertisement cannot bring
  it back. `TlsPortDiscovery` is the thin framework adapter: one
  `NsdManager` discovery listener for `_adb-tls-connect._tcp`, one resolve in
  flight, and `FAILURE_ALREADY_ACTIVE` means the next tick. `MdnsGate` is the
  plain static flag both source sets share so the monitor leaves mDNS alone
  while `PairActivity` is pairing.
- `Ensurer` — the actual setting write, with a 3 s quiet window so its own change
  notification cannot cause a write/notify loop (which would restart adbd repeatedly).
- `WifiSuggestion` — registers one `WifiNetworkSuggestion` per profile, each marked
  `setIsMetered(true)`, using that profile's saved passphrase (none for an open or OWE
  network), WPA3 when the scan says the AP is WPA3-only, and enhanced open for OWE. A
  per-profile applied record under `suggestion_applied.<id>` lets one profile be removed
  without touching the others. Approve the system notification once; Android reconnects
  on its own afterwards, including after reboots. Being metered and never validating, it
  does not become the default route, so mobile data keeps carrying internet.
- `LocalWifi` — optional local-only mode using `WifiNetworkSpecifier`. This can never be
  silent: Android shows a dialog on every reconnect, and the app supplies the saved
  passphrase. Kept as a non-default mode.
- `Profiles` — the saved-network list in the `local_wifi` prefs: ordered opaque ids
  (`default`, `p1`, ...), one profile per SSID, capped at 16. Passphrases stay only in
  the encrypted `PassphraseStore`, under `profile.<id>`. The first read of an upgraded
  install turns the old single SSID and passphrase into `default`, so nothing has to be
  retyped. The list is also available from adb/Termux through `scripts/keeper.sh profiles`.
- `NetworkRows` — the Network page without Android types: one row per profile in try
  order with its security badge, password state, last suggestion status and the active
  marker, plus the summary and delete-confirmation text.
- `ControlProvider` — the adb command surface: the same actions the buttons run,
  reachable with `adb shell content call` and readable through `scripts/keeper.sh`.
  `ControlReceiver` is the same dispatch over an ordered broadcast, the only
  control channel an ordinary app uid can reach (see [Control from Termux](control.md#control-from-termux-no-adb)).
  The gate, control token, reply grammar and `content call` extras parser come
  from `io.github.mbanucu:android-control-surface:0.4.0` (Maven Central); this
  repo keeps only the method switch and its log lines in `src-control/`. The
  dependency-free bootstrap has no AAR, so the same components answer with an
  explicit not-built error there.
- `JournalPanes` — the read-only Diagnostics journal and previous-journal
  panes. `io.github.mbanucu:android-accessible-terminal:0.3.2` (Maven Central,
  GPL-3.0-or-later like this app) owns the grid, scrollback, row accessibility
  nodes and selection copy; `src-journal/JournalPanes.java` only creates a
  `TerminalView`, appends the lines `Diag.journal()` already returns and adds
  copy-all. The journal file remains the store. `src/JournalBridge.java` names
  the Gradle-only class reflectively and gives the dependency-free bootstrap a
  plain scrollable fallback, the same seam as the autostart and control
  libraries (#131).
- `PinnedPort` — probes `127.0.0.1:5555` every 10 seconds and, when nothing listens, asks
  Termux to run `scripts/pin-adb-port.sh` through Termux's own `RUN_COMMAND` API. Its
  `state()` is the authoritative pinned-port text in the notification, and the
  same 400 ms loopback probe is exposed for the TLS port. All the
  decisions (when to ask, how often, whether Termux is usable) live here; the
  intent extras, the result bundle keys and the parser come from
  `io.github.mbanucu:termux-result:0.1.0` /
  `io.github.mbanucu:termux-run-command:0.1.0`. The Gradle APK resolves those
  from Maven Central, and `build.sh` uses the byte-identical vendored pin under
  `third_party/termux-libs`, so the Termux fallback behaves the same in both
  APKs.
- `WifiRadio` — switches the Wi-Fi radio on. Apps lost that right in Android 10, so the
  Gradle build sends `shell:svc wifi enable` over the app's trusted TLS key. Termux's
  `scripts/wifi-on.sh` stays as the fallback for an unpaired install and for `build.sh`, and
  the Wi-Fi panel opens when neither client can help. The journal names the client
  that took the request (`WifiRoute`).
- Boot receiver + periodic job as fallbacks.

**Termux scripts (`*.sh`, `*.py`)**

- `scripts/adb-keepalive.sh` — polls `adb devices` every 5 s. On disconnect it tries, cheapest
  first: the pinned port 5555, the previous port, the port advertised over mDNS, then a
  TCP scan of the kernel's ephemeral range (32768–60999 when
  `/proc/sys/net/ipv4/ip_local_port_range` is readable, which it is not from Termux).
  Single instance, wake lock held while running and released on exit, rotating log.
- `scripts/pin-adb-port.sh` — attaches to adbd (a serial the keepalive already holds, then
  mDNS, then the phone's TCP table or a scan) and sends `adb tcpip 5555`. Run by the
  app, not by hand. Its last stdout line is `RESULT pinned=5555` (or
  `RESULT error=no-adbd`); see [Script result contract](control.md#script-result-contract).
- `scripts/pair-local.sh` — one-time bootstrap for a phone that has never been paired:
  pairs adbd over loopback and prints `uid=2000(shell)` as proof. See
  [Pair from Termux, no laptop](build.md#pair-from-termux-no-laptop).
- `scripts/keeper.sh` — laptop/Termux-side wrapper that maps friendly command names onto the
  app's content provider, and prints the `key=value` reply.
- `scripts/keeperctl.sh` — the same friendly commands straight from a Termux prompt, without
  adb, using the one-time control token. See [Control from Termux](control.md#control-from-termux-no-adb).
- `scripts/wifi-on.sh` — turns the Wi-Fi radio on with `svc wifi enable` over Termux's adb,
  which keeps working with the radio off because it goes through loopback. Tries the
  pinned port first, then any serial adb already holds. This is the fallback for an
  install whose app key is not paired and for the `build.sh` APK; the Gradle build
  sends the same request over its own TLS connection first. Ends with
  `RESULT wifi=on` or `RESULT error=...`.
- `adb-connect` — the mDNS browser from `adb-harness[mdns]` (pinned in
  `tools/requirements.txt`). It reads adbd's own `_adb-tls-connect._tcp` or
  `_adb-tls-pairing._tcp` advertisement and hands the live port to adb; for a
  connect port it only reports one that `adb connect` reaches, so stale records
  are discarded. `scripts/discover.sh` runs it from
  `tools/.venv` (created by `tools/setup-adb-harness.sh`) or from `PATH`; without
  it the keepalive falls back to scanning. The local `adb-mdns.py` fork is gone
  (#68), and `tools/check-adb-harness.sh` fails if one grows back.
- `scripts/reconnect.sh` / `scripts/wait_adb.sh` — one-shot reconnect and a bounded "wait for adbd to
  appear" helper, useful after rebooting the phone. Both try the pinned port first;
  `scripts/wait_adb.sh` ends with `RESULT connected=<port>` or `RESULT error=timeout`.
- `scripts/discover.sh` / `scripts/scan_ports.py` — the one discovery implementation: shared port
  range, pinned-port default, mDNS, the phone's `/proc/net/tcp` table, the loopback
  scan, and connect-and-verify. Sourced by the other scripts so they cannot drift
  apart again.
- Reboot/unlock live in the sibling `phone-tools` package: `phone-reboot` waits
  for the new boot and a responsive package manager, `phone-unlock` clears the
  keyguard.
- `io.github.mbanucu:blackview-autostart:0.2.0` — owns the DokeOS autostart
  screen walk, the accessibility service (`AutostartService`), the in-app
  command receiver, the boot recorder and the settled `AutostartOutcome`.
  Gradle includes it from Maven Central; `src-autostart/AutostartGrants.java`
  keeps only this app's policy (when to ask, the
  `WRITE_SECURE_SETTINGS` service enablement and the reply wording). The
  dependency-free bootstrap has no AAR, so it has no in-app autostart.
- The pinned `autostart-allow.sh` from that library's **v0.3.0** release —
  drives DokeOS's autostart list over adb, because no grant reaches it.
  `--check "Wireless ADB Keeper"` reports without toggling. It is no longer in
  `scripts/`; [`install.md`](install.md#the-dokeos-autostart-row) has the
  download and SHA-256.
- `scripts/keeper.sh autostart` — the fast path to the same row: the library's
  accessibility service reads that one window and clicks the switch, about a
  second or two instead of the ~35 s screen walk. The vendor screen has to be
  open first (`adb shell am start -n
  com.blackview.systemmanager/com.freeme.freemanager.autoboot.AutoStartMainActivity`),
  because Android refuses that activity start from a background app;
  `scripts/install.sh --autostart` opens it. The pinned CLI also opens it, and
  stays the fallback where the service cannot be enabled or the APK is the
  dependency-free bootstrap; its `--check` remains the independent read.

## How port discovery works

Android's wireless debugging advertises `_adb-tls-connect._tcp` over mDNS itself, and
the advertisement carries adbd's current port. adb's *client* support for mDNS is
compiled out of common builds (Termux's package and nixpkgs' `android-tools` both
report `mdns is not supported by this version of adb`), but the advertisement is
standard mDNS and any browser can read it — no adb support required.

```
adb-<device>._adb-tls-connect._tcp.local.  port 32997
```

`scripts/discover.sh` runs `adb-connect` from `adb-harness[mdns]` (pinned in
`tools/requirements.txt`) for that lookup: it browses the service and only reports a
port after `adb connect` reaches a device, so a stale advertisement outliving its
adbd is discarded. `scripts/pair-local.sh` uses the same command with `--pair` for
`_adb-tls-pairing._tcp`. The CLI is the only supported interface; the local
zeroconf fork was deleted in #68 and `tools/check-adb-harness.sh` keeps it out.

The app takes the same two steps without libadb, because `AdbMdns` is Gradle-only
and the dependency-free `./build.sh` APK must keep the feature. `TlsPortDiscovery`
registers one `NsdManager` discovery listener for `_adb-tls-connect._tcp` in the
monitor's `onCreate`, resolves one service at a time, and hands the port to
`TlsPort`. That port is not shown until a `127.0.0.1:<port>` connection succeeds;
each 10 s tick re-probes it, so a killed adbd drops the number instead of leaving
it in the shade. The listener is unregistered in `onDestroy`, a network change or
an `Ensurer` re-enable forces a new resolve, and `MdnsGate` pauses the monitor's
resolves while the pairing screen is open.

When an adb serial is already attached, `scripts/discover.sh` asks the phone instead:
`adb shell cat /proc/net/tcp /proc/net/tcp6` lists every listening socket (state `0A`,
local port in hex) in one round trip. That is far cheaper than opening tens of
thousands of loopback connections, and it falls back to the scan when no serial is
attached or the tables are empty. The shared scan covers the kernel's ephemeral range and is the last resort.
## Watchdog

```bash
bash tools/setup-adb-harness.sh  # optional, enables mDNS port discovery
./scripts/adb-keepalive.sh &             # foreground: omit "&"
```

Log: `adb-keepalive.log` at the checkout root (the script keeps the log and its
pid file there after moving into `scripts/`).

For start-at-boot, install **Termux:Boot** and place a script in `~/.termux/boot/`
that waits ~20 s and then execs `scripts/adb-keepalive.sh`. An existing phone may
still call the old root `adb-keepalive.sh`; that is the deprecated shim, which
execs `scripts/adb-keepalive.sh`, so it keeps working for one release. Edit the
boot script to the `scripts/` path before the shim is removed.

If Shizuku is installed, the keepalive also restarts its shell server after every
reconnect (and once a minute if it was killed), as long as a `start-shizuku`
command exists on `PATH`. Shizuku's server must be started by adb after each
reboot, so this keeps `rish` working without extra steps.

## See also

[README](../README.md) · [Build](build.md) · [Install](install.md) · [Control](control.md) · [Boot](boot.md) · [Limits](limits.md) · [Diagnostics](diagnostics.md) · [Reboot verdict](reboot-verdict.md) · [Pre-unlock connect](preunlock-connect.md) · [Termux build](termux-build.md)
