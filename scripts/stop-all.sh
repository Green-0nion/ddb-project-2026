#!/usr/bin/env bash
# Stops the processes recorded by scripts/start-all.sh.
set -uo pipefail

cd "$(dirname "$0")/.."

stop() {
    local name="$1"
    local file="out/run/$name.pid"
    if [ ! -f "$file" ]; then
        return
    fi
    local pid
    pid="$(cat "$file")"
    if kill -0 "$pid" 2>/dev/null; then
        kill "$pid" 2>/dev/null || true
        sleep 0.2
        kill -9 "$pid" 2>/dev/null || true
        echo "stopped $name (pid $pid)"
    fi
    rm -f "$file"
}

# Reverse start order.
for name in WC RMCustomers RMCars RMRooms RMFlights TM; do
    stop "$name"
done