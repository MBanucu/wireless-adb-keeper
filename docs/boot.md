# Boot

```bash
tools/reboot-verdict.sh check     # prove what survived the reboot
```

## Reboot and unlock

The entry point is the sibling `phone-tools` package (`MBanucu/phone-tools`),
not a script copied next to this checkout:

```bash
phone-prepare --json --stay-on      # wake, stay-on, unlock; stop on a non-zero exit
phone-reboot --yes                  # wait for sys.boot_completed and pm path android
phone-reboot --yes --unlock         # and unlock once it is up
phone-unlock --json                 # PIN from $PHONE_PIN or --pin-file, never argv
```

`phone-reboot` polls both `sys.boot_completed=1` and `pm path android` on the
phone and times out with the last state instead of reporting success; without
`--yes` on a non-interactive stdin it changes nothing. The PIN is never an
argument: `$PHONE_SECRETS` is the documented source, and a readable copy is at
`~/.config/phone-tools/phone-socks-secrets`.

To leave evidence across the reboot, even if the shell that starts it dies:

```bash
tools/reboot-verdict.sh record    # before the reboot
tools/reboot-verdict.sh check     # after it, once unlocked
```

`check` compares `boot_id`, the diagnostics snapshot and the journal's newest
`boot.received` section. To also prove what was reachable *before* the
unlock, start it while the phone boots (it samples 5555, the TLS port and
wlan0 at ~27/45/60/90 s):

```bash
tools/reboot-verdict.sh check --preunlock-wait 180
```

A pre-unlock sample that saw 5555 closed while Wi-Fi was up fails only with
`--require-preunlock-port` (off by default). See
[`reboot-verdict.md`](reboot-verdict.md).

The wait runs on the phone, so the cost is one adb round trip at 100 ms
granularity rather than an adb call per tick. `phone-reboot --unlock` then wakes
the screen, raises the PIN bouncer, types the PIN once and verifies the keyguard
from system state. Measured on this phone: adbd back at
t+44 s, `sys.boot_completed` at t+52 s, unlocked at t+55 s.

### Two independent boot gates (DokeOS)

On the XPLORE 2 a reboot has two independent gates. Passing one does not pass
the other, and neither is visible as "port closed" alone:

1. **DokeOS Auto Start Management** — **System Manager → App Management →
   Auto Start Management**, allow **Wireless ADB Keeper**. This decides whether
   the package may receive boot broadcasts at all. The manifest is necessary and
   already correct here — `RECEIVE_BOOT_COMPLETED` plus
   `android:directBootAware="true"` on `BootReceiver` itself, since DokeOS does
   not inherit it from `<application>` — but it is not sufficient. With the row
   off, DokeOS leaves the package `stopped=true` at boot and logs
   `BVPFWLogger: AppAutoStartupPolicy: prevent start receiver of package ...`.
   The app-targeted `LOCKED_BOOT_COMPLETED`/`BOOT_COMPLETED` then arrive only
   when the app is opened by hand: measured **+238 s** on the 2026-11-24 boot,
   with `process_started_after_boot_s=238`. With the row on, delivery was about
   **27 s** after boot, before the first unlock.
2. **Doze / battery exemption** — **Settings → Apps → Wireless ADB Keeper →
   Battery → Unrestricted** (or `adb shell cmd deviceidle whitelist
   +io.github.mbanucu.wirelessadbkeeper`). This keeps the monitor from being
   stopped after boot. It does not deliver the boot broadcast, so it cannot
   compensate for gate 1.

Verify each after a reboot with **no manual launch**. Gate 1 is the first line
below; gate 2 is a whitelist entry, not a boot event:

```bash
adb shell dumpsys deviceidle whitelist | grep io.github.mbanucu.wirelessadbkeeper
./scripts/keeper.sh diag | grep -E 'oem\.autostart|process_started_after_boot_s'
./scripts/keeper.sh diag | grep 'boot.received'   # the first line should say before unlock
./scripts/keeper.sh diag | grep 'pin.state'       # listening on 5555
```

`oem.autostart=allowed` means a `boot.received` arrived **before unlock**, which
DokeOS only does for a package it started at boot. `blocked` means the broadcast
arrived only **after unlock** and the process started at least 120 s after boot
— the measured gate-1 signature. `unknown` means the evidence is not enough
(no `boot.received` this boot, an early unlock, or no DokeOS manager); it is
never a claim that the row is on. The app does not read the vendor list; the
signature permission is not available to it. To read what the screen shows, run
`./scripts/keeper.sh autostart` (it reports `before=`/`after=` and switches the row on
if it was off), or `~/blackview-autostart/autostart-allow.sh --check "Wireless ADB Keeper"`
for a read-only second opinion on an unlocked phone. That CLI is the one pinned
to the `blackview-autostart` v0.3.0 release; [Install](install.md#the-dokeos-autostart-row)
has the download and SHA-256.

### Connect before unlock (host)

adbd answers wireless debugging while the phone is still locked. From the host, without
USB and without the app:

```bash
tools/preunlock-connect.sh                  # discover the TLS port and attach
tools/preunlock-connect.sh --tcpip          # ... then pin 5555 for later
tools/preunlock-connect.sh --host 192.168.77.232 --no-scan
```

It reads `_adb-tls-connect._tcp` with `avahi-browse`, falls back to adb-harness's
`adb-connect` and then the shared `scripts/scan_ports.py` range scan, proves each candidate with
a TCP connect, and attaches with the host's existing key. The last line is
`RESULT connected=<addr>:<port>` (see the table in
[preunlock-connect.md](preunlock-connect.md), which also has the systemd/udev
hook). No new key or secret: pair the host once, then it survives reboots.

### Termux boot hook

`~/.termux/boot/adb-keepalive` starts the Termux-side watchdog. The real script
is `scripts/adb-keepalive.sh`; an existing boot file that still calls the old
root `adb-keepalive.sh` hits the deprecated shim, which execs the new path, so
no phone change is needed for one release. Update that line to
`scripts/adb-keepalive.sh` before the shim is removed. See
[the watchdog](architecture.md#watchdog).

## See also

[README](../README.md) · [Build](build.md) · [Install](install.md) · [Control](control.md) · [Architecture](architecture.md) · [Limits](limits.md) · [Diagnostics](diagnostics.md) · [Reboot verdict](reboot-verdict.md) · [Pre-unlock connect](preunlock-connect.md) · [Termux build](termux-build.md)
