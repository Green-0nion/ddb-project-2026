#!/usr/bin/env bash
# Compiles the project and runs the end-to-end test suite. The suite starts
# and kills its own TM/RM/WC processes, so nothing else may use ports
# 8080-8085 while it runs.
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
exec "$JAVA_BIN" -cp out/classes transaction.test.TestRunner