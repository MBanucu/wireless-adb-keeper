#!/data/data/com.termux/files/usr/bin/bash
# Deprecated: the script moved to scripts/discover.sh. Kept so an un-migrated
# Termux checkout keeps working for one release. Sourcing-compatible on
# purpose: discover.sh is sourced, so this shim must leave the functions in the
# caller's shell instead of exec'ing a child. Update the caller; this shim is
# removed in the next one.
_discover_shim_dir=$(CDPATH='' cd -- "$(dirname -- "${BASH_SOURCE[0]:-$0}")" && pwd) || exit 1
. "$_discover_shim_dir/scripts/discover.sh"
_discover_shim_status=$?
unset _discover_shim_dir
return "$_discover_shim_status" 2>/dev/null || exit "$_discover_shim_status"
