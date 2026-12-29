package id.web.shanev.space

import android.app.Application
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import id.web.shanev.space.data.preferences.SettingsStore
import id.web.shanev.space.notification.BadgePollingWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class ShanevApp : Application() {

    override fun onCreate() {
        super.onCreate()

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
        }
    }
}
