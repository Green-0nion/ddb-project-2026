#!/usr/bin/env bash
# Compiles all sources into out/classes.
#
# The sources are written at the Java 8 language level so the project runs on
# any JDK from 8 to 21. When compiling with JDK 9+ we pass --release 8, which
# also checks the API usage against Java 8.
set -euo pipefail

cd "$(dirname "$0")/.."

find_javac() {
    if [ -n "${JAVAC:-}" ]; then
        printf '%s\n' "$JAVAC"
        return
    fi
    if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
        printf '%s\n' "$JAVA_HOME/bin/javac"
        return
    fi
    # common Windows install locations used during development
    for candidate in \
        "/c/Program Files/Eclipse Adoptium/jdk-17.0.21.10002-hotspot/bin/javac" \
        "/c/Program Files/Microsoft/jdk-17.0.21.10002-hotspot/bin/javac" \
        "/c/Program Files/Java"/*/bin/javac \
        "/c/Program Files/Eclipse Adoptium"/*/bin/javac
    do
        if [ -x "$candidate" ]; then
            printf '%s\n' "$candidate"
            return
        fi
    done
    command -v javac || {
        echo "javac not found; set JAVA_HOME or JAVAC" >&2
        exit 1
    }
}

JAVAC_BIN="$(find_javac)"
JAVA_BIN="$(dirname "$JAVAC_BIN")/java"

MAJOR="$("$JAVAC_BIN" -version 2>&1 | sed -E 's/^javac ([0-9]+).*/\1/')"
RELEASE=()
if [ -n "$MAJOR" ] && [ "$MAJOR" -ge 9 ] 2>/dev/null; then
    RELEASE=(--release 8)
fi

rm -rf out/classes
mkdir -p out/classes
find src -name '*.java' | sort > out/sources.txt

"$JAVAC_BIN" "${RELEASE[@]}" -encoding UTF-8 -d out/classes @out/sources.txt
echo "compiled $(wc -l < out/sources.txt) files to out/classes (javac $MAJOR, ${RELEASE[*]:-default language level})"
echo "java: $JAVA_BIN"