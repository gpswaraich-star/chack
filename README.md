# Chack

From Punjabi "chuk lai": pick it up, take it.

Copy text or a picture on your Mac and paste it on your Android phone, and the other way round. Devices connect directly.
There is no account, no server and no cloud storage: every device keeps its own copy of the history.

**[Download the latest version](https://github.com/gpswaraich-star/chack/releases/latest)**: `Chack-mac.zip` for the Mac and `Chack.apk` for the phone.

Needs macOS 14 or later (Intel or Apple silicon) and Android 10 or later. Bluetooth needs Android 12 or later.

## Setup (once)

**Mac**

1. Unzip `Chack-mac.zip`, drag **Chack** to Applications and open it.
2. macOS says it can't check the app, because it isn't signed with an Apple developer certificate. Go to System Settings >
   Privacy & Security, scroll down and click **Open Anyway**.
3. Click the clipboard icon in the menu bar. Choose an email and a password of at least 10 characters. No account is created
   anywhere: they only make the key your devices share.
4. Allow local network and Bluetooth access.
5. Chack opens by itself when the Mac starts. To change that, use **Open at login** in the gear menu.

**Phone**

1. Open `Chack.apk` on the phone and allow the install. Play Protect may warn that it doesn't know the app.
2. Enter the same email and password. Allow notifications, nearby devices and background use.
3. Keep both close together, on the same Wi-Fi if you can, until the phone says it's connected.
4. For automatic screenshots, turn on **Send new screenshots automatically** and choose **Allow all**.

## Using it

- **Mac:** press **⌃⌘V** or click the menu-bar icon for the history. ↩ or ⌘1-9 uses a clip, ⌘P pins it, ⌘⌫ deletes it.
- **Mac to phone:** automatic. Copy on the Mac, paste on the phone.
- **Phone screenshots to Mac:** automatic once turned on. Only the Screenshots folder is sent.
- **Phone text to Mac:** Android doesn't let apps read the clipboard in the background. Select text and choose
  **Send to Mac** (it may be under ⋮), or tap the **Send clipboard** Quick Settings tile, or open Chack.
- **Links on the phone:** tap a clip to copy it, or ↗ to open it.
- **Other pictures:** Share, then **Chack** or **My Mac**. Copying a picture isn't enough on its own, for the same reason as text.

Clips are grouped by day with only Today open, and Pinned on top. They vanish 30 days after they were last copied unless pinned
(sooner only past 2,000 clips or 200 pictures). Pictures over 6 MB are sent as a
smaller JPEG. Other files and videos are not synced.

## How it connects

The phone uses the same Wi-Fi when it can, which is fastest and works without internet. With no shared Wi-Fi it switches to
Bluetooth, within about 10 metres and without pairing, and goes back to Wi-Fi when that returns. Bluetooth is fine for text but slow
for pictures, and needs Android 12 or later. Nothing goes over the internet.

If the devices are apart or the Mac is asleep, copies wait and arrive when they meet again. Several phones can link to one
Mac, and they reach each other through it.

## Privacy

The email and password never leave your devices. They make the key that encrypts everything sent (AES-256-GCM), so they
can't be
recovered. Forgot it? Linked devices keep working, and **Change password** in the Mac's gear menu sets a new one without the
old one, after Touch ID or your Mac password. Then choose Change password (⋮) on each phone. Clips and pins stay. On the Mac the history is stored encrypted. On the
phone, pictures are kept in the app's private storage. Copies that password managers mark as secret are skipped.

## Building

`mac/build.sh` needs Apple's Command Line Tools. `android/build.sh` needs Java 17+. `./test.sh` runs the tests.
The first Android build makes its own signing key, `android/chack.keystore`. Keep it private and backed up: updates must be
signed with the same key, so your own build won't install over the released one.

## Licence

Free and open source under the [MIT licence](LICENSE). Use it, change it, share it or sell it. Just keep the licence text with any
copy of the code. It comes with no warranty.
