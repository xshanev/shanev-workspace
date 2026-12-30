# Shanev Space keeps no reflection-heavy code. Room, Compose, WorkManager and
# AndroidX WebKit ship their own consumer rules. The JavaScript bridge is
# invoked by name from injected page script, so keep it explicitly.
-keepclassmembers class id.web.shanev.space.notification.WebNotificationBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# OkHttp (proxy core download, node fetch, exit IP checks)
-dontwarn okhttp3.**
-dontwarn okio.**
-keepattributes Signature
-keepattributes *Annotation*
