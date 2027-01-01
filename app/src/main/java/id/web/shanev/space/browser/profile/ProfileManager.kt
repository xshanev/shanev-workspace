package id.web.shanev.space.browser.profile

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID

/**
 * Owns the mapping between Shanev Space accounts and AndroidX WebKit
 * multi-profiles.
 *
 * Each account gets its own named profile. A profile has its own
 * [CookieManager], [WebStorage] (localStorage / IndexedDB / service-worker
 * storage), cache and geolocation permissions, so logging into one account
 * cannot authenticate another.
 *
 * Multi-profile requires a sufficiently new Android System WebView
 * (feature [WebViewFeature.MULTI_PROFILE], WebView 113+). When the installed
 * WebView does not support it, [isSupported] is false and the app must say so
 * plainly instead of pretending isolation exists; see README "Session
 * isolation" for the fallback behaviour.
 *
 * All functions must be called on the main thread.
 */
object ProfileManager {

    private const val PREFIX = "shanev_"

    /**
     * Profile of the standalone Browser, separate from every account.
     * Same value as the constant BrowserScreen has always used; the
     * name must never change or the Browser's saved session is lost.
     */
    const val BROWSER_PROFILE_ID = "shanev_browser_main"

    /** Outcome of [copyCookiesForOrigin]; counts only, never values. */
    sealed interface CookieCopyResult {
        /**
         * [copied] of [attempted] cookies are present in the target
         * profile afterwards (verified by reading it back).
         */
        data class Copied(val copied: Int, val attempted: Int) :
            CookieCopyResult

        /** The source profile holds no cookies for this origin. */
        data object NoCookies : CookieCopyResult

        /**
         * No multi-profile support: source and target would be the
         * same shared [CookieManager], so there is nothing to copy.
         */
        data object Unsupported : CookieCopyResult

        data object SameProfile : CookieCopyResult

        /** Invalid origin or the platform rejected the operation. */
        data object Failed : CookieCopyResult
    }

    val isSupported: Boolean
        get() = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        }.getOrDefault(false)

    /** A fresh, never-reused profile name for a new account. */
    fun newProfileId(): String = PREFIX + UUID.randomUUID().toString().replace("-", "")

    fun isShanevProfile(profileId: String): Boolean = profileId.startsWith(PREFIX)

    /**
     * Binds [webView] to the account's profile. Must be called before the
     * WebView loads anything. Returns true when real isolation is active,
     * false when the device fell back to the shared default profile.
     */
    fun attach(webView: WebView, profileId: String): Boolean {
        if (!isSupported) return false
        val profile = ProfileStore.getInstance().getOrCreateProfile(profileId)
        WebViewCompat.setProfile(webView, profile.name)
        return true
    }

    /** The profile bound to this WebView, or null in fallback mode. */
    fun profileOf(webView: WebView): Profile? {
        if (!isSupported) return null
        return runCatching { WebViewCompat.getProfile(webView) }.getOrNull()
    }

    fun profileExists(profileId: String): Boolean {
        if (!isSupported) return false
        return runCatching {
            ProfileStore.getInstance().getProfile(profileId) != null
        }.getOrDefault(false)
    }

    fun cookieManagerFor(profileId: String): CookieManager {
        if (isSupported) {
            val profile = runCatching {
                ProfileStore.getInstance().getOrCreateProfile(profileId)
            }.getOrNull()
            if (profile != null) return profile.cookieManager
        }
        return CookieManager.getInstance()
    }

    /**
     * Clears one account's cookies and web storage without touching any other
     * account. In fallback mode (no multi-profile) only the given origins can
     * be cleared, because storage is shared; callers pass the website origin.
     */
    fun clearProfileData(profileId: String, fallbackOrigins: List<String> = emptyList()) {
        if (isSupported) {
            val profile = runCatching {
                ProfileStore.getInstance().getProfile(profileId)
            }.getOrNull() ?: return
            profile.cookieManager.removeAllCookies(null)
            profile.cookieManager.flush()
            profile.webStorage.deleteAllData()
            runCatching { profile.geolocationPermissions.clearAll() }
        } else {
            // Shared-profile fallback: remove this site's cookies/storage only.
            // Other sites keep their data, but other accounts of the SAME site
            // share this storage — the UI warns about this before proceeding.
            val cookies = CookieManager.getInstance()
            for (origin in fallbackOrigins) {
                cookies.getCookie(origin)
                    ?.split(';')
                    ?.map { it.substringBefore('=').trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.forEach { name ->
                        cookies.setCookie(origin, "$name=; Max-Age=0; Path=/")
                    }
                WebStorage.getInstance().deleteOrigin(origin)
            }
            cookies.flush()
        }
    }

    /**
     * Permanently deletes an account's profile and all of its data.
     * The account's WebView must already be destroyed, otherwise the profile
     * is still in use and deletion is deferred by the platform.
     */
    fun deleteProfile(profileId: String) {
        if (!isSupported) return
        runCatching {
            val store = ProfileStore.getInstance()
            if (store.getProfile(profileId) != null) {
                store.deleteProfile(profileId)
            }
        }
    }

    /**
     * Copies the cookies [fromProfileId] holds for [originUrl]
     * (scheme + host of one website) into [toProfileId], overwriting
     * same-name cookies there, then flushes the target profile.
     * Other origins and other profiles are untouched, and the source
     * profile keeps its cookies. See [SessionCookieCopy] for what a
     * copy can and cannot preserve. Cookie values are credentials:
     * this function never logs them.
     */
    fun copyCookiesForOrigin(
        fromProfileId: String,
        toProfileId: String,
        originUrl: String
    ): CookieCopyResult {
        if (!isSupported) return CookieCopyResult.Unsupported
        if (fromProfileId == toProfileId) {
            return CookieCopyResult.SameProfile
        }
        val uri = runCatching { java.net.URI(originUrl) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (uri?.host == null || (scheme != "http" && scheme != "https")) {
            return CookieCopyResult.Failed
        }
        return runCatching<CookieCopyResult> {
            val source = cookieManagerFor(fromProfileId)
            val target = cookieManagerFor(toProfileId)
            val pairs = SessionCookieCopy.parse(
                source.getCookie(originUrl)
            )
            if (pairs.isEmpty()) {
                return@runCatching CookieCopyResult.NoCookies
            }
            target.setAcceptCookie(true)
            val isHttps = scheme == "https"
            for (pair in pairs) {
                target.setCookie(
                    originUrl,
                    SessionCookieCopy.setCookieValue(pair, isHttps)
                )
            }
            target.flush()
            // setCookie silently drops values Chromium rejects, so
            // report what actually landed instead of what was tried.
            val landed = SessionCookieCopy.parse(
                target.getCookie(originUrl)
            ).mapTo(HashSet()) { it.first }
            CookieCopyResult.Copied(
                copied = pairs.count { it.first in landed },
                attempted = pairs.size
            )
        }.getOrDefault(CookieCopyResult.Failed)
    }

    /** Names of all Shanev profiles currently known to the WebView. */
    fun allProfileNames(): List<String> {
        if (!isSupported) return emptyList()
        return runCatching {
            ProfileStore.getInstance().allProfileNames.filter { isShanevProfile(it) }
        }.getOrDefault(emptyList())
    }
}
