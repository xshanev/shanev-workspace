# Shanev Space

**One application. Multiple websites. Multiple accounts. Independent sessions. Centralized notifications.**

Shanev Space is a native Android multi-account website workspace manager.
Add any website, create several account sessions for it, switch between
accounts instantly, and collect notifications per website account — all in
one standalone app. No server, no VPS, no hosted dashboard, no Shanev
account.

| | |
|---|---|
| Package | `id.web.shanev.space` |
| Version | 1.0.0 |
| Language / UI | Kotlin, Jetpack Compose |
| Min Android | 8.0 (API 26) |
| Target / compile SDK | 36 |
| Build | Gradle Kotlin DSL, version catalog |

## Features

- **Website workspaces** — add arbitrary websites (HTTPS preferred, HTTP
  warned), automatic favicon fetched from the site itself, optional custom
  icon symbol and description, edit/rename/delete with confirmation.
- **Multiple accounts per website** — add account, log in on the real
  website, the username is detected from public page markers when possible
  (otherwise you name it), rename, custom icon, remove, clear data,
  per-account notification settings.
- **Genuine session isolation** — every account gets its own AndroidX WebKit
  multi-profile (see below). Switching accounts never clears cookies and
  never mixes storage.
- **Custom website viewer** — no permanent address bar; favicon + site +
  account header, compact Back / Forward / Refresh / Home / More toolbar,
  account switcher, copy/share/open-externally, desktop-site toggle,
  bookmarks, website/account information, correct Android back and gesture
  handling, loading progress, SSL and Safe Browsing protection.
- **Notification center** — grouped by website and account, All / Unread /
  per-website filters, mark read / mark all / delete / clear history,
  unread badge, Android notification channels per website, grouping, sound
  and vibration settings, tap to open the exact account session (and the
  notification URL when known).
- **Downloads and uploads** — system DownloadManager with the account's own
  cookies, Android file picker for uploads (including multiple files and
  accept-type filtering).
- **Settings** — dark (default) / light / system theme, accent colour,
  Inter or Plus Jakarta Sans (bundled), JavaScript, desktop-by-default,
  third-party cookies, default homepage, download confirmation,
  notification controls, badge-polling interval, app lock (PIN +
  biometrics/device credential), cache and per-account data management,
  about / licenses / privacy.
- **Premium design** — deep black, charcoal surfaces, electric amethyst
  accent, silver typography, grouped cards, floating iOS-inspired bottom
  navigation, Lucide vector icons, designed empty states. No emoji icons.

## Session isolation (how it works, and its limits)

Android WebView instances normally share one cookie jar and storage area.
Shanev Space does **not** rely on multiple WebView instances. It uses the
AndroidX WebKit **Multi-Profile API**:

- `ProfileStore.getOrCreateProfile(profileId)` creates a named profile per
  account. Profile ids are random UUIDs, unique in the database, and never
  reused for another account.
- `WebViewCompat.setProfile(webView, profileId)` binds the WebView to that
  profile **before** anything loads.
- Each profile owns its own `CookieManager`, `WebStorage`
  (localStorage / IndexedDB / service-worker storage), cache and
  geolocation permissions. Logging into one account cannot authenticate
  another.
- Deleting an account destroys its WebView and deletes its profile.
  Clearing account data clears only that profile. Global cookies are never
  cleared when switching.
- Up to four account WebViews are kept in memory for instant switching;
  eviction or process death loses nothing because the session lives in the
  on-disk profile.

**Compatibility:** Multi-Profile requires Android System WebView 113 or
newer (`WebViewFeature.MULTI_PROFILE`), which is independent of the Android
version and updates through the Play Store. Shanev Space checks support at
runtime. On a device whose WebView is too old it says so plainly in the
viewer and workspace screens, warns before adding a second account, and
falls back to the shared default profile — it never claims isolation it
cannot provide. Updating Android System WebView restores full isolation;
accounts created in fallback mode keep their profile ids and become
isolated from then on (their previously shared cookies stay in the default
profile).

## Notifications (what is real, and what is not)

Android WebView does not implement Web Push or the Notification API.
Shanev Space therefore provides two honest, modular sources and never
claims real-time push:

1. **In-page notifications** — while an account is open, a small shim
   forwards the page's `new Notification(...)` calls into the notification
   center, tagged with the correct website and account. The bridge accepts
   only a title/body, is rate-limited, and exposes no cookies or storage.
   Sites that notify through their page (many chat/community apps) work
   this way. Service-worker `showNotification` and push messages received
   while the app is closed are not supported by WebView.
2. **Badge polling (optional, per account)** — WorkManager periodically
   (15–180 min, network-constrained) fetches the site with that account's
   own cookies and watches the unread badge in the page title, e.g.
   `(3) GitHub`. A growing count creates a notification. This is periodic,
   not real-time, uses one gentle request per opted-in account, and can be
   disabled per account, per website, or globally.

The architecture (`NotificationSource`) allows adding official,
documented website APIs later. Shanev Space never scrapes private
endpoints and never asks for website passwords.

## Security

- HTTPS preferred; plain HTTP requires explicit confirmation; mixed
  content blocked; cleartext blocked by network security config.
- Certificate errors are never bypassed; Safe Browsing is enabled.
- No passwords or tokens are requested, stored, or logged. HTTP-auth
  credentials go straight to the site.
- Session data lives in app-private storage and is excluded from Android
  backup and device transfer.
- File access from web content is disabled; camera/microphone/location
  requests always ask the user first and then request the Android runtime
  permission.
- The only JavaScript bridge is the notification forwarder described
  above.
- App-lock PIN is stored as a salted hash encrypted with an Android
  Keystore AES-256-GCM key; biometrics/device credential also unlock.
- External intents are scheme-filtered (`tel:`, `mailto:`, `intent:` with
  fallback handling, etc.); unknown schemes are blocked.

## Project structure

```
app/src/main/java/id/web/shanev/space/
  MainActivity.kt          entry point, notification deep links
  ShanevApp.kt             Safe Browsing, polling schedule
  data/
    database/              Room entities, DAOs, database
    repository/            SpaceRepository (Room + profile lifecycle)
    preferences/           DataStore settings
  domain/                  URL validation, badge parsing, username detection
  browser/
    profile/               ProfileManager (multi-profile isolation)
    session/               WebViewPool (instant switching)
    website/               WebsiteViewer (toolbar, clients, dialogs)
  notification/            sources, bridge, poster, badge-polling worker
  security/                Keystore-backed PIN crypto
  ui/
    theme/                 design system (colour, type)
    components/            reusable cards, nav, dialogs, switcher
    screens/               Home, Websites, Detail, Notifications, Settings, Lock
    AppRoot.kt             navigation, app-lock gate, deep links
    SpaceViewModel.kt
.github/workflows/android-build.yml
```

## Build

Requirements: JDK 17, Android SDK platform 36 + build-tools 36.0.0.
Dependency versions are pinned in `gradle/libs.versions.toml`
(AGP 8.13.2, Kotlin 2.2.21, Compose BOM 2025.12.01, Room 2.7.2,
AndroidX WebKit 1.15.0, WorkManager 2.10.5, DataStore 1.1.7).

Binary assets (Gradle wrapper jar and the bundled Inter / Plus Jakarta
Sans fonts) are not committed. Fetch them once after cloning:

```bash
pip install fonttools
python3 scripts/fetch-assets.py
```

```bash
./gradlew testDebugUnitTest     # unit tests
./gradlew assembleDebug         # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease       # signed if signing is configured (below)
```

Or open the project in Android Studio and run the `app` configuration.

### Release signing

Never commit keys or passwords. Either create `keystore.properties` in the
project root (git-ignored):

```properties
storeFile=/absolute/path/to/shanev-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

or set environment variables `SHANEV_KEYSTORE_PATH`,
`SHANEV_KEYSTORE_PASSWORD`, `SHANEV_KEY_ALIAS`, `SHANEV_KEY_PASSWORD`.
Without signing configuration, `assembleRelease` produces an unsigned APK.

Generate a keystore with:

```bash
keytool -genkeypair -v -keystore shanev-release.jks -alias shanev \
  -keyalg RSA -keysize 2048 -validity 10000
```

## GitHub Actions

`.github/workflows/android-build.yml` runs on pushes to `main`, pull
requests, manual dispatch, and `v*` tags. It sets up JDK 17 and the Android
SDK, caches Gradle, runs unit tests, builds the debug APK, and uploads it
as the `shanev-space-debug-apk` artifact — downloadable directly from
GitHub, no hosting required.

For signed releases, add these repository secrets:

| Secret | Value |
|---|---|
| `SHANEV_KEYSTORE_BASE64` | `base64 -w0 shanev-release.jks` |
| `SHANEV_KEYSTORE_PASSWORD` | keystore password |
| `SHANEV_KEY_ALIAS` | key alias |
| `SHANEV_KEY_PASSWORD` | key password |

When present, CI also builds and uploads the signed release APK. Pushing a
tag such as `v1.0.0` publishes the APK to GitHub Releases.

## Testing

Automated:

- Unit tests (`app/src/test`): URL validation/normalisation, badge parsing,
  username-result parsing, profile-id uniqueness.
- Instrumented tests (`app/src/androidTest`): Room relations, cascade
  deletes, unique profile ids. Run with `./gradlew connectedAndroidTest`
  on a device/emulator.

Manual QA checklist (device with WebView 113+):

1. Add a website (e.g. `github.com`) — favicon appears, HTTPS is used.
2. Add two accounts, log into different users, switch repeatedly — each
   stays signed in as itself.
3. Force-stop and reopen — sessions are restored.
4. Back/forward/refresh/home/more all behave; system back walks WebView
   history before leaving the viewer.
5. Open a chat site that uses page notifications — notification arrives
   tagged with the right account; tapping it reopens that account.
6. Enable badge polling for an account; use “check now” in Notifications.
7. Delete an account — only its session is gone; the other account is
   untouched. Clear account data — logged out, account row remains.
8. Airplane mode — error state with retry. Invalid URL — inline error.
   Self-signed site — SSL block dialog, no bypass.
9. Upload a file, download a file, toggle desktop site, bookmark a page.
10. Enable app lock, background the app, reopen — PIN/biometric required.

## Known limitations

- No Web Push while the app is closed (WebView limitation, see above).
- Username auto-detection is best-effort; some sites expose no public
  identity marker, so the account is named manually.
- `blob:`/`data:` downloads generated inside a page cannot be saved.
- Some sites block WebView sign-in (e.g. Google's embedded-webview policy
  for certain flows); use “Open in external browser” for those, noting the
  external browser has its own session.
- Multi-profile isolation needs WebView 113+ (see above).

## Licenses

Kotlin/Jetpack Compose/AndroidX (Apache 2.0), Lucide icons (ISC),
Inter and Plus Jakarta Sans (SIL OFL 1.1). Fonts and icons are bundled in
the APK; nothing is loaded from a CDN at runtime.
