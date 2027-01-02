# Chack

From Punjabi "chuk lai": pick it up, take it.

Copy text or a picture on your computer and paste it on your Android phone, and the other way round. Works with Mac, Windows
and Linux, in any combination. Devices connect directly.
There is no account, no server and no cloud storage: every device keeps its own copy of the history.

**[Download the latest version](https://github.com/gpswaraich-star/chack/releases/latest)**: `Chack-mac.zip` for the Mac, `Chack.apk` for the phone,
the `.msi` for Windows and the `.deb` for Linux.

Needs macOS 14 or later (Intel or Apple silicon) and Android 10 or later. Bluetooth needs a Mac and
Android 12 or later. Windows 10 or 11, or Ubuntu 22.04 or later, on a normal 64-bit PC. Windows and Linux are new, so treat them as
a beta. Other Linux systems that use `.deb` files may work but aren't tested.

## Setup (once)

**Mac**

1. Unzip `Chack-mac.zip`, drag **Chack** to Applications and open it.
2. macOS says it can't check the app, because it isn't signed with an Apple developer certificate. Go to System Settings >
   Privacy & Security, scroll down and click **Open Anyway**.
3. Click the clipboard icon in the menu bar. Choose an email and a password of at least 10 characters. No account is created
   anywhere: they only make the key your devices share.
4. Allow local network and Bluetooth access.
5. Chack opens by itself when the Mac starts. To change that, use **Open at login** in the gear menu.

**Windows**

1. Open the `.msi`. Windows may say it protected your PC, because the app isn't signed with a paid certificate: choose **More
   info**, then **Run anyway**.
2. Open Chack and enter the same email and password as on your other devices.
3. If Windows Firewall asks, allow **private networks**. Without that, phones can't reach the PC.

**Linux (Ubuntu)**

1. In the folder with the download, run `sudo apt install ./chack_1.5.0_amd64.deb`.
2. Open **Chack** from the apps and enter the same email and password as on your other devices.
3. If you've turned on Ubuntu's firewall, run `sudo ufw allow 47821/tcp` and `sudo ufw allow 5353/udp`.

On both, Chack opens at login (change that in its menu) and **Ctrl+Alt+V** opens it from anywhere. On Linux the shortcut is set up
on GNOME, Ubuntu's normal desktop; elsewhere, add one for `/opt/chack/bin/Chack` yourself.

**Phone**

1. Open `Chack.apk` on the phone and allow the install. Play Protect may warn that it doesn't know the app.
2. Enter the same email and password. Allow notifications, nearby devices and background use.
3. Keep both close together, on the same Wi-Fi if you can, until the phone says it's connected.
4. For automatic screenshots, turn on **Send new screenshots automatically** and choose **Allow all**.

## Using it

- **Mac:** press **⌃⌘V** or click the menu-bar icon for the history. ↩ or ⌘1-9 uses a clip, ⌘P pins it, ⌘⌫ deletes it.
- **Windows and Linux:** press **Ctrl+Alt+V**. Enter or a click copies a clip, then paste it. Ctrl+P pins it, Ctrl+Delete deletes it.
- **Computer to phone:** automatic. Copy on the computer, paste on the phone.
- **Phone screenshots to computer:** automatic once turned on. Only the Screenshots folder is sent.
- **Phone text to computer:** Android doesn't let apps read the clipboard in the background. Select text and choose
  **Send to computer** (it may be under ⋮), or tap the **Send clipboard** Quick Settings tile, or open Chack.
- **Links on the phone:** tap a clip to copy it, or ↗ to open it.
- **Other pictures:** Share, then **Chack** or **My computer**. Copying a picture isn't enough on its own, for the same reason as text.

Clips are grouped by day with only Today open, and Pinned on top. They vanish 30 days after they were last copied unless pinned
(sooner only past 2,000 clips or 200 pictures). Pictures over 6 MB are sent as a
smaller JPEG. Other files and videos are not synced.

## How it connects

The phone uses the same Wi-Fi when it can, which is fastest and works without internet. With no shared Wi-Fi and a Mac nearby it
switches to Bluetooth, within about 10 metres and without pairing, and goes back to Wi-Fi when that returns. Bluetooth is fine for text but slow
for pictures, and needs Android 12 or later. Nothing goes over the internet.

If the devices are apart or the computer is asleep, copies wait and arrive when they meet again. Several phones can link to one
computer, and several computers link to each other. Clips are passed on, so everything reaches everyone. Two phones need a computer
between them.

## Privacy

The email and password never leave your devices. They make the key that encrypts everything sent (AES-256-GCM), so they
can't be
recovered. Forgot it? Linked devices keep working, and **Change password** in the menu on a computer sets a new one without the
old one (on the Mac, after Touch ID or your Mac password). Then choose Change password on each other device. Clips and pins stay. On computers the history is stored encrypted. The
key is in the Keychain on a Mac, protected by your Windows account on Windows, and on Linux in a file only your user can read. On the
phone, pictures are kept in the app's private storage. Copies that password managers mark as secret are skipped.

## Building

`mac/build.sh` needs Apple's Command Line Tools. `android/build.sh` needs Java 17+. `./test.sh` runs the tests.
`desktop/build.sh` needs Java 25 and makes the installer for the system it runs on, and `desktop/test.sh` tests that app. It shares its
core with the Android app. Every push is checked on real Windows, Ubuntu and Mac machines, see `.github/workflows/check.yml`.
The first Android build makes its own signing key, `android/chack.keystore`. Keep it private and backed up: updates must be
signed with the same key, so your own build won't install over the released one.

## Licence

Free and open source under the [MIT licence](LICENSE). Use it, change it, share it or sell it. Just keep the licence text with any
copy of the code. It comes with no warranty.
