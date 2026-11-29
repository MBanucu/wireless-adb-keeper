#!/data/data/com.termux/files/usr/bin/sh
# Deprecated: the script moved to scripts/adb-keepalive.sh. Kept so an un-migrated
# Termux checkout (and ~/.termux/boot/adb-keepalive) keeps working for one
# release. Update the caller; this shim is removed in the next one.
exec "$(dirname "$0")/scripts/adb-keepalive.sh" "$@"
