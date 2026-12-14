#!/usr/bin/env bash
# Starts TM, the four RMs and the WC in the background.
# PIDs go to out/run/, logs to out/logs/.
set -euo pipefail

cd "$(dirname "$0")/.."
bash scripts/build.sh

find_java() {
    if [ -n "${JAVA:-}" ]; then
        printf '%s\n' "$JAVA"
        return
    fi
    if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
        printf '%s\n' "$JAVA_HOME/bin/java"
        return
    fi
    for candidate in \
        "/c/Program Files/Eclipse Adoptium/jdk-17.0.21.10002-hotspot/bin/java" \
        "/c/Program Files/Microsoft/jdk-17.0.21.10002-hotspot/bin/java" \
        "/c/Program Files/Java"/*/bin/java \
        "/c/Program Files/Eclipse Adoptium"/*/bin/java
    do
        if [ -x "$candidate" ]; then
            printf '%s\n' "$candidate"
            return
        fi
    done
    command -v java || {
        echo "java not found; set JAVA_HOME or JAVA" >&2
        exit 1
    }
}

JAVA_BIN="$(find_java)"
mkdir -p out/run out/logs

start() {
    local name="$1"
    shift
    nohup "$JAVA_BIN" -cp out/classes "$@" > "out/logs/$name.log" 2>&1 &
    echo $! > "out/run/$name.pid"
    echo "started $name (pid $(cat "out/run/$name.pid"))"
}

stop_stale() {
    local name="$1"
    if [ -f "out/run/$name.pid" ]; then
        local pid
        pid="$(cat "out/run/$name.pid")"
        if kill -0 "$pid" 2>/dev/null; then
            echo "$name is already running (pid $pid)" >&2
            exit 1
        fi
        rm -f "out/run/$name.pid"
    fi
}

for name in TM WC RMFlights RMRooms RMCars RMCustomers; do
    stop_stale "$name"
done

start TM       transaction.launcher.TmMain
sleep 1
start RMFlights   transaction.launcher.RmMain RMFlights
start RMRooms     transaction.launcher.RmMain RMRooms
start RMCars      transaction.launcher.RmMain RMCars
start RMCustomers transaction.launcher.RmMain RMCustomers
sleep 1
start WC       transaction.launcher.WcMain

echo
echo "data: data/   logs: out/logs/"
echo "stop with: bash scripts/stop-all.sh"