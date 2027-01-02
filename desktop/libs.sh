# Sourced by build.sh and test.sh: fetches the open-source libraries once and checks them.
libs=${LIBS:-$PWD/build/libs}; mkdir -p "$libs"
sha() { if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -c1-64; }
while read -r path sum; do
  f=$libs/$(basename "$path")
  [ -s "$f" ] || { curl -fsSL -o "$f.tmp" "https://repo1.maven.org/maven2/$path" && mv "$f.tmp" "$f"; }
  [ "$(sha "$f")" = "$sum" ] || { echo "$(basename "$path") isn't the expected file"; exit 1; }
done <<'L'
com/formdev/flatlaf/3.8.1/flatlaf-3.8.1.jar bc136f3918381dd9ed31771563494c2aeac23fb1c05b5f639c06d7fae8e23c57
org/jmdns/jmdns/3.6.6/jmdns-3.6.6.jar aebb3b404371a5f009931e57ba3a5c5a66c088b84ff64a9a6f93ae7d6eb4a3a6
org/json/json/20261213/json-20261213.jar a7c05b8479650a14f0cd84efc117682b942d911306960c078f4c4d2cfec31a5c
org/slf4j/slf4j-api/2.0.17/slf4j-api-2.0.17.jar 7b751d952061954d5abfed7181c1f645d336091b679891591d63329c622eb832
org/slf4j/slf4j-nop/2.0.17/slf4j-nop-2.0.17.jar 3716f83649ec66161a2edefd4f49df34d1dd1c51cdcf941996c6987260f0a829
L
case "$(uname -s)" in MINGW*|MSYS*) sep=';'; libs=$(cygpath -m "$libs");; *) sep=:;; esac
core=(../android/src/app/chack/{Vault,Clip,Engine,Lan}.java)
