#!/data/data/com.termux/files/usr/bin/sh
# Deprecated: the script moved to scripts/scan_ports.py. Kept so an un-migrated
# Termux checkout (and ~/.termux/boot/adb-keepalive) keeps working for one
# release. Update the caller; this shim is removed in the next one.
exec python3 "$(dirname "$0")/scripts/scan_ports.py" "$@"
