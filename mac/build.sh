#!/bin/bash
# Builds mac/build/Chack.app. Needs only Apple's Command Line Tools.
set -euo pipefail
pids=()
cd "$(dirname "$0")"
app=build/Chack.app
rm -rf "$app"
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources"
# One app for Apple silicon and Intel Macs.
for arch in arm64 x86_64; do
  swiftc -O -swift-version 5 -parse-as-library -target "$arch-apple-macosx14.0" Sources/*.swift -o "build/$arch" & pids+=($!)
done
for p in "${pids[@]}"; do wait "$p"; done
lipo -create build/arm64 build/x86_64 -output "$app/Contents/MacOS/Chack"
rm build/arm64 build/x86_64
cat > "$app/Contents/Info.plist" <<'P'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleIdentifier</key><string>app.chack.mac</string>
<key>CFBundleName</key><string>Chack</string>
<key>CFBundleExecutable</key><string>Chack</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>CFBundleShortVersionString</key><string>1.4.1</string>
<key>CFBundleVersion</key><string>6</string>
<key>LSMinimumSystemVersion</key><string>14.0</string>
<key>LSUIElement</key><true/>
<key>NSLocalNetworkUsageDescription</key><string>Lets your phone and Mac share the clipboard directly when they are on the same Wi-Fi.</string>
<key>NSBluetoothAlwaysUsageDescription</key><string>Lets your phone and Mac share the clipboard when they are near each other without a shared Wi-Fi.</string>
<key>NSBonjourServices</key><array><string>_chack._tcp</string></array>
</dict></plist>
P
codesign --force --sign - "$app"
codesign --verify --deep --strict "$app"
rm -f build/Chack-mac.zip
ditto -c -k --norsrc --noextattr --keepParent "$app" build/Chack-mac.zip  # for sharing
echo "Built $PWD/$app and Chack-mac.zip"
