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

    private val EXTERNAL_SCHEMES =
        setOf("tel", "mailto", "sms", "smsto", "geo", "market")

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
    fun handleScheme(context: Context, view: WebView, uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase()
        return when (scheme) {
            "http", "https", "about" -> false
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
            else -> {
                Toast.makeText(
                    context, "Blocked an unsupported link type.",
                    Toast.LENGTH_SHORT
                ).show()
                true
            }
        }
    }
}
