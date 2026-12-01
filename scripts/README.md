# Scripts

The runtime scripts live here. The checkout root keeps a **deprecated shim** at
each old name for one release, so an un-migrated Termux checkout (including
`~/.termux/boot/adb-keepalive`) keeps working after a `git pull`. The shims
exec the file under `scripts/`; they are removed in the release after next.
Update the caller instead of relying on them.

`build.sh` stays at the repository root: it is the dependency-free bootstrap
and the CI `bootstrap` job runs `bash build.sh` there. `tools/` stays as the
host-side tooling directory; `tools/termux-libs-test.sh` checks the vendored
Termux 0.1.0 pin and the bootstrap wiring.

## Entry points

| I want to … | Run | Host | Phone over adb | Phone in Termux |
| --- | --- | --- | --- | --- |
| control the app from a shell, over adb | `scripts/keeper.sh` | yes | yes | yes |
| control the app from Termux without adb | `scripts/keeperctl.sh` | — | — | yes |
| install the APK and grant its permissions | `scripts/install.sh` | yes | yes | yes |
| keep the adb connection alive across adbd restarts | `scripts/adb-keepalive.sh` | — | — | yes, or at boot |
| pair this phone's adb over loopback, first time | `scripts/pair-local.sh` | — | — | yes |
| pin adbd to port 5555 by hand (Android ≤10 or recovery) | `scripts/pin-adb-port.sh` | yes | yes | yes |
| switch the Wi-Fi radio on through adb | `scripts/wifi-on.sh` | yes | yes | yes |
| allow the app in DokeOS's autostart list | pinned `autostart-allow.sh` from `blackview-autostart` v0.3.0 ([Install](../docs/install.md#the-dokeos-autostart-row)) | yes | yes | yes |
| reconnect once without a loop | `scripts/reconnect.sh` | yes | yes | yes |
| wait, bounded, for adbd and connect | `scripts/wait_adb.sh` | yes | yes | yes |
| report what is reachable before the first unlock | `scripts/prelock-eval.sh` | yes | yes | yes |
| run the dependency-free APK build | `build.sh` (stays at the root) | yes | — | yes |
| discover adbd for another script | `scripts/discover.sh` (sourced) | — | — | internal |
| connect-scan a port range | `scripts/scan_ports.py` | yes | — | internal |

`scripts/discover.sh` is sourced, not run: it exports `discover_ports`,
`discover_mdns`, `discover_connect` and the port range to `scripts/pin-adb-port.sh`,
`scripts/wait_adb.sh`, `scripts/reconnect.sh`, `scripts/pair-local.sh` and
`tools/preunlock-connect.sh`. Its root shim is sourcing-compatible for the same
reason.

There is no local `autostart-allow.sh` (#113). The CLI is the one attached to
the `blackview-autostart` **v0.3.0** release, and it is not vendored:
`scripts/install.sh --autostart` fetches it and verifies its SHA-256, and the
[Install](../docs/install.md#the-dokeos-autostart-row) page has the standalone
download. The app-side screen walk is the `blackview-autostart` AAR in the
Gradle APK; the dependency-free bootstrap has neither.

## Overlaps, and which one wins

- **`scripts/keeper.sh wifi-on` vs `scripts/wifi-on.sh`.** Prefer
  `scripts/keeper.sh wifi-on`: it asks the app, which uses its own trusted TLS
  client when paired and otherwise runs the Termux fallback. `scripts/wifi-on.sh`
  is that fallback, and is useful directly only to test or recover the Termux
  route. Both print the same `RESULT wifi=on` contract.
- **`scripts/adb-keepalive.sh` vs the app's monitor.** They are not substitutes.
  The app re-enables wireless debugging and pins 5555; the watchdog keeps the
  Termux-side `adb` client attached while adbd restarts on a new port. Run both.
- **`scripts/keeperctl.sh` vs `scripts/keeper.sh`.** `keeper.sh` needs adb
  (shell uid). `keeperctl.sh` needs no adb: it sends the token-gated ordered
  broadcast, so it works from Termux where `content call` is not permitted.
  Prefer `keeperctl.sh` on the phone when `adb` is not attached; the commands
  are otherwise the same. Both reach the app's control surface, whose uid gate,
  token and `key=value` reply grammar come from
  `io.github.mbanucu:android-control-surface:0.4.0`; only the Gradle APK has
  that library. The dependency-free `build.sh` APK answers control calls with an
  explicit not-built error.

## Deployment layouts

- **Git checkout** (the phone's self-hosted runner): run `scripts/<name>` or the
  root shim during the compatibility window.
- **Flat copy** (`~/wireless-adb-keeper/`, the path the app's optional
  `wifi-on.sh` helper uses): copy the real file out of `scripts/` into that
  directory, as [Install](../docs/install.md#optional-wi-fi-helper) shows. The
  app path then points at the real script, not a shim.
