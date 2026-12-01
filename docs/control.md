# Control

```bash
./scripts/keeper.sh status    # the same actions the buttons run, from adb
```

## Control from adb

Every action is also a shell command, so the app never needs to be tapped.
`scripts/keeper.sh` wraps the raw call; `content call` starts the app even when it was
force-stopped or only just installed, which a broadcast cannot do.

The provider/receiver mechanism is
`io.github.mbanucu:android-control-surface:0.4.0` from Maven Central: its
`ControlSurface` owns the uid allowlist, the control token, the `code`/`data`
reply and the `--extra` parser. This repo keeps the method names, replies and
log lines in `src-control/ControlSurfaceImpl.java` and the token store path at
`/data/user_de/0/<package>/files/adb-identity/control.token`. The
dependency-free `build.sh` APK cannot resolve the AAR, so its control calls
answer with an explicit `error=... is not built into this APK ...` reply (the
`autostart` method keeps its blackview-autostart wording) and never a silent
success; use the Gradle APK for the control surface.

```bash
./scripts/keeper.sh status            # the Status page as key=value lines
./scripts/keeper.sh enable            # Enable now
./scripts/keeper.sh wifi-on           # Turn Wi-Fi on
./scripts/keeper.sh start | stop      # monitor service
./scripts/keeper.sh connect           # Connect now
./scripts/keeper.sh mode auto|local   # Connect mode
./scripts/keeper.sh profiles          # saved profiles, one line each, in try order
./scripts/keeper.sh save SSID [PASS]  # Save SSID and password (add or update)
./scripts/keeper.sh save --profile ID SSID [PASS]  # update one profile by id
./scripts/keeper.sh profile-rm ID     # delete a profile, its secret and applied record
./scripts/keeper.sh priority ID N     # move a profile in the try order (1 is first)
./scripts/keeper.sh pin               # Pin adb port 5555 now
./scripts/keeper.sh pubkey            # the app's own ADB public key
./scripts/keeper.sh pair CODE         # pair with the code Developer options shows
./scripts/keeper.sh pair-verify       # open shell:id over the trusted port
./scripts/keeper.sh schedule          # 15-minute keep-alive job
./scripts/keeper.sh diag              # status snapshot + recent events
```

### Profiles from the command line

`profiles` prints one line per saved network, in try order:

```
id=default ssid=WP22 security=wpa2 passphrase=set priority=1
id=p1 ssid=Lab security=auto passphrase=none priority=2
```

`security=auto` means the security is decided from the scan; the four explicit
values are `wpa2`, `wpa3`, `owe` and `open`. The passphrase itself is never part
of a reply; `passphrase=set|none` is all that is reported. With nothing saved,
`profiles` replies `profiles=0`.

`save SSID [PASSWORD]` keeps its old meaning: the profile with that SSID is
updated, or a new one is appended, so calling it twice with the same SSID does
not create a duplicate. `save --profile ID SSID [PASSWORD]` targets one id
instead; a rename keeps that id, and an unknown id is an error rather than an
implicit add. `profile-rm ID` deletes the profile, its ciphertext and its
applied-suggestion record. `priority ID N` moves a profile to a 1-based
position, where 1 is tried first; a position outside the list is refused.

`status` also reports `profiles=<n>` and `profile_active=<id>` (the first
profile in the try order), plus `tls_port=` with adbd's TLS port or `off`,
`unknown` or `unverified`. A save, rename, delete or move writes one coded
journal event: `profile.added`, `profile.updated` or `profile.removed`.

`mode` and `save` reply with `reload=monitor` when a running monitor applied the
change, or `reload=next start` when no service was running: the value is saved in
either case and does not need a service restart. (`content call` cannot start the
monitor service on Android 12+, so the running service watches the saved settings
instead of being told by an intent.)

Without the wrapper, the same thing by hand:

```bash
adb shell content call --uri content://io.github.mbanucu.wirelessadbkeeper.control \
    --method status
```

The provider is exported, but it gates the caller: adb shell, root, system and the
app itself get through by uid, and an ordinary app that reaches it through its
own `ContentResolver` may present the control token instead. A caller with
neither gets the same 403 whether it sends no token or a wrong one. Errors come back as `code=400, data=error=...`; `scripts/keeper.sh` strips the
envelope. `start` is the one command that does not use the provider: Android 12+
refuses to let a background app start its own foreground service, so the shell
starts it with `am start-foreground-service` instead.

## Control from Termux (no adb)

`adb shell content call` — and therefore `scripts/keeper.sh` — runs as uid 2000 and has
always passed the gate. The path that did not work is `content call` straight
from a Termux prompt: the `content` command asks the platform for an "external"
provider, which needs the signature permission
`ACCESS_CONTENT_PROVIDERS_EXTERNALLY`. Only shell and root hold that permission,
so an app uid is refused inside `getContentProviderExternal()` before
`ControlProvider` is entered. A token extra cannot change that; the provider is
simply not reachable from that command.

The app therefore also exports an ordered broadcast (`ControlReceiver`) with the
same dispatch and the token gate. It is token-only because a broadcast does not
give the receiver a trustworthy sender uid on every supported release; shell and
root keep their uid gate through the provider. `scripts/keeperctl.sh` uses the
broadcast. Mint the token once, from adb:

```bash
mkdir -p ~/.config/wireless-adb-keeper
chmod 700 ~/.config/wireless-adb-keeper
touch ~/.config/wireless-adb-keeper/token
chmod 600 ~/.config/wireless-adb-keeper/token
adb shell content call --uri content://io.github.mbanucu.wirelessadbkeeper.control \
    --method token \
  | sed -n 's/.*data=token=\([0-9a-f]\{64\}\).*/\1/p' \
  > ~/.config/wireless-adb-keeper/token
```

`--method token` is shell-only, like `pubkey`, and mints 32 random bytes on first
use. The app keeps them in device-protected storage beside its ADB key, at
`/data/user_de/0/<package>/files/adb-identity/control.token` with mode 0600. The
copy in Termux holds the 64 hex characters with mode 600. `scripts/keeperctl.sh` refuses
a file that is not owned by the current user or is not 600, and never prints the
token.

```bash
./scripts/keeperctl.sh status            # the same key=value fields as scripts/keeper.sh status
./scripts/keeperctl.sh enable
./scripts/keeperctl.sh wifi-on
./scripts/keeperctl.sh connect | stop
./scripts/keeperctl.sh mode auto|local
./scripts/keeperctl.sh profiles
./scripts/keeperctl.sh save SSID [PASS]
./scripts/keeperctl.sh save --profile ID SSID [PASS]
./scripts/keeperctl.sh profile-rm ID
./scripts/keeperctl.sh priority ID N
./scripts/keeperctl.sh schedule
./scripts/keeperctl.sh diag
```

It runs from the checkout; there is nothing to install. If the scripts are copied to
`~/wireless-adb-keeper/`, copy `scripts/keeperctl.sh` beside them.

The token is a capability, not a package check: any process that can read the
600 file can drive the app, and no other app can. That is deliberate — it
survives a Termux reinstall and works with a Termux fork whose package id is
different. Root, adb shell and the app itself keep working without it, so the
existing `adb shell` path is unchanged. `start`, `pin`, `pubkey`, `pair`,
`pair-verify` and `token` still need adb; they do something an app uid cannot
(start another app's foreground service, run `adb tcpip`, or handle identity
material).

A force-stopped app receives no broadcasts. If `scripts/keeperctl.sh` reports no reply,
run `./scripts/keeper.sh status` once (the provider starts the app) or open it; the
provider path is the recovery path.

Residual exposure: the token travels in the argv of the short-lived `am`/`cmd`
process as `--es token ...`. On this device `/proc` is mounted
`hidepid=invisible`, so another app cannot read it; a process running as
Termux's uid can, but it can also read the 600 file. `am`/`content` have no
environment or stdin channel for a provider extra, so avoiding argv entirely
would need a second app with a Binder helper. The token is not echoed by the
wrapper, written to logcat, or put in an error reply: the app logs the caller
(or `broadcast sender`), the method and only whether a token was presented,
never its characters.

`ENSURE` is a broadcast rather than a provider call:

```bash
adb shell am broadcast -a io.github.mbanucu.wirelessadbkeeper.ENSURE \
    -n io.github.mbanucu.wirelessadbkeeper/.EnsureReceiver
```

`scripts/reconnect.sh` prints the same command as a hint. The receiver is exported but
requires `WRITE_SECURE_SETTINGS`, which shell, root, system and the app itself
hold; an ordinary app's broadcast is refused.

## Script result contract

The app asks Termux for the execution result with the
`com.termux.RUN_COMMAND_PENDING_INTENT` extra (Termux >= 0.109). The only script
the app still runs is the optional `wifi-on.sh` helper. Every script in the
repository ends with one machine-readable line on stdout,
`RESULT key=value ...`; values are single tokens separated by whitespace, and
the last `RESULT` line wins if a script prints more than one.

| script | success | failure |
| --- | --- | --- |
| `scripts/pin-adb-port.sh` | `RESULT pinned=5555` | `RESULT error=no-adbd`, `RESULT error=port-closed port=5555` |
| `scripts/wait_adb.sh` | `RESULT connected=5555` | `RESULT error=timeout` |
| `scripts/wifi-on.sh` | `RESULT wifi=on` | `RESULT error=no-device`, `RESULT error=wifi-off state=0` |

A `pin-adb-port.sh` already running under another PID exits 0 with
`RESULT skipped=running`; that applies to the manual and Android ≤10 use of the
script. For `wifi-on.sh` the app parses the line, keeps Termux's stdout, stderr
and exit code, and writes one `script.result` event to the journal. The raw
bundle keys are Termux's own: `result` → `stdout`, `stderr`, `exitCode`, `err`,
`errmsg`.

What the person holding the phone sees:

- **Wi-Fi success**: the Status page's **Wi-Fi script** row shows the script's
  own `wifi=on (exit 0)`, and `wifi_client=termux` is in the journal.
- **Wi-Fi failure**: **Wi-Fi script** shows the script's error, its exit code
  and the first stderr line, for example `error=no-device (exit 1); wifi-on: no
  adb device to ask`.
- **Older Termux** (before 0.109): the pending intent is ignored, **Wi-Fi
  script** stays `none`, and one `wifi.no_result` journal event says the result
  will not arrive.

Pinning is not a script result at all: **Pinned port** is the app's TLS state
(`listening on 5555`, `closed (asked the app's TLS client)`,
`closed (the app's TLS client could not pin)`), and the dependency-free APK
reports `pin.no_transport`. The probe remains the authority on whether the
socket answers.

Measured on this phone (Android 15, unrooted):

| event | 5555 closed → reachable |
| --- | --- |
| monitor service running: Wi-Fi back, wireless debugging re-enabled, `adb usb`, or adbd dying | typically ≤ ~16 s; up to ~31 s if the close follows a Termux ask inside the 30 s window (10 s probe, a check 15 s after a network/ensure event, ~1 s script) |
| reboot, without touching anything | ≈ 60 s after `sys.boot_completed` (boot receiver → ask → `tcpip`) |

The first check after the service starts runs 8 s in. The monitor's checks ask Termux at
most once per 30 s, so a close that follows an ask inside that window waits for the
window to pass (≤ ~31 s); `scripts/keeper.sh pin` and the button ask immediately. After a closed
result the port is probed once more 15 s later; that is when `pinned_port=` catches up,
so the status line can lag the port by up to 15 s.
The 10 s probe interval is what keeps the no-event case inside #5's ≤ 30 s target; the
probe is a loopback connect, and the 30 s window still limits what Termux is asked to do.

The Termux script itself takes about a second once it has a serial to talk to. Pinning
survives the keeper re-enabling wireless debugging: adbd restarts with a fresh TLS port
*and* keeps listening on 5555 (measured: TLS 46015 and 5555 listening at the same time).

Caveats:

- `tcpip` mode is **unencrypted and authorised by RSA key only** — unlike wireless
  debugging, which is TLS. Use it on the network you control (the phone-link AP), never
  on a public one. `adb usb` removes it again.
- The property is not persistent: a reboot clears it, which is why the app re-pins at
  every boot instead of trying to make it survive on its own.
- Only needed if something wants the phone at a predictable port. The mount transport
  is sshd on 8022, which is fixed already.

## See also

[README](../README.md) · [Build](build.md) · [Install](install.md) · [Boot](boot.md) · [Architecture](architecture.md) · [Limits](limits.md) · [Diagnostics](diagnostics.md) · [Reboot verdict](reboot-verdict.md) · [Pre-unlock connect](preunlock-connect.md) · [Termux build](termux-build.md)
