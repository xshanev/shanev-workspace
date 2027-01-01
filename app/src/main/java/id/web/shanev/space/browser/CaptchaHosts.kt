package id.web.shanev.space.browser

import java.net.URI

/**
 * Bot-challenge / captcha endpoints that must be left completely
 * alone by Shanev's routing and page shims:
 *
 * - Turnstile (challenges.cloudflare.com) and the Cloudflare
 *   interstitial challenge platform (same-origin
 *   /cdn-cgi/challenge-platform/...).
 * - hCaptcha (*.hcaptcha.com), reCAPTCHA (*.recaptcha.net and
 *   google.com/recaptcha/...).
 * - Vercel Security Checkpoint: same-origin interstitial, worker at
 *   /.well-known/vercel/security/... and a first-party _vcrcs
 *   cookie. There is no dedicated checkpoint host, so this is a
 *   path rule on any host.
 * - DataDome (*.captcha-delivery.com challenge iframe,
 *   *.datadome.co tag/API, datado.me).
 * - Arkose Labs / FunCaptcha (*.arkoselabs.com, *.funcaptcha.com,
 *   plus vanity hosts with an "arkoselabs"/"funcaptcha" label such
 *   as arkoselabs.example.com).
 * - GeeTest (*.geetest.com: static, gcaptcha4, api, api-na...).
 * - Friendly Captcha (*.friendlycaptcha.com/.eu, *.frcapi.com).
 *
 * Why: these widgets fingerprint the frame (UA stability, WebGL,
 * postMessage to the opener, third-party cookies). Routing their
 * navigation into the link-preview sheet or an external app, or
 * running Shanev's heavy document-start shims inside their iframe,
 * reads as bot behaviour (device log: Turnstile on
 * dash.cloudflare.com failing with error 600010 after the UA was
 * swapped mid-session). Detection is host/path only -- never query
 * strings, sitekeys or tokens -- and diagnostics log the host only.
 *
 * Honest limits: same-origin interstitials (Vercel checkpoint,
 * Cloudflare/DataDome block pages) are served at the site's own
 * URL, so the main frame cannot be recognised from its location
 * alone; only their worker/challenge subresource paths match here.
 * Arkose vanity subdomains without an arkoselabs/funcaptcha label
 * are likewise not recognisable by host.
 */
object CaptchaHosts {

    /** Domain suffix -> provider, matched on the domain or a subdomain. */
    private val DOMAIN_PROVIDERS: List<Pair<String, String>> = listOf(
        "challenges.cloudflare.com" to "turnstile",
        "hcaptcha.com" to "hcaptcha",
        "recaptcha.net" to "recaptcha",
        "captcha-delivery.com" to "datadome",
        "datadome.co" to "datadome",
        "datado.me" to "datadome",
        "arkoselabs.com" to "arkose",
        "funcaptcha.com" to "arkose",
        "geetest.com" to "geetest",
        "friendlycaptcha.com" to "friendlycaptcha",
        "friendlycaptcha.eu" to "friendlycaptcha",
        "frcapi.com" to "friendlycaptcha"
    )

    /** Same-origin challenge paths -> provider, any host. */
    private val PATH_PROVIDERS: List<Pair<String, String>> = listOf(
        "/.well-known/vercel/security/" to "vercel-checkpoint",
        "/cdn-cgi/challenge-platform/" to "cloudflare-challenge",
        "/cdn-cgi/challenge/" to "cloudflare-challenge"
    )

    private val GOOGLE_RECAPTCHA_HOSTS = setOf(
        "google.com", "www.google.com",
        "gstatic.com", "www.gstatic.com"
    )

    fun providerFor(host: String?, path: String?): String? {
        val h = host?.lowercase()?.trimEnd('.')?.takeIf {
            it.isNotEmpty()
        } ?: return null
        val p = path.orEmpty()
        for ((domain, provider) in DOMAIN_PROVIDERS) {
            if (h == domain || h.endsWith(".$domain")) return provider
        }
        // Arkose vanity hosts: arkoselabs.<site>, funcaptcha.<site>.
        val labels = h.split('.')
        if ("arkoselabs" in labels || "funcaptcha" in labels) {
            return "arkose"
        }
        // reCAPTCHA served from Google hosts by path.
        if ((h in GOOGLE_RECAPTCHA_HOSTS ||
                labels.firstOrNull() == "recaptcha") &&
            (p == "/recaptcha" || p.startsWith("/recaptcha/"))
        ) {
            return "recaptcha"
        }
        for ((prefix, provider) in PATH_PROVIDERS) {
            if (p.startsWith(prefix)) return provider
        }
        return null
    }

    fun isCaptcha(host: String?, path: String?): Boolean =
        providerFor(host, path) != null

    /** Host+path of [url] only; query/fragment are never inspected. */
    fun providerForUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        return providerFor(uri.host, uri.path)
    }

    fun isCaptchaUrl(url: String?): Boolean =
        providerForUrl(url) != null

    fun hostOf(url: String?): String? =
        url?.let { runCatching { URI(it).host }.getOrNull() }
            ?.lowercase()

    /**
     * JS mirror of the rules above, for the document-start shims.
     * Those scripts are registered for "*" (Shanev must work on any
     * site and addDocumentStartJavaScript has no exclusion rules),
     * so each shim checks its own frame first and returns before
     * touching anything when the frame is a captcha frame. Keep in
     * sync with [DOMAIN_PROVIDERS]/[PATH_PROVIDERS]; the unit test
     * asserts every domain/path appears here.
     */
    val JS_GUARD: String = """
try{
  var __shHost=(location.hostname||'').toLowerCase();
  var __shPath=location.pathname||'';
  var __shDomains=['challenges.cloudflare.com','hcaptcha.com',
    'recaptcha.net','captcha-delivery.com','datadome.co',
    'datado.me','arkoselabs.com','funcaptcha.com','geetest.com',
    'friendlycaptcha.com','friendlycaptcha.eu','frcapi.com'];
  for(var __shI=0;__shI<__shDomains.length;__shI++){
    var __shD=__shDomains[__shI];
    if(__shHost===__shD||
       __shHost.slice(-(__shD.length+1))==='.'+__shD) return;
  }
  var __shLabels=__shHost.split('.');
  if(__shLabels.indexOf('arkoselabs')>=0||
     __shLabels.indexOf('funcaptcha')>=0) return;
  if((__shHost==='google.com'||__shHost==='www.google.com'||
      __shHost==='gstatic.com'||__shHost==='www.gstatic.com'||
      __shLabels[0]==='recaptcha')&&
     (__shPath==='/recaptcha'||
      __shPath.indexOf('/recaptcha/')===0)) return;
  if(__shPath.indexOf('/.well-known/vercel/security/')===0||
     __shPath.indexOf('/cdn-cgi/challenge-platform/')===0||
     __shPath.indexOf('/cdn-cgi/challenge/')===0) return;
}catch(__shE){}
""".trimIndent()
}
