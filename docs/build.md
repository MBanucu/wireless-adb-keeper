# Build

The Gradle build is canonical and feature-complete; `build.sh` is the
dependency-free bootstrap a phone-only setup can always run.

```bash
tools/termux-build.sh        # canonical: full app, pairing included
./build.sh                   # bootstrap: no Gradle, no dependency, no pairing
```

## The two builds

There are two builds, and the difference is a contract, not an accident:

| build | command | APK | feature set | needs |
| --- | --- | --- | --- | --- |
| **Gradle (canonical)** | `tools/termux-build.sh` | `build-gradle/outputs/apk/debug/wireless-adb-keeper-debug.apk` | Termux path, pairing (`src-pairing`, `libadb-android`), in-app DokeOS autostart (`src-autostart`, `blackview-autostart`) and the full control surface (`src-control`, `android-control-surface`) | JDK 17+, Android SDK 35, Termux `aapt2` |
| bootstrap | `./build.sh` | `wifidebug.apk` | Termux path only, with the published Termux parser/intent from the vendored 0.1.0 pin and the AAT 0.3.0 journal pane: no dependency resolution, no native library, no pairing, no in-app autostart, no control library (provider/receiver answer an explicit not-built error) | the vendored `third_party/termux-apkbuild`, `third_party/termux-libs` and `third_party/aat-libs`, JDK 17+ and an Android SDK (`aapt2`, `d8`, `zipalign`, `apksigner`) |

Gradle is canonical because it is the complete app. `build.sh` remains the
dependency-free bootstrap: it must keep working with no network, no Gradle and
no SDK configuration, which is what a phone-only setup can rely on. Neither
silently becomes the other; [`termux-build.md`](termux-build.md)
records the full contract and the measured builds.

### Bootstrap (no Gradle)

```bash
# ANDROID_HOME / ANDROID_SDK_ROOT (or ~/android-sdk) supplies the platform and
# build-tools; ANDROID_JAR overrides just the platform jar.
./build.sh          # compiles, dexes, signs with debug.keystore
```

`build.sh` is a thin wrapper around `third_party/termux-apkbuild`, vendored
verbatim and pinned at v1.2.1 by `VERSION` and `SHA256SUMS`. The wrapper keeps
only this repository's inputs: `src/`, Java 8, and the root
`debug.keystore`. It creates that keystore on first run and signs `wifidebug.apk`;
signing goes through the tool's `KEYSTORE`/`KEYSTORE_PASSWORD`/`KEY_ALIAS`/
`KEY_PASSWORD` variables, and the verifier is the same `apksigner` the build
used (`"$apkbuild" tool apksigner`). The manifest is also the source of the
minSdk: the wrapper does not pass `--min-sdk`, so the tool reads
`android:minSdkVersion` from it instead of hardcoding an API level, and a
`minSdk` bump cannot leave the dex behind.

This build has no dependency resolution at all: no Gradle, no Maven, no
network. It therefore cannot resolve `libadb-android`, `blackview-autostart` or
`android-control-surface`; it compiles `src/` only, so there is no pairing
screen, **no in-app DokeOS autostart grant**, and **no working control surface**.
That is deliberate (#113, #68): the alternative is a second copy of the screen
walk or of the uid gate and token, which is the duplication the libraries exist
to remove. The control call answers explicitly that the requested method is not
built into this APK, and `scripts/install.sh --autostart` falls back to the
pinned CLI. [Install](install.md#the-dokeos-autostart-row) describes the
fallback; [Limits](limits.md) lists the reduced feature set.

It does use the published Termux library. `src/` builds the `RUN_COMMAND`
intent and parses the result through `io.github.mbanucu:termux-result:0.1.0` and
`io.github.mbanucu:termux-run-command:0.1.0`, and `build.sh` puts the
byte-identical copies from `third_party/termux-libs` on the javac classpath and
in the dex. (It unpacks them, with the AAT classes below, into one throwaway
jar first: the pinned `termux-apkbuild` 1.2.1 joins repeated `--classpath`
entries with `:`, which `d8` 8.6 reads as a single missing file. The vendored
jars are not modified.) The Termux library is not optional for pinning, so it
cannot be a not-built stub. The copies are a vendored pin, not a fork: nothing
in `src/` duplicates the parser or the intent extras.

It also uses the published read-only terminal for the Diag journal.
`MainActivity` replaces the two journal `TextView`s with
`io.github.mbanucu.terminal.TerminalView`; `build.sh` puts the AAR's
byte-identical `classes.jar` from `third_party/aat-libs` on the same classpath
and in the same throwaway dex bundle. A hand-written second log pane would be
the duplication AAT exists to remove, and the journal source stays `Diag`'s
text: the view renders it, it does not become the store. AAT 0.3.0 is
GPL-3.0-or-later, and this app is too under the same decision; see
[LICENSE](../LICENSE) and
[android-accessible-terminal#59](https://github.com/MBanucu/android-accessible-terminal/issues/59).

To re-vendor, check out the tag next to this checkout and copy over the pinned
files:

```bash
git -C ../termux-apkbuild checkout v1.2.1
../termux-apkbuild/bin/apkbuild-vendor third_party/termux-apkbuild
bash build.sh                       # the APK shape must be unchanged
```

`tests/test_apkbuild.py` fails if the vendored files stop matching `VERSION` or
`SHA256SUMS`, if only the four expected files are not present, or if an
`aapt`/`aapt2`/`javac`/`d8`/`zipalign`/`apksigner sign` step grows back into
`build.sh`. A hosted `bootstrap` CI job checks the pin, runs `bash build.sh` on
a plain Linux runner and verifies the APK, so the shared tool, not a copy, is
what CI builds.

#### Updating the vendored Termux libraries

`third_party/termux-libs` holds the bytes `build.sh` compiles against:

| file | what it is |
| --- | --- |
| `VERSION` | the release the next two files came from, currently `0.1.0` |
| `termux-result-0.1.0.jar` | the `termux-result` JAR, byte-identical to Maven Central |
| `termux-run-command-0.1.0-classes.jar` | `classes.jar` from the `termux-run-command` AAR, byte-identical to the entry inside the AAR |
| `SHA256SUMS` | `sha256sum -c` lines for both jars |

The AAR itself is not vendored: `build.sh` does not merge manifests or resolve
Android resources (the 0.1.0 AAR has no `res/` at all), it only needs the
classes. The app keeps its own
`TermuxResultService` and `PendingIntent`, so the library's service declaration
and manifest are not part of the bootstrap.

To move the pin:

```bash
# 1. Change both versions in gradle/libs.versions.toml, then let Gradle fetch
#    them. verifyVendoredTermux fails until step 2 has produced matching bytes.
./gradlew verifyVendoredTermux

# 2. Re-vendor the two files (same names, new version).
v=0.1.0
base=https://repo1.maven.org/maven2/io/github/mbanucu
curl -fsSL "$base/termux-result/$v/termux-result-$v.jar" \
    -o "third_party/termux-libs/termux-result-$v.jar"
curl -fsSL "$base/termux-run-command/$v/termux-run-command-$v.aar" \
    -o "/tmp/termux-run-command-$v.aar"
unzip -p "/tmp/termux-run-command-$v.aar" classes.jar \
    > "third_party/termux-libs/termux-run-command-$v-classes.jar"
printf '%s\n' "$v" > third_party/termux-libs/VERSION
# Delete the previous version's jars, then rebuild the recorded hashes.
( cd third_party/termux-libs && sha256sum termux-*.jar > SHA256SUMS )

# 3. Prove the pin, the bootstrap and the app.
bash tools/termux-libs-test.sh
./gradlew verifyVendoredTermux probe
bash build.sh
```

`verifyVendoredTermux` resolves the same coordinates Gradle compiles against
and fails if the vendored JAR or the AAR's `classes.jar` differ by one byte;
`tools/termux-libs-test.sh` is the offline half (recorded hashes, build.sh
wiring, no second parser). Never edit a vendored jar in place.

#### Updating the vendored AAT classes

`third_party/aat-libs` holds the classes `build.sh` compiles and dexes:

| file | what it is |
| --- | --- |
| `VERSION` | the release the next two files came from, currently `0.3.0` |
| `android-accessible-terminal-0.3.0-classes.jar` | `classes.jar` from the AAT AAR, byte-identical to the entry inside the AAR |
| `SHA256SUMS` | the `sha256sum -c` line for that JAR |

The AAR manifest and `R.txt` are not vendored: the app declares nothing from
AAT, and the library has no resources. `MainActivity` imports only
`TerminalView`.

To move the pin:

```bash
# 1. Change android-accessible-terminal in gradle/libs.versions.toml, then let
#    Gradle fetch it. verifyVendoredAat fails until step 2 has matching bytes.
./gradlew verifyVendoredAat

# 2. Re-vendor the AAR's classes.jar (same name, new version).
v=0.3.0
base=https://repo1.maven.org/maven2/io/github/mbanucu
curl -fsSL "$base/android-accessible-terminal/$v/android-accessible-terminal-$v.aar" \
    -o "/tmp/android-accessible-terminal-$v.aar"
unzip -p "/tmp/android-accessible-terminal-$v.aar" classes.jar \
    > "third_party/aat-libs/android-accessible-terminal-$v-classes.jar"
printf '%s\n' "$v" > third_party/aat-libs/VERSION
# Delete the previous version's jar, then rebuild the recorded hash.
( cd third_party/aat-libs \
    && sha256sum android-accessible-terminal-$v-classes.jar > SHA256SUMS )

# 3. Prove the pin and the bootstrap.
./gradlew verifyVendoredAat probe
bash build.sh
```

`verifyVendoredAat` extracts `classes.jar` from the resolved AAR and compares
its SHA-256 with the vendored file, so an edited or rebuilt JAR cannot pass as
the published one. The Gradle APK and the bootstrap APK therefore render the
journal with the same classes. AAT is GPL-3.0-or-later, matching this app's
licence; the decision is recorded in [LICENSE](../LICENSE) and
[android-accessible-terminal#59](https://github.com/MBanucu/android-accessible-terminal/issues/59).

### Canonical Gradle build

```bash
tools/termux-build.sh                 # checkBuildEnv + assembleDebug, offline by default
OFFLINE=0 tools/termux-build.sh       # first run, allows the downloads
tools/termux-build.sh lintDebug       # any Gradle task, same environment
tools/termux-build.sh --check         # print the resolved SDK and aapt2 only
```

The wrapper resolves the SDK from `ANDROID_HOME`, `ANDROID_SDK_ROOT`,
`local.properties` or `$HOME/android-sdk`, exports it for the Gradle process,
and passes Termux's bionic `aapt2` as `android.aapt2FromMavenOverride`. A fresh
checkout therefore needs one command; `local.properties.example` is the
template if you prefer to pin `sdk.dir` instead. The same tasks by hand:

```bash
export ANDROID_HOME="$HOME/android-sdk"
./gradlew --offline checkBuildEnv probe lintDebug assembleDebug
```

It builds the same `src/` and the same root `AndroidManifest.xml`, which stays
canonical for `build.sh`, plus the dependency-using `src-pairing/`,
`src-autostart/` and `src-control/` (see [Pairing](#pairing) and
[Autostart](#autostart)). The package name, `versionCode`, `versionName`,
`minSdk` and `targetSdk` are read from that manifest, so the two builds cannot
disagree.
Gradle stages a copy under `build-gradle/` with the attributes AGP owns removed;
the staging is a DOM transformation, and `checkStagedManifest` fails the build if
the result loses an activity, a permission or the control provider. Output goes
to `build-gradle/` because `build.sh` owns `build/`.

The two APKs use different debug keys: the Gradle APK is signed with the SDK's
`~/.android/debug.keystore`, not the `debug.keystore` `build.sh` creates. One
cannot update the other.

### Dependency policy

`gradle/libs.versions.toml` owns AGP, `compileSdk`, `libadb-android`,
`blackview-autostart`, `android-control-surface`, `termux-result`,
`termux-run-command` and `android-accessible-terminal`; no version is a string
in `build.gradle.kts`. `blackview-autostart`, `android-control-surface`,
`termux-result`, `termux-run-command` and `android-accessible-terminal` come
from Maven Central; `libadb-android` is a JitPack artifact, so the build pins
each one twice:

- `gradle/verification-metadata.xml` carries a SHA-256 for every artifact,
  including `libadb-android`, its `spake2` transitive, `blackview-autostart`,
  `android-control-surface`, `termux-result`, `termux-run-command` and
  `android-accessible-terminal`. A re-published artifact fails the build
  instead of entering it unnoticed; `checkDependencyPolicy` fails if any pinned
  version loses its component or artifact checksum.
- `gradle/vendor/` is a committed, project-controlled Maven repository holding
  both libadb modules. `settings.gradle.kts` resolves it first, so a fresh
  checkout needs no JitPack; `tools/vendor-libadb.sh` (re)creates it and refuses
  bytes that do not match the verification metadata. `blackview-autostart`
  resolves from Maven Central (or the Gradle cache offline), not from the
  vendor tree.

```bash
./gradlew checkDependencyPolicy    # each version has a checksum entry
tools/vendor-libadb.sh --check     # verify the committed vendor tree
```

JitPack is only libadb's upstream source now: it is contacted when the catalog
asks for a version the vendor tree does not have. If Maven Central or JitPack is
unavailable, the fallbacks are, in order: the committed vendor tree, the Gradle
cache, a controlled mirror serving the same coordinates, or the dependency-free
`build.sh` APK (pairing and in-app autostart excluded).
[`termux-build.md`](termux-build.md#dependencies) has the exact commands and the
mirror procedure. Offline builds are unchanged: `--offline` still resolves from
the Gradle cache, and the wrapper checksum is in
`gradle/wrapper/gradle-wrapper.properties`.

### Probes and CI

`tests/unit/` holds the JVM suites (see [`tests/README.md`](../tests/README.md)) and
`tools/` holds host-side diagnostics. Gradle compiles the probes against the
app's `android.jar`, so neither needs a hand-written `javac` line:

```bash
./gradlew probeUnit   # the tests/unit suites, no device, no JUnit
./gradlew probe       # probeUnit, build/manifest checks and the host probes
./gradlew probeResult # termux-result TermuxResult: the RESULT-line parser, no device
./gradlew probeTermuxLibs # the vendored termux-libs 0.1.0 pin and build.sh wiring
./gradlew verifyVendoredTermux # the vendored bytes against the resolved artifacts
./gradlew verifyVendoredAat # the vendored AAT classes against the resolved AAR
./gradlew probeScripts # the scripts and tests/device.sh with a fake adb
./gradlew probeDeviceTooling # tests/device.sh: flags, recording, artifacts, restore
./gradlew probeBuildTooling # wrapper hash guard and the Termux script's env handling
./gradlew probeAdb    # AdbProbe: needs a phone with adbd on 127.0.0.1:5555
./gradlew probeAdb -PadbKey=$HOME/.android/adbkey -PadbPort=5555 -PadbPinPort=5555
./gradlew probeAdb -PadbTcpip=true   # also sends `tcpip:5555` and times the re-pin
```

On a phone with the debuggable Gradle build installed, `bash tests/device.sh`
runs the on-device suites over `scripts/keeper.sh` with a state snapshot and restore;
the default records the whole run with screenstream (`--no-record` opts out, and
`--list` needs no device).
The run starts with `phone-prepare --json --stay-on` from the sibling
`phone-tools` (`pip install phone-tools`) and restores stay-on on the way out;
the opt-in reboot uses `phone-reboot --yes --unlock`. The device run itself is
not part of CI; its device-free contracts (flags, recording, artifacts,
restore, the preflight) are checked by `probeDeviceTooling`. See
[`tests/README.md`](../tests/README.md#the-device-suite).

`probe` runs only what can run without a phone; `test` and `check` depend on it.
`probeAdb` stays manual and is never part of CI. There is deliberately no JUnit
dependency: it does not resolve from the offline Gradle cache this project builds
from on the phone, so `tests/unit.sh` runs the suites itself and reports
`PASS`/`FAIL` with a non-zero exit code.

`.github/workflows/build.yml` runs `./gradlew checkBuildEnv probe lintDebug
assembleDebug` on every push and pull request, on JDK 17 with the Android SDK.
It validates the wrapper JAR (`gradle/actions/wrapper-validation`) and the
distribution SHA-256 (`tools/check-wrapper.sh --online`). It needs no device.
A `bootstrap` job on Ubuntu 24.04 checks the vendored tool's pin, runs
`bash build.sh` and verifies `wifidebug.apk`, with no Gradle involved. A third,
opt-in `termux` job runs `tools/termux-build.sh` and `build.sh` on a
self-hosted phone runner; it is skipped until `TERMUX_RUNNER_ENABLED=true` and a
runner labelled `self-hosted, termux` is registered. See
[`termux-build.md`](termux-build.md#ci-and-the-on-device-job).

### Pairing

Wireless-debugging pairing is one of the two things in the app that needs a
library. It is SPAKE2 plus a certificate exchange, so it uses `libadb-android`
and lives in `src-pairing/`, a source directory only the canonical Gradle build
compiles. `build.sh` still sees `src/` alone: its APK has no dependency, no
native library, and no pairing screen. The extra `<activity>` for the pairing
screen is added to the staged manifest by a DOM transformation, not to the
canonical manifest, and `checkStagedManifest` verifies it is there.

The one-time setup, for the canonical Gradle build only. In Developer options,
open **Wireless debugging** → **Pair device with pairing code** and leave that
dialog up — the port it advertises exists only while it is open. Then either:

1. Open the app → **Help** → **Pair this phone**, type the 6-digit code and tap
   **Pair**; or
2. From adb, with the dialog still open:

   ```bash
   ./scripts/keeper.sh pair 123456       # the code from the dialog
   ./scripts/keeper.sh pair-verify       # proves it: uid=2000(shell)
   ```

   The raw form is `content call --method pair --extra code:s:123456` and
   `--method pair_verify`. Both are shell-only, like `pubkey`: they handle
   identity material, so a control token cannot call them.

The exported pairing screen can also be driven from adb. `pair_host` and
`pair_port` are optional; without them the app discovers the pairing port over
mDNS. The code still has to be the one the system dialog is showing.

```bash
adb shell am start -n io.github.mbanucu.wirelessadbkeeper/.PairActivity \
  --es pair_code 123456 \
  --es pair_host 192.168.77.232 \
  --ei pair_port 37123
```

`--ez pair_verify true` runs **Test connection** directly, or runs it
after a successful pairing when combined with `pair_code`:

```bash
adb shell am start -n io.github.mbanucu.wirelessadbkeeper/.PairActivity \
  --ez pair_verify true
```

The result is shown on the screen and logged under the `WirelessAdbKeeper`
tag (`adb logcat -s WirelessAdbKeeper`).

`AdbCertificate` gives the existing key a self-signed certificate beside it in
device-protected storage (built as DER by hand, so `src/` needs no BouncyCastle;
`keytool -printcert` reads it back as v3, SHA256withRSA, 2048-bit,
`digitalSignature`, not a CA). The pairing port comes from mDNS
(`_adb-tls-pairing._tcp`). **Test connection** (or `./scripts/keeper.sh pair-verify`)
then opens `shell:id` over the trusted TLS port — that, not the key file, is the
proof: adbd only answers a key it has stored, and `/data/misc/adb/adb_keys` is
unreadable to this app anyway.

### Autostart

The DokeOS autostart screen walk is the other dependency. It is
`io.github.mbanucu:blackview-autostart:0.2.0` from Maven Central, pinned in
`gradle/libs.versions.toml` and checked in `gradle/verification-metadata.xml`.
The AAR contributes its accessibility service, command receiver, boot recorder
and `res/xml/accessibility`; app policy lives in `src-autostart/`, which only the
Gradle build compiles. Its published POM lists `kotlin-stdlib`, but the AAR is
pure Java (no Kotlin class or metadata), so the dependency is excluded instead
of growing the APK:

| file | build | what it owns |
| --- | --- | --- |
| `src/.../AutostartBridge.java` | both | the seam; the bootstrap compiles this and no library |
| `src/.../AutostartReply.java` | both | this app's failure wording, testable without Android |
| `src-autostart/.../AutostartGrants.java` | Gradle only | service enablement, label, `BlackviewAutostart.apply()`, `AutostartOutcome` mapping |

The bridge uses one `Class.forName` because `build.sh` and `tests/unit.sh`
compile `src/` with javac and no dependency resolution. It is not a second
walker: the Gradle build compiles `src-autostart/` against the real API, so a
signature change fails javac, while the bootstrap APK answers
`error=autostart is not built into this APK ...` instead of crashing.

The adb CLI is not vendored. `scripts/install.sh --autostart` downloads the
`autostart-allow.sh` attached to the **v0.3.0** release and verifies its
SHA-256; [Install](install.md#the-dokeos-autostart-row) has the standalone
commands.

### Pair from Termux, no laptop

`scripts/pair-local.sh` is the bootstrap for a phone that has never been paired with
anything. It runs `adb pair` against adbd's pairing service on `127.0.0.1`, then
discovers the connect port with the shared helper and runs `adb connect`. It
prints the `adb shell id` reply; `uid=2000(shell)` in it is the proof. adbd only
answers a key it has stored, so that line means Termux's `~/.android/adbkey` is
the key adbd just learned.

```bash
./scripts/pair-local.sh 123456          # pairing port from mDNS
./scripts/pair-local.sh 123456 37123    # ... or typed from the dialog
PAIR_CODE=123456 ADB_PAIR_PORT=37123 ./scripts/pair-local.sh
```

What a person has to do, and what the script does:

| Step | Who |
| --- | --- |
| Enable **Developer options → Wireless debugging** | person |
| Tap **Pair device with pairing code** and keep the dialog on screen | person |
| Read and type the 6-digit code | person (the code is not in mDNS or a property) |
| Find `_adb-tls-pairing._tcp` | script (mDNS; a typed port if mDNS is unavailable) |
| `adb pair 127.0.0.1:<port> <code>` | script |
| Find `_adb-tls-connect._tcp`, else the shared discovery helper | script |
| `adb connect`, then `adb shell id` as the proof | script |

The dialog has to stay open until `adb pair` returns: its advertisement exists
only while it is up. The script never scans for a pairing port: the
advertisement is the only reliable way to tell the pairing listener from adbd's
TLS port, so a missing advertisement means the port has to be typed. If mDNS
cannot see it, pass the port the dialog shows as the second argument (or
`ADB_PAIR_PORT`); the error says so instead of guessing.

The connect port is always rediscovered, so a wireless-debugging toggle is
handled by re-running the script. Nothing here uses the pinned 5555 either:
pairing can happen before any pin exists.

#### Spike findings

Verified without a phone:

- Termux's adb is `37.0.0p1-android-tools` and has `adb pair HOST[:PORT]
  [PAIRING CODE]`. That proves the client command exists, not that adbd accepts
  a loopback pairing connection.
- `adb mdns services` is not usable here: this adb says `mdns is not supported
  by this version of adb`. The browser is `adb-connect --pair` from `adb-harness`
  (the same dependency and zeroconf path the keeper uses for the connect port);
  `scripts/pair-local.sh` browses `_adb-tls-pairing._tcp.local.` through it.
- With a fake adb and fake mDNS (`tools/pair-local-test.sh`,
  `./gradlew probeScripts`) the flow covers success, wrong code, wireless
  debugging off, no pairing service, a stale port, no mDNS, a typed port, and
  rediscovery of both ports after a toggle.

The four unknowns, and what this change can honestly say about them:

| Unknown | Status |
| --- | --- |
| 1. `adb pair 127.0.0.1:<port> <code>` with no laptop | **Device check.** Nothing host-side can prove adbd accepts its own loopback address. The script's `Successfully paired` plus `uid=2000(shell)` is that test. |
| 2. Pairing port without reading the dialog | **Partly verified; visibility is a device check.** Android advertises `_adb-tls-pairing._tcp` while the dialog is open (the app's pairing screen already reads it), and the helper can now browse it from Termux. Whether the advertisement is visible from Termux on this Wi-Fi, or over loopback with Wi-Fi off, is not verified here. The [README](../README.md#why)'s existing constraint — adbd only listens while a Wi-Fi network is connected — suggests Wi-Fi-off loopback is the unlikely case; that is a hypothesis, not a measurement. |
| 3. Connect port after pairing | **Device check; the script does not depend on it.** If `_adb-tls-connect._tcp` is advertised it is used directly. Otherwise `scripts/discover.sh` reads the phone's `/proc/net/tcp` when a serial is attached, or scans the loopback range as the last resort. No port is hardcoded. |
| 4. Pairing lifetime with the screen off (DokeOS) | **Device check / hypothesis.** The service is tied to the dialog, not to a timer this repo can observe. Treat "open the dialog, note the code, run the script promptly" as the supported flow; whether DokeOS keeps it alive with the screen off has not been measured. |

Not yet checked on a phone: the real loopback `adb pair`, which key adbd stores,
whether the pairing advertisement appears when Wi-Fi is off, whether the connect
advertisement appears immediately after pairing, and the screen-off lifetime.
The script is written so that the last three are discovered rather than assumed.

## See also

[README](../README.md) · [Install](install.md) · [Control](control.md) · [Boot](boot.md) · [Architecture](architecture.md) · [Limits](limits.md) · [Diagnostics](diagnostics.md) · [Reboot verdict](reboot-verdict.md) · [Pre-unlock connect](preunlock-connect.md) · [Termux build](termux-build.md)
