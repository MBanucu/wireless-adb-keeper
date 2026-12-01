# Install

```bash
PHONE_SERIAL=192.168.77.232:5555 ./scripts/install.sh     # or just ./scripts/install.sh
./scripts/install.sh --autostart                          # also drive the DokeOS row
```

With no argument, `scripts/install.sh` prefers the canonical Gradle APK at
`build-gradle/outputs/apk/debug/wireless-adb-keeper-debug.apk` (the one `tools/termux-build.sh`
builds, with pairing). If that file is absent it falls back to `wifidebug.apk`,
the dependency-free bootstrap APK `./build.sh` signs. Pass a path to install
something else. The two are signed with different keys, so installing one over
the other requires an uninstall first (which also clears the app's saved
settings).

`scripts/install.sh` does the install and then the four grants, because a reinstall
silently drops them:

```bash
adb install -r build-gradle/outputs/apk/debug/wireless-adb-keeper-debug.apk
# ... or `adb install -r wifidebug.apk` for the dependency-free bootstrap APK
adb shell pm grant io.github.mbanucu.wirelessadbkeeper android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant io.github.mbanucu.wirelessadbkeeper android.permission.ACCESS_FINE_LOCATION
adb shell pm grant io.github.mbanucu.wirelessadbkeeper android.permission.POST_NOTIFICATIONS
adb shell pm grant io.github.mbanucu.wirelessadbkeeper com.termux.permission.RUN_COMMAND
```

The `RUN_COMMAND` grant is needed for the fixed port and for the **Turn Wi-Fi on**
button (see [Fixed port 5555](#fixed-port-5555) below), and only works once the installed APK declares it — granting it to an older build is a
silent no-op. Losing it does not break anything loudly: the app keeps running and
keeps logging, and only `pin.no_permission` (or the state line
`closed (grant com.termux.permission.RUN_COMMAND; fix: adb shell pm grant …)`)
says why the port never comes back — which is exactly the situation in
which there is no cable to fix it with. Hence the script.

## The DokeOS autostart row

On a DokeOS phone the install also prints the vendor prerequisite from the
[boot gates](boot.md#two-independent-boot-gates-dokeos). Nothing is toggled by
default: `--autostart` is the opt-in, and it checks that the phone is
`RUNNING_UNLOCKED` first.

The canonical Gradle APK consumes
`io.github.mbanucu:blackview-autostart:0.2.0` from Maven Central. That AAR's
manifest contributes `AutostartService` (the accessibility service),
`AutostartCommand`, `BootStart$Recorder` and its own
`res/xml/accessibility`, so this app declares none of them. The service is
scoped to `packageNames="com.blackview.systemmanager"`: it is only ever handed
the vendor app's window. `scripts/install.sh --autostart` enables it, opens
**System Manager → App Management → Auto Start Management** with `am start`, and
calls `content call --method autostart`. The app calls
`BlackviewAutostart.apply(...)` and returns `AutostartOutcome.format()`, which
is the same `result=allowed`/`result=blocked` reply the old local walker
produced. This app keeps its own policy around the call: when to ask, enabling
the service through `WRITE_SECURE_SETTINGS`, and the `oem.autostart` boot
evidence.

If the service cannot be enabled, the install falls back to the adb CLI pinned
to the `blackview-autostart` **v0.3.0** release. The local
`scripts/autostart-allow.sh` is gone; `install.sh` downloads
`autostart-allow.sh` from the release, checks it against the published
`autostart-allow.sh.sha256`, and runs it. The upstream source is
`cli/autostart-allow.sh` in that repository; the release assets are what this
repository pins. To keep a copy yourself:

```bash
mkdir -p ~/blackview-autostart
curl -fsSL -o ~/blackview-autostart/autostart-allow.sh \
    https://github.com/MBanucu/blackview-autostart/releases/download/v0.3.0/autostart-allow.sh
echo "34c54f427de84adae15f0765ed01e5246f2d565187156de183f505b4b78f6254  $HOME/blackview-autostart/autostart-allow.sh" \
    | sha256sum -c -
chmod +x ~/blackview-autostart/autostart-allow.sh
```

v0.3.0 adds `--toggle`: `install.sh` uses it, because a reinstall leaves the
row reading on while DokeOS has stopped honouring it, and only an off-and-back-on
pass re-registers it. `--on` stays the idempotent allow mode, and `--check`,
`--off` and `--list` are unchanged. `AUTOSTART_CLI` points `install.sh` at a
local copy instead of downloading another one.

The dependency-free bootstrap APK (`./build.sh`, `wifidebug.apk`) has no AAR and
therefore no in-app autostart. `content call --method autostart` answers with an
explicit `error=autostart is not built into this APK ...` instead of failing
silently, and `install.sh --autostart` goes straight to the pinned CLI. That is
part of the reduced bootstrap feature set, alongside no pairing, no libadb and
no `android-control-surface` (every control call answers a not-built error);
see [Build](build.md#the-two-builds).

After the next reboot, `./scripts/keeper.sh diag | grep oem.autostart` is the
check. With the service enabled, `content call --method autostart` is enough to
switch the row back on later (idempotent: `before=on after=on` when it already
is); `scripts/keeper.sh autostart` is the same call.

A reinstall keeps the service enabled. To turn the capability off again:

```bash
adb shell settings put secure enabled_accessibility_services ""
adb shell settings put secure accessibility_enabled 0
```

(Or toggle it in Settings → Accessibility; the service appears there as
*Autostart toggle*, from the library's own label. Clearing the setting leaves
the other enabled services alone only if you edit the list instead of emptying
it.)

## Termux fallback scripts

The fallback scripts the app may run live in `~/wireless-adb-keeper/`, so copy them
there and mark them executable. A Gradle install whose app key is paired uses the
in-app TLS client for pinning and Wi-Fi instead and does not need them:

```bash
mkdir -p ~/wireless-adb-keeper
cp scripts/pin-adb-port.sh scripts/wifi-on.sh scripts/discover.sh scripts/scan_ports.py ~/wireless-adb-keeper/
chmod +x ~/wireless-adb-keeper/*.sh ~/wireless-adb-keeper/*.py

# mDNS discovery is adb-connect from the pinned adb-harness[mdns].
# A venv beside the runtime scripts is what scripts/discover.sh prefers:
ADB_HARNESS_VENV=~/wireless-adb-keeper/tools/.venv \
    bash tools/setup-adb-harness.sh
# ... or install the pinned extra and let scripts/discover.sh find it on PATH:
pip install "adb-harness[mdns]==0.2.3"
```

The copy install above puts the **real** files at the app's fixed path
(`~/wireless-adb-keeper/pin-adb-port.sh`), so it needs no shim. A git checkout
keeps the real files under `scripts/`; the old root names are deprecated shims
for one release, which is what keeps the app's fixed path working until it is
updated.

An existing install at `~/wireless-adb-keeper/` must re-run that command after
upgrading: `scripts/pin-adb-port.sh` now needs `scripts/discover.sh`, `scripts/scan_ports.py` and
`adb-connect` (from adb-harness) beside it or on `PATH`.
Termux 0.109+ sends the script's exit code, stdout and stderr back, so a missing
helper now shows its own error under **Pin result** and in the journal; older
Termux still only sees the port stay closed (#37).

Open the app, add the Wi-Fi network on the **Network** page (both modes need it; open
networks need no password), tap **Save**, then **Connect now** and approve the
"available networks" notification once. Leave **Connect mode** on `auto-connect`. Add
more networks there to keep several saved; tap a row to edit or delete it, and the
up/down controls set the try order (the first row is marked active).

## Fixed port 5555

`adb` is told to listen on a fixed port, so a script on the other side does not have to
rediscover adbd's port after every restart. The port is set with `adb tcpip 5555`, which
is an adb *service request*: it needs an adb client whose key adbd already accepts.
Once the probe sees it listening, the ongoing notification's collapsed text names the
address, and its expanded text carries `5555 listening · TLS 46015` and the
`adb connect <address>:5555` line. The pinned word comes from the existing 10 s
probe, so a five-minute-old script RESULT cannot override it; when the port is
closed, the expanded text also carries the script's reason.

The second half of the ports line is adbd's own wireless-debugging TLS port, the
random port that changes every time adbd restarts. The app discovers it in `src/`
with `NsdManager` (`_adb-tls-connect._tcp`) and only shows it after a
`127.0.0.1:<port>` connection answers; each 10 s tick re-probes it, so a killed
adbd drops the number. The states are `TLS 46015`, `TLS off` while wireless
debugging is off, `TLS unknown` before anything is advertised, and
`TLS unverified` while a discovered port is being probed. A network change, or
the monitor re-enabling wireless debugging, drops the old answer and resolves
again. While the pairing screen is open the monitor leaves mDNS resolves to it,
so `adb pair` is not disturbed.

The canonical Gradle build is that client now. Its key and certificate live in
device-protected storage, so `PinnedPort` can open adbd's TLS port and send
`tcpip:5555` even before the first unlock. It discovers the TLS port with
`NsdManager` (`_adb-tls-connect._tcp`) and falls back to listening local ports in
the ephemeral range; a stale advertisement fails the TLS handshake and the next
candidate is tried.

Termux remains the fallback for an install whose app key is not paired and for
the dependency-free `build.sh` APK. When `127.0.0.1:5555` stops accepting
connections, `PinnedPort` sends a `RUN_COMMAND` intent to Termux, which runs
`scripts/pin-adb-port.sh` and sends `tcpip:5555` with its own paired client.

Fallback requirements:

- Termux from F-Droid/GitHub with `allow-external-apps=true` and a working `adb`.
- This checkout **at `~/wireless-adb-keeper`** in Termux — that is the path the app
  calls. (`PinnedPort.SCRIPT` is the one place to change if it lives elsewhere.)
- `pm grant io.github.mbanucu.wirelessadbkeeper com.termux.permission.RUN_COMMAND`, and an APK whose
  manifest declares it (1.6+).
- The `INTERNET` permission. Not for the network as such: without it Android refuses
  even a loopback `socket()`, which made the watchdog report the port as closed while it
  was listening perfectly well.
- Termux 0.109+ to report the script's result. It is not required for pinning: an older
  Termux ignores the pending intent and the port probe remains the fallback.

## See also

[README](../README.md) · [Build](build.md) · [Control](control.md) · [Boot](boot.md) · [Architecture](architecture.md) · [Limits](limits.md) · [Diagnostics](diagnostics.md) · [Reboot verdict](reboot-verdict.md) · [Pre-unlock connect](preunlock-connect.md) · [Termux build](termux-build.md)
