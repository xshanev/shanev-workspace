# Cloudflare Turnstile compatibility

Shanev Space treats Turnstile (and hCaptcha, reCAPTCHA, Vercel
Checkpoint, DataDome, Arkose, GeeTest, Friendly Captcha) as a
legitimate browser-compatibility surface, never as something to
bypass. No fingerprint is spoofed, no verification result is
altered, and no security mechanism is disabled.

## WebView configuration audited

- JavaScript: on by default; if the global setting is off, a
  sighted captcha enables JavaScript + DOM storage for that
  WebView session only and reloads once, because the widget
  cannot load without it. The stored setting is not changed.
- DOM storage and database storage: enabled.
- Cookies: accepted; third-party cookies are turned on for the
  view once a captcha is sighted and stay on for the session, so
  the cross-site challenge frame can set/read its cookies in the
  account profile. Cookies are flushed on page finish, on
  captcha failure, after diagnostics, and when the app pauses.
- Cache: `LOAD_DEFAULT`, honouring Cache-Control/ETag like a
  browser. `shouldInterceptRequest` only observes and returns
  null, so challenge scripts/iframes use the real network
  pipeline.
- Lifecycle: the viewer and Browser resume the WebView and its
  timers on return to foreground and flush cookies on pause.
  Nothing is cleared.
- User-Agent: pinned per WebView for the whole session and never
  swapped per host; only an explicit user action (desktop toggle,
  UA picker) re-pins it, with a reload. The default is Chrome's
  reduced form built from the real WebView engine version and
  Android version, model withheld ("Android <ver>; K"): the old
  static preset claimed Chrome 131 / Android 14 / Pixel 8 while
  the device runs WebView 159 on Android 16, a UA/engine mismatch
  bot checks score (Turnstile 600010). Client hints carry the
  same real Chrome version and no invented model.
- Routing/shims: captcha navigation stays in the main frame
  (never preview sheet or external app), `about:blank`/`srcdoc`
  bootstrap is allowed, and Shanev's document-start shims skip
  captcha frames.

## Failure classification

Diagnostics log `[captcha] failure kind=...` with provider, host
and a numeric detail only (never URL, query, sitekey or token):

- `widget-load` — provider script/iframe failed to load or
  render (subresource network/HTTP error, missing or zero-size
  iframe in the delayed diagnostic).
- `challenge` — widget loaded but the challenge failed in-page
  (provider console error code such as Turnstile 600010, or a
  main-frame challenge page that could not load).
- `server-rejection` — challenge request answered 401/403/429.
  That is the server deciding; it is not fixed by spoofing.
- `cookie-storage` — cookies unavailable in the frame
  (`navigator.cookieEnabled=false` in the diagnostic).

## Limits

- A provider can still reject an embedded WebView or a public
  proxy exit IP server-side; that decision is outside the app's
  control and is reported as `server-rejection`/`challenge`,
  not worked around.
- Same-origin interstitials (Cloudflare/DataDome block pages,
  Vercel Checkpoint) are served at the site's own URL, so only
  their challenge subresource paths are recognisable.
- Device verification is still required: CI compile/unit tests
  and a real Turnstile page on the phone decide whether the
  widget now passes, not this document.
