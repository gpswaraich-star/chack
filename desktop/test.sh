#!/bin/bash
# Tests the desktop app. Needs Java 25. "./test.sh link [Mac test port]" or "./test.sh clipboard" (takes over the clipboard).
set -euo pipefail
cd "$(dirname "$0")"
. ./libs.sh
out=build/test-$1; rm -rf "$out"; mkdir -p "$out/classes"
javac -nowarn -encoding UTF-8 -cp "$libs/*" -d "$out/classes" "${core[@]}" src/app/chack/*.java ../android/tests/LinkTest.java tests/DesktopTest.java
mode=$1; shift
[ "$mode" = link ] && set -- "$out/data" "$@"
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 --enable-native-access=ALL-UNNAMED -cp "$out/classes$sep$libs/*" app.chack.DesktopTest "$mode" "$@"
