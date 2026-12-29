package id.web.shanev.space.notification

import android.webkit.JavascriptInterface
import id.web.shanev.space.data.database.NotificationEntity

/**
 * Modular notification architecture.
 *
 * Shanev Space is honest about what Android WebView can and cannot do:
 *
 * 1. [WebNotificationBridge] — in-page Notification API. Android WebView does
 *    not implement the web Notification API or Web Push. Shanev Space injects
 *    a small shim that forwards `new Notification(...)` calls from the page
 *    (while the account is open) into the notification center. This covers
 *    sites that notify through the page itself, e.g. chat apps.
 *
 * 2. Badge polling ([BadgePollingWorker]) — optional, per account. Periodically
 *    fetches the site's page with the account's own cookies and watches the
 *    unread-count badge in the title, e.g. "(3) GitHub". This is periodic,
 *    not real-time, and respects WorkManager/battery limits.
 *
 * 3. Official APIs — a future source can implement [NotificationSource] with
 *    a documented, authorized API (OAuth etc.). No scraping of private
 *    endpoints and no password collection is ever used.
 *
 * True Web Push (service-worker push while the app is closed) is NOT
 * supported by Android WebView and is not claimed anywhere in the UI.
 */
interface NotificationSource {
    val id: String
    val displayName: String
}

object WebNotificationSource : NotificationSource {
    override val id: String = "web"
    override val displayName: String = "In-page notifications"
}

object PollingNotificationSource : NotificationSource {
    override val id: String = "polling"
    override val displayName: String = "Badge polling"
}

/**
 * JavaScript bridge exposed to pages as `ShanevBridge`. It accepts exactly
 * one thing — a notification title/body — validates lengths, rate-limits,
 * and hands off to [onNotification]. It exposes no cookies, no storage, and
 * no other app capability to the page.
 */
class WebNotificationBridge(
    private val websiteId: Long,
    private val accountId: Long,
    private val currentUrl: () -> String?,
    private val isEnabled: () -> Boolean,
    private val onNotification: (NotificationEntity) -> Unit
) {
    @Volatile
    private var lastAcceptedAt: Long = 0

    @JavascriptInterface
    fun postNotification(title: String?, body: String?, tag: String?) {
        if (!isEnabled()) return
        val now = System.currentTimeMillis()
        // Rate limit: at most one accepted notification every 3 seconds
        // per account, so a misbehaving page cannot flood the user.
        if (now - lastAcceptedAt < 3_000) return
        val cleanTitle = title?.trim()?.take(160).orEmpty()
        val cleanBody = body?.trim()?.take(500).orEmpty()
        if (cleanTitle.isEmpty() && cleanBody.isEmpty()) return
        lastAcceptedAt = now
        onNotification(
            NotificationEntity(
                websiteId = websiteId,
                accountId = accountId,
                title = cleanTitle.ifEmpty { "New activity" },
                body = cleanBody,
                sourceUrl = currentUrl(),
                source = WebNotificationSource.id,
                receivedAt = now
            )
        )
    }

    companion object {
        const val BRIDGE_NAME = "ShanevBridge"

        /**
         * Shim installed after each page load. It replaces window.Notification
         * with a forwarder and reports permission as granted only because the
         * user enabled notifications for this account in Shanev Space.
         */
        val SHIM_SCRIPT: String = """
            (function() {
              if (window.__shanevNotificationShim) return;
              window.__shanevNotificationShim = true;
              function ShanevNotification(title, options) {
                options = options || {};
                try {
                  ShanevBridge.postNotification(
                    String(title || ''),
                    String(options.body || ''),
                    String(options.tag || '')
                  );
                } catch (e) {}
                this.title = title;
                this.body = options.body || '';
                this.tag = options.tag || '';
              }
              ShanevNotification.permission = 'granted';
              ShanevNotification.requestPermission = function(callback) {
                if (callback) callback('granted');
                return Promise.resolve('granted');
              };
              ShanevNotification.prototype.close = function() {};
              ShanevNotification.prototype.addEventListener = function() {};
              ShanevNotification.prototype.removeEventListener = function() {};
              try {
                Object.defineProperty(window, 'Notification', {
                  value: ShanevNotification, configurable: true, writable: true
                });
              } catch (e) {
                window.Notification = ShanevNotification;
              }
            })();
        """.trimIndent()
    }
}
