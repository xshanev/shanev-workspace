package id.web.shanev.space.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import android.widget.Toast

/**
 * Shared navigation policy for viewer, Browser tab, and link preview.
 *
 * Rules (never silently cancel valid navigation):
 * - http/https and about:blank stay in the WebView.
 * - intent:// resolves to an installed app or its browser fallback URL.
 * - tel/mailto/sms/geo/market go to the system handler, with a toast
 *   when nothing can open them.
 * - Everything else (file:, content:, javascript:, unknown schemes) is
 *   blocked with a toast instead of being handed to ACTION_VIEW, which
 *   would let a page launch arbitrary app components.
 */
object WebNavigation {

    private val EXTERNAL_SCHEMES = setOf(
        "tel", "mailto", "sms", "smsto", "geo", "market", "whatsapp",
        "tg", "signal", "zoommtg", "zoomus", "skype", "facetime",
        "bitcoin", "ethereum", "upi", "spotify", "fb", "instagram",
        "twitter", "line", "viber", "weixin", "alipays", "kakao",
        "gojek", "grab", "ovo", "dana", "shopeeid", "tokopedia"
    )

    /** Schemes that must never leave the WebView / launch components. */
    private val BLOCKED_SCHEMES = setOf(
        "file", "content", "javascript", "chrome", "devtools",
        "view-source", "filesystem", "res", "android-app"
    )

    /**
     * Hosts that run sign-in flows. A user tap that leaves the site for
     * one of these must stay in the main frame: routing OAuth into the
     * preview panel breaks window.opener/postMessage completion and the
     * redirect back never lands in the account session view.
     */
    private val AUTH_HOSTS = setOf(
        "accounts.google.com",
        "accounts.youtube.com",
        "login.microsoftonline.com",
        "login.live.com",
        "appleid.apple.com",
        "auth.openai.com"
    )

    // NOTE: there is deliberately no per-host UA treatment any
    // more. Swapping the UA for Google auth hosts (and restoring it
    // afterwards) changed the identity mid-session, which captcha
    // widgets read as bot behaviour; the UA is pinned per WebView
    // in WebViewSetup instead.

    fun isAuthHost(host: String?): Boolean {
        val normalized = host?.lowercase() ?: return false
        return normalized in AUTH_HOSTS ||
            normalized.startsWith("login.") ||
            normalized.startsWith("auth.") ||
            normalized.startsWith("accounts.") ||
            normalized.startsWith("oauth.") ||
            normalized.startsWith("sso.")
    }

    /**
     * Handles a non-http(s) navigation. Returns true when the WebView
     * must not load it (handled externally or blocked), false when the
     * WebView should load it normally.
     */
    fun handleScheme(
        context: Context, view: WebView, uri: Uri,
        isForMainFrame: Boolean = true,
        hasGesture: Boolean = false,
        isRedirect: Boolean = false
    ): Boolean {
        val scheme = uri.scheme?.lowercase()
        // Captcha/challenge endpoints never leave the WebView:
        // no preview sheet, no external app. Their iframe/script/
        // postMessage flow only works in place (see CaptchaHosts).
        if ((scheme == "http" || scheme == "https") &&
            CaptchaHosts.isCaptcha(uri.host, uri.path)
        ) {
            return false
        }
        return when (scheme) {
            // about:blank / about:srcdoc are how captcha widgets
            // and many embeds bootstrap their frame; always allow.
            "http", "https", "about" -> false
            "blob", "data" -> {
                // Blob/data navigation is preview by default:
                // iframe src and plain main-frame navigation are
                // the site showing a file, not saving it. Only a
                // just-tapped explicit download control turns this
                // into a download; non-displayable content still
                // reaches DownloadListener as the fallback.
                val decision = FileDownloads.navigationIntent(
                    view, isForMainFrame, hasGesture, isRedirect
                )
                FileDownloads.logIntent(
                    decision,
                    if (isForMainFrame) "navigation"
                    else "iframe-src",
                    DownloadLogic.originOf(
                        uri.toString().removePrefix("blob:")
                    )?.host ?: uri.host ?: "page"
                )
                if (decision.intent ==
                    DownloadLogic.BlobIntent.DOWNLOAD
                ) {
                    FileDownloads.requestBlob(
                        view, uri.toString(), null,
                        decision.reason
                    )
                    true
                } else {
                    false
                }
            }
            "intent" -> {
                runCatching {
                    val intent = Intent.parseUri(
                        uri.toString(), Intent.URI_INTENT_SCHEME
                    )
                    // Never let a page pick an explicit component.
                    intent.component = null
                    intent.selector = null
                    val fallback =
                        intent.getStringExtra("browser_fallback_url")
                    if (intent.resolveActivity(context.packageManager) != null) {
                        context.startActivity(intent)
                    } else if (fallback != null &&
                        (fallback.startsWith("https://") ||
                            fallback.startsWith("http://"))
                    ) {
                        view.loadUrl(fallback)
                    } else {
                        Toast.makeText(
                            context, "No app can open this link.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }.onFailure {
                    Toast.makeText(
                        context, "Could not open this link.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                true
            }
            in EXTERNAL_SCHEMES -> {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                }.onFailure {
                    Toast.makeText(
                        context, "No app can open this link.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                true
            }
            in BLOCKED_SCHEMES -> {
                Toast.makeText(
                    context, "Blocked an unsupported link type.",
                    Toast.LENGTH_SHORT
                ).show()
                true
            }
            else -> {
                // Unknown custom scheme (banking, transit, game deep
                // links…): a normal browser offers it to the installed
                // app. Only launch when something resolves, never an
                // explicit component chosen by the page.
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    component = null
                    selector = null
                }
                if (intent.resolveActivity(context.packageManager) != null) {
                    runCatching { context.startActivity(intent) }
                        .onFailure {
                            Toast.makeText(
                                context, "No app can open this link.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                } else {
                    Toast.makeText(
                        context, "No app can open this link.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                true
            }
        }
    }
}

/**
 * Hands a live popup WebView (window.open / target=_blank) to the
 * preview sheet so window.opener, POST bodies and the opener's
 * postMessage channel survive, instead of destroying the popup and
 * re-loading its URL in a fresh view.
 */
object PopupHolder {
    var pendingView: WebView? = null

    fun offer(view: WebView) {
        pendingView?.destroy()
        pendingView = view
    }

    fun take(): WebView? {
        val view = pendingView
        pendingView = null
        return view
    }
}
