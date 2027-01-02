package id.web.shanev.space.browser

import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.data.preferences.AppSettings
import id.web.shanev.space.domain.UserAgentPreset
import id.web.shanev.space.domain.UserAgents
import java.util.Collections
import java.util.WeakHashMap

/**
 * Shared WebView configuration for account sessions, link previews, and
 * browser mode, tuned for maximum site compatibility:
 *
 * - Chrome-like user agent. The default WebView UA contains "; wv", which
 *   many sites (several app shells and bot checks) use to
 *   block or blank the page. We strip that marker and the legacy
 *   "Version/4.0" token so sites treat us like Chrome on Android.
 * - Algorithmic darkening OFF. Sites with their own dark theme were being
 *   darkened again into unreadable/blank pages.
 * - Mixed content in compatibility mode (Chrome's behaviour) instead of
 *   blocking every http subresource on https pages.
 * - JavaScript windows allowed, with onCreateWindow routing popups into
 *   the link preview panel instead of dropping them.
 */
object WebViewSetup {

    @Volatile
    private var serviceWorkerClientSet = false

    /**
     * UA pinned per WebView for the whole session. A captcha widget
     * (Turnstile 600010 on dash.cloudflare.com in the device log)
     * treats a UA that changes between page load and challenge as
     * bot behaviour, so navigation must never swap the UA: the old
     * per-host Google-auth desktop-UA swap is gone, and configure()
     * re-runs (pooled view re-entry, preview sheet adopting a popup)
     * keep the pinned value. Only an explicit user action -- desktop
     * toggle or the UA picker -- calls [applyUserAgent].
     */
    /** explicit = picker/desktop/inherited choice; non-explicit pins
     * follow a global Settings change on next configure(). */
    private data class PinnedUa(
        val ua: String, val explicit: Boolean,
        val identity: String? = null,
        val inherited: Boolean = false
    )
    private val pinnedUserAgents: MutableMap<WebView, PinnedUa> =
        Collections.synchronizedMap(WeakHashMap())
    /** Real engine Chrome version captured before any preset UA. */
    private val stockChromeVersions: MutableMap<WebView, String> =
        Collections.synchronizedMap(WeakHashMap())

    /** Views where a captcha was seen; third-party cookies stay on. */
    private val captchaCookieViews: MutableSet<WebView> =
        Collections.newSetFromMap(
            Collections.synchronizedMap(WeakHashMap<WebView, Boolean>())
        )

    /** [view]+provider+host already logged, so [captcha] stays short. */
    private val captchaLogged: MutableSet<String> =
        Collections.synchronizedSet(mutableSetOf())

    /** Views+provider with diagnostics already scheduled. */
    private val captchaDiagScheduled: MutableSet<String> =
        Collections.synchronizedSet(mutableSetOf())

    /** View+parent-host already reloaded in captcha-clean mode. */
    private val captchaCleanReloaded: MutableSet<String> =
        Collections.synchronizedSet(mutableSetOf())

    /** Views already reloaded once after enabling JavaScript. */
    private val captchaJsReloaded: MutableSet<WebView> =
        Collections.newSetFromMap(
            Collections.synchronizedMap(WeakHashMap<WebView, Boolean>())
        )

    /** [view]+kind+detail failures already logged. */
    private val captchaFailureLogged: MutableSet<String> =
        Collections.synchronizedSet(mutableSetOf())

    /**
     * Generic Chrome-like UA. Previously derived from the stock
     * WebView UA, which exposed the real device model and build
     * (e.g. "Infinix X6853 Build/..."); now a generic identity.
     */
    fun chromeLikeUserAgent(context: Context): String =
        UserAgentPreset.CHROME_ANDROID.userAgent!!

    /**
     * Default UA built from the REAL WebView engine: device log
     * 2027-01-02 shows WebView 159 on Android 16, while the old
     * static preset claimed Chrome 131 / Android 14 / Pixel 8.
     * That mismatch between the UA, client hints and the actual
     * JS engine is exactly what bot checks (Turnstile 600010)
     * score. Chrome's reduced-UA form keeps the model private
     * ("Android <ver>; K") while the Chrome version matches the
     * engine that will run the challenge. Explicit presets
     * (Safari/Firefox/custom) are the user's choice and untouched;
     * desktop keeps its form with the real Chrome version.
     */
    fun consistentUserAgent(view: WebView, resolved: String): String {
        val stock = view.settings.userAgentString.orEmpty()
        val chrome = stockChromeVersions[view]
            ?: Regex("""Chrome/([0-9]+(?:\.[0-9]+){0,3})""")
                .find(stock)?.groupValues?.get(1)
                ?.also { stockChromeVersions[view] = it }
            ?: Regex("""Chrome/([0-9]+(?:\.[0-9]+){0,3})""")
                .find(resolved)?.groupValues?.get(1)
            ?: return resolved
        val major = chrome.substringBefore('.')
        val version = if (chrome.contains('.')) chrome
            else "$major.0.0.0"
        // Chrome-family presets (incl. catalog Edge): keep the
        // chosen platform/form, but the Chrome token must match
        // the real engine and Android must not claim a version /
        // model the device is not. Safari/Firefox/custom are the
        // user's explicit choice and pass through untouched.
        if (!resolved.contains("Chrome/") ||
            resolved.contains("CriOS/") ||
            !id.web.shanev.space.domain.UserAgentCatalog
                .isPresetUa(resolved)
        ) return resolved
        var ua = resolved.replace(
            Regex("""Chrome/[0-9]+(?:\.[0-9]+)*"""),
            "Chrome/$version"
        )
        if (ua.contains("Android")) {
            val android = android.os.Build.VERSION.RELEASE
                .substringBefore('.')
            ua = ua.replace(
                Regex("""\(Linux; Android [0-9.]+; [^)]+\)"""),
                "(Linux; Android $android; K)"
            )
        }
        return ua
    }

    fun resolveUserAgent(
        settings: AppSettings,
        desktopMode: Boolean,
        websiteId: Long? = null
    ): String = UserAgents.resolve(
        globalPreset = settings.userAgentPreset,
        globalCustom = settings.userAgentCustom,
        desktopMode = desktopMode,
        siteOverride = websiteId?.let {
            UserAgents.decodeSite(settings.siteUserAgents, it)
        }
    )

    /**
     * Compose AndroidView creates the WebView with WRAP_CONTENT layout
     * params, which puts Chromium in forceZeroLayoutHeight mode: CSS
     * viewport units (100dvh/vh/svh) resolve to 0px and pages using them
     * collapse to a blank screen. Explicit MATCH_PARENT gives the page a
     * real layout viewport.
     */
    fun ensureMatchParent(view: WebView) {
        val params = view.layoutParams
        if (params == null ||
            params.width != android.view.ViewGroup.LayoutParams.MATCH_PARENT ||
            params.height != android.view.ViewGroup.LayoutParams.MATCH_PARENT
        ) {
            view.layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
    }

    /** Persist cookies to disk so a login survives process death. */
    fun flushCookies(profileId: String?) {
        runCatching {
            if (profileId != null) ProfileManager.cookieManagerFor(profileId).flush()
            android.webkit.CookieManager.getInstance().flush()
        }
    }


    /**
     * Explicit user UA change (desktop toggle, UA picker): re-pin,
     * apply, and keep client hints in sync. Callers reload after
     * this so the whole session restarts under one identity --
     * never call it from navigation callbacks.
     */
    fun applyUserAgent(
        view: WebView, ua: String, identity: String? = null,
        inherited: Boolean = false
    ) {
        val consistent = consistentUserAgent(view, ua)
        pinnedUserAgents[view] = PinnedUa(
            consistent, explicit = true, identity = identity,
            inherited = inherited
        )
        @Suppress("NAME_SHADOWING") val ua = consistent
        if (view.settings.userAgentString != ua) {
            view.settings.userAgentString = ua
        }
        applyClientHints(view, ua)
    }

    /**
     * A popup (window.open / target=_blank) must present the exact
     * identity of its opener; a fresh WebView would otherwise fall
     * back to the stock WebView UA (with "; wv" and the device
     * model) or to the global preset, both mid-session changes.
     */
    fun inheritUserAgent(from: WebView, to: WebView) {
        val pin = pinnedUserAgents[from]
        val ua = pin?.ua ?: from.settings.userAgentString ?: return
        applyUserAgent(to, ua, pin?.identity, inherited = true)
    }

    /**
     * Parent hosts where a captcha was seen, persisted across
     * process death. Normalising the UA only after api.js has
     * loaded (the old flow) flips identity mid-session -- main
     * document and first challenge attempt under the Safari
     * preset, reload under Chrome, cookies from attempt one
     * still in the jar -- and Turnstile kept answering 600010
     * (device log 2027-01-02 17:06: ua-normalized+clean-reload,
     * then http-401/600010). Remembering the host lets the next
     * navigation start under the consistent Chrome UA before
     * the first request is sent.
     */
    private fun captchaHostsPrefs(view: WebView) =
        view.context.getSharedPreferences(
            "shanev_captcha_hosts", Context.MODE_PRIVATE
        )

    private fun rememberCaptchaHost(view: WebView, host: String) {
        runCatching {
            val prefs = captchaHostsPrefs(view)
            val hosts = prefs.getStringSet("hosts", emptySet())
                .orEmpty().toMutableSet()
            if (hosts.add(host)) {
                while (hosts.size > 200) hosts.remove(hosts.first())
                prefs.edit().putStringSet("hosts", hosts).apply()
            }
        }
    }

    fun isKnownCaptchaHost(view: WebView, host: String?): Boolean =
        host != null && runCatching {
            captchaHostsPrefs(view)
                .getStringSet("hosts", emptySet())
                .orEmpty().contains(host)
        }.getOrDefault(false)

    private fun uaMismatch(view: WebView, ua: String): Boolean =
        !ua.contains("Chrome/") || ua.contains("CriOS/") ||
            consistentUserAgent(view, ua) != ua

    private fun normalizedUa(view: WebView, currentUa: String): String {
        // Exactly the identity that passed on device before the
        // UA catalog: reduced form, real Android major, real
        // engine Chrome version. The catalog fallback form
        // ("Android 10; K", Chrome/159.0.8154.109) slipped past
        // consistentUserAgent (isPresetUa only matched catalog
        // entries) and Turnstile answered 600010 again.
        val chrome = stockChromeVersions[view]
            ?: Regex("""Chrome/([0-9]+(?:\.[0-9]+){0,3})""")
                .find(view.settings.userAgentString.orEmpty())
                ?.groupValues?.get(1)
            ?: return consistentUserAgent(
                view, UserAgentPreset.CHROME_ANDROID.userAgent!!
            )
        val version = if (chrome.contains('.')) chrome
            else "$chrome.0.0.0"
        return if (currentUa.contains("Mobile")) {
            val android = android.os.Build.VERSION.RELEASE
                .substringBefore('.')
            "Mozilla/5.0 (Linux; Android $android; K) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/$version Mobile Safari/537.36"
        } else {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/$version Safari/537.36"
        }
    }

    /**
     * Main-frame navigation is about to start (shouldOverride):
     * if this host is known to embed a captcha and the current
     * UA cannot match the engine, normalise BEFORE the first
     * request, so the whole session presents one identity.
     */
    fun prepareForNavigation(view: WebView, url: String?) {
        val host = CaptchaHosts.hostOf(url) ?: return
        if (!isKnownCaptchaHost(view, host)) return
        val currentUa = view.settings.userAgentString.orEmpty()
        if (!uaMismatch(view, currentUa)) return
        val target = normalizedUa(view, currentUa)
        if (target == currentUa) return
        applyUserAgent(view, target)
        id.web.shanev.space.util.AppLog.log(
            "captcha", "ua-pre-normalized host=$host"
        )
    }

    /**
     * A captcha/challenge endpoint was sighted in this view (main
     * frame, iframe or script -- see [CaptchaHosts]). Turn
     * third-party cookies on for the view so the cross-site
     * challenge frame can set/read its cookies, and keep them on
     * for the rest of the session even if the setting is off:
     * CookieManager only has a per-WebView flag, there is no
     * per-host switch. Logs "[captcha] provider host" only --
     * never the URL, query, sitekey or token.
     */
    fun onCaptchaSeen(
        view: WebView, url: String?, profileId: String?
    ) {
        val provider = CaptchaHosts.providerForUrl(url) ?: return
        val host = CaptchaHosts.hostOf(url) ?: return
        captchaCookieViews.add(view)
        // shouldInterceptRequest runs on a network thread; the
        // per-view cookie flag belongs on the UI thread. A script
        // sighting (api.js) still lands before the challenge
        // iframe is created.
        view.post {
            runCatching {
                // Parent-frame shims (DevTools fetch/XHR wraps,
                // WebCompat API polyfills, download hooks) run in
                // the page that embeds Turnstile api.js, even
                // though the challenge iframe itself is guarded.
                // Cloudflare requires no modification to core
                // browser behaviour, so once a captcha is sighted
                // reload this origin once with every Shanev shim
                // suppressed via a sessionStorage flag the JS
                // guard checks. Bridges remain present but no
                // page API is wrapped. Once per view+host.
                // Regression 2027-01-02: after testing UA presets
                // the pooled view stayed pinned to Safari (explicit
                // pin, no identity), so Turnstile ran under an
                // iPhone UA on a Chromium engine and 600010
                // returned despite clean mode. A non-Chrome (or
                // stale-Chrome) UA cannot match this engine; on a
                // captcha origin restart the session once under
                // the engine-consistent Chrome UA, together with
                // the clean-mode reload below.
                val currentUa = view.settings.userAgentString.orEmpty()
                var uaNormalized = false
                if (uaMismatch(view, currentUa)) {
                    val target = normalizedUa(view, currentUa)
                    if (target != currentUa) {
                        uaNormalized = true
                        applyUserAgent(view, target)
                        id.web.shanev.space.util.AppLog.log(
                            "captcha", "ua-normalized host=" +
                                (CaptchaHosts.hostOf(view.url) ?: host)
                        )
                    }
                }
                val parentHost = CaptchaHosts.hostOf(view.url)
                if (parentHost != null) {
                    rememberCaptchaHost(view, parentHost)
                }
                var cleanReloadPending = false
                if (parentHost != null &&
                    CaptchaHosts.providerForUrl(view.url) == null
                ) {
                    val cleanKey = System.identityHashCode(view)
                        .toString() + "|" + parentHost
                    if (captchaCleanReloaded.add(cleanKey)) {
                        cleanReloadPending = true
                        view.evaluateJavascript(
                            "(function(){try{" +
                                "if(localStorage.getItem(" +
                                "'__shanevCaptchaClean')==='1')" +
                                "return 'already';" +
                                "localStorage.setItem(" +
                                "'__shanevCaptchaClean','1');" +
                                "try{sessionStorage.setItem(" +
                                "'__shanevCaptchaClean','1')}" +
                                "catch(e2){}" +
                                "return 'set'}catch(e){" +
                                "return 'error'}})()"
                        ) { result ->
                            if (result?.contains("set") == true ||
                                uaNormalized
                            ) {
                                id.web.shanev.space.util.AppLog
                                    .log(
                                        "captcha",
                                        "clean-reload host=" +
                                            parentHost
                                    )
                                view.reload()
                            }
                        }
                    }
                }
                if (uaNormalized && !cleanReloadPending) {
                    // Clean mode was already set in an earlier
                    // session, so the block above will not reload;
                    // the UA change alone still needs a fresh
                    // document under the new identity.
                    view.reload()
                }
                // Turnstile/hCaptcha/reCAPTCHA are JavaScript
                // widgets: with the global JavaScript setting off
                // they can never load, which looks exactly like a
                // provider block. Enable JS + DOM storage for this
                // view's session only (the stored setting is not
                // changed) and reload once so the widget script
                // runs from a clean document. The UA is untouched.
                if (!view.settings.javaScriptEnabled) {
                    view.settings.javaScriptEnabled = true
                    view.settings.domStorageEnabled = true
                    id.web.shanev.space.util.AppLog.log(
                        "captcha",
                        "provider=$provider host=$host " +
                            "javascript=enabled-for-session"
                    )
                    if (captchaJsReloaded.add(view)) view.reload()
                }
                val managers = buildList {
                    if (profileId != null) {
                        add(ProfileManager.cookieManagerFor(profileId))
                    }
                    add(android.webkit.CookieManager.getInstance())
                }.distinct()
                managers.forEach { manager ->
                    manager.setAcceptCookie(true)
                    manager.setAcceptThirdPartyCookies(view, true)
                }
            }
        }
        val key = System.identityHashCode(view).toString() +
            "|" + provider + "|" + host
        if (captchaLogged.add(key)) {
            id.web.shanev.space.util.AppLog.log(
                "captcha",
                "provider=$provider host=$host " +
                    "third-party-cookies=on shim=skipped-in-frame"
            )
            val diagKey = System.identityHashCode(view)
                .toString() + "|" + provider
            if (captchaDiagScheduled.add(diagKey)) {
                logCaptchaDiagnostics(view, provider, profileId)
            }
        }
    }

    /**
     * Record one classified captcha failure (see
     * [CaptchaHosts.FailureKind]): widget load vs challenge vs
     * server rejection vs cookie storage. Provider, host, kind
     * and a numeric detail only -- never URL, query, sitekey,
     * token or console text. Also flushes cookies: a challenge
     * that did set state must persist it in this profile even
     * when the page itself then fails.
     */
    fun onCaptchaFailure(
        view: WebView,
        url: String?,
        kind: CaptchaHosts.FailureKind?,
        detail: String,
        profileId: String?
    ) {
        if (kind == null) return
        val provider = CaptchaHosts.providerForUrl(url) ?: "unknown"
        val host = CaptchaHosts.hostOf(url) ?: "unknown"
        val key = System.identityHashCode(view).toString() +
            "|" + kind.logName + "|" + host + "|" + detail
        if (captchaFailureLogged.add(key)) {
            id.web.shanev.space.util.AppLog.log(
                "captcha",
                "failure kind=${kind.logName} provider=$provider " +
                    "host=$host detail=$detail"
            )
        }
        view.post { flushCookies(profileId) }
    }

    /** Console provider error code (e.g. Turnstile 600010). */
    fun onCaptchaConsole(
        view: WebView,
        sourceUrl: String?,
        message: String?,
        profileId: String?
    ) {
        val code = CaptchaHosts.consoleErrorCode(
            sourceUrl, message
        ) ?: return
        onCaptchaFailure(
            view,
            sourceUrl ?: "https://challenges.cloudflare.com/",
            CaptchaHosts.FailureKind.CHALLENGE,
            "provider-error-$code",
            profileId
        )
    }

    /**
     * One delayed diagnostic per view+provider+host, because the
     * widget can load (log shows turnstile) yet never render or
     * pass: iframe rect (0-size = invisible widget), parent
     * viewport, navigator.webdriver, cookieEnabled, WebGL
     * presence, UA pinned or not, and whether the in-app proxy
     * is on (public-node exit IPs are a classic Turnstile
     * 600010 trigger). Numbers/booleans/hosts only -- no URL,
     * sitekey or token ever reaches the log.
     */
    private fun logCaptchaDiagnostics(
        view: WebView, provider: String, profileId: String?
    ) {
        // The widget iframe is often nested inside a same-origin
        // auth iframe (dash.cloudflare.com) or an open shadow
        // root, so a top-document querySelectorAll reported
        // iframe=none while the console proved the Turnstile
        // frame had loaded (device log 2027-01-02 09:52, with
        // http-401 + 600010). Search recursively, count frames
        // we cannot enter, and retry: the widget may render
        // seconds after the first provider resource is sighted.
        // Hosts/numbers/booleans only in the log.
        val delays = longArrayOf(1_500, 4_000, 9_000)
        delays.forEachIndexed { index, delay ->
            val last = index == delays.lastIndex
            view.postDelayed({
                runCatching {
                    val proxy = id.web.shanev.space.browser.proxy
                        .ProxyCoreController.state.value
                    val uaPinned =
                        pinnedUserAgents.containsKey(view)
                    val js = """
                    (function() {
                      var out = [], total = 0, blocked = 0;
                      var hosts = {};
                      var RE = /challenges\.cloudflare|hcaptcha|recaptcha|captcha-delivery|arkoselabs|funcaptcha|geetest|friendlycaptcha/;
                      function scan(root, depth) {
                        if (!root || depth > 3) return;
                        var frames;
                        try {
                          frames = root.querySelectorAll('iframe');
                        } catch (e) { return; }
                        for (var i = 0; i < frames.length; i++) {
                          total++;
                          var f = frames[i];
                          var src = f.src || '';
                          var host = '';
                          try {
                            host = new URL(src).hostname;
                          } catch (e) {}
                          if (host) hosts[host] = 1;
                          if (RE.test(src)) {
                            var r = f.getBoundingClientRect();
                            var cs = getComputedStyle(f);
                            out.push('iframe=' +
                              Math.round(r.width) + 'x' +
                              Math.round(r.height) +
                              ' display=' + cs.display +
                              ' visibility=' + cs.visibility +
                              ' opacity=' + cs.opacity +
                              ' depth=' + depth);
                          }
                          var doc = null;
                          try { doc = f.contentDocument; }
                          catch (e) {}
                          if (doc) scan(doc, depth + 1);
                          else if (src) blocked++;
                        }
                        try {
                          var all = root.querySelectorAll('*');
                          for (var j = 0;
                               j < all.length && j < 4000; j++) {
                            if (all[j].shadowRoot) {
                              scan(all[j].shadowRoot, depth + 1);
                            }
                          }
                        } catch (e) {}
                      }
                      scan(document, 0);
                      var widget = 0, scripts = 0, response = 0;
                      try {
                        widget = document.querySelectorAll(
                          '.cf-turnstile,[data-sitekey],' +
                          '.h-captcha,.g-recaptcha').length;
                        scripts = document.querySelectorAll(
                          'script[src*="turnstile"],' +
                          'script[src*="hcaptcha"],' +
                          'script[src*="recaptcha"]').length;
                        response = document.querySelectorAll(
                          'input[name="cf-turnstile-response"],' +
                          'input[name="h-captcha-response"],' +
                          'input[name="g-recaptcha-response"]'
                        ).length;
                      } catch (e) {}
                      var gl = false, gl2 = false, gpu = '-';
                      try {
                        var c = document.createElement('canvas');
                        var ctx = c.getContext('webgl2');
                        gl2 = !!ctx;
                        if (!ctx) ctx = c.getContext('webgl');
                        gl = !!ctx;
                        if (ctx) {
                          var ext = ctx.getExtension(
                            'WEBGL_debug_renderer_info');
                          gpu = ext ? String(ctx.getParameter(
                            ext.UNMASKED_RENDERER_WEBGL))
                            .replace(/[^A-Za-z0-9 .,_()-]/g, '')
                            .slice(0, 80) : 'masked';
                        }
                      } catch (e) {}
                      var res = 0, resBad = 0;
                      try {
                        performance.getEntriesByType('resource')
                          .forEach(function(r) {
                            if (RE.test(r.name)) {
                              res++;
                              if (r.responseStatus >= 400)
                                resBad++;
                            }
                          });
                      } catch (e) {}
                      return (out.length ? out.join(' ')
                          : 'iframe=none') +
                        ' frames=' + total +
                        ' blockedFrames=' + blocked +
                        ' frameHosts=' +
                        (Object.keys(hosts).join(',') || '-') +
                        ' widget=' + widget +
                        ' scripts=' + scripts +
                        ' responseField=' + response +
                        ' turnstileApi=' +
                        (typeof window.turnstile) +
                        ' viewport=' + window.innerWidth + 'x' +
                        window.innerHeight +
                        ' webdriver=' + !!navigator.webdriver +
                        ' cookieEnabled=' +
                        navigator.cookieEnabled +
                        ' webgl=' + gl + ' webgl2=' + gl2 +
                        ' gpu=' + gpu +
                        ' captchaResources=' + res +
                        ' captchaResourceErrors=' + resBad +
                        ' hardwareConcurrency=' +
                        (navigator.hardwareConcurrency || 0) +
                        ' clean=' + (function(){try{return localStorage.getItem('__shanevCaptchaClean')==='1'?1:0}catch(e){return -1}})() +
                        ' uaFamily=' + (/CriOS/.test(navigator.userAgent)?'crios':/Chrome\//.test(navigator.userAgent)?'chrome':/Firefox\//.test(navigator.userAgent)?'firefox':/Safari\//.test(navigator.userAgent)?'safari':'other');
                    })()
                    """.trimIndent()
                    view.evaluateJavascript(js) { result ->
                        val diag = result?.trim('"').orEmpty()
                        val found = diag.isNotEmpty() &&
                            !diag.contains("iframe=none")
                        if (found || last) {
                            id.web.shanev.space.util.AppLog.log(
                                "captcha",
                                "diag provider=$provider " +
                                    "attempt=${index + 1} " +
                                    "proxy=$proxy " +
                                    "uaPinned=$uaPinned view=" +
                                    "${view.width}x${view.height} " +
                                    diag
                            )
                        }
                        if (!last) return@evaluateJavascript
                        // Only the final attempt may classify,
                        // and iframe=none alone no longer proves
                        // widget-load: the frame may sit inside
                        // a cross-origin parent we cannot enter
                        // (blockedFrames>0) while its resources
                        // demonstrably loaded. Require no widget
                        // container and no inaccessible frame.
                        val kind = when {
                            diag.contains(
                                "cookieEnabled=false"
                            ) -> CaptchaHosts.FailureKind
                                .COOKIE_STORAGE
                            Regex(
                                "iframe=0x|iframe=\\d+x0\\b"
                            ).containsMatchIn(diag) ->
                                CaptchaHosts.FailureKind
                                    .WIDGET_LOAD
                            diag.contains("iframe=none") &&
                                diag.contains("widget=0") &&
                                diag.contains("scripts=0") &&
                                diag.contains(
                                    "blockedFrames=0"
                                ) -> CaptchaHosts.FailureKind
                                    .WIDGET_LOAD
                            else -> null
                        }
                        if (kind != null) {
                            onCaptchaFailure(
                                view, view.url, kind,
                                "diag", profileId
                            )
                        }
                        flushCookies(profileId)
                    }
                }
            }, delay)
        }
    }

    fun applyClientHints(view: WebView, ua: String) {
        if (!WebViewFeature.isFeatureSupported(
                WebViewFeature.USER_AGENT_METADATA
            )
        ) return
        runCatching {
            val chromeMajor = Regex("Chrome/(\\d+)")
                .find(ua)?.groupValues?.get(1)
            // Exactly the hint set from the build that passed
            // Turnstile on device: mobile, platform, brand list
            // with the real Chrome version. No invented
            // platformVersion/model/architecture/bitness --
            // those were added after the catalog regression and
            // do not match Chrome's reduced hints on Android.
            // The builder is fresh each call, so no stale iOS
            // hint survives a Safari->Chrome switch.
            val builder = androidx.webkit.UserAgentMetadata.Builder()
                .setMobile(ua.contains("Mobile"))
                .setPlatform(
                    when {
                        ua.contains("Android") -> "Android"
                        ua.contains("iPhone") -> "iOS"
                        ua.contains("Windows") -> "Windows"
                        ua.contains("Macintosh") -> "macOS"
                        else -> "Linux"
                    }
                )

            if (chromeMajor == null) {
                // Firefox/Safari/custom: no Chrome brands in
                // Sec-CH-UA / userAgentData (stale Chrome hints
                // from a previous preset must not survive).
                builder.setBrandVersionList(emptyList())
            }
            if (chromeMajor != null) {
                builder.setBrandVersionList(
                    listOf(
                        androidx.webkit.UserAgentMetadata
                            .BrandVersion.Builder()
                            .setBrand("Google Chrome")
                            .setMajorVersion(chromeMajor)
                            .setFullVersion(
                                Regex("Chrome/([0-9.]+)").find(ua)
                                    ?.groupValues?.get(1)
                                    ?: "$chromeMajor.0.0.0"
                            )
                            .build(),
                        androidx.webkit.UserAgentMetadata
                            .BrandVersion.Builder()
                            .setBrand("Chromium")
                            .setMajorVersion(chromeMajor)
                            .setFullVersion(
                                Regex("Chrome/([0-9.]+)").find(ua)
                                    ?.groupValues?.get(1)
                                    ?: "$chromeMajor.0.0.0"
                            )
                            .build()
                    )
                )
            }
            WebSettingsCompat.setUserAgentMetadata(
                view.settings, builder.build()
            )
        }
    }

    fun configure(
        view: WebView,
        settings: AppSettings,
        desktopMode: Boolean,
        profileId: String?,
        websiteId: Long? = null
    ) {
        ensureMatchParent(view)
        // Keep the renderer at important priority even when the window is
        // briefly not visible (floating windows, PiP transitions, tab
        // switches). Without this Chromium may deprioritise/kill the
        // renderer and long-lived streams (AI chat SSE/WebSocket) stall
        // until the page is refreshed.
        view.setRendererPriorityPolicy(
            WebView.RENDERER_PRIORITY_IMPORTANT, false
        )
        view.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        // Android Autofill / password managers only offer to fill
        // WebView forms when the view is marked important for
        // autofill (and constructed with an Activity context, which
        // all surfaces do). Without this, login fields never trigger
        // the system autofill prompt.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            view.importantForAutofill =
                android.view.View.IMPORTANT_FOR_AUTOFILL_YES
        }
        view.scrollBarStyle = android.view.View.SCROLLBARS_INSIDE_OVERLAY
        view.overScrollMode = android.view.View.OVER_SCROLL_IF_CONTENT_SCROLLS
        view.settings.apply {
            // Captcha widgets require JavaScript; once one has
            // been seen in this view it stays on for the session
            // (see onCaptchaSeen), whatever the global setting.
            javaScriptEnabled = settings.javaScriptEnabled ||
                view in captchaCookieViews
            domStorageEnabled = true
            databaseEnabled = true
            // HTTP cache exactly like a browser: LOAD_DEFAULT honours
            // Cache-Control/ETag, so hashed JS/CSS bundles, module
            // graphs, WASM and fonts are reused instead of refetched.
            // Nothing intercepts or rewrites subresource responses
            // (shouldInterceptRequest only observes and returns null),
            // so module CORS, workers and service workers see the
            // real network pipeline.
            cacheMode = WebSettings.LOAD_DEFAULT
            loadsImagesAutomatically = true
            blockNetworkImage = false
            blockNetworkLoads = false
            defaultTextEncodingName = "UTF-8"
            defaultFontSize = 16
            defaultFixedFontSize = 13
            minimumFontSize = 1
            @Suppress("DEPRECATION")
            setRenderPriority(WebSettings.RenderPriority.HIGH)
            // Text autosizing / layout like Chrome mobile.
            layoutAlgorithm = WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            // content:// access is needed for upload previews and
            // picked-file object URLs; it does not grant file:// access.
            allowContentAccess = true
            // Geolocation API on; the prompt itself is handled per
            // origin in onGeolocationPermissionsShowPrompt.
            setGeolocationEnabled(true)
            // Never persist form/autofill data outside the profile.
            @Suppress("DEPRECATION")
            saveFormData = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            // Overview mode zooms some mobile pages out to a blank
            // strip; Chrome does not do this for viewport-meta pages.
            loadWithOverviewMode = false
            textZoom = 100
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            safeBrowsingEnabled = true
        }
        // Pin the UA for the session (see pinnedUserAgents): the
        // first configure wins, later ones keep the pinned value so
        // re-entering a pooled view or adopting a popup into the
        // preview sheet never changes identity mid-session.
        // Capture engine version while stock UA may still show.
        consistentUserAgent(view, UserAgentPreset.CHROME_ANDROID.userAgent!!)
        val resolvedUa = consistentUserAgent(
            view, resolveUserAgent(settings, desktopMode, websiteId)
        )
        val identity = UserAgents.identityFor(
            settings.userAgentPreset, settings.userAgentCustom,
            desktopMode,
            websiteId?.let {
                UserAgents.decodeSite(settings.siteUserAgents, it)
            }
        )
        val existingPin = pinnedUserAgents[view]
        val pinnedUa = when {
            existingPin == null -> resolvedUa.also {
                pinnedUserAgents[view] =
                    PinnedUa(it, explicit = false, identity = identity)
            }
            // Same choice, newer catalog string: keep the pinned
            // UA. A weekly catalog refresh must never change the
            // identity of a live (possibly captcha) session.
            existingPin.identity == identity -> existingPin.ua
            // Choice itself changed (global/per-site/desktop,
            // explicit user action): follow it unless this pin
            // was inherited from an opener (popup must keep the
            // opener identity) or carries no identity (Browser
            // per-host picker, whose choice configure() cannot
            // see). Explicit pins used to keep the old preset
            // forever, so returning to default in Settings left
            // pooled views on Safari and captcha broke again.
            !existingPin.inherited &&
                (existingPin.identity != null ||
                    !existingPin.explicit) -> resolvedUa.also {
                pinnedUserAgents[view] =
                    PinnedUa(it, explicit = false, identity = identity)
            }
            else -> existingPin.ua
        }
        if (view.settings.userAgentString != pinnedUa) {
            view.settings.userAgentString = pinnedUa
        }
        // Passkeys / WebAuthn: default is NONE (API hidden). Use
        // FOR_APP, never FOR_BROWSER: the browser mode makes Chromium
        // call Credential Manager with a web origin, which requires
        // the privileged CREDENTIAL_MANAGER_SET_ORIGIN permission a
        // normal app cannot hold -- on device (v1.0.22) that threw a
        // SecurityException inside RenderFrameHost and crashed the
        // whole app. FOR_APP is the documented mode for apps; the
        // origin becomes the APK key hash, so only relying parties
        // that accept it via asset links succeed, and others fail
        // gracefully in-page instead of crashing.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
            runCatching {
                WebSettingsCompat.setWebAuthenticationSupport(
                    view.settings,
                    WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_APP
                )
            }
        }
        // Client Hints must match the pinned UA: setUserAgentString
        // alone leaves Sec-CH-UA / navigator.userAgentData exposing
        // the real device model and WebView brand, which sites use
        // for bot checks and fingerprinting.
        applyClientHints(view, pinnedUa)
        // Payment Request API (WebView 137+): opt-in via AndroidX
        // WebKit; manifest declares the PAY queries intents payment
        // handlers answer. Secure Payment Confirmation stays
        // unavailable in WebView.
        if (WebViewFeature.isFeatureSupported(
                WebViewFeature.PAYMENT_REQUEST
            )
        ) {
            runCatching {
                WebSettingsCompat.setPaymentRequestEnabled(
                    view.settings, true
                )
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(view.settings, false)
        }
        // Auth flows (muse.ai GatewayWS token, Claude/ChatGPT sign-in)
        // fetch tokens cross-site with credentials; if third-party cookies
        // are off for THIS WebView's profile the token request arrives
        // unauthenticated and the page logs "Failed to get auth token".
        // Apply to both the profile manager and the global manager: with
        // multi-profile the profile manager owns the jar, but some WebView
        // builds consult the global instance for the accept flags.
        val managers = buildList {
            if (profileId != null) add(ProfileManager.cookieManagerFor(profileId))
            add(android.webkit.CookieManager.getInstance())
        }.distinct()
        // Once a captcha has been seen in this view its cookies
        // stay on (see onCaptchaSeen); configure must not turn
        // them back off mid-challenge.
        val thirdParty = settings.thirdPartyCookies ||
            view in captchaCookieViews
        managers.forEach { manager ->
            manager.setAcceptCookie(true)
            manager.setAcceptThirdPartyCookies(view, thirdParty)
        }
        // Allow service workers (many AI app shells register one for the
        // session/token refresh); default client = network passthrough.
        // Set once: re-setting the client on every configure could
        // disturb a controlling service worker mid-session.
        if (!serviceWorkerClientSet) {
            serviceWorkerClientSet = true
            runCatching {
                android.webkit.ServiceWorkerController.getInstance()
                    .setServiceWorkerClient(
                        object : android.webkit.ServiceWorkerClient() {}
                    )
            }
        }
    }
}

/** One captured console line for the devtools panel. */
data class ConsoleEntry(
    val level: String,
    val message: String,
    val source: String,
    val line: Int,
    val at: Long = System.currentTimeMillis()
)
