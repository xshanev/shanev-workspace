package id.web.shanev.space.browser

import android.content.Context
import android.webkit.WebView

/**
 * Eruda mobile devtools overlay, bundled as an asset (MIT, see
 * assets/eruda.LICENSE.txt) and injected with evaluateJavascript, which
 * bypasses page CSP that would block a CDN script tag.
 *
 * A page navigation destroys the injected DOM, so persistence across page
 * changes is achieved by re-injecting automatically: callers invoke
 * [injectIfEnabled] from onPageFinished and from doUpdateVisitedHistory
 * (SPA pushState navigations). A window flag prevents double-init on the
 * same document, and Eruda's own settings persist in the page origin's
 * localStorage, so panel position/theme survive reloads.
 */
object ErudaInjector {

    @Volatile
    private var script: String? = null

    private fun loadScript(context: Context): String? {
        script?.let { return it }
        return runCatching {
            context.assets.open("eruda.min.js").bufferedReader().use { it.readText() }
        }.getOrNull()?.also { script = it }
    }

    fun injectIfEnabled(view: WebView, enabled: Boolean) {
        if (!enabled) return
        // Devtools overlay must not land on a captcha main frame.
        if (CaptchaHosts.isCaptchaUrl(view.url)) return
        val eruda = loadScript(view.context) ?: return
        // Fast path: already present in this document, just make sure the
        // entry button is shown.
        view.evaluateJavascript(
            "window.__shanevEruda ? 'present' : 'missing'"
        ) { result ->
            if (result?.contains("present") == true) {
                view.evaluateJavascript(
                    "try { eruda.show() } catch (e) {}", null
                )
            } else {
                view.evaluateJavascript(
                    eruda +
                        "\n;try { if (!window.__shanevEruda) {" +
                        " window.__shanevEruda = true; eruda.init(); } }" +
                        " catch (e) {}",
                    null
                )
            }
        }
    }

    fun remove(view: WebView) {
        view.evaluateJavascript(
            "try { eruda.destroy() } catch (e) {}" +
                " window.__shanevEruda = false;",
            null
        )
    }
}
