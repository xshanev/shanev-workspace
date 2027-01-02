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

## 2027-01-02 device log follow-up

Widget frame demonstrably loaded (console source is the Turnstile
iframe, http-401 from challenges host, error 600010, proxy OFF, UA
pinned) while diagnostics reported iframe=none: the diag only
queried the top document, but the widget sits nested inside an
auth iframe/shadow root. Diagnostics now search recursively
(same-origin frames + open shadow roots), retry at 1.5/4/9s, log
frame hosts/counts/widget container/script/response-field
presence, and only classify widget-load when no widget container
and no inaccessible frame exist. Remaining 600010 with proxy off
and consistent UA is a server-side challenge decision; not
spoofed around.

## 2027-01-02 second site (gist) log

Same 600010 + failure_retry on a different site, proxy off.
Permissions-Policy warnings ignored (site header, unrelated).
WebGL INVALID_VALUE, WebGPU "No available adapters", and the
WOFF2 OTS error all originate inside the challenge frame;
shouldInterceptRequest returns null on every surface and cache
is LOAD_DEFAULT, so Shanev does not modify or truncate those
resources. The postMessage origin mismatch is api.js addressing
the challenges origin while the recipient is the embedding page.
Per Cloudflare docs, 600*** is generic challenge failure /
potential automated visitor, suffix internal; WebView guidance
requires consistent UA and no modification to core browser
behaviour. Shanev's parent-frame shims (DevTools fetch/XHR/WS
wraps, WebCompat polyfills, download hooks) still ran in the
embedding page. Now, on first captcha sighting per view+host,
the origin reloads once with a sessionStorage flag that makes
every document-start shim return immediately (clean mode for
that origin session; download/compat features pause there).
Diagnostics add webgl2, GPU renderer, and captcha resource
count/errors. Eruda remains opt-in only and must stay off when
testing Turnstile.

## Regression 2027-01-02 (UA presets)

After UA preset testing, Turnstile returned 600010 again: the
explicit picker pin carried no identity, so returning to the
default preset in Settings never applied to pooled views -- they
stayed on the Safari iPhone UA under a Chromium engine. Fixes:
explicit pins now record their choice identity and follow a later
choice change in configure() (inherited popup pins excepted), and
a captcha origin sighted under a non-Chrome or stale-Chrome UA
restarts once under the engine-consistent Chrome UA together with
the clean-mode reload (`[captcha] ua-normalized`).

## Regresi 2027-01-02 17:06 (ua-normalized terlambat)

Log: `ua-normalized` + `clean-reload` jalan, tetap http-401/600010,
diag `iframe=none widget=0 scripts=1 turnstileApi=object`.
Penyebab: normalisasi baru terjadi setelah api.js termuat di bawah
UA Safari, jadi identitas flip di tengah sesi dan cookie attempt
pertama tetap di jar. Perbaikan: host induk captcha diingat
persisten (SharedPreferences), navigasi berikutnya ke host itu
di-pre-normalisasi sebelum request pertama
(`ua-pre-normalized`), clean flag pindah ke localStorage agar
kunjungan dingin berikutnya bersih sejak document-start tanpa
reload, client hints ditulis lengkap (platformVersion/model/
architecture/bitness) agar sisa hint iOS tidak tertinggal, diag
menambah `clean=`/`uaFamily=` dan klasifikasi widget-load kini
mensyaratkan `scripts=0` (iframe=none + api object bukan bukti
widget gagal load).

## Regresi katalog UA (17:29, pre-normalized tetap 600010)

Log: `ua-pre-normalized` + `clean-reload`, diag `clean=1
uaFamily=chrome`, tetap http-401/600010. Perbandingan dengan build
clean mode yang lolos: saat lolos UA default/normalisasi adalah
reduced form `Android 16; K` + versi Chrome engine asli
(159.0.8154.107) dan client hints hanya mobile/platform/brand.
Setelah katalog, target normalisasi memakai fallback katalog
`Android 10; K` + `Chrome/159.0.8154.109` yang lolos dari rewrite
`consistentUserAgent` (isPresetUa hanya mencocokkan entri katalog,
bukan fallback enum), dan client hints ditambah
platformVersion/architecture/bitness. Cookie jar juga sudah berisi
attempt Safari/normalisasi terlambat, tidak dihapus.

Perbaikan: default Chrome tidak lagi dari katalog (katalog hanya
preset non-default pilihan eksplisit, fetch hanya saat picker
dibuka), target normalisasi dibangun persis bentuk saat lolos,
isPresetUa mencakup fallback enum, client hints dikembalikan ke
set saat lolos.


## Regression rollback 2027-01-02 evening

Pre-normalized host registry, mid-session UA normalization and
localStorage clean flag (added after the passing clean-mode build)
were removed: device log still showed http-401/600010 with
`ua-pre-normalized`, `clean=1`, `uaFamily=chrome`. Behaviour is back
to the passing build: engine-consistent default Chrome UA (catalog
never drives Chrome Android/Desktop), sessionStorage clean-mode
reload once per view+host, third-party cookies on, no UA swap on
captcha sighting. Kept: pin identity (returning to default in
Settings applies to pooled views) and catalog for explicit
non-Chrome presets, fetched only when the picker opens. Note the
profile cookie jar still holds cookies from the Safari/normalized
attempts; if this build still fails, test in a fresh account
profile before changing code again -- cf cookies are UA-bound.

## Regresi tersisa 2027-01-02 malam (akun baru + Chrome tetap gagal)

Audit beda tersisa vs build clean mode yang lolos menemukan tiga
sisa katalog/pin, bukan cookie jar (akun baru pun gagal):

1. Versi engine teracuni fallback katalog: capture versi Chrome
   menyimpan token pertama yang terlihat; di pooled view yang
   masih Safari, warm-up configure() jatuh ke fallback katalog
   Chrome/159.0.8154.109 dan menyimpannya sebagai versi
   "engine", jadi balik ke Chrome tetap mengirim .109 di atas
   engine .107 (client hints ikut .109). Sekarang versi engine
   diambil dari paket WebView
   (WebViewCompat.getCurrentWebViewPackage), fallback string
   hanya UA stock ("; wv"), warm-up call dihapus.
2. Pin Browser tanpa identity: picker/desktop Browser memanggil
   applyUserAgent tanpa identity dan configure() Browser hanya
   mengenal preset global, jadi pin eksplisit tidak pernah
   diikuti perubahan Settings -- view Browser nyangkut Safari.
   Sekarang Browser meneruskan override per-host ke configure()
   dan identity ke applyUserAgent, sama seperti viewer.
3. Katalog masih aktif untuk preset non-Chrome + label picker
   ("Chrome Android 159.0.8154.109", klaim useragents.me).
   Katalog kini nonaktif default (ENABLED=false): tidak ada
   init/load cache/fetch, resolve dan label murni enum bawaan
   seperti build yang lolos, subtitle picker tidak lagi
   mengklaim preset terbaru.

Client hints tetap set saat lolos (mobile/platform/brand versi
engine asli, brand kosong untuk non-Chrome). Belum terverifikasi
CI/perangkat; tes penentu: preset Chrome Android, situs
Turnstile yang sama, akun yang sama seperti saat lolos.
