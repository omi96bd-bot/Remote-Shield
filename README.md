# Remote Shield v2.0
Control your Android phone from a browser (same Wi-Fi) with PIN login + Touch Protection.

## Build (GitHub)
Push everything to a repo -> Actions -> "Build APK" -> download `RemoteShield-debug-apk`.

## Phone setup
1. Overlay permission  2. Accessibility ON  3. Notification access (optional, for OTP view)  4. Start (allow screen capture)
Open the address shown in the app (or scan the QR) in a browser on the same Wi-Fi.

## Features
Navigation, tap/long-press/swipe, scroll wheel, zoom +/-, keyboard capture, text/paste, clipboard (PC -> phone),
wake/lock/power menu, volume, screenshot + screen recording (in browser), quality/FPS control,
app launcher, file upload (-> Downloads/RemoteShield), notification + OTP viewer, battery/storage info,
Touch protection (transparent overlay + min brightness; emergency exit: 5 taps top-left),
login alert notification, Disconnect-all, Telegram bot (/shield_on /shield_off /status /kick).

## Access from outside your Wi-Fi
Install Tailscale on phone + PC and open `http://<phone-tailscale-ip>:8080`, or run a Cloudflare Tunnel.
