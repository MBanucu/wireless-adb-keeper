# Images

The pictures the README shows, where they came from and how to make them again.
House rules: [MBanucu/phone-link-proxy#141](https://github.com/MBanucu/phone-link-proxy/issues/141).

| file | alt text | provenance |
|---|---|---|
| `notification-and-pinned-port.png` | Three panels: the ongoing Wireless ADB Keeper notification from an earlier build (before the route text), Developer options with "Use wireless debugging" on, and a terminal where `adb devices` answers `192.168.77.x:5555 device` | Three real stills from a Blackview XPLORE 2 (Android 15, DokeOS 4.2) on 2026-11-30, `adb exec-out screencap` for the phone panels and a host terminal still for the third. Nothing was painted. Top: notification shade (`cmd statusbar expand-notifications`), the keeper's card expanded by its chevron; it predates #111, so current builds name the reachable route there instead of the old mode sentence. Middle: Developer options → Wireless debugging, cropped to the toggle and the device name; the vendor screen's ephemeral `IP address & Port` line and the paired-device list are outside the crop. Bottom: `adb devices` filtered to the TCP transport, last octet masked by the `sed` shown in the picture. 720x646, 76 KB. |

## How the hero was made

The three panels answer the three questions the prose cannot: whether the
notification really stays, whether wireless debugging is on, and whether the
fixed port answers. The port line is the interesting one — the keeper pins
`adbd` to 5555 while the vendor screen keeps advertising its own ephemeral
debugging port, so the terminal is the honest witness for the pin.

```console
$ adb shell cmd statusbar expand-notifications      # then expand the keeper's card
$ adb shell am start -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS
# scroll to Debugging -> Wireless debugging
$ adb devices | grep 5555 | sed "s/192\.168\.77\.[0-9]*/192.168.77.x/"
192.168.77.x:5555	device
```

The phone panels are cropped to their cards: the shade crop keeps only the
keeper's notification, and the settings crop keeps the toggle and the device
name. Neither crop contains the status bar, the SSID, another notification, or
the paired-device list with the host names.

## Not pictured

The DokeOS autostart screen from `install.sh --autostart`, the install output
and the app's own state screen are the issue's supporting pictures and are left
for a follow-up; the hero carries the claim that matters, and the app screen
needs the keeper's own UI rather than a crop of the shade.
