# The unit harness

The suites under `unit/java` run on a plain JVM: no device, no Android SDK, no
Gradle and no test framework. JUnit does not resolve from the offline Gradle
cache this project builds from on the phone, so the runner is a few dozen lines
of Java instead.

## Layout

```
tests/
  unit.sh                              # discovery, cached javac, one JVM
  gate.sh                              # counts, empty-run guard, timing gate
  unit/harness/SuiteRunner.java        # runs every named suite in one JVM
  unit/harness/TestSupport.java        # ok/FAIL lines, counts, exit code
  unit/java/.../*Test.java             # the suites
  unit/fixtures/local_wifi.xml         # pre-profiles prefs shape, no secret
```

`unit.sh` finds every `*Test.java`, derives its class name from the path, and
passes the names to `SuiteRunner`. Adding a suite needs no edit here or in
`build.gradle.kts`.

## The host tooling (`tools/`)

`tests/` is the half that asserts. `tools/` is the half that checks the build,
sets up the environment and operates a phone, and until now its names did not
say which is which:

| file | what it does | needs |
| --- | --- | --- |
| `AdbProbe.java` | Manual ADB client probe: handshake, pubkey, and the `--tcpip` re-pin measurement | phone with adbd on `127.0.0.1:5555` · `./gradlew probeAdb` |
| `DiagProbe.java` | Fake passphrase, token and pairing code through the real journal append path; fails if a canary reaches the file | host · `./gradlew probe` |
| `TokenProbe.java` | `android-control-surface` `ControlToken` round-trip, the same store the app uses | host · `./gradlew probeToken` |
| `ResultProbe.java` | `termux-result` `TermuxResult` formatting | host · `./gradlew probeResult` |
| `result-contract.sh` | The scripts' final `RESULT` line and their exit codes, against a fake adb, plus the `scripts/` layout, shim checks and the one-control-surface guard | host · `bash tools/result-contract.sh` |
| `termux-libs-test.sh` | The vendored `termux-result`/`termux-run-command` 0.1.0 pin: recorded hashes, `VERSION`, `build.sh` wiring, and no second parser in `src/`. The byte comparison against the resolved artifacts is `verifyVendoredTermux` in `build.gradle.kts` | host · `./gradlew probeTermuxLibs verifyVendoredTermux` |
| `scripts-layout-test.sh` | Every moved runtime script exists and is executable; every root shim is deprecated and reaches its target; no shell file or doc calls a root path as an entry point | host |
| `build-tooling-test.sh` | The wrapper hash guard and the Termux wrapper's environment handling; no SDK, Gradle or network | host · `./gradlew probeBuildTooling` |
| `device-tooling-test.sh` | `tests/device.sh` and `tests/device/lib.sh` with a stateful fake adb, a fake screenstream session, selector actions and fake artifacts | host |
| `emulator-tooling-test.sh` | `tests/emulator.sh` with a fake adb and fake runner: no emulator is exit 3, a failed install is non-zero, the deterministic subset is selected and a pending snapshot is restored | host |
| `pair-local-test.sh` | `scripts/pair-local.sh` with a fake adb and a fake mDNS helper | host |
| `preunlock-connect-test.sh` | `preunlock-connect.sh` without a phone, a reboot or a network | host |
| `reboot-verdict-test.sh` | `reboot-verdict.sh` against a snapshot and journal fixture | host |
| `check-wrapper.sh` | The Gradle wrapper a checkout ships: URL, hash format, wrapper JAR (`--online` also fetches it) | host · CI |
| `check-adb-harness.sh` | Discovery still comes from the pinned `adb-harness`, not a forked copy (#68) | host · CI |
| `setup-adb-harness.sh` | Creates the pinned `adb-harness` venv that `scripts/discover.sh` prefers | host |
| `vendor-libadb.sh` | Copies `libadb-android` and spake2 from the Gradle cache into `gradle/vendor/` | host + warm Gradle cache |
| `termux-build.sh` | One-command Gradle build: finds the SDK, runs the checks, builds debug | phone or host |
| `preunlock-connect.sh` | Attaches this host to adbd while the phone is still locked | host + phone |
| `reboot-verdict.sh` | Records a good pre-reboot state, then reads the boot-surviving journal after the reboot | host + phone |
| `requirements.txt` | Pinned `adb-harness` extras for discovery | host |

The four Java probes stay beside the shell checks for now: `build.gradle.kts`
compiles `tools/*.java` as its probe step, so giving them `tools/probes/` is a
build change and belongs with the build hardening in #69 rather than here.

## Running

```bash
bash tests/unit.sh                 # no Gradle, no SDK needed for pure suites
./gradlew probeUnit                # the same script through Gradle
./gradlew probe                    # probeUnit plus the tools/ probes
./gradlew probeBuildTooling        # wrapper hash guard + termux-build.sh's env handling
./gradlew checkStagedManifest      # the generated manifest still has its components
./gradlew checkDependencyPolicy    # libadb-android still has a verification checksum
./gradlew check                    # probeUnit, probes, manifest/policy checks and lint

# What CI does: run the suites, then let the gate read the log.
mkdir -p tests/out
bash tests/unit.sh > tests/out/unit.log 2>&1; status=$?
bash tests/gate.sh --log tests/out/unit.log --status "$status"
```

Output is one `ok`/`FAIL` line per check, then `PASS n <suite>` or
`FAIL n of m <suite>` for each suite. The exit code is 1 when any check failed.
`SuiteRunner` also prints `timing: <class>#main <ms> passed` per suite, the
`test-timings` format used by android-accessible-terminal.

`./gradlew probe` also runs `tools/DiagProbe.java`, the host-only redaction
probe. It writes a fake passphrase, token and pairing code through the real
journal append path into a temporary file and fails if any of them appears in
the file. It needs no device and no Android runtime, because the formatting,
retention and rotation decisions live in the pure classes the probe and the app
share. A deliberate failure prints `redaction probe: FAIL n check(s)` and exits
non-zero.

## The CI gate

CI has one `tests` job that runs, in this order:

1. `bash tests/unit.sh` on the plain JDK, before any Gradle step. This is the
   phone path: no `./gradlew`, no `build.sh`, no test framework.
2. `bash tests/gate.sh`, which reads that log.
3. `./gradlew checkBuildEnv probe lintDebug assembleDebug` (locally add
   `--offline`; CI resolves the wrapper and dependencies over the network it
   already uses). The wrapper JAR and the distribution SHA-256 are validated
   before this step.

`tests/gate.sh` prints the counts every time, not only a verdict:

```
gate: checks: 196 (0 failed)
gate: suites: 11
gate: timing lines: 11 (1155ms total)
gate: timing: median 1140ms of last 5; limit 4560ms (4x), floor 1000ms
gate: PASS 196 checks in 11 suites
```

It exits 1 when `unit.sh` failed, when no checks, suites or `timing:` lines were
found (a zero-test run is red), when the number of `timing:` lines does not
match the number of suites, or when the timed total is more than 4x the median
of the last ten green runs. The median is `tests/out/timings.tsv`, one total-ms
line per run; CI restores it with `actions/cache` and appends only green runs.
Fewer than three samples, or a missing/corrupt history file, skips the
regression comparison instead of failing it. The log and summary are uploaded as
artifacts on failure; only the timing history and the javac stamp are cached,
never the suite output.

A red run should not need a rerun to explain itself. The failure artifact holds
`unit.log` (the `FAIL <check>: expected <x> got <y>` lines), `failing-checks.txt`
(just those lines), `gate-summary.txt`, `gradle.log`, and lint's
`lint-results-debug.html`. Compilation and lint failures still fail the Gradle
step; `lintDebug` uses `abortOnError = true`.

### What green proves

Green means every discovered JVM check passed, the staged manifest and the
dependency policy still hold, the build tooling accepts and rejects the right
wrapper files, lint reported nothing fatal, and the debug APK assembled. It does **not** mean the app works on a phone: no unit
suite can reach the real adbd, a `Context`, notifications, the activity or the
network. Those are the manual device checks below.

The full device suite is never in the pull-request workflow: CI is a container
with no phone, no adbd on `127.0.0.1:5555` and no Termux `RUN_COMMAND` delivery.
The deterministic half runs after a merge on a hosted emulator (L3a, below);
the wireless, mDNS, pairing and vendor half stays a manual/self-hosted phone
run (L3b). `./gradlew probeAdb` against a running adbd (plus
`-PadbTcpip=true` for the re-pin path) and a full `tests/device.sh` run on the
phone are both L3b. Neither is part of `probe`, and neither belongs in the
pull-request workflow.

## Discovery tooling (#68)

The scripts' mDNS lookup is `adb-connect` from the pinned `adb-harness[mdns]`
(`tools/requirements.txt`), not a local zeroconf fork. Set it up once:

```bash
bash tools/setup-adb-harness.sh   # creates tools/.venv
bash tools/check-adb-harness.sh   # policy: no zeroconf outside the dependency
```

`scripts/discover.sh` finds `tools/.venv/bin/adb-connect` first, then `adb-connect` on
`PATH`; `ADB_CONNECT` overrides both and an empty value disables mDNS (used by
`tools/result-contract.sh`). `tools/pair-local-test.sh` fakes `adb-connect` so
the pairing flow still runs with no phone, network or zeroconf install. The
loopback/TCP-table fallback remains in `scripts/scan_ports.py`/`scripts/discover.sh` until
adb-harness grows that path.

## Writing a suite

A suite is a `public final` class with a `public static void main(String[])`,
because `SuiteRunner` calls it reflectively:

```java
package io.github.mbanucu.wirelessadbkeeper;

import static io.github.mbanucu.wirelessadbkeeper.harness.TestSupport.*;

public final class FooTest {
    private FooTest() {
    }

    public static void main(String[] args) {
        check("expected value", 2 + 2, 4);
        checkTrue("a condition", "x".startsWith("x"));
        checkThrows("bad input is rejected", IllegalArgumentException.class,
                () -> Integer.parseInt("nope"));
        report("FooTest");
    }
}
```

`TestSupport` has `check(what, expected, actual)`, `checkTrue(what, actual)`,
`checkThrows(what, expectedType, body)` and `report(suite)`. Counters reset in
`report`, so suites can share the one JVM.

## Compilation and the cache

Compilation is skipped when the sorted source list, every source's mtime and
size, and the chosen `android.jar` are unchanged since the last run. A deleted
suite changes the list, so its class is removed with the rest of the output
rather than left behind.

`android.jar` is found in the same order as `build.sh`: `ANDROID_JAR`, then the
newest platform under `ANDROID_HOME` or `ANDROID_SDK_ROOT` (what CI sets), then
`$HOME/android-sdk/platforms/*/android.jar`, then a jar beside `tests/unit.sh`
or at the repository root. The SDK wins over a stale root jar on purpose: the
app targets constants that an older jar does not have. With a
jar, all of `src/` is compiled against it. Without one, only sources that do
not `import android.*` are compiled, and the two ported probe suites below are
skipped with a message; the pure seam suites still run.

The **run** classpath contains the test output only - deliberately not
`android.jar`. A suite that reaches an Android API by accident fails with
`NoClassDefFoundError` instead of passing because a stub happened to be on the
classpath.

The identity and certificate suites are the exception to the jar-less subset:
their classes (`AdbIdentity`, `AdbCertificate`) import `android.content.Context`
for the device-protected storage entry points, which the suites never call.
They need the jar to compile, like the app itself; the suites over pure classes
(`DiagFormat`, `DiagJournal`, `DiagRetention`, `DiagRotation`, `DiagSnapshot`,
`DiagReasons`, `PermissionAudit`, `SuggestionRecord`, `SuggestionRegistry`,
`ProfileTable`, `Selection`, `NetworkRows`, `Backoff`, `EnsureDecision`,
`ControlArgs`, `Base64Codec`, `Provider`, `TermuxResult` (the library's, in the vendored
`termux-result` jar), `VerboseLog`) do not.

The store suite's migration fixture is `unit/fixtures/local_wifi.xml`, shaped
like a real pre-profiles `shared_prefs/local_wifi.xml`: the legacy `ssid`, the
encrypted passphrase slot and the monitor settings. Its ciphertext and IV are
placeholders, not a secret; the suite supplies its own canary through the
`PassphraseStore` fake, so no credential is committed and the loader can prove
the pre-migration shape on a plain JVM.

## The device suite

`tests/device.sh` drives the installed app through `scripts/keeper.sh` on the phone:
the Status page, the journal, redaction, permissions, recovery after a
force-stop, error replies, the 200-event ring, and a timed adb reachability
check. A missing phone is a skip, never a pass.

### L3a and L3b

The device checks run at two levels; neither is a substitute for the other.

| tier | target | trigger | suites |
| --- | --- | --- | --- |
| L3a | disposable API 35 `google_apis` x86_64 AVD, `pixel_6` profile (1080×2400, 420 dpi) | `push` to `main` and `workflow_dispatch` in `.github/workflows/emulator-e2e.yml` | `status`, `diag`, `redaction`, `recovery`, `errors`; `cap` only with `--slow` |
| L3b | the Blackview XPLORE 2 | manual/self-hosted `bash tests/device.sh` | every suite the phone can run; `wifi`, `cap` and the reboot are opt-in |

L3a is `tests/emulator.sh`. It is deliberately a wrapper, not a second
harness: it requires exactly one online `emulator-*` serial (or an explicit
`--serial`/`EMULATOR_SERIAL`), installs the debuggable Gradle APK, grants the
three usable permissions, starts the monitor service, and makes sure 5555
listens inside the guest: the API 35 image's adbd already owns the port, and
when an image does not, the wrapper exposes it with `adb reverse tcp:5555
tcp:15555` (host 5555 belongs to the emulator's adb transport). It then runs
`tests/device.sh --no-record --only ...` with
`DEVICE_STATE=tests/out/emulator-state`. The
runner's snapshot/restore trap, `zz-test-*` cleanup and exit codes are
unchanged. A missing emulator or a non-emulator serial is exit 3, never a pass;
a failed install is exit 1; a restore that still leaves a snapshot is exit 1.
The workflow runs `.github/scripts/emulator-e2e.sh` as its one `script:` line:
`android-emulator-runner` executes each line separately with `sh -c`, so that
file owns the logcat capture, the exit code and the evidence collection.

A fresh AVD has no Termux and no paired adb key, so L3a does not test the pin
path. The guest listener (the image's adbd, or the reverse fallback) is an
independent 5555 listener for the port assertions, not the app's
`tcpip:5555` request. L3a also does not run
screenstream (it uses `--no-record`), `cap` by default, the `permissions`
suite (the runner supports it, but this subset is the five above), `wifi`,
`reach`, `journal`, the mDNS/moved-port checks, `svc wifi`, Termux
`RUN_COMMAND`, the DokeOS autostart row, the reboot/`LOCKED_BOOT_COMPLETED`
path, or the non-shell provider uid check. The AVD's keyguard is the stock
swipe keyguard, not the phone's secure unlock.

L3b is the exact-device gate: the real Wi-Fi radio and suggestion status codes,
mDNS discovery and moved ADB ports, `svc wifi`, the real `adb tcpip`/paired-key
pin path, Termux delivery, DokeOS, reboot, and the non-shell uid. Run it on the
phone with `bash tests/device.sh`; `--slow` adds `cap`, `--allow-reboot` opts
into the reboot check, and `DEVICE_WIFI_PASSPHRASE` opts into `wifi`.

Both tiers use `phone-tools`: `phone-prepare --json --stay-on` before a run and
`--restore` on the way out. L3a pins `phone-tools==0.1.4` and supplies a dummy
`PHONE_PIN`; a fresh AVD's keyguard is already dismissible, so the PIN is not
typed while it is dismissed.

```bash
bash tests/device.sh                 # every suite except the slow one, recorded
bash tests/device.sh --only diag     # one suite, or --only diag,status
bash tests/device.sh --list          # the suite names, no device needed
bash tests/device.sh --quiet         # failures and the summary only
bash tests/device.sh --serial 127.0.0.1:5555
bash tests/device.sh --no-record     # tier 1 only: no screenstream session
bash tests/device.sh --connect       # opt in to setup auto-reconnect
bash tests/device.sh --restore       # put back a dead run's state
bash tests/device.sh --slow          # add cap.sh (210 mode changes, in parallel)
bash tests/device.sh --allow-reboot  # opt in to the #39 reboot in recovery.sh
DEVICE_WIFI_SSID=WP22 DEVICE_WIFI_PASSPHRASE=... \
    bash tests/device.sh --only wifi # opt-in real-network check

bash tests/emulator.sh --apk build-gradle/outputs/apk/debug/*-debug.apk
                                     # L3a: status, diag, redaction, recovery, errors
bash tests/emulator.sh --apk ... --slow
                                     # L3a plus cap
```

The flags follow `android-accessible-terminal/samples/e2e.sh`: `--list`,
`--only` (a name, a comma list or a space list), `--quiet`, `--restore`, and
`--serial`, which is passed through every adb call. `--slow` and
`--allow-reboot` keep their old meaning. `--record` is accepted as an explicit
alias for the default; `--no-record` is the only opt-out.

Before any suite, the runner calls the shared toolkit's
`phone-prepare --json --stay-on` once: it selects the transport, wakes the
panel, sets stay-on and clears the keyguard. A non-zero exit stops the run with
that same code (`3` is the skip, never a pass), and the serial it chose becomes
`PHONE_SERIAL` for every adb call. On the way out — success, a failed suite or
`Ctrl-C` — `phone-prepare --restore` puts the previous
`stay_on_while_plugged_in` back; a restore failure fails the run.

The opt-in reboot in `recovery.sh` is `phone-reboot --yes --unlock` from the
same toolkit, which waits for `sys.boot_completed` and the package manager,
reconnects a dropped TCP transport and unlocks once. The existing boot-verdict
assertions (a new `svc.start`, 5555 listening) are unchanged.

Install the toolkit with `pip install phone-tools` (or run it with `nix run
github:MBanucu/phone-tools`); it is not vendored here. The PIN is never an
argument: `phone-prepare` reads `$PHONE_SECRETS`, whose readable copy is at
`~/.config/phone-tools/phone-socks-secrets`.

The `wifi` suite is skipped in the default run because it needs a real
credential. Set `DEVICE_WIFI_PASSPHRASE` (and optionally `DEVICE_WIFI_SSID`,
default `WP22`) and select it explicitly. It stores the password through the
provider, proves auto-connect reports `suggestion <id>: active`, and proves the
password is absent from the profile list, SharedPreferences and the diag
report. Its cleanup clears the password, removes the suggestion and restores
the previous mode; a failed assertion reports that the secret was found without
printing it. The value is never committed.

The slow `cap` suite is the one long default check. Each host-side `keeper`
call starts a new adb shell and `content` process (about 1.1 s), so 210 calls
used to take about 229 s. The calls are now issued in two device-side parallel
batches, followed by one sequential write to make the newest event
(`auto-connect`) deterministic; the same assertions take about 17 s. It also
drives the Diag journal at the 200-event cap: the pane must expose the newest
row, scroll back to the oldest, return to the newest, and copy exactly 200
lines, not the pane's retained history.

`journal.sh` is the short UI check that can run without the slow fixture: it
opens Diag, proves the journal is a `TerminalView` with `TextView` rows and no
`EditText`, taps a row without opening the keyboard, and compares copy-all's
logged line count with the `run-as` file.

### The recorded tier and its fallback

1. **Recorded — the default.** `tests/device.sh` starts one
   `screenstream_client.run.Run` for the whole pass. It installs the pinned
   0.6.1 APK, records `screen.mp4`, opens the UI recorder and writes
   `run.json`, `index.csv`, `events.ndjson`, the snapshots and
   `actions.jsonl` into `tests/out/device/<run>/screenstream/`. Each suite is a
   mark on the recording's clock; a failed check is marked too, and the session
   extracts `frames/<check>.png` after the MP4 is final. UI checks use
   `ui_sequence` selectors (`tap-text`, `wait`, `wait-change`, `expect`), not
   coordinates. The report prints `report: tier=recorded` and the directory.

   Install the recorder with `pip install screenstream-client` and put the
   release APK at `tests/out/screenstream-0.6.1.apk`, or set
   `SCREENSTREAM_APK`. Its SHA-256 is pinned in the session script and checked
   before anything is installed. A missing client, APK or executable is a
   printed reason and a tier-1 run, never a silent skip; `--no-record` is the
   deliberate opt-out.
2. **Tier 1 — the fallback.** The suites still use `scripts/keeper.sh` and
   `run-as` for the journal and prefs. When the recorder is off or cannot
   start, the semantic helpers find the same text in a `uiautomator dump` and
   tap its centre, and a failing check writes the failing command, expected
   value, actual value, the journal tail, a dump and a `screencap`. This needs
   adb, bash and coreutils only, and is what a bare adb shell gets.
3. **`--ui semantic` — retired.** Accessibility is the default now, through
   screenstream; the separate a11y probe and its flag are no longer needed.
   `--ui` remains an unknown option.

Requirements for tier 1 (and for the recorded tier's non-UI checks):

- The **debuggable Gradle APK**, not the `build.sh` APK. The journal and the
  SharedPreferences are read and restored with `run-as`, which an APK whose
  manifest is not debuggable refuses. The runner says which package it could
  not enter and exits 3 without running a suite.
- The device is unlocked, `adb get-state` returns `device`, and the package is
  installed. Unlocking is the preflight's job, not the runner's: `phone-tools`
  (tier 1's only extra command) is on `PATH` next to `adb`, and the PIN comes
  from `$PHONE_SECRETS`.
- On the phone (L3b), Termux with the `RUN_COMMAND` grant is needed by the
  pin/connect checks, as on a normal install. Use `--serial` (or
  `PHONE_SERIAL`) when more than one adb target is attached. L3a has no Termux;
  its guest listener is not a pin, so it does not run those checks.

Exit codes, one convention across the device suites:

| code | meaning |
| --- | --- |
| 0 | every selected suite passed |
| 1 | a check failed, or the state restore did not complete |
| 2 | bad option, or an unknown `--only` name |
| 3 | blocked: no adb, no device, a missing required tool, setup failed, no suite ran, or a selected suite skipped itself |

A skip is never 0. A named skip inside a suite (`skip <check>: <reason>`) prints
the reason and does not pretend that check passed; the suite can still pass its
other checks. A suite that skips as a whole exits 3. This deliberately differs
from `freebuff-native-termux`, which uses 77 for a skip.

### What green proves

A green L3b run means every selected check executed on the real phone, the
semantic checks saw the text they name, and the snapshot was restored and
verified. A green L3a run means the deterministic subset executed on the fresh
API 35 AVD and its snapshot was restored; it does not prove the phone-only
items listed above. On the recorded tier it also means the run left a playable
MP4 and a `run.json` whose marks place each suite and failure on its clock. The
`uiautomator` fallback and the screenstream protocol are exercised without a
device by `tools/device-tooling-test.sh` (a fake dump, a fake session and a
fake adb). The Diag and Network pages still have no semantic check of their own;
the run records them if a check visits them. The reboot path is still opt-in and
cannot run on this phone, which is both the host and the target.

### Layout

```
tests/
  device.sh                         # discovery, flags, snapshot, trap, timing
  emulator.sh                       # L3a: select AVD, install APK, expose 5555, wrap device.sh
  device/lib.sh                     # adb/UI/artifact/assert/state helpers
  device/status.sh                  # documented fields and port consistency
  device/diag.sh                    # journal format/order, both readers, force-stop
  device/journal.sh                 # journal rows, no keyboard, copy-all
  device/redaction.sh               # canary passphrase, journal and prefs
  device/permissions.sh             # revoke/grant location with the app running
  device/recovery.sh                # force-stop, service and 5555 return
  device/errors.sh                  # unknown method, missing SSID, gate
  device/reach.sh                   # timed adb reachability, auto-heal off
  device/cap.sh                     # slow: the 200-event ring
  device/screenstream_session.py    # one recording run, driven over stdin/stdout
tools/device-tooling-test.sh        # fake adb/session/connect, no device
tools/emulator-tooling-test.sh      # L3a wrapper fail-closed paths, no AVD
tests/out/device-state/             # saved state, only while a run needs it
tests/out/emulator-state/           # L3a saved state, only while a run needs it
tests/out/device/<run>/             # failures, dumps, screenshots, screenstream/
```

`device.sh` sources `lib.sh` once, then sources each suite in a subshell. A
suite that is run directly refuses with the runner command, because it would
otherwise change the phone without a snapshot. Adding a suite is a file drop;
`# device-slow: 1` marks one that only runs with `--slow` (or `--only`).

`lib.sh` has the semantic-UI and evidence primitives:

- `ui_dump`, `ui_find`, `ui_text`, `assert_ui_contains`, `assert_ui_absent`:
  text and content descriptions. With the recorder these two assertions are
  `expect`/`expect-gone` sequences; tier 1 reads the same text from a dump.
- `ui_tap_text`, `ui_tap_id`, `ui_tap_until`, `ui_wait_text`,
  `ui_wait_change`, `ui_expect_text`, `ui_expect_contains`,
  `ui_expect_absent`: a selector, never a hard-coded coordinate. With the
  recorder the same call is one `ui_sequence`; without it the selector is found
  in the dump and its centre tapped.
- `ui_mark`, `stream_request`: the recorder's line protocol, used by the runner
  for suite and failure marks. A suite normally calls only the semantic helpers.
- `ui_scroll_page`, `ui_scroll_to`, `ui_journal_swipe`, `assert_dump_absent`:
  page and pane scrolling that stays off the terminal's own scrollback, and a
  class-attribute check for the read-only pane in both tiers.
- `artifact_failure`: the dump and screenshot written on a failure, and the
  recorder mark that the session turns into `frames/<check>.png`; the runner
  calls it for an assertion, an ERR abort and a suite that exits non-zero.
- `timing`: one `timing: tests/device/<suite>.sh#main <ms>ms <passed|failed>`
  line per suite that ran, in the `test-timings` format. A blocked suite is
  written as `failed` because `skipped` is not a status the timing gate parses;
  a suite excluded by `--slow` does not print a timing line at all.
- `adb_online`, `reconnect_ensure`, `reconnect_report`, `autoheal_off`: the
  reconnect policy below.

### Reconnect policy for #39

Setup does not heal a dropped device by default. `--connect` (or
`DEVICE_AUTOHEAL=1`) allows at most `DEVICE_RECONNECT_MAX` attempts (3 by
default). Each attempt prints and appends
`attempt <n>/<max> at <UTC timestamp>` to
`tests/out/device/<run>/reconnect.log`; `adb-connect` is used when installed,
`adb reconnect` otherwise. `DEVICE_RECONNECT_DELAY` is the pause between
attempts. `adb-watch` is a long-running daemon and is not started by a timed
check.

`reach.sh` calls `autoheal_off` and asserts that the setup time is within
`DEVICE_REACH_BOUND_MS` (15 s by default), printing the attempts. A target that
needed a reconnect is not a failure; one that needed longer than the bound is.
A run without `--connect` cannot silently pass a reachability check it healed,
because nothing was healed.

### The state contract

Before any suite, the runner records:

- connect mode (`auto-connect` / `local-only`), the saved SSID, whether a
  passphrase is stored (never its value), and the monitor service state;
- `granted` / `denied` / `unknown` for `ACCESS_COARSE_LOCATION`,
  `ACCESS_FINE_LOCATION`, `POST_NOTIFICATIONS`, `WRITE_SECURE_SETTINGS` and
  Termux's `RUN_COMMAND`;
- a byte copy of `shared_prefs/local_wifi.xml` and
  `shared_prefs/wifi_suggestion.xml` (including their `.bak` files).

The snapshot lives in `tests/out/device-state/` (override with
`DEVICE_STATE`/`DEVICE_STATE_DIR`), not in a random temporary directory. That is
what makes `--restore` possible: a run killed before its trap leaves the
snapshot on disk, the next normal run repairs the phone before taking a new
snapshot, and `bash tests/device.sh --restore` does the repair explicitly and
then removes the saved state. A restore that fails keeps the snapshot and says
so instead of deleting the only record of what the phone should look like.

The runner installs a trap on `EXIT` and `INT` (and `TERM`). It stops any
recording (so the video is not cut mid-file), then restores in this order:

1. If a temp profile was saved, put the monitor back in local mode while the
   temp applied record is still present, so the app's own
   `WifiSuggestion.remove` path drops the suggestion. A restored prefs file
   alone would hide it from `add()`.
2. `am force-stop` the app, write the saved prefs back (or remove files that
   did not exist), so the encrypted passphrase and the user's SSID are exactly
   what they were.
3. Grant or revoke every permission whose current state differs from the
   snapshot.
4. Restore the monitor service state and the mode.
5. Re-read mode, SSID, passphrase presence and every permission, then check
   the saved prefs and `dumpsys wifi` for any `zz-test` SSID. Any difference is
   a restore failure and the runner exits non-zero.

Tests may only save SSIDs of the form `zz-test-<runner pid>-<n>`, and only via
the tracked `temp_profile` helper. They never save, forget or edit the user's
saved network; the original prefs are restored byte for byte. A test that
fails half way still restores, because the trap belongs to the parent runner,
not the failed subshell. `tools/device-tooling-test.sh` proves that order with
fakes: local mode, `am force-stop`, then the saved mode, with the saved prefs
byte-identical afterwards.

Everything the run writes on this side is under `tests/out/`, which is already
ignored: the saved state while a run or a dead run needs it, and one artifact
directory per run holding the failed dumps, screenshots, `reconnect.log` and
the `screenstream/` run (`run.json`, `screen.mp4`, the UI files and the failure
frames). The runner never deletes the artifact directory; a red run can be
explained by copying it.

### Running a suite by hand

The same checks can be reproduced without the runner, but they do not restore
anything. Snapshot by hand first (mode, SSID, permission) and restore it
afterwards. The useful primitives are:

```bash
./scripts/keeper.sh status
./scripts/keeper.sh diag
adb shell run-as io.github.mbanucu.wirelessadbkeeper \
    cat /data/user_de/0/io.github.mbanucu.wirelessadbkeeper/files/diagnostics/events.log
adb shell run-as io.github.mbanucu.wirelessadbkeeper cat shared_prefs/local_wifi.xml
adb shell dumpsys package io.github.mbanucu.wirelessadbkeeper | grep granted=
adb shell pm revoke io.github.mbanucu.wirelessadbkeeper android.permission.ACCESS_FINE_LOCATION
adb shell pm grant  io.github.mbanucu.wirelessadbkeeper android.permission.ACCESS_FINE_LOCATION
```

`--only redaction` is the quickest sanity check: it saves a canary profile,
greps both readers, deletes the profile and restores the SSID, usually well
under 20 s on this phone.

### What the device suite never asserts

- The OS dialog, notification wording or timing for approving a Wi-Fi
  suggestion. Only the app's side (`wifi.suggest.added` and the status code)
  is visible.
- Suggestion ranking or which network Android prefers. That is platform
  policy, not the app.
- A real `LOCKED_BOOT_COMPLETED` broadcast. It is protected and cannot be sent
  from adb; the reboot check waits for the boot path instead, and only with
  `--allow-reboot`. The phone has to unlock after the reboot, because the
  Wi-Fi prefs are unreadable while it is locked. The package-replaced path is
  what installs actually exercise.
- The user's own SSID or credentials. Tests only save `zz-test` profiles and
  only ever see whether a passphrase is present.
- The provider's 403 for an ordinary app uid, unless `DEVICE_FOREIGN_UID_CMD`
  gives a non-shell caller (root or a helper app). The suite names that skip.
- Every rendered page. `status.sh` drives the Status page and the mode switch
  through selectors, and the recorder captures whatever those checks see; the
  Diag and Network pages still have no semantic check of their own. A page that
  changes without a text assertion is evidence in the MP4, not an assertion.
- Pixel-level rendering, accessibility event timing, logcat, and anything that
  depends on how fast Android chooses to reconnect. The reachability check
  bounds the setup time and prints the attempts; it does not promise a
  particular reconnect latency.

## What the unit harness deliberately does not test

- Android framework behaviour: `Context`, storage permissions, broadcasts,
  `WifiManager`, notifications, services and the activity. Those need a device.
- The real adbd connection, pairing/TLS and the network. The pairing code also
  lives in `src-pairing`, which needs `libadb-android` and is not on this
  classpath.
- `RUN_COMMAND` delivery from Termux, the app's receiver wiring and the Status
  page. `tools/result-contract.sh` checks the scripts' side with a fake adb, and
  `probeAdb` is the manual phone check.
- Script behaviour beyond the `RESULT` contract. `tools/AdbProbe` stays a
  manual device probe; `tools/TokenProbe` and `tools/ResultProbe` remain
  runnable alongside their Gradle tasks. The old identity, certificate and
  provider probes are now `IdentityTest`, `CertificateTest` and `ProviderTest`,
  so one gate counts their checks.
- UI, accessibility and anything timing-dependent on the phone.

The harness also does not pretend that zero suites is a pass: `unit.sh` exits 1
when it finds no `*Test.java`.
