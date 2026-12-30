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
| Clipboard | Partial | Async clipboard in secure contexts per Chromium policy; no extra bridge |
| Web Share | Not supported | `navigator.share` absent in WebView; not spoofed |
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

## Platform limitations (not fixable in app code)

- No Web Push / service-worker push while the app is closed.
- No FedCM, no Web Share API, no Chrome extensions, no payment
  handler parity with Chrome.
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
