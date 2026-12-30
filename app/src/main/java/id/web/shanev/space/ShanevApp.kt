package id.web.shanev.space

import android.app.Application
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import id.web.shanev.space.browser.proxy.ProxyCoreController
import id.web.shanev.space.browser.proxy.ProxyLocation
import id.web.shanev.space.data.preferences.SettingsStore
import id.web.shanev.space.notification.BadgePollingWorker
import id.web.shanev.space.notification.UpdateCheckWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class ShanevApp : Application() {

    override fun onCreate() {
        super.onCreate()

        // Record the last crash so it can be shown in Settings instead of
        // the user only seeing "app stopped".
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val writer = java.io.StringWriter()
                error.printStackTrace(java.io.PrintWriter(writer))
                java.io.File(filesDir, "last-crash.txt").writeText(
                    java.util.Date().toString() + "\n" + writer.toString()
                )
            }
            previousHandler?.uncaughtException(thread, error)
        }

        // Enable Safe Browsing for all WebViews in the app.
        runCatching {
            WebViewCompat.startSafeBrowsing(this) { }
        }

        // WebView debugging stays off in release builds; sessions and
        // cookies must never be inspectable in production.
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)

        // Schedule optional badge polling at the user's chosen interval.
        // The worker itself no-ops when no account opted in.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val settings = SettingsStore(this@ShanevApp).settings.first()
            BadgePollingWorker.schedule(
                this@ShanevApp,
                settings.pollingIntervalMinutes
            )
            // Background update check every 15 min: one system
            // notification per version, app open or not.
            UpdateCheckWorker.schedule(this@ShanevApp)
            // Start the proxy as early as possible when the user left
            // it on. Pages opened in the first seconds, before Mihomo is
            // ready and the proxy override is installed, can still load
            // directly; enabling from Settings/viewer reloads the page.
            if (settings.proxyEnabled) {
                ProxyCoreController.enable(
                    this@ShanevApp,
                    runCatching {
                        ProxyLocation.valueOf(settings.proxyLocation)
                    }.getOrDefault(ProxyLocation.SINGAPORE),
                    settings.proxyCustomConfig
                )
            }
        }
    }
}
