#!/bin/bash
# Builds the installer for the system it runs on: build/chack_*.deb on Ubuntu, build/Chack-*.msi on Windows (in Git Bash).
# Needs Java 25, and on Windows the WiX toolset.
set -euo pipefail
cd "$(dirname "$0")"
. ./libs.sh
version=1.5.0
w=build/work; rm -rf "$w"; mkdir -p "$w"/{classes,input,icons}
javac -nowarn -encoding UTF-8 -cp "$libs/*" -d "$w/classes" "${core[@]}" src/app/chack/*.java package/Icons.java
java -Djava.awt.headless=true -cp "$w/classes$sep$libs/*" app.chack.Icons "$w/icons"
rm "$w"/classes/app/chack/Icons.class
jar --create --file "$w/input/chack.jar" --main-class app.chack.Desktop -C "$w/classes" .
cp "$libs"/*.jar package/*.txt ../LICENSE "$w/input/"
case "$(uname -s)" in
  Linux) own=(--type deb --icon "$w/icons/Chack.png" --linux-package-name chack --linux-shortcut --linux-app-category utils
              --linux-deb-maintainer "gpswaraich-star@users.noreply.github.com" --resource-dir package/linux);;
  MINGW*|MSYS*) own=(--type msi --icon "$w/icons/Chack.ico" --win-per-user-install --win-menu --win-shortcut
              --win-upgrade-uuid 6f0c3a52-2b0e-4d0c-9f0f-6c1a7c4b9e15);;
  *) own=(--type app-image);;
esac
rm -rf build/Chack.app build/*.deb build/*.msi
jpackage --name Chack --app-version "$version" --description "Shared clipboard for your phone and computers" --vendor Chack \
  --copyright "MIT licence" --input "$w/input" --main-jar chack.jar --main-class app.chack.Desktop --dest build \
  --add-modules java.desktop,java.logging --jlink-options "--strip-debug --no-header-files --no-man-pages --compress zip-6" \
  --java-options "--enable-native-access=ALL-UNNAMED" --java-options "-Xmx512m" --java-options "-XX:+UseSerialGC" --java-options "-Xshare:auto" "${own[@]}"
ls -lh build | grep -E 'Chack|chack' | awk '{print "Built", $5, $NF}'
