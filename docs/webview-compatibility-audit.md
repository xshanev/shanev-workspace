# Shanev Space — WebView Compatibility Audit

Date: 2026-12-30. Scope: `WebViewSetup`, `WebsiteViewer`, `BrowserScreen`,
`WebPanels` (link preview), `ProfileManager`, `WebViewPool`,
`FileChooserController`, `BlobDownload`, `MainActivity`.
Method: code audit against the A–K spec; only confirmed gaps were changed.
No claim of full Chrome compatibility — Android WebView is a different
product with its own limits (section "Platform limitations").

## Capability table

| Area | Status | Notes |
|---|---|---|
| JavaScript | Supported | Toggleable in Settings, default on |
| DOM Storage / IndexedDB | Supported | `domStorageEnabled`, `databaseEnabled`; per-profile storage |
| Web SQL | Platform-deprecated | Chromium removed it; `databaseEnabled` kept for legacy |
| First-party cookies | Supported | Profile `CookieManager`, flushed on page finish |
| Third-party cookies | Configurable | Default on (AI/auth token flows need it), per-WebView flag on profile + global manager |
| WebSocket / Fetch / XHR | Supported | Native Chromium; renderer kept at important priority, wake-on-resume events for reconnect logic |
| Service Workers | Supported | Explicit passthrough `ServiceWorkerClient`; storage per profile |
| WebAssembly | Supported | Native Chromium |
| Cache | Supported | `LOAD_DEFAULT`; clear-cache actions per account/all |
| Modern JS | Supported | Whatever the installed WebView (113+ recommended) ships |
| Redirects / SPA / History API | Supported | `doUpdateVisitedHistory`, back/forward from WebView history |
| Renderer crash | Handled everywhere | Viewer, Browser, preview all return `true` from `onRenderProcessGone` and recreate/close (see bugs) |
| File upload | Supported | `FileChooserParams.createIntent()` (accept/MIME, single/multiple, capture), exactly-once callback owner |
| Downloads | Supported | DownloadManager with profile cookies + UA; blob/data via in-page bridge; progress via system notification |
| Popups / `target=_blank` | Supported | Preview panel in same profile; nested popups load in preview |
| OAuth popups | Partial | Auth hosts stay in main frame; `window.opener` postMessage flows that require a real second window remain a platform limit |
| Camera/mic (WebRTC) | Supported | Ask-first dialog + Android runtime permission; per-site auto-allow opt-in |
| Geolocation | Supported | `setGeolocationEnabled(true)`, per-origin prompt |
| Notifications | Partial | In-page Notification shim while page open + badge polling; no Web Push while closed |
| Clipboard | Supported | `navigator.clipboard.writeText` to system clipboard; `readText` only after user approval (WebCompat bridge) |
| Web Share | Supported | `navigator.share`/`canShare` backed by the Android share sheet |
| Google Sign-In / FedCM | Partial | Generic Chrome-like UA (no device model); FedCM not available in WebView, sites must fall back |
| Captcha | Best effort | JS + cookies + generic UA; some providers still challenge WebView |
| Desktop mode / viewport | Supported | Desktop UA preset, wide viewport, no overview zoom |
| Account isolation | Supported | AndroidX WebKit multi-profile (WebView 113+), profile bound before load, never recycled across accounts, honest fallback warning |
| SSL | Strict | Always cancel, never bypass; Safe Browsing back-to-safety |
| File access | Restricted | `allowFileAccess=false`, file-URL access off, content access on for upload previews |
| JS bridges | Minimal | DevTools, blob download, notifications, auto-approve; each narrow, validated, rate-limited where relevant |

## Confirmed bugs found and fixed in this audit

1. **Browser tab and link preview had no `onRenderProcessGone`.**
   The platform default returns `false`, which kills the whole app
   process when a renderer dies — a force-close. Both now return
   `true`, log it, and recreate (Browser) or close (preview).
2. **Browser/preview silently denied camera/mic/geolocation** (no
   `onPermissionRequest` / geolocation prompt), so WebRTC and location
   sites failed with no explanation. Browser now asks (dialog +
   runtime permission); preview denies with a toast telling the user
   to open the full page.
3. **Preview panel had no file chooser**, so uploads inside a preview
   did nothing. Now wired through the same exactly-once
   `FileChooserController` + fixed-request-code picker.
4. **Preview/Browser downloads sent no cookies**, so authenticated
   downloads failed or saved a login page. Both now attach the
   profile's cookies, like the viewer already did.
5. **Cross-host sign-in taps were routed into the preview panel**,
   breaking OAuth completion. Known auth hosts (`accounts.*`,
   `login.*`, `auth.*`, `oauth.*`, `sso.*`, Google/Microsoft/Apple/
   OpenAI auth) now stay in the main frame.
6. **Non-http schemes were handed to `ACTION_VIEW` unchecked** in
   Browser/preview (a page could launch arbitrary components), and
   `about:blank` navigation was cancelled. Shared `WebNavigation`
   policy: http/https/about in-page, `intent://` with component
   stripped + fallback, tel/mailto/sms/geo/market to system, rest
   blocked with a toast.
7. **`window.close()` did nothing** in viewer/Browser/preview; now
   closes the viewer/tab/preview. `onJsBeforeUnload` now shows the
   leave-page confirmation instead of being ignored.
8. **Silent SSL/error handling in Browser/preview**: now cancel +
   toast + log, matching the viewer. Safe Browsing hits handled.
9. **Settings hygiene**: `saveFormData` off, file-URL access
   explicitly off, geolocation explicitly on (was implicit).
10. **Crash visibility**: a crash was only a file behind a Settings
    row that copied it. Now the next launch shows a dialog with the
    sanitized detail and Copy / Create GitHub issue / Share / Export;
    Settings gained Latest log + Last crash dialogs with the same
    actions. `latest.log` is a capped (256 KB) sanitized ring buffer.

## Browser-support overhaul (2027-01-01, unreleased)

Triggered by muse.ai console warnings and "normal browser use does
not work" reports. Installed on all three surfaces (account viewer,
Browser tab, link preview) via `WebCompat` + shared navigation policy:

- **Web API shims with real native backing**: Web Share (share sheet),
  async clipboard write / user-approved read, `navigator.vibrate`,
  Wake Lock (`FLAG_KEEP_SCREEN_ON`), `navigator.permissions.query`
  honest states, Storage Access API, element fullscreen fallback,
  video PiP fallback to activity PiP, Notification.requestPermission routed to the Android
  POST_NOTIFICATIONS prompt on every surface (state from Android
  truth; the old denied stub and the viewer granted-always shim are
  gone).
- **Motion sensors**: `DeviceOrientationEvent.requestPermission()` and
  `deviceorientation`/`devicemotion` listeners stream SensorManager
  accelerometer/magnetometer/gyroscope as synthetic events (~10 Hz),
  only after the user approves in a dialog, stopped when listeners are
  removed or native events prove WebView support works. This answers
  the muse.ai "accelerometer is not allowed in this document" class
  of failure for pages that listen for orientation.
- **Permissions**: camera/mic/protected-media/MIDI all prompt (preview
  included; it used to deny silently), geolocation prompts everywhere,
  auto-allow covers protected media + MIDI (no runtime permission).
  HTML5 video fullscreen (`onShowCustomView`) and JS
  alert/confirm/beforeunload dialogs now exist on Browser + preview.
- **Links**: http/https/about/data load in-page; blob/data navigation
  is preview by default (iframe src, plain anchor, window.open,
  location) and downloads only on explicit intent (download
  attribute, save/download/export control, attachment disposition,
  save picker, user choice), each decision logged as
  `[download] intent decision=... reason=...`;
  `intent://` with component stripped + fallback; tel/mailto/sms/geo/
  market and known app schemes go to the system; unknown custom
  schemes launch only if an installed app resolves them (never an
  explicit component); file/content/javascript/chrome stay blocked.
  `window.open`/`target=_blank` popups stay alive into the preview
  sheet, preserving `window.opener`, POST bodies and postMessage.
- **Address bar**: domains, localhost, private/public IPs, IPv6,
  ports, path/query/fragment (fragment preserved), IDN→punycode,
  scheme-relative URLs, percent-encoding of spaces/non-ASCII, custom
  schemes handed to the OS; only phrases become searches
  (`AddressInput`, unit-tested). Local/private targets default http.
- **External entry**: manifest VIEW+BROWSABLE http/https and SEND
  text/plain share target; links/shared text open in the Browser tab
  (URL extracted from shared text); notification deep links unchanged;
  `onNewIntent` (singleTop) handled; initial URL held until the
  Browser WebView exists.
- **Files**: picker grants are persisted (`takePersistableUriPermission`
  + self grant) so slow/large uploads do not lose read access
  mid-upload ("could not read the file"); accept/multiple/capture via
  `FileChooserParams.createIntent()` on every surface.
- **WebSettings**: UTF-8 default encoding, network images/loads on,
  text autosizing, high render priority, focusable WebViews, plus the
  existing JS/DOM/DB/cache/zoom/wide-viewport/mixed-content/safe-
  browsing/geolocation/content-access/multiple-windows/darkening-off/
  third-party-cookies/service-worker set. WebView debugging stays
  debug-build only.

### Console warnings that come from the site, not the app

These muse.ai warnings are harmless and cannot be fixed by any
browser embedding the page; they describe the site's own headers:

- `Permissions-Policy header: Unrecognized feature: bluetooth/hid/usb/
  serial/xr-spatial-tracking/…` — the site lists policy tokens this
  Chromium version does not know; unknown tokens are ignored. It also
  means those device APIs are not available to the page (see limits).
- `resource …muse-logo.svg was preloaded but not used` — site preload
  hint waste; no functional impact.
- `Unrecognized Content-Security-Policy directive navigate-to/webrtc`
  — site CSP uses directives Chromium dropped/never shipped; ignored.
- `iframe allow-scripts + allow-same-origin can escape sandboxing` —
  site iframe configuration warning.
- `Origin-Agent-Cluster … site-keyed` — site header inconsistency.
- `CVM frame handshake stalled` — the site's embedded frame did not
  finish its own handshake in time; third-party cookies, popups,
  storage access and JS bridges on our side are all enabled for it,
  but the frame's internal protocol is the site's.

## Platform limitations (not fixable in app code)

- No Web Push / service-worker push while the app is closed.
- No FedCM / Credential Management parity, no Chrome extensions, no
  payment handler parity with Chrome. Web Bluetooth, WebUSB, WebHID
  and Web Serial do not exist in Android WebView at all — a site
  listing them in Permissions-Policy cannot use them here.
- A site's own Permissions-Policy header cannot be rewritten from
  WebView; sensor events are supplied synthetically after user
  approval, but policy-blocked APIs (camera/mic in cross-origin
  iframes without `allow=`, etc.) remain the site's decision.
- `window.opener` popup contracts (some OAuth/payment flows) cannot
  be fully emulated with a preview panel.
- Web SQL removed by Chromium; sites depending on it cannot work.
- Multi-profile isolation needs WebView 113+; older WebViews get the
  documented shared-profile fallback with UI warnings.
- Download progress for blob/data downloads is indeterminate
  (in-page fetch); HTTP downloads report via DownloadManager.

## Security implications

- SSL validation is never bypassed anywhere, including preview.
- CSP/CORS untouched; no `shouldInterceptRequest` response rewriting
  (observe-only for DevTools, returns `null`).
- Bridges stay narrow: no generic JS-to-native eval bridge; blob
  bridge can only save to Downloads with size cap and sanitized name.
- Error reports are sanitized before copy/share/issue: cookie and
  authorization lines redacted whole, secret key-values, JWTs, long
  hex blobs, and URL query strings stripped. Nothing is sent until
  the user taps an action; the GitHub issue is a prefilled URL the
  user reviews and submits themselves.
- `latest.log` records only app events (error codes, hosts, renderer
  events), never page content or credentials, and is sanitized again
  on write.

## Tests

- Existing unit tests unchanged; new `ErrorReporterTest` covers
  sanitization (secrets, JWT, query strings) and stack-trace
  readability.
- Not compiled locally (no local Gradle daemon); CI is the build
  route. Device checklist: Google/GitHub/Grok/YouTube load + login,
  OAuth redirect stays in frame, upload single/multiple + MIME
  filter in viewer/Browser/preview, authenticated download, camera/
  mic prompt in Browser, renderer kill recovery, crash dialog on
  next launch, Settings Latest log export/copy/share, GitHub issue
  URL opens prefilled without secrets.

## Internet verification round (2027-01-01)

Checked against official Android/Chromium documentation, then gaps
implemented. Sources:

- Android Developers, passkey implementation choices (WebView needs
  AndroidX WebKit 1.12+ + Credential Manager deps, feature check,
  `setWebAuthenticationSupport`):
  https://developer.android.com/identity/passkeys/architecture
- Android Developers, Jetpack WebKit overview (WebAuthn):
  https://developer.android.com/develop/ui/views/layout/webapps/jetpack-webkit-overview
- Android Developers, WebSettingsCompat (FOR_APP vs FOR_BROWSER):
  https://developer.android.google.cn/reference/androidx/webkit/WebSettingsCompat
- Android Developers, in-app browsing WebView vs Custom Tabs
  (Custom Tabs share the browser session; WebView is sandboxed —
  per-account isolation requires WebView, so Custom Tabs are only an
  external-open option, never the account surface):
  https://developer.android.com/develop/ui/views/layout/webapps/in-app-browsing-embedded-web
- Android Developers, CookieManager (third-party cookies default off
  for targetSdk >= Lollipop, per-WebView policy):
  https://Developer.android.com/reference/kotlin/android/webkit/CookieManager
- Google Developers, WebView click behavior (no tabbed browsing, no
  custom schemes, no Google/Facebook sign-in support in WebView;
  override shouldOverrideUrlLoading):
  https://developers.google.com/admob/android/browser/webview/click-behavior
- Chromium source, APIs not exposed in WebView (bluetooth, hid, usb,
  serial, xr, mediaSession, permissions, share, WebAuthn default,
  WebOTP, PiP API, file system, payments, speech synthesis):
  https://chromium.googlesource.com/chromium/src/+/559c81fe6af735695a8395549adcd672a2c091ff/android_webview/tools/system_webview_shell/test/data/webexposed/not-webview-exposed.txt
- Chrome for Developers, WebGPU in WebView (on by default in modern
  WebView, Android 121+; no action needed):
  https://developer.chrome.com/blog/new-in-webgpu-157-160
- Android Developers, WebView API (createPrintDocumentAdapter,
  setDownloadListener; JS cannot trigger printing by itself):
  https://developer.android.com/reference/android/webkit/WebView

### Newly implemented from this round

| API | Implementation |
|---|---|
| Passkeys / WebAuthn | `WEB_AUTHENTICATION_SUPPORT_FOR_APP` guarded by feature check + `androidx.credentials` 1.6.0 + play-services-auth. FOR_BROWSER crashed the app on device (v1.0.22): Chromium called Credential Manager with a web origin requiring the privileged `CREDENTIAL_MANAGER_SET_ORIGIN` permission, throwing SecurityException inside RenderFrameHost. FOR_APP origin is the APK key hash; only relying parties accepting it via asset links succeed, others fail gracefully in-page. |
| `window.print()` | Shim -> Android `PrintManager` + `createPrintDocumentAdapter` on every surface. |
| File System Access (`showOpenFilePicker`/`showDirectoryPicker`/`showSaveFilePicker`) | Open/save pickers real; `showDirectoryPicker` uses SAF `ACTION_OPEN_DOCUMENT_TREE` (the old `<input webkitdirectory>` route cannot work in WebView) returning directory handles whose `values()`/`getFileHandle()` read through the bridge, only for picker-granted document URIs. No persistent handle/origin-private FS parity claimed. |
| `getDisplayMedia` | Present for feature detection, rejects `NotSupportedError`: Android WebView has no screen-capture stream and MediaProjection is not wired into a synthetic stream. Honest rejection instead of "not a function". |
| Microphone (`getUserMedia` audio) | Requires `MODIFY_AUDIO_SETTINGS` in the manifest in addition to `RECORD_AUDIO`; without it Chromium fails audio capture with NotAllowedError even after the runtime grant (device evidence v1.0.22: camera success, microphone error). |
| Speech synthesis | Shim -> Android `TextToSpeech` (lang/rate/pitch). |
| Speech recognition | Shim -> Android `SpeechRecognizer` (needs mic permission granted to the app; single-shot). |
| Media Session | Shim -> Android `MediaSession` metadata/playback state; system play/pause/next/previous/stop dispatch back to page handlers. |

### Verified already supported (no change needed)

JS/DOM/IndexedDB/WebSocket/fetch/service workers/WebAssembly/WebGL/
WebGPU (modern WebView)/WebRTC camera-mic with permission prompt/
geolocation prompt/fullscreen video/PiP fallback/sensors shim/share/
clipboard/vibrate/wake lock/storage access/third-party cookies
configurable per profile/downloads http+blob+data/file upload all
surfaces/popups alive/intent+custom schemes/address-bar URL parsing/
external VIEW+BROWSABLE and SEND share target.

### Impossible in Android WebView (documented, not faked)

Web Bluetooth, WebUSB, WebHID, Web Serial, WebXR, Web NFC, FedCM,
Web Push while closed, Payment Request handler parity, Contact
Picker, EyeDropper, Idle Detection, Local Font Access, Window
Management, Chrome extensions, Google/Facebook native sign-in inside
WebView (sites must offer web flow), rewriting a site's
Permissions-Policy/CSP headers. Custom Tabs would gain browser
session/features but destroy per-account isolation, so they are not
used for account surfaces.

## Universal file handling (download/save/export)

Shared `FileDownloads` component on viewer, Browser and preview/popup:
document-start blob registry (Blob object + anchor name captured before
`revokeObjectURL`), per-download-ID streaming to MediaStore IS_PENDING,
data URLs, profile cookies on every surface, recorded POST/Authorization
requests replayed once via OkHttp with manual redirects (auth headers
stripped cross-origin, cookies re-read per URL from the profile jar),
Content-Disposition filename/filename* (RFC 5987), MIME extension
correction, ask-before-download with SAF choose-location, completion
notification with Open action, sanitised stage diagnostics in AppLog
(detected/captured/metadata/data/storage/saved/failed:<stage>).
Preview-vs-download intent is classified from click context
(element label/attributes/target/frame) plus recent explicit
control taps; a Preview tap suppresses a following
DownloadListener auto-download, while attachment disposition
always downloads and non-displayable content with no explicit
intent falls back to DownloadListener like a normal browser.

Limits: blob streaming needs the page renderer alive (background
suspension pauses it; partial entries are discarded, never reported
saved). Multipart form bodies with file fields are not replayed (text
fields only). Requests the page makes with bodies that cannot be
recorded (FormData with files, streams) fall back to blob capture or
plain GET. Not yet verified on a physical device; JS capture verified
by Node harness, metadata logic by unit tests. Test page:
`docs/test-pages/file-handling.html`.

## DevTools Network capture

Document-start page-side wrap captures fetch/XHR/WebSocket/sendBeacon
(method, URL, request/response headers, capped payload and textual
response preview from clones, timing, initiator stack, WebSocket
frames) and Resource Timing covers subresources/bundles (transfer,
encoded/decoded size, protocol, cache, phase timings). Native
`shouldInterceptRequest` only observes and returns null, merging into
the JS-captured row, so module/worker/WASM/service-worker loading and
HTTP caching run through the real Chromium pipeline untouched.
Payloads live only in DevTools memory (500 entries, 32K chars/body,
50 frames/entry), are masked for Authorization/Cookie/token headers
on screen, and are included in Copy-as-cURL/fetch/HAR like desktop
DevTools -- treat exports as credentials. Limits: response bodies of
navigation and non-fetch subresource requests cannot be read by
WebView without a proxy; binary and `text/event-stream` bodies are
labelled, not buffered; requests made inside Workers/Service Workers
are visible only via Resource Timing/native intercept, without
payload.

## Deep compatibility research (2027-01-01, second round)

Sources: Android/Chromium/MDN documentation and GitHub/Chromium
issues. WebView is Blink without a browser shell: rendering, JS and
networking are native; browser UI (tabs, install, push, permission
prompts, error pages, find bar) must be built by the app.

### Newly implemented from this round

- **Find in page**: native `findAllAsync`/`findNext`/`clearMatches`
  with a shared find bar (match count, prev/next) in the account
  viewer and Browser tab More menus.
- **Autofill / password managers**: WebViews are now marked
  `IMPORTANT_FOR_AUTOFILL_YES` (all surfaces construct with an
  Activity context), so the system autofill service can offer
  credentials for HTML forms with autocomplete attributes.
- **Client Hints consistency**: `setUserAgentMetadata` now matches
  the custom UA (brand/major version, mobile, platform, Pixel 8
  model). Changing only the UA string left `Sec-CH-UA` and
  `navigator.userAgentData` exposing the real device, an
  inconsistency bot checks flag.
- **prefers-color-scheme**: app theme declares `isLightTheme=false`
  explicitly; WebView derives the media query from that attribute,
  so pages see dark matching the dark-first app.

### Verified native (no app code needed)

Navigation/redirects/SPA history, cookies (third-party per-WebView
flag already set), localStorage/IndexedDB/Cache Storage
(domStorage on), HTTP cache, service worker fetch/offline shell,
WebSocket/SSE/streaming fetch, CSP/CORS/iframe sandbox enforcement,
view transitions (WebView 111+/126+), WebGL/WebGPU/WASM/workers,
media codecs/autoplay (gesture requirement off), Widevine DRM via
protected-media permission, zoom/viewport/text autosizing,
keyboard resize (adjustResize + imePadding).

### Hard platform limits (documented, not faked)

- ProxyController is process-global: one proxy for all WebViews,
  never per-account simultaneously.
- `shouldInterceptRequest` never exposes request bodies; POST
  downloads use the recorded-request replay instead.
- Storage Access API (`document.requestStorageAccess`) is not
  implemented in Android WebView; third-party cookies on is the
  broader workaround already in place.
- No Web Push, Notification API shell, PWA install/WebAPK,
  beforeinstallprompt, Payment Request handler, FedCM, Web
  Bluetooth/USB/HID/Serial/XR/NFC, getDisplayMedia stream, Chrome
  extensions, or cookie/storage sharing with Chrome.
- Speculation-rules prerender and back-forward cache are
  experimental opt-ins in AndroidX WebKit; not enabled, sites must
  not depend on them here.
- A site's Permissions-Policy/CSP headers cannot be rewritten;
  unrecognized-feature warnings are the site's own header noise.
- Background WebSocket/SSE dies with the process; no push channel
  exists to wake it.
- Payment Request is opt-in enabled where WebView 137+ supports it
  (`setPaymentRequestEnabled` + PAY queries intents); Google Pay
  additionally needs Play Services and production approval, and
  Secure Payment Confirmation is unavailable in WebView.
- Widevine in WebView is L3 only: HD DRM content may be reduced or
  refused even on L1 devices.
- SharedWorker is disabled in WebView; sites must fall back.
