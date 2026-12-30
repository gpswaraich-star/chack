#!/bin/bash
# Builds android/build/Chack.apk without Android Studio or Gradle.
# Needs Java 17+. Downloads the open-source build parts (about 230 MB) into build/parts once.
set -euo pipefail
cd "$(dirname "$0")"
parts=${PARTS:-build/parts}
mkdir -p "$parts" build
google=https://dl.google.com/android/maven2/com/android/tools
fw=16-robolectric-13921718-2 aapt=9.5.3-16666295
case "$(uname -s)" in Darwin) os=osx;; Linux) os=linux;; *) echo "Unsupported system"; exit 1;; esac
get() { [ -s "$parts/$1" ] || { curl -fL --progress-bar -o "$parts/$1.tmp" "$2" && mv "$parts/$1.tmp" "$parts/$1"; }; }
get android-all.jar "https://repo1.maven.org/maven2/org/robolectric/android-all/$fw/android-all-$fw.jar"
get r8.jar "$google/r8/9.6.3/r8-9.6.3.jar"
get apksig.jar "$google/build/apksig/9.5.3/apksig-9.5.3.jar"
get aapt2.jar "$google/build/aapt2/$aapt/aapt2-$aapt-$os.jar"
[ -f "$parts/aapt2" ] || unzip -oq "$parts/aapt2.jar" aapt2 -d "$parts"
chmod +x "$parts/aapt2"

w=build/work
rm -rf "$w"; mkdir -p "$w"/{gen,classes,dex}
"$parts/aapt2" compile --dir res -o "$w/res.zip"
"$parts/aapt2" link -I "$parts/android-all.jar" --manifest AndroidManifest.xml --java "$w/gen" \
  --auto-add-overlay -o "$w/app.apk" "$w/res.zip"
javac -nowarn --release 11 -encoding UTF-8 -cp "$parts/android-all.jar" -d "$w/classes" \
  $(find src "$w/gen" -name '*.java') 2>&1 | grep -v '^Note:' || [ "${PIPESTATUS[0]}" = 0 ]
java -cp "$parts/r8.jar" com.android.tools.r8.D8 --release --min-api 29 --lib "$parts/android-all.jar" \
  --output "$w/dex" $(find "$w/classes" -name '*.class')
(cd "$w/dex" && zip -q ../app.apk classes.dex)

# Updates install over the old version only when signed with the same key, so keep this file.
if [ ! -f chack.keystore ]; then
  keytool -genkeypair -keystore chack.keystore -storetype PKCS12 -storepass chack-local -alias chack \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Chack" 2>/dev/null
fi
java -cp "$parts/apksig.jar" tools/Sign.java "$w/app.apk" build/Chack.apk chack.keystore
echo "Built $PWD/build/Chack.apk"
