#!/data/data/com.termux/files/usr/bin/bash
# Pin adbd to a fixed TCP port, so `adb connect <phone>:5555` keeps working
# after adbd restarts instead of chasing a new random port every time.
#
# Why this is a script and not app code: `adb tcpip 5555` is an adb service
# request, so it needs an adb client and a key adbd accepts. The keeper app has
# neither; this phone's Termux adb is paired with adbd already. The app only
# decides when to run this — it calls it through Termux's RUN_COMMAND API, so
# allow-external-apps=true and the RUN_COMMAND permission are required (README).
#
# Usage:  ./scripts/pin-adb-port.sh
#   ADB_PIN_PORT   port to pin (default 5555)
# Log:    pin-adb-port.log (at the checkout root, where it lived before the
#         script moved into scripts/)
# Exit:   0 pinned, 1 nothing to attach to (wireless debugging off / no adbd)
# Result: the last stdout line is machine readable, for the app:
#   RESULT pinned=5555 | RESULT skipped=running
#   RESULT error=no-adbd | RESULT error=port-closed port=5555

set -u
SCRIPT_DIR=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd) || exit 1
cd "$SCRIPT_DIR" || exit 1
# The log and the pid file stay at the checkout root (one level up from
# scripts/), or beside the script in a flat copy install, where they were
# before the move.
if [ "$(basename "$SCRIPT_DIR")" = scripts ]; then
    STATE_DIR=$(CDPATH='' cd -- "$SCRIPT_DIR/.." && pwd) || exit 1
else
    STATE_DIR=$SCRIPT_DIR
fi
# shellcheck source=discover.sh
. "$SCRIPT_DIR/discover.sh" || exit 1

PORT=$ADB_PIN_PORT
LOG="$STATE_DIR/pin-adb-port.log"

log() {
    echo "$(date '+%H:%M:%S') $*" >> "$LOG"
    if [ "$(wc -c < "$LOG" 2>/dev/null || echo 0)" -gt 100000 ]; then
        tail -n 300 "$LOG" > "$LOG.tmp" && mv "$LOG.tmp" "$LOG"
    fi
}

# The app retries on a timer and a scan is expensive; never run two copies.
# A flock is unusable here: the forked adb server inherits the lock fd.
PIDFILE="$STATE_DIR/.pin-adb-port.pid"
if [ -f "$PIDFILE" ]; then
    old=$(cat "$PIDFILE" 2>/dev/null)
    if [ -n "${old:-}" ] && tr '\0' ' ' < "/proc/$old/cmdline" 2>/dev/null | grep -q pin-adb-port; then
        log "already running (pid $old), exiting"
        echo "RESULT skipped=running"
        exit 0
    fi
fi
echo $$ > "$PIDFILE"
trap 'rm -f "$PIDFILE"' EXIT

state_of() {
    adb devices 2>/dev/null | awk -v a="127.0.0.1:$1" '$1==a{print $2}'
}

pinned() {
    [ "$(state_of "$PORT")" = device ]
}

if pinned; then
    log "already pinned on $PORT"
    echo "RESULT pinned=$PORT"
    exit 0
fi

# adb keeps serials it can no longer reach as "offline", and one of them can be
# named like the port we are about to use.
adb devices 2>/dev/null | awk '$2=="offline"{print $1}' | while read -r s; do
    adb disconnect "$s" >/dev/null 2>&1
done

# try_tcpip <port>: attach to adbd there and ask it to listen on $PORT instead.
# Returns 0 once adbd said yes (the old serial goes offline; that is expected).
try_tcpip() {
    local port="$1"
    [ "$port" = "$PORT" ] && return 1
    [ "$port" = "5037" ] && return 1
    discover_connect "$port" 5 || return 1
    log "attached to adbd on $port"
    if ! timeout 10 adb -s "127.0.0.1:$port" tcpip "$PORT" >/dev/null 2>&1; then
        log "tcpip $PORT refused on $port"
        adb disconnect "127.0.0.1:$port" >/dev/null 2>&1
        return 1
    fi
    adb disconnect "127.0.0.1:$port" >/dev/null 2>&1
    return 0
}

# 1. A serial the keepalive already holds (cheapest, usually the TLS port).
# 2. The port adbd advertises over mDNS (adb-connect from adb-harness).
# 3. The shared discovery helper: the phone's TCP table when a serial is
#    attached (one round trip), otherwise a scan of the shared range.
found=""
for port in $(adb devices 2>/dev/null | awk '$2=="device"{print $1}' | awk -F: 'NF>1{print $NF}'); do
    if try_tcpip "$port"; then found=1; break; fi
done
if [ -z "$found" ]; then
    mdns_ports=$(discover_mdns 3)
    mdns_status=$?
    if [ "$mdns_status" -eq 3 ]; then
        log "mdns unavailable (adb-connect/adb-harness); falling back to the TCP table/scan"
    fi
    for port in $mdns_ports; do
        if try_tcpip "$port"; then found=1; break; fi
    done
fi
if [ -z "$found" ]; then
    log "discovering adbd in $PORT_START-$PORT_END"
    for port in $(discover_ports); do
        if try_tcpip "$port"; then found=1; break; fi
    done
fi

if [ -z "$found" ]; then
    log "no adbd to attach to (wireless debugging off, or no Wi-Fi link)"
    echo "RESULT error=no-adbd"
    exit 1
fi

for _ in 1 2 3 4 5; do
    if pinned; then
        log "pinned: 127.0.0.1:$PORT"
        echo "RESULT pinned=$PORT"
        exit 0
    fi
    timeout 5 adb connect "127.0.0.1:$PORT" >/dev/null 2>&1
    sleep 1
done

log "port $PORT did not come up after tcpip"
echo "RESULT error=port-closed port=$PORT"
exit 1
