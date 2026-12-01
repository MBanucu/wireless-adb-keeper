# Wireless ADB Keeper

![Three panels: the ongoing Wireless ADB Keeper notification from an earlier build (before the route and port text), Developer options with "Use wireless debugging" on, and a terminal where adb devices answers 192.168.77.x:5555 device](docs/images/notification-and-pinned-port.png)

Keeps Android **wireless debugging** enabled while Wi-Fi is connected, auto-reconnects
to a chosen Wi-Fi network (silently, via a network suggestion), and **pins adbd to a
fixed TCP port (5555)** so `adb connect <phone>:5555` keeps working even though adbd
changes port every time it restarts. The Gradle build pins with its own paired ADB
key; Termux is optional and is used only for the Wi-Fi radio-on helper and the
separate on-phone watchdog.

The ongoing notification names the route a laptop can use, such as
`192.168.77.232:5555` once the pinned port is listening, plus adbd's TLS state.
The collapsed text stays short: the route and `TLS 46015` (or `TLS off`,
`TLS unknown`, `TLS unverified`). Its expanded text lists every route — Wi-Fi
with the SSID when Location allows it, USB tether, hotspot, Ethernet and
loopback — then the two ports as `5555 listening · TLS 46015` and the
ready-to-paste `adb connect` line, so the shade answers "what do I type?"
without opening the Status page. A closed 5555 carries the app's pin state under
the ports line. The TLS port comes from the framework
`NsdManager` and is only shown after a loopback connection answers; it is not a
stale mDNS record.

Built for unrooted devices. The Gradle APK needs no Termux; Termux can still act
as the adb host on the phone itself.

## Why

Wireless debugging turns itself off when Wi-Fi drops, and `adbd` only listens while a
Wi-Fi network is connected. Android also picks a **new random port** every time it
restarts, so a one-shot `adb connect` goes stale immediately.

Neither half can be solved by the app alone:

| Problem | Solved by | Why not the other side |
| --- | --- | --- |
| Re-enable wireless debugging | the app (`WRITE_SECURE_SETTINGS`) | Termux cannot write secure settings |
| Reconnect to Wi-Fi silently | the app (`WifiNetworkSuggestion`) | — |
| Run `adb connect` | Termux, or the app's own client for the pin | the bootstrap APK has no adb client |
| Learn adbd's port | app: `NsdManager` mDNS, then local listening ports | adbd's port is not exposed in any property |
| Pin adbd to port 5555 | app: `tcpip:5555` over its own trusted TLS key (Gradle APK) | only a client whose key adbd already accepts can send the service request; the bootstrap APK has no client and cannot pin |
| Turn the Wi-Fi radio on | app: `shell:svc wifi enable` over the trusted TLS key; optional Termux helper; Wi-Fi panel | Android 10+ forbids `WifiManager.setWifiEnabled` for apps |

Port 5555 is adbd's legacy `tcpip` mode: its ADB RSA authentication is not
encrypted, so the pinned port carries cleartext over the local network. Treat it
as trusted-LAN only; adbd's wireless-debugging TLS port remains encrypted.

## Requirements

- Android 10+ (network suggestions), tested on Android 15, unrooted.
- Bootstrap APK (`build.sh`): the vendored `third_party/termux-apkbuild` and
  `third_party/termux-libs` (the `termux-result`/`termux-run-command` 0.1.0
  pin), JDK 17+, and an Android SDK with platform 35 and build-tools 35.0.0
  (`aapt2`, `d8`, `zipalign`, `apksigner`); Termux's `aapt`/`d8`/`apksigner`
  packages and an `android.jar` also work.
- Canonical APK (`tools/termux-build.sh`): JDK 17+, Android SDK platform 35, and
  Termux's bionic `aapt2` (`pkg install aapt`). The wrapper pins Gradle 9.9.2
  and AGP 9.5.2, and the APK resolves `io.github.mbanucu:blackview-autostart:0.2.0`,
  `io.github.mbanucu:android-control-surface:0.4.0`,
  `io.github.mbanucu:android-accessible-terminal:0.3.2`,
  `io.github.mbanucu:termux-result:0.1.0` and
  `io.github.mbanucu:termux-run-command:0.1.0` (all Maven Central) and
  `com.github.MuntashirAkon:libadb-android:3.1.1`.
- Optional Wi-Fi-on helper: Termux from F-Droid/GitHub with
  `allow-external-apps=true` and the `RUN_COMMAND` grant. Pinning does not need
  Termux; without the helper the app opens the Wi-Fi panel.
- For the watchdog: `python3`, `adb-harness[mdns]==0.5.0` (optional; enables
  mDNS discovery — `bash tools/setup-adb-harness.sh`), `termux-wake-lock`
  (Termux:API not required for the lock itself; the `termux-wake-lock` binary ships
  with Termux).

## Quickstart

Five minutes on a phone that is already reachable with `adb`:

```bash
# 1. build the complete APK (Termux, or a host with JDK 17, SDK 35 and aapt2)
tools/termux-build.sh

# 2. install it and grant the permissions it needs
PHONE_SERIAL=192.168.77.232:5555 ./scripts/install.sh

# 3. add the Wi-Fi network in the app, tap Save, then Connect now,
#    and approve the "available networks" notification once
# 4. confirm that the monitor and the fixed port are up
./scripts/keeper.sh status
./scripts/keeper.sh diag | grep -E 'pin.state|oem.autostart'
```

On a DokeOS phone, also allow the app in **System Manager → App Management →
Auto Start Management**; `./scripts/install.sh --autostart` drives that row for
you (the canonical Gradle APK uses `blackview-autostart`; see
[Install](docs/install.md#the-dokeos-autostart-row)).

With no laptop at all, stay inside Termux: `./build.sh` builds the dependency-free
APK, `./scripts/pair-local.sh 123456` pairs Termux's adb the first time, and
`./scripts/adb-keepalive.sh` keeps the connection. That APK keeps wireless debugging on
and can switch Wi-Fi on through the optional Termux helper or the panel; it has
no adb client, so it cannot pin 5555 and leaves that to the Gradle APK. It also
has no `android-control-surface` library, so the exported provider and receiver
answer every control call with an explicit not-built error, and its Diag journal
is a plain scrollable fallback rather than the Gradle APK's read-only terminal
panes. The Gradle APK is the one with a working control surface and journal
scrollback. See [Limits](docs/limits.md).

## Scripts and entry points

Runtime scripts live under [`scripts/`](scripts/README.md); that page is the
"I want to … → run …" index. The old root names (`keeper.sh`,
`adb-keepalive.sh`, `install.sh`, …) are **deprecated shims** for one release:
each execs the file under `scripts/`, so an un-migrated Termux checkout and
`~/.termux/boot/adb-keepalive` keep working after a `git pull`. Update the
caller to `scripts/<name>`; the shims are removed in the release after next.
`build.sh` stays at the root because it is the dependency-free bootstrap.

## Tests: L3a emulator and L3b phone

The device work has two targets, and neither pretends to be the other:

- **L3a: hosted emulator (post-merge, deterministic).** After every merge to
  `main`, [`.github/workflows/emulator-e2e.yml`](.github/workflows/emulator-e2e.yml)
  builds the debuggable Gradle APK, boots a fresh API 35 `google_apis` x86_64
  AVD on `ubuntu-24.04`, and runs `status`, `diag`, `redaction`, `recovery` and
  `errors` through [`tests/emulator.sh`](tests/emulator.sh). The AVD uses the
  `pixel_6` profile (1080×2400, 420 dpi): a phone-shaped display that keeps the
  status and journal layouts meaningful. `cap` stays behind `--slow`. The
  wrapper is a thin door in front of [`tests/device.sh`](tests/device.sh), so
  the same snapshot/restore trap, `zz-test-*` profiles and exit codes apply.
  A hosted AVD has no Termux and no paired phone key, so the wrapper starts the
  monitor and opens 5555 inside the guest with `adb reverse` for the port
  assertions; the pin path itself is not tested there. It runs with
  `--no-record`, leaves `cap` behind `--slow`, and does not run the `wifi`,
  `reach`, `permissions` or `journal` suites, screenstream, mDNS or vendor
  checks.
- **L3b: the Blackview XPLORE 2 (manual/self-hosted, exact device).** The full
  `bash tests/device.sh` run is still the phone gate. It owns everything L3a
  cannot: the real Wi-Fi radio and suggestion status codes, mDNS discovery and
  moved ADB ports, `svc wifi`, the real `adb tcpip`/paired-key pin path,
  Termux's `RUN_COMMAND` delivery, the DokeOS autostart row, the opt-in reboot
  and `LOCKED_BOOT_COMPLETED` proxy, and the non-shell provider uid check.

A missing emulator is exit 3, never a pass; a failed install fails the job.
`tests/README.md` has the suite table and the full coverage boundary.

## Documentation

The README stays a front page. Everything else is one click away:

| Page | Sections |
| --- | --- |
| [Scripts](scripts/README.md) | [entry points](scripts/README.md#entry-points), [overlaps](scripts/README.md#overlaps-and-which-one-wins), [deployment layouts](scripts/README.md#deployment-layouts) |
| [Build](docs/build.md) | [the two builds](docs/build.md#the-two-builds), [bootstrap](docs/build.md#bootstrap-no-gradle), [Gradle](docs/build.md#canonical-gradle-build), [dependency policy](docs/build.md#dependency-policy), [probes and CI](docs/build.md#probes-and-ci), [pairing](docs/build.md#pairing), [pair from Termux](docs/build.md#pair-from-termux-no-laptop), [spike findings](docs/build.md#spike-findings) |
| [Install](docs/install.md) | [the APK and the grants](docs/install.md#install), [the DokeOS autostart row](docs/install.md#the-dokeos-autostart-row), [the fixed port 5555](docs/install.md#fixed-port-5555) |
| [Control](docs/control.md) | [control from adb](docs/control.md#control-from-adb), [profiles from the command line](docs/control.md#profiles-from-the-command-line), [control from Termux](docs/control.md#control-from-termux-no-adb), [the `RESULT` contract](docs/control.md#script-result-contract) |
| [Boot](docs/boot.md) | [reboot and unlock](docs/boot.md#reboot-and-unlock), [the two DokeOS boot gates](docs/boot.md#two-independent-boot-gates-dokeos), [connect before unlock](docs/boot.md#connect-before-unlock-host) |
| [Architecture](docs/architecture.md) | [components](docs/architecture.md#components), [how port discovery works](docs/architecture.md#how-port-discovery-works), [the watchdog](docs/architecture.md#watchdog) |
| [Limits](docs/limits.md) | [what the app cannot do](docs/limits.md) |
| [Diagnostics](docs/diagnostics.md) | [the Diag tab and `diag`](docs/diagnostics.md#diagnostics-from-the-app-or-adb), [snapshot fields](docs/diagnostics.md#snapshot-fields), [reason codes](docs/diagnostics.md#reason-codes) |
| [Reboot verdict](docs/reboot-verdict.md) | [recording a pre-reboot state and proving what survived](docs/reboot-verdict.md) |
| [Pre-unlock connect](docs/preunlock-connect.md) | [attaching a host to adbd while the phone is still locked](docs/preunlock-connect.md) |
| [Termux build](docs/termux-build.md) | [the on-device Gradle build in depth](docs/termux-build.md) |

## Licence

GPL-3.0-or-later. The full text is in [LICENSE](LICENSE); the SPDX identifier
is `GPL-3.0-or-later`. Copyright (C) 2026 Michael Banucu.

This program is free software: you can redistribute it and/or modify it under
the terms of the GNU General Public License as published by the Free Software
Foundation, either version 3 of the License, or (at your option) any later
version. It is distributed in the hope that it will be useful, but WITHOUT ANY
WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
PARTICULAR PURPOSE. See the GNU General Public License for more details.
