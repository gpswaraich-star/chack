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
  Linux) own=(--type deb --icon "$w/icons/Chack.png" --linux-package-name chack --linux-app-category utils
              --linux-deb-maintainer "gpswaraich-star@users.noreply.github.com");;
  MINGW*|MSYS*) own=(--type msi --icon "$w/icons/Chack.ico" --win-per-user-install --win-menu --win-shortcut
              --win-upgrade-uuid 6f0c3a52-2b0e-4d0c-9f0f-6c1a7c4b9e15);;
  *) own=(--type app-image);;
esac
rm -rf build/Chack.app build/*.deb build/*.msi
jpackage --name Chack --app-version "$version" --description "Shared clipboard for your phone and computers" --vendor Chack \
  --copyright "MIT licence" --input "$w/input" --main-jar chack.jar --main-class app.chack.Desktop --dest build \
  --add-modules java.desktop,java.logging --jlink-options "--strip-debug --no-header-files --no-man-pages --compress zip-6" \
  --java-options "--enable-native-access=ALL-UNNAMED" --java-options "-Xmx512m" --java-options "-XX:+UseSerialGC" --java-options "-Xshare:auto" "${own[@]}"
if [ "$(uname -s)" = Linux ]; then
  # The menu entry goes in as a plain file: jpackage's own way needs a script that fails on slimmer desktops.
  deb=$(ls build/*.deb); dpkg-deb -R "$deb" "$w/deb"; rm "$deb"
  rm -f "$w"/deb/DEBIAN/{preinst,postinst,prerm,postrm}
  install -Dm644 package/linux/chack.desktop "$w/deb/usr/share/applications/chack.desktop"
  sed -i 's/^Depends: .*/&, libxfixes3, libfontconfig1, xdg-utils/; s/, xdg-utils\(.*\), xdg-utils/\1, xdg-utils/' "$w/deb/DEBIAN/control"
  dpkg-deb --root-owner-group -Zxz -b "$w/deb" "build/chack_${version}_$(dpkg --print-architecture).deb" >/dev/null
fi
ls -lh build | grep -E 'Chack|chack' | awk '{print "Built", $5, $NF}'
