package id.web.shanev.space.browser.session

import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView
import id.web.shanev.space.browser.profile.ProfileManager

/**
 * Keeps a small number of account WebViews alive in memory so switching
 * accounts is instant and in-page state (scroll position, SPA state) is
 * preserved. Each pooled WebView is permanently bound to its account's
 * profile; a WebView is never recycled for a different account.
 *
 * The pool is only a cache: after process death every account is restored
 * from its on-disk profile, which is where the session actually lives.
 *
 * Main thread only.
 */
object WebViewPool {

    private const val MAX_POOLED = 4

    // Access-ordered so the least recently used account is evicted first.
    private val pool = LinkedHashMap<Long, WebView>(MAX_POOLED, 0.75f, true)

    /**
     * Returns the account's WebView, creating and profile-binding it on first
     * use. [configure] runs only for a freshly created WebView.
     */
    fun obtain(
        context: Context,
        accountId: Long,
        profileId: String,
        configure: (WebView) -> Unit
    ): WebView {
        pool[accountId]?.let { existing ->
            detach(existing)
            return existing
        }
        val webView = WebView(context)
        // Bind the profile BEFORE any content loads; this is what makes the
        // session independent. Never load first and attach later.
        ProfileManager.attach(webView, profileId)
        configure(webView)
        pool[accountId] = webView
        evictIfNeeded(keepAccountId = accountId)
        return webView
    }

    fun peek(accountId: Long): WebView? = pool[accountId]

    fun isAlive(accountId: Long): Boolean = pool.containsKey(accountId)

    /** Detaches the WebView from its parent so Compose can re-attach it. */
    fun detach(webView: WebView) {
        (webView.parent as? ViewGroup)?.removeView(webView)
    }

    /** Clears cache/history of the pooled WebView for one account. */
    fun clearData(accountId: Long) {
        pool[accountId]?.let { webView ->
            webView.clearCache(true)
            webView.clearHistory()
            webView.clearFormData()
        }
    }

    fun clearAllCaches() {
        pool.values.forEach { it.clearCache(true) }
    }

    /** Destroys one account's WebView (account deleted or render crash). */
    fun destroy(accountId: Long) {
        pool.remove(accountId)?.let { webView ->
            detach(webView)
            webView.stopLoading()
            webView.webChromeClient = null
            webView.webViewClient = android.webkit.WebViewClient()
            webView.destroy()
        }
    }

    fun destroyAll() {
        pool.keys.toList().forEach { destroy(it) }
    }

    private fun evictIfNeeded(keepAccountId: Long) {
        while (pool.size > MAX_POOLED) {
            val eldest = pool.keys.firstOrNull { it != keepAccountId } ?: break
            // Destroying the view does not delete the session: cookies and
            // storage live in the profile on disk and are restored on reopen.
            destroy(eldest)
        }
    }
}
