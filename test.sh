#!/bin/bash
# Tests the Mac code, and the Android code talking to the Mac code. Needs Java 17+ and android/build.sh run once.
set -euo pipefail
cd "$(dirname "$0")"
parts=${PARTS:-$PWD/android/build/parts}
b=$PWD/build; rm -rf "$b"; mkdir -p "$b/classes"
swiftc -swift-version 5 -parse-as-library mac/Sources/{Core,Engine,Images,Lan,Link}.swift mac/Tests/Tests.swift -o "$b/tests" & one=$!
javac -nowarn -encoding UTF-8 -cp "$parts/android-all.jar" -d "$b/classes" android/src/app/*/{Vault,Clip,Engine,Lan}.java android/tests/LinkTest.java & two=$!
wait $one; wait $two
echo "Mac"; "$b/tests" unit "$b/unit"
echo "Android with Mac"
"$b/tests" serve 47899 "$b/serve" & server=$!
trap 'kill $server 2>/dev/null || true' EXIT
sleep 2
java -cp "$b/classes:$parts/android-all.jar" "$(sed -n 's/^package \(.*\);/\1/p' android/tests/LinkTest.java).LinkTest" 47899
