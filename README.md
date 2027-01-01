<p align="center">
  <img src="site/logo.png" width="140" alt="Shanev Space logo">
</p>

# Shanev Space

[English](README.md) · [Bahasa Indonesia](README.id.md)

**One application. Multiple websites. Multiple accounts. Independent sessions. Centralized notifications.**

Shanev Space is a free, open-source Android app for people who use several
accounts on the same websites. Add any website, sign in with as many
accounts as you need, and switch between them instantly — each account
keeps its own separate login session, so accounts never mix. Everything
stays on your phone: no server, no Shanev account, no analytics.

[![Download APK](https://img.shields.io/badge/Download-APK%20(v1.0.15)-8b5cf6?style=for-the-badge&logo=android&logoColor=white)](https://github.com/xshanev/shanev-workspace/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue?style=for-the-badge)](LICENSE)
[![Website](https://img.shields.io/badge/Website-shanevspace.pages.dev-8b5cf6?style=for-the-badge)](https://shanevspace.pages.dev)

> Android 8.0+ · arm64 (64-bit) devices only · ~28 MB APK (includes the bundled Mihomo proxy core) · MIT licensed · Created by [xshanev](https://github.com/xshanev)

> **Official source only.** Shanev Space is distributed only through
> [shanevspace.pages.dev](https://shanevspace.pages.dev) and the official
> [GitHub Releases](https://github.com/xshanev/shanev-workspace/releases).
> It is not on the Google Play Store or any third-party APK site.

## Who is it for?

If you have ever searched for a way to use **multiple accounts on the same
website on Android** without logging out, a **multi-account browser for
Android** with **separate sessions per account**, or an **app cloner
alternative for websites** that does not duplicate whole apps — that is
exactly what Shanev Space does. It is also handy as a **second account
manager** for AI tools, social media, email and work dashboards: keep a
personal and a work account signed in side by side, switch in one tap,
and get all their notifications in one place. Unlike dual-app cloners it
works with any website, and unlike a normal browser's private tabs, the
sessions persist and stay isolated.

Dalam Bahasa Indonesia: aplikasi **akun ganda satu aplikasi** untuk
**login banyak akun di satu website** di Android, **browser multi akun**
dengan **sesi terpisah per akun**, alternatif **dual app / aplikasi
ganda** untuk website tanpa clone aplikasi. Cocok untuk **dua akun
WhatsApp Web, Telegram Web, Instagram, Gmail, ChatGPT, Claude** dan
dashboard kerja dalam satu aplikasi.

## Screenshots

<p align="center">
  <img src="docs/screenshots/home.png" width="220" alt="Shanev Space multi-account Android workspace home dashboard">
  <img src="docs/screenshots/websites.png" width="220" alt="Multiple accounts per website with isolated sessions on Android">
  <img src="docs/screenshots/add-website.png" width="220" alt="Add website">
  <img src="docs/screenshots/settings.png" width="220" alt="Settings">
  <img src="docs/screenshots/lock.png" width="220" alt="App lock">
</p>

## Features

- **Multi-account workspaces** — add any website (favicon is fetched from
  the site itself), then add multiple accounts per website. You sign in on
  the real website; Shanev Space never asks for or stores your password.
- **Genuine session isolation** — every account runs in its own AndroidX
  WebKit profile with separate cookies, local storage, IndexedDB and
  cache. Switching accounts never clears cookies and never mixes logins.
- **Guided spotlight tour** — on first launch, a spotlight tour highlights
  the real buttons and tabs step by step. Skip it anytime, and replay it
  later from Settings.
- **Centralized notifications** — one notification center grouped by
  website and account, with filters, unread badge, per-website Android
  notification channels, and real status-bar notifications. Tap a
  notification to open the exact account. A Home banner reminds you to
  allow notification permission, and turning notifications on opens the
  Android permission prompt (or system settings if permanently denied).
- **Update notifications** — when a new version is available you get both
  an in-app dialog and an Android notification: **Update**, **Later**, or
  **Don't show this version again**.
- **Link preview panel** — cross-site links open as a preview sheet with a
  full-page button, instead of losing your place.
- **Edit URL** — change the current page address right from the viewer
  More menu, prefilled with the current URL.
- **Fullscreen + edge pill** — hide the app UI and use the website like a
  native app; a soft-black assistive pill stuck to the screen edge brings
  the controls back. The status bar stays, like a real app.
- **Picture-in-picture** — shrink the open space to a floating window when
  you leave the app (optional, per settings).
- **Live websites stay live** — streaming and live-updating pages are
  woken up (visibility/focus/online events) when you return to a
  workspace, so responses keep flowing instead of stalling until refresh.
- **Developer tools** — built-in Eruda overlay that survives page changes,
  plus a native DevTools panel: preserved console and network logs,
  copy-as-cURL / copy-as-fetch, copy all as cURL, and HAR export.
- **Downloads and uploads** — system DownloadManager with the account's
  own cookies; `blob:`/`data:` downloads generated inside a page (for
  example a site's "save image" button) are saved to the Downloads folder
  like a normal browser; file picker uploads including multiple files.
- **Backup export/import** — export your websites, accounts and cookies to
  a file and import them on another phone. Treat the file like a
  credential. (Local storage/IndexedDB cannot be exported from WebView, so
  some sites may ask you to sign in once after import.)
- **App lock** — PIN plus biometrics or device credential, re-locks when
  the app goes to the background.
- **In-app updates** — check for and install new releases from inside the
  app, straight from GitHub Releases.
- **Premium, lightweight UI** — deep black, amethyst accent, liquid-glass
  bottom navigation, splash animation with the name appearing letter by
  letter, Inter / Plus Jakarta Sans, Lucide icons. No emoji icons, no
  heavy effects.
- **Developer credit** — Settings → Open-source licenses shows the
  developer profile card, the full MIT license text, and links to GitHub
  and the WhatsApp channel.

## How session isolation works (and its limits)

Android WebView instances normally share one cookie jar. Shanev Space does
not rely on multiple WebView instances — it uses the AndroidX WebKit
**Multi-Profile API**:

- Each account gets a named profile (`ProfileStore.getOrCreateProfile`)
  with a random, never-reused ID, bound to its WebView
  (`WebViewCompat.setProfile`) before anything loads.
- Each profile owns its own `CookieManager`, `WebStorage`
  (localStorage / IndexedDB / service-worker storage), cache and
  geolocation permissions.
- Deleting an account deletes its profile. Clearing account data clears
  only that profile. Global cookies are never cleared when switching.

**Requirement:** Multi-Profile needs Android System WebView **113 or
newer** (updates via the Play Store, independent of your Android
version). On an older WebView the app says so plainly, warns before you
add a second account, and never claims isolation it cannot provide.

## Notifications — honest limits

Android WebView has no Web Push. Shanev Space provides two real sources
and never claims real-time push:

1. **In-page notifications** — while an account is open, the page's
   `new Notification(...)` calls are forwarded to the notification center
   and posted as Android status-bar notifications, tagged with the right
   website and account.
2. **Badge polling (optional)** — periodically (15–180 min) fetches the
   site with that account's cookies and watches the unread badge in the
   page title, e.g. `(3) GitHub`. Periodic, not real-time.

Status-bar notifications need the Android notification permission; the
app asks for it properly and never crashes if you decline. App-update
notifications use their own channel and appear once per version.

## Privacy

- Everything stays on your device. No server, no account system, no
  analytics.
- Website passwords are never requested or stored. You sign in on the
  website itself.
- Session data is app-private and excluded from Android backup and device
  transfer.
- Certificate errors are never bypassed; Safe Browsing is enabled.
- Favicons are fetched from the website itself, never a third-party
  service.

## Download

Get the latest signed APK from
[GitHub Releases](https://github.com/xshanev/shanev-workspace/releases/latest)
(current: **v1.0.15**), or from the landing page at
[shanevspace.pages.dev](https://shanevspace.pages.dev). After installing,
future updates can be installed from inside the app (Settings → Check for
updates, or the update dialog/notification when a new version appears).
Android may ask you to allow installs from your browser/files app for the
first install — that is normal for APKs outside the Play Store.

## Build from source

Requirements: JDK 17, Android SDK platform 36 + build-tools 36.0.0.
Versions are pinned in `gradle/libs.versions.toml` (AGP 8.13.2,
Kotlin 2.3.10, Compose BOM 2025.12.01, Room 2.7.2, AndroidX WebKit
1.15.0). Package `id.web.shanev.space`, min SDK 26, target SDK 36.

Binary assets (Gradle wrapper jar, bundled fonts, launcher icons
generated from `site/logo.png`) are not committed; fetch them once after
cloning:

```bash
pip install fonttools
python3 scripts/fetch-assets.py
./gradlew testDebugUnitTest   # unit tests
./gradlew assembleDebug       # debug APK
./gradlew assembleRelease     # signed if signing is configured
```

Or open the project in Android Studio. Release signing uses a git-ignored
`keystore.properties` or the `SHANEV_KEYSTORE_*` environment variables —
never commit keys or passwords.

### GitHub Actions

`.github/workflows/android-build.yml` builds on pushes to `main`, manual
dispatch, and `v*` tags: JDK 17, Android SDK, unit tests, debug APK
artifact, signed release APK, and publishing the APK to GitHub Releases
for version tags.

## Known limitations

These are Android WebView platform limits, stated plainly so nothing
surprises you after installing:

- **"Login with Google" does not work inside Space accounts**, because
  Google blocks sign-in from embedded WebViews. Use email/password
  sign-in in Space, or open Google-only websites in your browser (the
  external browser has its own session; it does not carry into Space).
- No Web Push while the app is closed; optional badge polling is
  periodic (15 minutes minimum), not real-time.
- Chrome extensions cannot run in Android WebView.
- No Web Bluetooth, USB, HID, Serial, XR or NFC.
- No FedCM sign-in prompts.
- No screen sharing (`getDisplayMedia`).
- Passkeys only work on websites that accept this app; arbitrary
  websites may reject them.
- DRM video is Widevine L3 only, so HD streams may play at lower
  resolution.
- The proxy/VPN applies to all spaces at once; different accounts
  cannot use different proxies simultaneously.
- Free public VPN nodes are not safe or private: their operators can
  see which sites you visit and your real IP (HTTPS content stays
  encrypted). Use your own trusted config for sensitive logins.
- 32-bit devices are not supported (arm64 only).
- Backup files contain session cookies — treat them like credentials.
  They do not include localStorage/IndexedDB, so some websites may ask
  you to sign in once after restoring.
- Session isolation needs WebView 113+ (see above); on older WebViews
  the app warns instead of pretending.
- Username auto-detection is best-effort; some sites expose no public
  identity marker, so you name the account manually.
- Background workspaces keep their session, but page JavaScript/timers
  may be paused by Android while not visible; returning to the workspace
  wakes the page so live content can reconnect.

## License

MIT — see [LICENSE](LICENSE). Built with Kotlin/Jetpack Compose/AndroidX
(Apache 2.0), Lucide icons (ISC), Inter and Plus Jakarta Sans (SIL OFL
1.1), Eruda (MIT).

## Credit

Created by **xshanev** — [github.com/xshanev](https://github.com/xshanev)

- Source code: https://github.com/xshanev/shanev-workspace
- Website: https://shanevspace.pages.dev
- WhatsApp channel: https://whatsapp.com/channel/0029VbB4Kw8EFeXfeExaXc3Q
