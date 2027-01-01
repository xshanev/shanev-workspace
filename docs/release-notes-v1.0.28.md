Date: 2027-01-02

## What's new
- Choose where downloads are saved: Downloads automatically, ask every time, or a folder you pick.
- Usage ring on Muse account cards.
- Download diagnostics showing which capture strategy won.

## Improved
- Download indicator redesigned in an iOS style and auto-closes after success.
- Realtime AI usage for Muse, Claude and Grok with exact errors when a site changes.
- Latest log export now contains the newest entries.

## Fixed
- Blob downloads from AI sites and iframe file panels now save reliably.
- Previewing a file no longer auto-downloads it; only explicit Download/Save does.
- Identical site and download notifications no longer stack as spam.
- Downloads no longer sit in Waiting forever; a watchdog retries once then explains.

## Security
- Known limitation: "Login with Google" does not work inside Space accounts because Google blocks sign-in from embedded WebViews. Use email/password sign-in in Space, or open Google-only websites in your browser.
- Known limitations: no Web Push while the app is closed (badge polling is periodic, not real-time), no Chrome extensions, no Web Bluetooth/USB/HID/Serial/XR/NFC, no FedCM, and no screen sharing (getDisplayMedia).
- Known limitations: passkeys only work on websites that accept this app, DRM video is Widevine L3 only (HD may play at lower resolution), and 32-bit devices are not supported (arm64 only).
- Known limitations: the proxy/VPN applies to all spaces at once (no different proxy per account simultaneously), free public VPN nodes are not safe or private, and backup files do not include localStorage/IndexedDB so some websites may ask you to sign in once after restoring.
