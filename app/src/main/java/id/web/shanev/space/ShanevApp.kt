package id.web.shanev.space

import android.app.Application
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import id.web.shanev.space.browser.proxy.ProxyCoreController
import id.web.shanev.space.browser.proxy.ProxyLocation
import id.web.shanev.space.data.preferences.SettingsStore
import id.web.shanev.space.notification.BadgePollingWorker
import id.web.shanev.space.notification.UpdateCheckWorker
import id.web.shanev.space.util.AppLog
import id.web.shanev.space.util.ErrorReporter
import id.web.shanev.space.util.StorageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class ShanevApp : Application() {

    override fun onCreate() {
        super.onCreate()

        AppLog.init(this)
        // UA catalog intentionally not initialised: inactive by
        // default after the 2027-01-02 captcha regression (see
        // UserAgentCatalog.ENABLED).
        // Arm the periodic background update check immediately, not
        // after the settings read below; KEEP policy makes repeat
        // calls on every start harmless (no clock reset).
        runCatching { UpdateCheckWorker.schedule(this) }
        AppLog.log("app", "start ${BuildConfig.VERSION_NAME}")

        // Record the last crash so it can be shown in Settings instead of
        // the user only seeing "app stopped". The next launch surfaces it
        // in a dialog with Copy / GitHub issue actions (AppRoot).
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val writer = java.io.StringWriter()
                error.printStackTrace(java.io.PrintWriter(writer))
                java.io.File(filesDir, "last-crash.txt").writeText(
                    java.util.Date().toString() + "\n" +
                        ErrorReporter.deviceInfo(this@ShanevApp) + "\n\n" +
                        writer.toString()
                )
                AppLog.log(
                    "crash",
                    "${error.javaClass.simpleName}: ${error.message}"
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
        // If the proxy auto-disables (all nodes dead), persist the
        // off state and tell the user instead of leaving a broken
        // proxy silently enabled.
        ProxyCoreController.onAutoDisabled = { message ->
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                SettingsStore(this@ShanevApp).update {
                    it.copy(proxyEnabled = false)
                }
            }
            android.widget.Toast.makeText(
                this, message, android.widget.Toast.LENGTH_LONG
            ).show()
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val settings = SettingsStore(this@ShanevApp).settings.first()
            // Auto cache trim (opt-in): cache only, never logs anyone out.
            runCatching {
                StorageManager.trimCacheIfNeeded(
                    this@ShanevApp,
                    settings.autoCacheTrim,
                    settings.cacheLimitMb
                )
            }
            BadgePollingWorker.schedule(
                this@ShanevApp,
                settings.pollingIntervalMinutes
            )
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
                ) { ok ->
                    if (!ok) {
                        CoroutineScope(
                            SupervisorJob() + Dispatchers.IO
                        ).launch {
                            SettingsStore(this@ShanevApp).update {
                                it.copy(proxyEnabled = false)
                            }
                        }
                    }
                }
            }
        }
    }
}
