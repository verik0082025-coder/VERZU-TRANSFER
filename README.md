# VERZU Transfer

Direct Android-to-Android file transfer over a temporary local Wi-Fi hotspot. No router, SIM card, mobile data, or cloud storage is required.

## Devices
- Sender: Honor X7b (Android 13 expected; minimum supported Android is 10 / API 29).
- Receiver: Tecno Camon 50 (Android 15 or newer should be supported).

## Current MVP
- Create a temporary Local-Only Hotspot on the sender.
- Show a QR code containing the temporary Wi-Fi credentials and connection details.
- Scan the QR code on the receiver and request a direct Wi-Fi connection.
- Select source folders using Android's system folder picker.
- Select a destination folder on the receiver.
- Copy files without recompression and verify each transferred file with SHA-256.
- Keep the app open during a transfer.

## Important limits
This MVP transfers files that the user explicitly selects through Android's Storage Access Framework. It does not copy private application data, installed apps, SMS, call history, contacts stored in accounts, or WhatsApp chat databases. Those require separate Android/OEM migration or app-specific export/restore flows. Android also restricts access to some system folders such as Android/data.

The first version does not yet support resuming a partially transferred file. If the connection drops, files already verified remain in the destination; the unfinished file is marked with a `.verzu-part` suffix. Start the transfer again to retransmit it. Existing completed files are given a numbered name rather than overwritten.

## Build
GitHub Actions builds a debug APK on every push. Open the repository's **Actions** tab, select the latest successful workflow run, and download the **VERZU-Transfer-debug** artifact.

For local Android Studio builds, use JDK 17, Gradle 8.9, and Android SDK platform 35.

## Safety
The app only accepts a connection carrying the one-time token embedded in the QR code. The sender's temporary hotspot is closed when Stop is pressed or the activity is destroyed. Transfer only between devices you control.
