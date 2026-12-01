# Limits

```bash
./gradlew probe     # everything that can be checked without a phone
```


- The app cannot reconnect ADB; that is Termux's job (see the table in the [README](../README.md#why)).
- Pinning 5555 needs the app's paired key, so only the Gradle APK can do it. The
  dependency-free `build.sh` APK has no adb client and reports that it cannot
  pin. Switching Wi-Fi on uses the app's paired key when available, the optional
  Termux `wifi-on.sh` helper, or the Wi-Fi panel; a phone with none of the first
  two still keeps wireless debugging on.
- The pinned 5555 port uses adbd's legacy `tcpip` mode: authentication is the
  unencrypted ADB RSA exchange, so the connection is cleartext. Use it on a
  trusted LAN only; adbd's wireless-debugging TLS port stays encrypted.
- In-app DokeOS autostart granting belongs to the Gradle APK, which bundles
  `io.github.mbanucu:blackview-autostart:0.2.0`. The dependency-free `build.sh`
  APK has no AAR and no screen walk: `content call --method autostart` says so
  explicitly, and you use the pinned `autostart-allow.sh` from the same release
  instead ([Install](install.md#the-dokeos-autostart-row)).
- The control surface's uid gate, control token and `--extra` parsing belong to
  `io.github.mbanucu:android-control-surface:0.4.0`, which only the Gradle APK
  resolves. The dependency-free `build.sh` APK keeps the exported provider and
  receiver but answers every method with `error=<method> is not built into this
  APK ...`, never `NoClassDefFoundError` and never a silent success. Use the
  Gradle APK for `scripts/keeper.sh` and `scripts/keeperctl.sh`.
- The Diag journal's read-only terminal grid, scrollback, row accessibility
  nodes and selection copy belong to
  `io.github.mbanucu:android-accessible-terminal:0.3.2`, which only the Gradle
  APK resolves. The dependency-free `build.sh` APK shows the same journal in a
  plain scrollable text fallback through `JournalBridge`; it has no terminal
  scrollback, row nodes or selection copy. The journal file and its `run-as`
  contract are identical in both builds.
- Termux result parsing and the `RUN_COMMAND` intent belong to
  `io.github.mbanucu:termux-result:0.1.0` and
  `io.github.mbanucu:termux-run-command:0.1.0`. The Gradle APK resolves them
  from Maven Central; the dependency-free `build.sh` APK takes its result
  parsing and intent building from byte-identical copies vendored under
  `third_party/termux-libs`, so the optional Wi-Fi helper keeps working with no
  network. Those copies are pinned by `VERSION` and `SHA256SUMS`;
  [Build](build.md#updating-the-vendored-termux-libraries) is the update
  procedure. Do not edit them in place.
- `WifiNetworkSpecifier` (local-only mode) always needs a tap. Both modes need the saved
  passphrase unless the network is open or enhanced open (OWE).
- The TCP scan misses the live port if another scan runs at the same time — hence the
  single-instance guard. Avoid running `scripts/reconnect.sh` while the keepalive is scanning.
  With a serial attached, discovery reads `/proc/net/tcp` instead and no scan races.
- adbd only listens while a Wi-Fi network is connected; with Wi-Fi off there is nothing
  to connect to.
- The ongoing notification lists IPv4 routes only. IPv6 link-local addresses and
  their scope ids are skipped until the route text decides on a bracket/scope format.
- The TLS port in the notification comes from adbd's mDNS advertisement, shown
  only after a loopback connection answers it. mDNS can outlive adbd, so the
  port is re-probed every 10 s and dropped when it stops answering; an
  advertisement that is not yet verified shows `TLS unverified`. The pinned 5555
  word comes from the existing `PinnedPort` probe. Both are display text: they
  do not make a port reachable that adbd is not listening on.
- While the pairing screen is open, the monitor pauses its mDNS resolves so
  `adb pair` owns the framework listener. The TLS port can therefore stay
  `TLS unknown` or on its last state for those seconds; it resolves again on the
  next 10 s tick after the screen closes.

## See also

[README](../README.md) · [Build](build.md) · [Install](install.md) · [Control](control.md) · [Boot](boot.md) · [Architecture](architecture.md) · [Diagnostics](diagnostics.md) · [Reboot verdict](reboot-verdict.md) · [Pre-unlock connect](preunlock-connect.md) · [Termux build](termux-build.md)
