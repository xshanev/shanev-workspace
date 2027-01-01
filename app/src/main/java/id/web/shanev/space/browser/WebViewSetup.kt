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

/**
 * Shared WebView configuration for account sessions, link previews, and
 * browser mode, tuned for maximum site compatibility:
 *
 * - Chrome-like user agent. The default WebView UA contains "; wv", which
 *   many sites (including Google sign-in and several app shells) use to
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

    val DESKTOP_UA: String =
        UserAgentPreset.CHROME_DESKTOP.userAgent!!

    /**
     * Generic Chrome-like UA. Previously derived from the stock
     * WebView UA, which exposed the real device model and build
     * (e.g. "Infinix X6853 Build/..."); now a generic identity.
     */
    fun chromeLikeUserAgent(context: Context): String =
        UserAgentPreset.CHROME_ANDROID.userAgent!!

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
     * Google sign-in in an embedded WebView is rejected with
     * disallowed_useragent when the UA looks like a mobile WebView.
     * For Google auth hosts only, present the plain desktop Chrome
     * identity (same UA as Desktop site mode, client hints synced)
     * and allow third-party cookies so the OAuth round-trip can set
     * its cookies; leaving the auth host restores the normal UA and
     * the user's third-party-cookie setting. Returns true when the
     * UA changed and the caller must load [url] itself, so the very
     * first auth request already carries the desktop identity.
     * Honest limit: Google may still reject some flows server-side;
     * this removes the user-agent signal, it is not a guarantee.
     */
    fun authNavigationUa(
        view: WebView,
        url: String,
        normalUa: String,
        thirdPartyCookies: Boolean
    ): Boolean {
        val host = runCatching {
            android.net.Uri.parse(url).host?.lowercase()
        }.getOrNull()
        val auth = WebNavigation.isGoogleAuthHost(host)
        val desired = if (auth) DESKTOP_UA else normalUa
        runCatching {
            android.webkit.CookieManager.getInstance()
                .setAcceptThirdPartyCookies(
                    view, if (auth) true else thirdPartyCookies
                )
        }
        if (view.settings.userAgentString == desired) return false
        view.settings.userAgentString = desired
        applyClientHints(view, desired)
        id.web.shanev.space.util.AppLog.log(
            "auth",
            if (auth) "desktop UA for $host"
            else "normal UA restored at $host"
        )
        return true
    }

    fun applyClientHints(view: WebView, ua: String) {
        if (!WebViewFeature.isFeatureSupported(
                WebViewFeature.USER_AGENT_METADATA
            )
        ) return
        runCatching {
            val chromeMajor = Regex("Chrome/(\\d+)")
                .find(ua)?.groupValues?.get(1)
            val builder = androidx.webkit.UserAgentMetadata.Builder()
                .setMobile(ua.contains("Mobile"))
                .setPlatform(
                    when {
                        ua.contains("Android") -> "Android"
                        ua.contains("iPhone") -> "iOS"
                        else -> "Linux"
                    }
                )
            if (ua.contains("Pixel 8")) {
                builder.setModel("Pixel 8")
                    .setPlatformVersion("14.0.0")
            }
            if (chromeMajor != null) {
                builder.setBrandVersionList(
                    listOf(
                        androidx.webkit.UserAgentMetadata
                            .BrandVersion.Builder()
                            .setBrand("Google Chrome")
                            .setMajorVersion(chromeMajor)
                            .setFullVersion("$chromeMajor.0.0.0")
                            .build(),
                        androidx.webkit.UserAgentMetadata
                            .BrandVersion.Builder()
                            .setBrand("Chromium")
                            .setMajorVersion(chromeMajor)
                            .setFullVersion("$chromeMajor.0.0.0")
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
            javaScriptEnabled = settings.javaScriptEnabled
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
            userAgentString =
                resolveUserAgent(settings, desktopMode, websiteId)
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
        // Client Hints must match the custom UA: setUserAgentString
        // alone leaves Sec-CH-UA / navigator.userAgentData exposing
        // the real device model and WebView brand, which sites use
        // for bot checks and fingerprinting.
        if (WebViewFeature.isFeatureSupported(
                WebViewFeature.USER_AGENT_METADATA
            )
        ) {
            runCatching {
                val ua = view.settings.userAgentString ?: ""
                val chromeMajor = Regex("Chrome/(\\d+)")
                    .find(ua)?.groupValues?.get(1)
                val builder = androidx.webkit.UserAgentMetadata.Builder()
                    .setMobile(ua.contains("Mobile"))
                    .setPlatform(
                        when {
                            ua.contains("Android") -> "Android"
                            ua.contains("iPhone") -> "iOS"
                            else -> "Linux"
                        }
                    )
                if (ua.contains("Pixel 8")) {
                    builder.setModel("Pixel 8")
                        .setPlatformVersion("14.0.0")
                }
                if (chromeMajor != null) {
                    builder.setBrandVersionList(
                        listOf(
                            androidx.webkit.UserAgentMetadata
                                .BrandVersion.Builder()
                                .setBrand("Google Chrome")
                                .setMajorVersion(chromeMajor)
                                .setFullVersion("$chromeMajor.0.0.0")
                                .build(),
                            androidx.webkit.UserAgentMetadata
                                .BrandVersion.Builder()
                                .setBrand("Chromium")
                                .setMajorVersion(chromeMajor)
                                .setFullVersion("$chromeMajor.0.0.0")
                                .build()
                        )
                    )
                }
                WebSettingsCompat.setUserAgentMetadata(
                    view.settings, builder.build()
                )
            }
        }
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
        managers.forEach { manager ->
            manager.setAcceptCookie(true)
            manager.setAcceptThirdPartyCookies(view, settings.thirdPartyCookies)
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
