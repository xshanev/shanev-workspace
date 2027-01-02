package id.web.shanev.space.browser.website

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SafeBrowsingResponse
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import id.web.shanev.space.R
import id.web.shanev.space.browser.CaptchaHosts
import id.web.shanev.space.browser.ConsoleEntry
import id.web.shanev.space.browser.proxy.ProxyCoreController
import id.web.shanev.space.browser.proxy.ProxyLocation
import id.web.shanev.space.browser.DevToolsBridge
import id.web.shanev.space.browser.DevToolsStore
import id.web.shanev.space.browser.ErudaInjector
import id.web.shanev.space.browser.PageErrorInfo
import id.web.shanev.space.browser.PageErrors
import id.web.shanev.space.browser.WebNavigation
import id.web.shanev.space.browser.WebViewSetup
import id.web.shanev.space.util.AppLog
import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.browser.session.WebViewPool
import id.web.shanev.space.data.database.AccountEntity
import id.web.shanev.space.data.database.WebsiteEntity
import id.web.shanev.space.domain.AiSiteConfig
import id.web.shanev.space.domain.AiUsage
import id.web.shanev.space.domain.AiUsageBridge
import id.web.shanev.space.domain.UsageSnapshot
import id.web.shanev.space.domain.AutoApproveBridge
import id.web.shanev.space.domain.UrlResult
import id.web.shanev.space.domain.UrlValidator
import id.web.shanev.space.domain.SiteUserAgent
import id.web.shanev.space.domain.UserAgentPreset
import id.web.shanev.space.domain.UserAgents
import id.web.shanev.space.domain.UsernameDetector
import id.web.shanev.space.ui.SpaceViewModel
import id.web.shanev.space.ui.components.AccountSwitcher
import id.web.shanev.space.ui.components.ConfirmationDialog
import id.web.shanev.space.ui.components.DevToolsSheet
import id.web.shanev.space.ui.components.IconCircleButton
import id.web.shanev.space.ui.components.LinkPreviewSheet
import id.web.shanev.space.ui.components.PageErrorView
import id.web.shanev.space.ui.components.PrimaryButton
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.components.UserAgentSheet
import id.web.shanev.space.ui.components.WebsiteAvatar
import id.web.shanev.space.ui.theme.LocalShanevPalette
import id.web.shanev.space.util.Format

private data class JsDialogRequest(
    val kind: Kind,
    val message: String,
    val defaultValue: String?,
    val result: JsResult
) {
    enum class Kind { ALERT, CONFIRM, PROMPT }
}

private data class GeoRequest(
    val origin: String,
    val callback: GeolocationPermissions.Callback
)

private data class HttpAuthRequest(
    val host: String,
    val realm: String?,
    val handler: HttpAuthHandler
)

/** Direction of a session (cookie) copy for this website's origin. */
private enum class CopySessionDirection { FROM_BROWSER, TO_BROWSER }

/**
 * The Shanev Space website viewer. Not a browser: no permanent address bar,
 * the website fills the screen, and navigation is a compact custom toolbar.
 * The WebView underneath is bound to exactly one account profile.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebsiteViewerScreen(
    viewModel: SpaceViewModel,
    website: WebsiteEntity,
    account: AccountEntity,
    initialUrl: String?,
    isNewAccount: Boolean,
    onClose: () -> Unit,
    onSwitchAccount: (AccountEntity) -> Unit,
    onAddAccount: () -> Unit,
    onAccountSaved: () -> Unit,
    onDiscardNewAccount: () -> Unit,
    onOpenInBrowser: (String) -> Unit = {},
    onOpenVpnStatus: () -> Unit = {}
) {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    val settings by viewModel.settings.collectAsState()
    val allAccounts by viewModel.accounts.collectAsState()
    val allWebsites by viewModel.websites.collectAsState()
    val bookmarks by viewModel.bookmarksFor(account.id).collectAsState(initial = emptyList())

    var webView by remember { mutableStateOf<WebView?>(null) }
    // When another app's floating window covers Shanev Space, Chromium
    // pauses WebView compositing and timers; the page looks frozen until
    // refreshed. On return to foreground, resume and force a redraw so
    // the page continues without a manual refresh.
    // Long-lived WebSocket/SSE pages (AI chat) can sit with a dead
    // socket after the window was covered or the WebView detached:
    // JS timers freeze while hidden, so reconnect backoff never fires
    // and the reply only appears after a manual refresh. On return,
    // resume everything and nudge the page with focus/visibility/
    // online events so its own reconnect logic runs immediately.
    fun wakePage(view: WebView) {
        view.onResume()
        view.resumeTimers()
        view.requestLayout()
        view.invalidate()
        view.evaluateJavascript(
            "(function(){try{" +
                "document.dispatchEvent(new Event('visibilitychange'));" +
                "window.dispatchEvent(new Event('focus'));" +
                "window.dispatchEvent(new Event('online'));" +
                "window.dispatchEvent(new Event('pageshow'));" +
                "}catch(e){}})()",
            null
        )
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                webView?.let { view -> wakePage(view) }
            }
            if (event == Lifecycle.Event.ON_PAUSE) {
                // Persist challenge/session cookies before the
                // process can be killed in the background.
                WebViewSetup.flushCookies(account.profileId)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Keep the screen on while a workspace is open so long-running
    // page work (AI builds, uploads) is not throttled by doze/screen
    // off mid-stream. Cleared when the viewer leaves composition.
    val viewerActivity = context as? android.app.Activity
    DisposableEffect(Unit) {
        viewerActivity?.window?.addFlags(
            android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
        onDispose {
            viewerActivity?.window?.clearFlags(
                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
    }
    var recreateCounter by remember { mutableIntStateOf(0) }
    var currentUrl by remember { mutableStateOf(initialUrl ?: account.lastVisitedUrl ?: website.url) }
    var pageTitle by remember { mutableStateOf("") }
    var progress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var desktopMode by remember { mutableStateOf(settings.desktopSiteByDefault) }
    var showUserAgentPicker by remember { mutableStateOf(false) }
    // UA is pinned per session (WebViewSetup); only the desktop
    // toggle and UA picker re-pin it, with a reload. A settings
    // change elsewhere must not swap identity mid-session.
    var pageError by remember { mutableStateOf<PageErrorInfo?>(null) }
    var crashed by remember { mutableStateOf(false) }

    var showMore by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    var showUsage by remember { mutableStateOf(false) }
    var usageLoading by remember { mutableStateOf(false) }
    var usageSnapshot by remember { mutableStateOf<UsageSnapshot?>(null) }
    var usageError by remember { mutableStateOf<String?>(null) }
    var usageStage by remember { mutableStateOf("") }
    fun refreshUsage() {
        val view = webView ?: run {
            usageError = "Page not ready yet (stage: start)"; return
        }
        usageLoading = true
        usageError = null
        usageStage = "start"
        AiUsage.fetch(
            view, UrlValidator.hostOf(currentUrl),
            onStage = { usageStage = it }
        ) { result ->
            usageLoading = false
            result.onSuccess { snap ->
                usageSnapshot = snap
                snap.meters.firstOrNull { m ->
                    m.usedPercent != null
                }?.usedPercent?.let { pct ->
                    id.web.shanev.space.domain.UsageCache.save(
                        context, account.id, pct)
                }
            }
                .onFailure { e ->
                    usageError =
                        (e as? id.web.shanev.space.domain.UsageException)
                            ?.detail() ?: e.message
                            ?: "Usage unavailable"
                }
        }
    }
    var fullscreen by remember { mutableStateOf(false) }
    var showChrome by remember { mutableStateOf(false) }
    var assistiveOffset by remember {
        mutableStateOf(androidx.compose.ui.unit.IntOffset(24, 420))
    }
    val activity = context as? android.app.Activity
    LaunchedEffect(fullscreen) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = androidx.core.view.WindowCompat
            .getInsetsController(window, window.decorView)
        if (fullscreen) {
            // Fullscreen hides our UI and the navigation bar, but the
            // status bar (clock/battery) stays, like a native app.
            controller.hide(
                androidx.core.view.WindowInsetsCompat.Type.navigationBars()
            )
            controller.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat
                    .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(
                androidx.core.view.WindowInsetsCompat.Type.systemBars()
            )
            showChrome = false
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            activity?.window?.let { window ->
                androidx.core.view.WindowCompat
                    .getInsetsController(window, window.decorView)
                    .show(
                        androidx.core.view.WindowInsetsCompat.Type.systemBars()
                    )
            }
        }
    }
    var showSwitcher by remember { mutableStateOf(false) }
    var copySessionDirection by remember {
        mutableStateOf<CopySessionDirection?>(null)
    }
    var showSiteInfo by remember { mutableStateOf(false) }
    var showAccountInfo by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showOpenUrl by remember { mutableStateOf(false) }
    var showDevTools by remember { mutableStateOf(false) }
    var previewUrl by remember { mutableStateOf<String?>(null) }
    val devToolsKey = "account:${account.id}"
    val consoleEntries = DevToolsStore.console(devToolsKey)
    val networkEntries = DevToolsStore.network(devToolsKey)
    var showSaveAccount by remember { mutableStateOf(false) }
    var showExitNewAccount by remember { mutableStateOf(false) }
    var saveName by remember { mutableStateOf("") }
    var detectingName by remember { mutableStateOf(false) }
    var sslErrorHost by remember { mutableStateOf<String?>(null) }
    var safeBrowsingHost by remember { mutableStateOf<String?>(null) }

    var jsDialog by remember { mutableStateOf<JsDialogRequest?>(null) }
    var jsPromptValue by remember { mutableStateOf("") }
    var permissionRequest by remember { mutableStateOf<PermissionRequest?>(null) }
    var geoRequest by remember { mutableStateOf<GeoRequest?>(null) }

    // Permission-request notification: shown while the dialog is up,
    // cancelled the moment it resolves (allow/deny/dismiss/cancel/
    // teardown) so it never piles up in the shade. 60s timeout in
    // NotificationPoster covers a dialog left open.
    DisposableEffect(permissionRequest, geoRequest) {
        val perm = permissionRequest
        val geo = geoRequest
        val key = when {
            perm != null -> "viewer:" +
                System.identityHashCode(perm)
            geo != null -> "viewer-geo:" +
                System.identityHashCode(geo)
            else -> null
        }
        if (key != null) {
            id.web.shanev.space.notification.NotificationPoster
                .postPermissionRequest(
                    context, key,
                    when {
                        perm != null ->
                            (perm.origin.host ?: "A website") +
                                " is asking for permission"
                        else -> "A website is asking for your location"
                    }
                )
        }
        onDispose {
            if (key != null) {
                id.web.shanev.space.notification.NotificationPoster
                    .cancelPermissionRequest(context, key)
            }
        }
    }
    var httpAuthRequest by remember { mutableStateOf<HttpAuthRequest?>(null) }
    // WebCompat prompts (motion sensors / clipboard read) and the
    // HTML5 video fullscreen custom view.
    var compatPrompt by remember {
        mutableStateOf<Pair<String, (Boolean) -> Unit>?>(null)
    }
    var customView by remember {
        mutableStateOf<Pair<android.view.View,
            WebChromeClient.CustomViewCallback>?>(null)
    }
    var popupView by remember { mutableStateOf<WebView?>(null) }

    val latestAccount by rememberUpdatedState(account)
    val latestWebsite by rememberUpdatedState(website)
    val latestSettings by rememberUpdatedState(settings)

    // Auto-allow resolution: per-account override > legacy
    // per-website default > global Settings default. Switching
    // account re-resolves immediately; nothing leaks across
    // accounts because the override key includes the account id.
    val siteAutoAllow = AiSiteConfig.resolveFor(
        settings.autoAllowDefault, settings.siteAutoAllow,
        settings.accountAutoAllow, website.id, account.id
    )
    val accountOverride = AiSiteConfig.decodeAccount(
        settings.accountAutoAllow, website.id, account.id
    )
    val latestAutoAllow by rememberUpdatedState(siteAutoAllow)
    fun setAccountOverride(
        value: id.web.shanev.space.domain.AccountAutoAllowOverride
    ) {
        viewModel.updateSettings {
            it.copy(
                accountAutoAllow = AiSiteConfig.encodeAccount(
                    it.accountAutoAllow, website.id, account.id, value
                )
            )
        }
    }
    // Tri-state cycle for the More menu: inherit -> on -> off.
    fun cycle(current: Boolean?): Boolean? = when (current) {
        null -> true
        true -> false
        false -> null
    }
    fun triLabel(override: Boolean?, effective: Boolean): String =
        when (override) {
            null -> "Default (${if (effective) "On" else "Off"})"
            true -> "On"
            false -> "Off"
        }
    fun applyAutoApprove(view: WebView?) {
        // Actual loaded URL only, read on the UI thread: falling
        // back to the registered website URL evaluated START in an
        // about:blank document (host= in the 2027-01-02 log) and
        // the observer never installed. onPageFinished re-applies
        // once the real page commits.
        val host = UrlValidator.hostOf(view?.url)
        if (latestAutoAllow.autoApprovePrompts &&
            AiSiteConfig.isKnownAiHost(host)
        ) {
            view?.evaluateJavascript(
                AutoApproveBridge.startScript(host), null
            )
        } else if (host != null) {
            view?.evaluateJavascript(AutoApproveBridge.STOP_SCRIPT, null)
        }
    }

    // -- File upload --------------------------------------------------------
    var fileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val completedFileCallbacks = remember {
        java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<ValueCallback<Array<Uri>>, Boolean>()
        )
    }
    fun completeFileCallback(uris: Array<Uri>?) {
        fileCallback = null
        id.web.shanev.space.browser.FileChooserController.complete(uris)
    }

    // -- Runtime permissions for camera/mic/location ------------------------
    // Each caller keeps its own callback (no single shared slot that a
    // second request could overwrite, leaving the first WebView
    // PermissionRequest unresolved and the site reporting the mic as
    // blocked). MainActivity queues the system dialogs themselves.
    // checkSelfPermission is re-read on every request, so an Android
    // "Allow once" grant is honoured while it lasts and re-asked after
    // it expires or is revoked -- never cached as permanent.
    fun requestRuntimePermissions(
        permissions: List<String>,
        onResult: (Map<String, Boolean>) -> Unit
    ) {
        if (permissions.isEmpty()) {
            onResult(emptyMap())
            return
        }
        val activity = context as? id.web.shanev.space.MainActivity
        if (activity == null) {
            onResult(permissions.associateWith { false })
            return
        }
        activity.requestRuntimePermissions(permissions.toTypedArray(), onResult)
    }

    // WebView requests cancelled by the page while a dialog (ours or
    // Android's) is still open must never be granted afterwards.
    val cancelledPermissionRequests = remember {
        java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<PermissionRequest, Boolean>()
        )
    }

    /** Grant exactly the requested resources Android now allows. */
    fun resolvePermissionRequest(
        request: PermissionRequest,
        runtimeResults: Map<String, Boolean>,
        userApproved: Boolean
    ) {
        if (cancelledPermissionRequests.remove(request)) {
            id.web.shanev.space.browser.PermissionDiagnostics
                .cancelled("viewer", request)
            return
        }
        id.web.shanev.space.browser.PermissionDiagnostics
            .runtimeResult("viewer", request, runtimeResults)
        val granted = runtimeResults.filterValues { it }.keys
        val grantable = id.web.shanev.space.browser.PermissionLogic
            .grantableResources(request.resources.toList(), granted, userApproved)
        id.web.shanev.space.browser.PermissionDiagnostics
            .settle("viewer", request, grantable)
        if (grantable.isEmpty()) {
            Toast.makeText(
                context,
                "Permission denied, the website cannot use it.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun refreshNavState(view: WebView) {
        canGoBack = view.canGoBack()
        canGoForward = view.canGoForward()
        view.url?.let { currentUrl = it }
        pageTitle = view.title ?: ""
    }

    fun applySettings(view: WebView) {
        WebViewSetup.configure(
            view, latestSettings, desktopMode, account.profileId, website.id
        )
    }

    fun installClients(view: WebView) {
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val url = request.url.toString()
                val scheme = request.url.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") {
                    return WebNavigation.handleScheme(
                        context, view, request.url,
                        request.isForMainFrame,
                        request.hasGesture(),
                        request.isRedirect
                    )
                }
                val targetHost = request.url.host?.lowercase()
                val siteHost = UrlValidator.hostOf(latestWebsite.url)
                val currentHost = UrlValidator.hostOf(currentUrl)
                val leavesSite = targetHost != null &&
                    targetHost != siteHost &&
                    targetHost != currentHost &&
                    !targetHost.endsWith(".${siteHost ?: ""}") &&
                    !(siteHost?.endsWith(".$targetHost") ?: false)
                // Captcha/challenge navigation stays in place with
                // third-party cookies on; the UA is pinned and never
                // swapped per host (Turnstile 600010 root cause).
                if (request.isForMainFrame) {
                    WebViewSetup.prepareForNavigation(view, url)
                }
                WebViewSetup.onCaptchaSeen(
                    view, url, account.profileId
                )
                // Sign-in and captcha flows must stay in the main
                // frame; routing them to the preview panel breaks
                // opener/postMessage completion and the redirect back.
                return if (request.isForMainFrame &&
                    request.hasGesture() &&
                    leavesSite &&
                    !WebNavigation.isAuthHost(targetHost) &&
                    !CaptchaHosts.isCaptchaUrl(url) &&
                    latestSettings.linkPreviewEnabled
                ) {
                    previewUrl = url
                    true
                } else {
                    false
                }
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): android.webkit.WebResourceResponse? {
                // Observe only (return null below): a captcha
                // script/iframe sighting turns third-party cookies
                // on before the challenge frame needs them.
                WebViewSetup.onCaptchaSeen(
                    view, request.url.toString(), account.profileId
                )
                DevToolsStore.addRequest(
                    devToolsKey,
                    request.method ?: "GET",
                    request.url.toString(),
                    request.isForMainFrame,
                    requestHeaders = buildMap {
                        putAll(request.requestHeaders ?: emptyMap())
                        // CookieManager.getCookie() blocks the network thread
                        // this intercept runs on; doing it for every subresource
                        // serialises page loads and stalls streaming (AI chat).
                        // Capture only for main-frame and non-GET requests,
                        // which is what Copy-as-cURL actually needs.
                        val cookie = if (request.isForMainFrame ||
                            (request.method ?: "GET") != "GET"
                        ) {
                            runCatching {
                                ProfileManager.cookieManagerFor(account.profileId)
                                    .getCookie(request.url.toString())
                            }.getOrNull()
                        } else null
                        if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                    }
                )
                return null
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: android.webkit.WebResourceResponse
            ) {
                            WebViewSetup.onCaptchaFailure(
                                view, request.url.toString(),
                                CaptchaHosts.classifyHttp(
                                    request.url.toString(),
                                    request.isForMainFrame,
                                    errorResponse.statusCode
                                ),
                                "http-" + errorResponse.statusCode,
                                account.profileId
                            )
                DevToolsStore.completeRequest(
                    devToolsKey,
                    request.url.toString(),
                    errorResponse.statusCode,
                    null, null, null
                )
                if (PageErrors.shouldShow(request.isForMainFrame) &&
                    errorResponse.statusCode >= 400
                ) {
                    pageError = PageErrors.http(
                        request.url.toString(),
                        errorResponse.statusCode,
                        errorResponse.reasonPhrase
                    )
                    progress = 100
                    AppLog.log(
                        "webview",
                        "main-frame http ${errorResponse.statusCode} " +
                            "${request.url.host}"
                    )
                }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (!latestSettings.devtoolsPreserveLog) {
                    DevToolsStore.clearConsole(devToolsKey)
                    DevToolsStore.clearNetwork(devToolsKey)
                }
                pageError = null
                WebViewSetup.onCaptchaSeen(
                    view, url, account.profileId
                )
                if (url != null) currentUrl = url
                DevToolsStore.updateDiagnostic(devToolsKey) {
                    it.copy(
                        lastLifecycle = "onPageStarted",
                        currentUrl = url ?: it.currentUrl,
                        progress = 0
                    )
                }
                refreshNavState(view)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                progress = 100
                DevToolsStore.updateDiagnostic(devToolsKey) {
                    it.copy(
                        lastLifecycle = "onPageFinished",
                        currentUrl = url ?: view.url ?: it.currentUrl,
                        progress = 100
                    )
                }
                refreshNavState(view)
                WebViewSetup.flushCookies(account.profileId)
                if (url != null) {
                    viewModel.touchAccount(account.id, url)
                }
                ErudaInjector.injectIfEnabled(view, latestSettings.erudaEnabled)
                view.evaluateJavascript(
                    DevToolsStore.RESOURCE_TIMING_SCRIPT, null
                )
                val s = latestSettings
                if (s.javaScriptEnabled) {
                    id.web.shanev.space.browser.WebCompat.inject(view)
                    id.web.shanev.space.browser.FileDownloads.inject(view)
                    applyAutoApprove(view)
                }
            }

            override fun doUpdateVisitedHistory(
                view: WebView,
                url: String?,
                isReload: Boolean
            ) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (url != null) currentUrl = url
                refreshNavState(view)
                // SPA navigations keep the document, but some frameworks
                // replace the DOM; re-inject Eruda if it disappeared.
                ErudaInjector.injectIfEnabled(view, latestSettings.erudaEnabled)
                view.evaluateJavascript(
                    DevToolsStore.RESOURCE_TIMING_SCRIPT, null
                )
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                            WebViewSetup.onCaptchaFailure(
                                view, request.url.toString(),
                                CaptchaHosts.classifyNetwork(
                                    request.url.toString(),
                                    request.isForMainFrame
                                ),
                                "network-" + error.errorCode,
                                account.profileId
                            )
                if (PageErrors.shouldShow(request.isForMainFrame)) {
                    pageError = PageErrors.network(
                        request.url.toString(),
                        error.errorCode,
                        error.description?.toString()
                    )
                    AppLog.log(
                        "webview",
                        "main-frame error ${error.errorCode} " +
                            "${request.url.host}"
                    )
                    progress = 100
                    DevToolsStore.updateDiagnostic(devToolsKey) {
                        it.copy(
                            lastLifecycle = "onReceivedError (main frame)",
                            lastMainFrameError =
                                "${error.errorCode}: ${error.description} " +
                                    "(${request.url})"
                        )
                    }
                }
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError
            ) {
                // Never bypass certificate validation.
                handler.cancel()
                AppLog.log("webview", "ssl error ${UrlValidator.hostOf(error.url)}")
                sslErrorHost = UrlValidator.hostOf(error.url) ?: error.url
                progress = 100
            }

            override fun onReceivedHttpAuthRequest(
                view: WebView,
                handler: HttpAuthHandler,
                host: String?,
                realm: String?
            ) {
                httpAuthRequest = HttpAuthRequest(host ?: "", realm, handler)
            }

            override fun onSafeBrowsingHit(
                view: WebView,
                request: WebResourceRequest,
                threatType: Int,
                callback: SafeBrowsingResponse
            ) {
                callback.backToSafety(true)
                safeBrowsingHost = request.url.host
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail
            ): Boolean {
                DevToolsStore.updateDiagnostic(devToolsKey) {
                    it.copy(
                        lastLifecycle = "onRenderProcessGone " +
                            "(crash=${detail.didCrash()})",
                        lastMainFrameError = "Renderer process gone"
                    )
                }
                AppLog.log(
                    "webview",
                    "renderer gone crash=${detail.didCrash()}"
                )
                permissionRequest?.let {
                    id.web.shanev.space.browser.PermissionDiagnostics
                        .deny("viewer", it, "renderer-gone")
                }
                permissionRequest = null
                geoRequest?.let {
                    runCatching {
                        it.callback.invoke(it.origin, false, false)
                    }
                }
                geoRequest = null
                WebViewPool.destroy(account.id)
                crashed = true
                return true
            }
        }

        view.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                // Progress ticks fire constantly on streaming pages;
                // writing Compose state for every tick recomposes the
                // whole viewer. Update only on meaningful change.
                if (newProgress == 100 || kotlin.math.abs(newProgress - progress) >= 5) {
                    progress = newProgress
                    DevToolsStore.updateDiagnostic(devToolsKey) {
                        it.copy(
                            progress = newProgress,
                            currentUrl = view.url ?: it.currentUrl
                        )
                    }
                    refreshNavState(view)
                }
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                pageTitle = title ?: ""
            }

            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                WebViewSetup.onCaptchaConsole(
                    view, message.sourceId(), message.message(),
                    account.profileId
                )
                DevToolsStore.addConsole(
                    devToolsKey,
                    ConsoleEntry(
                        level = message.messageLevel().name,
                        message = message.message(),
                        source = message.sourceId() ?: "",
                        line = message.lineNumber()
                    )
                )
                return true
            }

            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                // Complete any previous pending callback exactly once.
                fileCallback = filePathCallback
                id.web.shanev.space.browser.FileChooserController
                    .begin(filePathCallback)
                return runCatching {
                    // Official intent from the params: respects the site's
                    // accept/MIME types and single/multiple mode.
                    val intent = fileChooserParams.createIntent().apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        putExtra(
                            Intent.EXTRA_ALLOW_MULTIPLE,
                            fileChooserParams.mode ==
                                FileChooserParams.MODE_OPEN_MULTIPLE
                        )
                    }
                    val launched = (activity as?
                        id.web.shanev.space.MainActivity)
                        ?.launchFilePicker(intent) ?: false
                    if (!launched) error("picker unavailable")
                    true
                }.getOrElse {
                    runCatching {
                        val fallback = Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            putExtra(
                                Intent.EXTRA_ALLOW_MULTIPLE,
                                fileChooserParams.mode ==
                                    FileChooserParams.MODE_OPEN_MULTIPLE
                            )
                        }
                        val launched = (activity as?
                            id.web.shanev.space.MainActivity)
                            ?.launchFilePicker(fallback) ?: false
                        if (!launched) error("picker unavailable")
                        true
                    }.getOrElse {
                        completeFileCallback(null)
                        false
                    }
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                id.web.shanev.space.browser.PermissionDiagnostics
                    .requested("viewer", request)
                // Auto-allow only when the user enabled it for this
                // website AND the requesting origin is that website
                // itself. Cross-origin frames and navigated-away pages
                // get the normal prompt. Android runtime permission is
                // still requested if missing; it cannot be bypassed.
                val resources = request.resources.toList()
                val covered = id.web.shanev.space.browser.PermissionLogic
                    .autoAllowCovers(
                        resources,
                        latestAutoAllow,
                        request.origin.host,
                        UrlValidator.hostOf(latestWebsite.url)
                    )
                if (covered) {
                    requestRuntimePermissions(
                        id.web.shanev.space.browser.PermissionLogic
                            .runtimePermissionsFor(resources)
                    ) { results ->
                        resolvePermissionRequest(request, results, true)
                    }
                } else {
                    // Ask the user first; never grant camera/mic silently.
                    // A still-open earlier request is denied rather than
                    // orphaned unresolved.
                    permissionRequest?.let {
                        id.web.shanev.space.browser
                            .PermissionDiagnostics
                            .deny("viewer", it, "superseded")
                    }
                    permissionRequest = request
                }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                id.web.shanev.space.browser.PermissionDiagnostics
                    .cancelled("viewer", request)
                cancelledPermissionRequests.add(request)
                if (permissionRequest == request) permissionRequest = null
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String,
                callback: GeolocationPermissions.Callback
            ) {
                if (id.web.shanev.space.browser.PermissionLogic
                        .autoAllowLocation(
                            latestAutoAllow,
                            UrlValidator.hostOf(origin),
                            UrlValidator.hostOf(latestWebsite.url)
                        )
                ) {
                    // retain=false always: the toggle is our persistence,
                    // re-checked with fresh Android permission each time,
                    // so Allow-once/revocation is honoured.
                    requestRuntimePermissions(
                        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
                    ) { results ->
                        val granted = results.values.all { it }
                        callback.invoke(origin, granted, false)
                    }
                } else {
                    geoRequest?.let { it.callback.invoke(it.origin, false, false) }
                    geoRequest = GeoRequest(origin, callback)
                }
            }

            override fun onJsAlert(
                view: WebView,
                url: String?,
                message: String?,
                result: JsResult
            ): Boolean {
                jsDialog = JsDialogRequest(
                    JsDialogRequest.Kind.ALERT, message ?: "", null, result
                )
                return true
            }

            override fun onJsConfirm(
                view: WebView,
                url: String?,
                message: String?,
                result: JsResult
            ): Boolean {
                jsDialog = JsDialogRequest(
                    JsDialogRequest.Kind.CONFIRM, message ?: "", null, result
                )
                return true
            }

            override fun onJsPrompt(
                view: WebView,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: JsPromptResult
            ): Boolean {
                jsPromptValue = defaultValue ?: ""
                jsDialog = JsDialogRequest(
                    JsDialogRequest.Kind.PROMPT, message ?: "", defaultValue, result
                )
                return true
            }

            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message
            ): Boolean {
                // target=_blank / window.open appears as a preview panel in
                // the same account session, with a full-page action.
                // Keep the popup WebView alive and hand it to the
                // preview sheet: window.opener, POST bodies and
                // postMessage completion survive (OAuth/payment).
                val temp = WebView(context)
                ProfileManager.attach(temp, account.profileId)
                WebViewSetup.configure(
                    temp, latestSettings, desktopMode, account.profileId,
                    website.id
                )
                WebViewSetup.inheritUserAgent(view, temp)
                // Install bridges + document-start capture BEFORE
                // the transport starts loading the popup URL; the
                // preview sheet replaces callbacks afterwards, but
                // a download/permission in the first document must
                // not race ahead of registration.
                DevToolsBridge.install(temp, devToolsKey)
                AiUsageBridge.install(temp)
                id.web.shanev.space.browser.WebCompat.install(
                    temp, context
                )
                id.web.shanev.space.browser.FileDownloads.install(
                    temp, context,
                    profileIdProvider = { account.profileId },
                    sourceLabel = website.name,
                    askBeforeDownload = {
                        latestSettings.askBeforeDownload
                    },
                    destination = {
                        id.web.shanev.space.browser.FileDownloads
                            .DestinationConfig(
                                latestSettings
                                    .downloadDestinationMode,
                                latestSettings.downloadFolderUri,
                                latestSettings.downloadFolderLabel
                            )
                    }
                )
                popupView = temp
                previewUrl = "about:blank"
                val transport = resultMsg.obj as WebView.WebViewTransport
                transport.webView = temp
                resultMsg.sendToTarget()
                return true
            }
            override fun onCloseWindow(window: WebView) {
                // window.close() from the page closes the viewer,
                // like closing the tab in a browser.
                if (window === view) onClose()
            }

            override fun onShowCustomView(
                custom: android.view.View,
                callback: CustomViewCallback
            ) {
                // HTML5 video fullscreen.
                customView = custom to callback
            }

            override fun onHideCustomView() {
                customView = null
            }

            override fun onJsBeforeUnload(
                view: WebView,
                url: String?,
                message: String?,
                result: JsResult
            ): Boolean {
                jsDialog = JsDialogRequest(
                    JsDialogRequest.Kind.CONFIRM,
                    message ?: "Leave this page?",
                    null, result
                )
                return true
            }
        }


        // Notification API is installed by WebCompat (document-start)
        // and prompts for POST_NOTIFICATIONS; the old viewer shim
        // hard-coded permission "granted" and must not override it.

        DevToolsBridge.install(view, devToolsKey)
        AiUsageBridge.install(view)
        id.web.shanev.space.browser.FileDownloads.install(
            view, context,
            profileIdProvider = { account.profileId },
            sourceLabel = website.name,
            askBeforeDownload = { latestSettings.askBeforeDownload },
            destination = {
                id.web.shanev.space.browser.FileDownloads
                    .DestinationConfig(
                        latestSettings.downloadDestinationMode,
                        latestSettings.downloadFolderUri,
                        latestSettings.downloadFolderLabel
                    )
            }
        )

        id.web.shanev.space.browser.WebCompat.install(
            view, context,
            id.web.shanev.space.browser.WebCompatCallbacks(
                onSensorRequest = { result ->
                    compatPrompt = "motion sensors" to result
                },
                onClipboardReadRequest = { result ->
                    compatPrompt = "read your clipboard" to result
                },
                onFullscreenRequest = { enter -> fullscreen = enter },
                onPipRequest = {
                    activity?.let {
                        id.web.shanev.space.browser.PipState.enter(it)
                    }
                },
                onMicrophoneRequest = { result ->
                    requestRuntimePermissions(
                        listOf(Manifest.permission.RECORD_AUDIO)
                    ) { results -> result(results.values.all { it }) }
                },
                onNotificationRequest = { result ->
                    val activity = context as?
                        id.web.shanev.space.MainActivity
                    if (activity == null) {
                        result(false)
                    } else {
                        activity.requestNotificationPermission(result)
                    }
                },
                onWebNotification = { title, body ->
                    if (latestSettings.notificationsEnabled &&
                        latestWebsite.notificationEnabled &&
                        latestAccount.notificationEnabled &&
                        latestAutoAllow.notifications
                    ) {
                        viewModel.recordNotification(
                            id.web.shanev.space.data.database
                                .NotificationEntity(
                                    websiteId = account.websiteId,
                                    accountId = account.id,
                                    title = title.ifBlank {
                                        "New activity"
                                    },
                                    body = body,
                                    sourceUrl = webView?.url,
                                    source = "web",
                                    receivedAt =
                                        System.currentTimeMillis()
                                ),
                            latestWebsite.name,
                            latestAccount.accountName
                        )
                    }
                },
                onDirectoryPickerRequest = { result ->
                    val activity = context as?
                        id.web.shanev.space.MainActivity
                    if (activity == null) {
                        result(null)
                    } else {
                        activity.launchOpenDocumentTree { uri ->
                            if (uri == null) {
                                result(null)
                            } else {
                                Thread {
                                    result(
                                        runCatching {
                                            id.web.shanev.space.browser
                                                .DirectoryTreeJson
                                                .build(context, uri)
                                        }.getOrNull()
                                    )
                                }.start()
                            }
                        }
                    }
                }
            )
        )
        view.removeJavascriptInterface(AutoApproveBridge.BRIDGE_NAME)
        view.addJavascriptInterface(
            AutoApproveBridge { label ->
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(
                        context,
                        "Auto-approved in-page prompt" +
                            if (label.isBlank()) "" else " ($label)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            AutoApproveBridge.BRIDGE_NAME
        )
    }

    LaunchedEffect(account.id, siteAutoAllow.autoApprovePrompts) {
        // Account switch or override change: stop/start the
        // auto-approve observer for THIS account's setting.
        applyAutoApprove(webView)
    }
    LaunchedEffect(account.id) {
        viewModel.touchAccount(account.id, initialUrl ?: account.lastVisitedUrl)
    }

    val inPip by id.web.shanev.space.browser.PipState.inPip
    LaunchedEffect(inPip) {
        // Let the page re-layout for the PiP window without reloading:
        // slightly smaller text zoom plus a resize event for responsive
        // sites. Session, URL and scroll position are untouched.
        webView?.let { view ->
            view.settings.textZoom = if (inPip) 80 else 100
            // Scale the whole page down for the small PiP window so the
            // layout fits instead of rendering at full-screen size.
            view.setInitialScale(if (inPip) 45 else 0)
            view.evaluateJavascript(
                "window.dispatchEvent(new Event('resize'))", null
            )
        }
    }
    LaunchedEffect(settings.pipEnabled) {
        id.web.shanev.space.browser.PipState.autoPipEnabled =
            settings.pipEnabled
    }
    DisposableEffect(account.id) {
        id.web.shanev.space.browser.PipState.viewerOpen = true
        onDispose {
            id.web.shanev.space.browser.PipState.viewerOpen = false
            // Keep the WebView pooled for instant switching; just detach it.
            webView?.let { WebViewPool.detach(it) }
        }
    }

    fun handleBack() {
        val view = webView
        when {
            fullscreen -> fullscreen = false
            view != null && view.canGoBack() -> view.goBack()
            isNewAccount -> showExitNewAccount = true
            else -> onClose()
        }
    }
    BackHandler { handleBack() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .then(
                if (inPip) Modifier
                else Modifier.statusBarsPadding()
            )
            // Edge-to-edge windows do not resize for the keyboard, so pad
            // by the IME inset: the page shrinks and the focused input
            // scrolls into view above the keyboard.
            .then(if (inPip) Modifier else Modifier.imePadding())
    ) {
        if (showFind && !inPip) {
            id.web.shanev.space.ui.components.FindInPageBar(
                webView = webView,
                onClose = { showFind = false }
            )
        }
        // -- Header ---------------------------------------------------------
        if ((!fullscreen || showChrome) && !inPip) Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WebsiteAvatar(website, size = 40.dp, cornerRadius = 12.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        website.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (currentUrl.startsWith("https://")) {
                        Spacer(Modifier.width(6.dp))
                        ShanevIcon(
                            R.drawable.ic_lock, "Secure connection",
                            tint = palette.success, size = 13.dp
                        )
                    }
                }
                Text(
                    text = account.accountName +
                        (UrlValidator.hostOf(currentUrl)?.let { "  ·  $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { showSiteInfo = true }
                )
            }
            IconCircleButton(
                resId = R.drawable.ic_users,
                contentDescription = "Switch account",
                onClick = { showSwitcher = true }
            )
        }

        if (!ProfileManager.isSupported) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.danger.copy(alpha = 0.14f))
                    .padding(horizontal = 12.dp, vertical = 9.dp)
            ) {
                Text(
                    "This device's WebView does not support isolated profiles, " +
                        "so accounts share one browser session. Update Android " +
                        "System WebView for true isolation.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.danger
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        if (progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp),
                color = palette.accent,
                trackColor = palette.surfaceRaised
            )
        }

        // -- Web content ------------------------------------------------------
        Box(modifier = Modifier.weight(1f)) {
            key(recreateCounter) {
                AndroidView(
                    factory = { ctx ->
                        val view = WebViewPool.obtain(ctx, account.id, account.profileId) { }
                        webView = view
                        applySettings(view)
                        installClients(view)
                        val target = initialUrl
                            ?: account.lastVisitedUrl
                            ?: website.url
                        if (view.url == null || initialUrl != null) {
                            WebViewSetup.prepareForNavigation(view, target)
                            view.loadUrl(target)
                        } else {
                            // Re-entering a pooled page: its socket may
                            // have died while detached; wake it so the
                            // page reconnects without a manual refresh.
                            wakePage(view)
                        }
                        refreshNavState(view)
                        view
                    },
                    update = { view ->
                        WebViewSetup.ensureMatchParent(view)
                        if (webView !== view) webView = view
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            pageError?.let { error ->
                PageErrorView(
                    error = error,
                    onRetry = {
                        pageError = null
                        webView?.reload()
                    },
                    onBack = if (canGoBack) {
                        {
                            pageError = null
                            webView?.goBack()
                        }
                    } else null,
                    onDismiss = { pageError = null }
                )
            }

            if (crashed) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.background)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
                ) {
                    Text(
                        "The page process stopped",
                        style = MaterialTheme.typography.headlineSmall,
                        color = palette.textPrimary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Your account session is saved. Reopen the account to continue.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(20.dp))
                    PrimaryButton(
                        text = "Reopen account",
                        onClick = {
                            crashed = false
                            recreateCounter++
                        }
                    )
                }
            }
        }

        // -- New-account save bar ---------------------------------------------
        if (isNewAccount && (!fullscreen || showChrome) && !inPip) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.accent.copy(alpha = 0.14f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "New account session",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.textPrimary
                    )
                    Text(
                        "Log in, then save. The session stays in this account only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
                PrimaryButton(
                    text = "Save account",
                    iconRes = R.drawable.ic_check,
                    onClick = {
                        detectingName = true
                        saveName = ""
                        showSaveAccount = true
                        val view = webView
                        if (view == null) {
                            detectingName = false
                        } else {
                            view.evaluateJavascript(UsernameDetector.script) { raw ->
                                detectingName = false
                                UsernameDetector.parseResult(raw)?.let { saveName = it }
                            }
                        }
                    }
                )
            }
        }

        // -- Toolbar ------------------------------------------------------------
        if ((!fullscreen || showChrome) && !inPip) Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolbarButton(
                R.drawable.ic_arrow_left, "Back",
                enabled = true,
                onClick = { handleBack() }
            )
            ToolbarButton(
                R.drawable.ic_arrow_right, "Forward",
                enabled = canGoForward,
                onClick = { webView?.goForward() }
            )
            ToolbarButton(
                R.drawable.ic_rotate_cw, "Refresh",
                enabled = progress !in 1..99,
                onClick = { webView?.reload() }
            )
            ToolbarButton(
                R.drawable.ic_house, "Shanev Space home",
                enabled = true,
                onClick = {
                    if (isNewAccount) showExitNewAccount = true else onClose()
                }
            )
            ToolbarButton(
                R.drawable.ic_ellipsis, "More",
                enabled = true,
                onClick = { showMore = true }
            )
        }
    }

    // -- Edge exit tab (fullscreen only) --------------------------------------
    // Vertical flat tab hugging the screen edge: narrow, tall, mostly
    // transparent, triangle-outline icon pointing at the edge.
    // Tap: exit fullscreen (tab disappears with it). Long-press then
    // drag to move to either edge / any height.
    if (fullscreen && !inPip) {
        var expanded by remember { mutableStateOf(false) }
        var dragging by remember { mutableStateOf(false) }
        var pillY by remember { mutableStateOf(420f) }
        var pillX by remember { mutableStateOf(0f) }
        var onLeftEdge by remember { mutableStateOf(true) }
        val density = androidx.compose.ui.platform.LocalDensity.current
        val screenWidthPx = with(density) {
            androidx.compose.ui.platform.LocalConfiguration.current
                .screenWidthDp.dp.toPx()
        }
        val pillWidthPx = with(density) { 24.dp.toPx() }
        LaunchedEffect(expanded, dragging) {
            if (expanded && !dragging) {
                kotlinx.coroutines.delay(2000)
                expanded = false
                showChrome = false
            }
        }
        val targetX = when {
            dragging -> pillX
            expanded -> if (onLeftEdge) 0f else screenWidthPx - pillWidthPx
            else -> if (onLeftEdge) 0f else screenWidthPx - pillWidthPx
        }
        val animatedX by androidx.compose.animation.core.animateFloatAsState(
            targetValue = targetX,
            animationSpec = androidx.compose.animation.core.spring(
                dampingRatio = androidx.compose.animation.core.Spring
                    .DampingRatioMediumBouncy,
                stiffness = androidx.compose.animation.core.Spring
                    .StiffnessMediumLow
            ),
            label = "assistiveX"
        )
        val animatedY by androidx.compose.animation.core.animateFloatAsState(
            targetValue = pillY,
            animationSpec = androidx.compose.animation.core.spring(
                dampingRatio = androidx.compose.animation.core.Spring
                    .DampingRatioNoBouncy,
                stiffness = androidx.compose.animation.core.Spring
                    .StiffnessMedium
            ),
            label = "assistiveY"
        )
        val pillAlpha by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (expanded || dragging) 0.94f else 0.58f,
            label = "assistiveAlpha"
        )
        Box(
            modifier = Modifier
                .offset {
                    androidx.compose.ui.unit.IntOffset(
                        animatedX.toInt(), animatedY.toInt()
                    )
                }
                .size(width = 24.dp, height = 56.dp)
                .clip(
                    // Flush square edge against the screen, large
                    // rounded outer corners (reference design).
                    if (onLeftEdge) RoundedCornerShape(
                        topStart = 0.dp, bottomStart = 0.dp,
                        topEnd = 18.dp, bottomEnd = 18.dp
                    ) else RoundedCornerShape(
                        topStart = 18.dp, bottomStart = 18.dp,
                        topEnd = 0.dp, bottomEnd = 0.dp
                    )
                )
                .background(
                    androidx.compose.ui.graphics.Color(0xFF2B2B31)
                        .copy(alpha = pillAlpha)
                )
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            // Tap exits fullscreen; the tab is only
                            // composed in fullscreen, so it vanishes.
                            fullscreen = false
                            showChrome = false
                        }
                    )
                }
                .pointerInput(Unit) {
                    detectDragGesturesAfterLongPress(
                            onDragStart = { offset ->
                                dragging = true
                                expanded = true
                                pillX = animatedX
                            },
                            onDragEnd = {
                                dragging = false
                                onLeftEdge =
                                    pillX + pillWidthPx / 2 < screenWidthPx / 2
                                expanded = true
                            },
                            onDragCancel = { dragging = false }
                        ) { change, dragAmount ->
                            change.consume()
                            pillX = (pillX + dragAmount.x)
                                .coerceIn(0f, screenWidthPx - pillWidthPx)
                            pillY = (pillY + dragAmount.y).coerceAtLeast(0f)
                        }
                },
            contentAlignment = Alignment.Center
        ) {
            ShanevIcon(
                if (onLeftEdge) R.drawable.ic_triangle_left
                else R.drawable.ic_triangle_right,
                "Exit fullscreen",
                tint = androidx.compose.ui.graphics.Color(0xFFE8E8EC)
                    .copy(alpha = if (expanded) 0.98f else 0.85f),
                size = 14.dp
            )
        }
    }

    if (showDownloads) {
        id.web.shanev.space.ui.components.DownloadHistorySheet {
            showDownloads = false
        }
    }

    if (showUsage) {
        ModalBottomSheet(
            onDismissRequest = { showUsage = false },
            sheetState = rememberModalBottomSheetState(),
            containerColor = palette.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Usage / limits",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { refreshUsage() },
                        enabled = !usageLoading
                    ) { Text(if (usageLoading) "Reading…" else "Refresh") }
                }
                val snap = usageSnapshot
                if (usageLoading && snap == null) {
                    Spacer(Modifier.height(16.dp))
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = palette.accent
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Reading live usage… stage: " + usageStage,
                        color = palette.textSecondary
                    )
                }
                if (snap != null) {
                    Text(
                        listOfNotNull(snap.site, snap.plan)
                            .joinToString(" · "),
                        color = palette.textSecondary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(12.dp))
                    snap.meters.forEach { meter ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                meter.label,
                                color = palette.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            meter.usedPercent?.let { pct ->
                                Text(
                                    "${pct.toInt()}% used · " +
                                        "${(100 - pct).toInt()}% left",
                                    color = palette.textPrimary
                                )
                            }
                        }
                        meter.usedPercent?.let { pct ->
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { (pct / 100.0).toFloat() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = if (pct >= 90) Color(0xFFE5484D)
                                    else if (pct >= 70) Color(0xFFF5A524)
                                    else palette.accent,
                                trackColor = palette.surfaceRaised
                            )
                        }
                        val sub = listOfNotNull(
                            meter.detail,
                            meter.resetsAtMs?.let { ms ->
                                "Resets " + java.text.SimpleDateFormat(
                                    "EEE d MMM HH:mm",
                                    java.util.Locale.getDefault()
                                ).format(java.util.Date(ms))
                            }
                        ).joinToString(" · ")
                        if (sub.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                sub,
                                color = palette.textSecondary,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                    Text(
                        "Source: ${snap.source} · fetched " +
                            java.text.SimpleDateFormat(
                                "HH:mm:ss", java.util.Locale.getDefault()
                            ).format(java.util.Date(snap.fetchedAtMs)),
                        color = palette.textSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                usageError?.let { err ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Could not read live usage:\n$err",
                        color = Color(0xFFE5484D)
                    )
                }
                if (usageError != null) {
                    TextButton(
                        onClick = { refreshUsage() },
                        enabled = !usageLoading
                    ) { Text("Retry") }
                }
                Spacer(Modifier.height(10.dp))
                TextButton(onClick = {
                    showUsage = false
                    AiSiteConfig.usageUrlFor(UrlValidator.hostOf(currentUrl))?.let { previewUrl = it }
                }) { Text("Open official usage page") }
                Spacer(Modifier.height(14.dp))
            }
        }
    }

    // -- More menu --------------------------------------------------------------
    if (showMore) {
        ModalBottomSheet(
            onDismissRequest = { showMore = false },
            sheetState = rememberModalBottomSheetState(
                skipPartiallyExpanded = true
            ),
            containerColor = palette.surface
        ) {
            androidx.compose.foundation.lazy.LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
            ) {
                item(key = "more-0") {
                    Text(
                        pageTitle.ifBlank { website.name },
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                item(key = "more-1") {
                    Text(
                        currentUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable {
                            showMore = false
                            showOpenUrl = true
                        }
                    )
                }
                item(key = "more-2") {
                    Spacer(Modifier.height(14.dp))

                }
                item(key = "more-3") {
                    MenuRow(R.drawable.ic_search, "Find in page") {
                        showMore = false
                        showFind = true
                    }
                }
                item(key = "more-4") {
                    MenuRow(R.drawable.ic_download, "Downloads") {
                        showMore = false
                        showDownloads = true
                    }
                }
                item(key = "more-5") {
                    MenuRow(R.drawable.ic_copy, "Copy URL") {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard.setPrimaryClip(ClipData.newPlainText("URL", currentUrl))
                        Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                        showMore = false
                    }
                }
                item(key = "more-6") {
                    MenuRow(R.drawable.ic_pencil, "Edit URL") {
                        showMore = false
                        showOpenUrl = true
                    }
                }
                item(key = "more-7") {
                    MenuRow(R.drawable.ic_share_2, "Share URL") {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, currentUrl)
                            putExtra(Intent.EXTRA_SUBJECT, pageTitle)
                        }
                        context.startActivity(Intent.createChooser(intent, "Share URL"))
                        showMore = false
                    }
                }
                item(key = "more-8") {
                    MenuRow(R.drawable.ic_external_link, "Open in external browser") {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl))
                            )
                        }
                        showMore = false
                    }
                }
                item(key = "more-9") {
                    MenuRow(
                        if (desktopMode) R.drawable.ic_smartphone else R.drawable.ic_monitor,
                        if (desktopMode) "Mobile site" else "Desktop site",
                        trailing = if (desktopMode) "On" else null
                    ) {
                        desktopMode = !desktopMode
                        webView?.let { view ->
                            // Explicit user change: re-pin + reload.
                            WebViewSetup.applyUserAgent(
                                view,
                                WebViewSetup.resolveUserAgent(
                                    settings, desktopMode, website.id
                                ),
                                UserAgents.identityFor(
                                    settings.userAgentPreset,
                                    settings.userAgentCustom,
                                    desktopMode,
                                    UserAgents.decodeSite(
                                        settings.siteUserAgents,
                                        website.id
                                    )
                                )
                            )
                            view.reload()
                        }
                        showMore = false
                    }
                }
                item(key = "more-10") {
                    MenuRow(
                        R.drawable.ic_smartphone,
                        "User agent",
                        trailing = UserAgents.labelFor(
                            settings.userAgentPreset,
                            UserAgents.decodeSite(
                                settings.siteUserAgents, website.id
                            )
                        )
                    ) {
                        showMore = false
                        showUserAgentPicker = true
                    }
                }
                item(key = "more-11") {
                    MenuRow(R.drawable.ic_bookmark, "Add bookmark") {
                        viewModel.addBookmark(website.id, account.id, pageTitle, currentUrl)
                        Toast.makeText(context, "Bookmark saved", Toast.LENGTH_SHORT).show()
                        showMore = false
                    }
                }
                item(key = "more-12") {
                    MenuRow(R.drawable.ic_star, "Bookmarks") {
                        showMore = false
                        showBookmarks = true
                    }
                }
                item(key = "more-13") {
                    if (settings.defaultHomepage.isNotBlank()) {
                        MenuRow(R.drawable.ic_house, "Go to homepage") {
                            webView?.loadUrl(settings.defaultHomepage)
                            showMore = false
                        }
                    }
                }
                item(key = "more-14") {
                    MenuRow(R.drawable.ic_info, "Website information") {
                        showMore = false
                        showSiteInfo = true
                    }
                }
                item(key = "more-15") {
                    MenuRow(R.drawable.ic_circle_user_round, "Account information") {
                        showMore = false
                        showAccountInfo = true
                    }
                }
                item(key = "more-16") {
                    MenuRow(R.drawable.ic_users, "Switch account") {
                        showMore = false
                        showSwitcher = true
                    }
                }
                item(key = "more-copy-session-from-browser") {
                    MenuRow(
                        R.drawable.ic_copy,
                        "Copy session from Browser"
                    ) {
                        showMore = false
                        copySessionDirection =
                            CopySessionDirection.FROM_BROWSER
                    }
                }
                item(key = "more-copy-session-to-browser") {
                    MenuRow(
                        R.drawable.ic_compass,
                        "Copy session to Browser"
                    ) {
                        showMore = false
                        copySessionDirection =
                            CopySessionDirection.TO_BROWSER
                    }
                }
                item(key = "more-17") {
                    MenuRow(R.drawable.ic_refresh_ccw, "Reload") {
                        webView?.reload()
                        showMore = false
                    }
                }
                item(key = "more-18") {
                    MenuRow(R.drawable.ic_picture_in_picture_2, "Picture in picture") {
                        showMore = false
                        id.web.shanev.space.browser.PipState.enter(activity)
                    }
                }
                item(key = "more-19") {
                    MenuRow(R.drawable.ic_maximize_2, "Fullscreen") {
                        fullscreen = true
                        showMore = false
                    }
                }
                item(key = "more-20") {
                    MenuRow(R.drawable.ic_history, "Hard reload (clear cache)") {
                        webView?.clearCache(true)
                        webView?.reload()
                        showMore = false
                    }
                }
                item(key = "more-21") {
                    MenuRow(R.drawable.ic_compass, "Open in browser") {
                        showMore = false
                        onOpenInBrowser(currentUrl)
                    }
                }
                item(key = "more-22") {
                    MenuRow(R.drawable.ic_terminal, "Developer tools") {
                        showMore = false
                        showDevTools = true
                    }
                }
                item(key = "more-23") {
                    MenuRow(
                        R.drawable.ic_bug,
                        "Eruda overlay",
                        trailing = if (settings.erudaEnabled) "On" else "Off"
                    ) {
                        val next = !settings.erudaEnabled
                        viewModel.updateSettings { it.copy(erudaEnabled = next) }
                        webView?.let { view ->
                            if (next) {
                                ErudaInjector.injectIfEnabled(view, true)
                            } else {
                                ErudaInjector.remove(view)
                            }
                        }
                    }
                }
                item(key = "more-24") {
                    MenuRow(
                        R.drawable.ic_panel_bottom_open,
                        "Link preview panel",
                        trailing = if (settings.linkPreviewEnabled) "On" else "Off"
                    ) {
                        viewModel.updateSettings {
                            it.copy(linkPreviewEnabled = !it.linkPreviewEnabled)
                        }
                    }
                }
                item(key = "more-25") {
                    val proxyState by ProxyCoreController.state.collectAsState()
                    MenuRow(
                        R.drawable.ic_shield,
                        "Proxy (all spaces)",
                        trailing = when (proxyState) {
                            ProxyCoreController.State.ON -> "On"
                            ProxyCoreController.State.STARTING -> "Starting…"
                            else -> "Off"
                        }
                    ) {
                        val next = proxyState != ProxyCoreController.State.ON &&
                            proxyState != ProxyCoreController.State.STARTING
                        viewModel.updateSettings { it.copy(proxyEnabled = next) }
                        if (next) {
                            ProxyCoreController.enable(
                                context,
                                runCatching {
                                    ProxyLocation.valueOf(settings.proxyLocation)
                                }.getOrDefault(ProxyLocation.SINGAPORE),
                                settings.proxyCustomConfig
                            ) { ok ->
                                if (ok) {
                                    webView?.reload()
                                } else {
                                    viewModel.updateSettings {
                                        it.copy(proxyEnabled = false)
                                    }
                                    Toast.makeText(
                                        context,
                                        ProxyCoreController.error.value
                                            ?: "Could not start proxy",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        } else {
                            ProxyCoreController.disable { webView?.reload() }
                        }
                        showMore = false
                    }
                }
                item(key = "more-26") {
                    MenuRow(R.drawable.ic_activity, "VPN status") {
                        showMore = false
                        onOpenVpnStatus()
                    }
                }
                item(key = "more-27") {
                    // -- AI site / auto-allow -----------------------------------
                }
                item(key = "more-28") {
                    run {
                        val host = UrlValidator.hostOf(currentUrl)
                            ?: UrlValidator.hostOf(website.url)
                        val knownAi = AiSiteConfig.isKnownAiHost(host)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (knownAi) {
                                "AI site · auto-allow for " +
                                    account.accountName
                            } else {
                                "Auto-allow for ${account.accountName}"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.accent
                        )
                        Text(
                            "Per account: tap to cycle Default / On / " +
                                "Off. Default comes from Settings (or " +
                                "this website's older setting). Android " +
                                "may still ask once for the system " +
                                "permission.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary
                        )
                        MenuRow(
                            R.drawable.ic_mic, "Auto-allow microphone",
                            trailing = triLabel(
                                accountOverride.microphone,
                                siteAutoAllow.microphone
                            )
                        ) {
                            setAccountOverride(
                                accountOverride.copy(
                                    microphone = cycle(
                                        accountOverride.microphone
                                    )
                                )
                            )
                        }
                        MenuRow(
                            R.drawable.ic_video, "Auto-allow camera",
                            trailing = triLabel(
                                accountOverride.camera,
                                siteAutoAllow.camera
                            )
                        ) {
                            setAccountOverride(
                                accountOverride.copy(
                                    camera = cycle(accountOverride.camera)
                                )
                            )
                        }
                        MenuRow(
                            R.drawable.ic_map_pin, "Auto-allow location",
                            trailing = triLabel(
                                accountOverride.location,
                                siteAutoAllow.location
                            )
                        ) {
                            setAccountOverride(
                                accountOverride.copy(
                                    location = cycle(
                                        accountOverride.location
                                    )
                                )
                            )
                        }
                        MenuRow(
                            R.drawable.ic_bell, "In-page notifications",
                            trailing = triLabel(
                                accountOverride.notifications,
                                siteAutoAllow.notifications
                            )
                        ) {
                            setAccountOverride(
                                accountOverride.copy(
                                    notifications = cycle(
                                        accountOverride.notifications
                                    )
                                )
                            )
                        }
                        if (knownAi) {
                            MenuRow(
                                R.drawable.ic_check,
                                "Auto-approve in-page prompts",
                                trailing = triLabel(
                                    accountOverride.autoApprovePrompts,
                                    siteAutoAllow.autoApprovePrompts
                                )
                            ) {
                                val nextOverride = cycle(
                                    accountOverride.autoApprovePrompts
                                )
                                setAccountOverride(
                                    accountOverride.copy(
                                        autoApprovePrompts = nextOverride
                                    )
                                )
                                val next = nextOverride
                                    ?: AiSiteConfig.resolveFor(
                                        settings.autoAllowDefault,
                                        settings.siteAutoAllow, "",
                                        website.id, account.id
                                    ).autoApprovePrompts
                                if (next) {
                                    Toast.makeText(
                                        context,
                                        "Warning: Shanev will click Approve/Allow/" +
                                            "Setuju buttons in approval dialogs " +
                                            "for you. Turn this off if unsure.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    webView?.evaluateJavascript(
                                        AutoApproveBridge.startScript(host),
                                        null
                                    )
                                } else {
                                    webView?.evaluateJavascript(
                                        AutoApproveBridge.STOP_SCRIPT, null
                                    )
                                }
                            }
                            val usageUrl = AiSiteConfig.usageUrlFor(host)
                            if (usageUrl != null) {
                                MenuRow(R.drawable.ic_gauge, "Usage / limits") {
                                    showMore = false
                                    showUsage = true
                                    refreshUsage()
                                }
                                Text(
                                    "Live % used, remaining and reset for this " +
                                        "account, read from the site itself.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }
                item(key = "more-29") {
                    MenuRow(
                        R.drawable.ic_trash_2, "Clear account data",
                        destructive = true
                    ) {
                        showMore = false
                        showClearConfirm = true
                    }
                }
                item(key = "more-30") {
                    Spacer(Modifier.height(14.dp))
                }
            }
        }
    }

    // -- Account switcher ---------------------------------------------------------
    if (showSwitcher) {
        ModalBottomSheet(
            onDismissRequest = { showSwitcher = false },
            sheetState = rememberModalBottomSheetState(),
            containerColor = palette.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    "Switch account",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(12.dp))
                // Only accounts belonging to this workspace/website.
                val ordered = allAccounts
                    .filter { it.websiteId == website.id }
                    .sortedByDescending { it.lastAccessedAt ?: 0L }
                AccountSwitcher(
                    accounts = ordered,
                    websitesById = allWebsites.associateBy { it.id },
                    activeAccountId = account.id,
                    onSelect = { selected ->
                        showSwitcher = false
                        if (selected.id != account.id) onSwitchAccount(selected)
                    }
                )
                Spacer(Modifier.height(10.dp))
                PrimaryButton(
                    text = "Add account to ${website.name}",
                    iconRes = R.drawable.ic_plus,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        showSwitcher = false
                        onAddAccount()
                    }
                )
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // -- Bookmarks ------------------------------------------------------------------
    if (showBookmarks) {
        ModalBottomSheet(
            onDismissRequest = { showBookmarks = false },
            sheetState = rememberModalBottomSheetState(),
            containerColor = palette.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    "Bookmarks · ${account.accountName}",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(10.dp))
                if (bookmarks.isEmpty()) {
                    Text(
                        "No bookmarks yet. Use More → Add bookmark while browsing.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
                bookmarks.forEach { bookmark ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                webView?.loadUrl(bookmark.url)
                                showBookmarks = false
                            }
                            .padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ShanevIcon(
                            R.drawable.ic_bookmark, null,
                            tint = palette.accent, size = 19.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                bookmark.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                bookmark.url,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconCircleButton(
                            resId = R.drawable.ic_trash_2,
                            contentDescription = "Delete bookmark",
                            onClick = { viewModel.deleteBookmark(bookmark) }
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // -- Dialogs ----------------------------------------------------------------------
    if (showSiteInfo) {
        InfoDialog(
            title = "Website information",
            rows = listOf(
                "Website" to website.name,
                "Address" to currentUrl,
                "Host" to (UrlValidator.hostOf(currentUrl) ?: "—"),
                "Connection" to if (currentUrl.startsWith("https://")) {
                    "Encrypted (HTTPS)"
                } else {
                    "Not encrypted (HTTP)"
                },
                "Session isolation" to if (ProfileManager.isSupported) {
                    "Isolated profile for ${account.accountName}"
                } else {
                    "Shared profile (WebView too old)"
                },
                "JavaScript" to if (settings.javaScriptEnabled) "On" else "Off",
                "Desktop site" to if (desktopMode) "On" else "Off",
                "Third-party cookies" to if (settings.thirdPartyCookies) "Allowed" else "Blocked"
            ),
            onDismiss = { showSiteInfo = false }
        )
    }

    if (showAccountInfo) {
        InfoDialog(
            title = "Account information",
            rows = listOf(
                "Account" to account.accountName,
                "Website" to website.name,
                "Last opened" to Format.relativeTime(account.lastAccessedAt),
                "Last page" to (account.lastVisitedUrl ?: "—"),
                "Notifications" to if (account.notificationEnabled) "On" else "Off",
                "Badge polling" to if (account.pollingEnabled) "On" else "Off",
                "Session" to if (
                    ProfileManager.isSupported &&
                    (ProfileManager.profileExists(account.profileId) ||
                        WebViewPool.isAlive(account.id))
                ) {
                    "Saved on this device"
                } else if (ProfileManager.isSupported) {
                    "Not created yet"
                } else {
                    "Shared with other accounts"
                }
            ),
            onDismiss = { showAccountInfo = false }
        )
    }

    if (showClearConfirm) {
        ConfirmationDialog(
            title = "Clear account data?",
            message = if (ProfileManager.isSupported) {
                "Cookies, storage and cache for ${account.accountName} on " +
                    "${website.name} will be deleted and you will be logged out. " +
                    "Other accounts are not affected."
            } else {
                "This device shares one browser profile, so clearing data for " +
                    "${website.name} may also log out other accounts of this site."
            },
            confirmLabel = "Clear data",
            destructive = true,
            onConfirm = {
                showClearConfirm = false
                viewModel.clearAccountData(account)
                webView?.loadUrl(website.url)
                Toast.makeText(context, "Account data cleared", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showClearConfirm = false }
        )
    }

    // Copy this website's cookies between the Browser profile and
    // this account's profile. Values are credentials: only the
    // cookie count is ever shown or logged.
    copySessionDirection?.let { direction ->
        val fromBrowser = direction == CopySessionDirection.FROM_BROWSER
        val host = UrlValidator.hostOf(website.url) ?: website.name
        val supported = ProfileManager.isSupported
        ConfirmationDialog(
            title = if (fromBrowser) {
                "Copy session from Browser?"
            } else {
                "Copy session to Browser?"
            },
            message = when {
                !supported ->
                    "This device's WebView does not support separate " +
                        "profiles, so the Browser and " +
                        "${account.accountName} already share one " +
                        "session. There is nothing to copy."
                fromBrowser ->
                    "Cookies for $host from the Browser will be copied " +
                        "into ${account.accountName}, replacing " +
                        "same-name cookies there. The Browser keeps " +
                        "its session. Only cookies for this site are " +
                        "copied, not local storage, so some sites may " +
                        "still ask you to sign in."
                else ->
                    "Cookies for $host from ${account.accountName} " +
                        "will be copied into the Browser, replacing " +
                        "same-name cookies there. This account keeps " +
                        "its session. Only cookies for this site are " +
                        "copied, not local storage, so some sites may " +
                        "still ask you to sign in."
            },
            confirmLabel = if (supported) "Copy session" else "OK",
            onConfirm = {
                copySessionDirection = null
                if (supported) {
                    val origin = UrlValidator.originOf(website.url)
                    val result = if (origin == null) {
                        ProfileManager.CookieCopyResult.Failed
                    } else {
                        ProfileManager.copyCookiesForOrigin(
                            fromProfileId = if (fromBrowser) {
                                ProfileManager.BROWSER_PROFILE_ID
                            } else {
                                account.profileId
                            },
                            toProfileId = if (fromBrowser) {
                                account.profileId
                            } else {
                                ProfileManager.BROWSER_PROFILE_ID
                            },
                            originUrl = "$origin/"
                        )
                    }
                    val sourceLabel = if (fromBrowser) {
                        "Browser"
                    } else {
                        account.accountName
                    }
                    val message = when (result) {
                        is ProfileManager.CookieCopyResult.Copied -> {
                            AppLog.log(
                                "session-copy",
                                "host=$host fromBrowser=$fromBrowser " +
                                    "copied=${result.copied} " +
                                    "attempted=${result.attempted}"
                            )
                            when {
                                result.copied == 0 ->
                                    "No cookies could be copied " +
                                        "for $host"
                                result.copied < result.attempted ->
                                    "Copied ${result.copied} of " +
                                        "${result.attempted} cookies " +
                                        "from $sourceLabel"
                                result.copied == 1 ->
                                    "Copied 1 cookie from $sourceLabel"
                                else ->
                                    "Copied ${result.copied} cookies " +
                                        "from $sourceLabel"
                            }
                        }
                        ProfileManager.CookieCopyResult.NoCookies ->
                            "No cookies for $host in $sourceLabel yet"
                        ProfileManager.CookieCopyResult.Unsupported ->
                            "Session copy is unavailable on this " +
                                "device's WebView"
                        ProfileManager.CookieCopyResult.SameProfile ->
                            "Browser and this account already share " +
                                "one session"
                        ProfileManager.CookieCopyResult.Failed ->
                            "Could not copy the session for $host"
                    }
                    Toast.makeText(
                        context, message, Toast.LENGTH_LONG
                    ).show()
                    if (fromBrowser &&
                        result is ProfileManager.CookieCopyResult.Copied &&
                        result.copied > 0
                    ) {
                        webView?.reload()
                    }
                }
            },
            onDismiss = { copySessionDirection = null }
        )
    }

    if (showOpenUrl) {
        // Prefilled with the current address so it can be edited in
        // place instead of typed from scratch.
        var urlInput by remember { mutableStateOf(currentUrl) }
        var urlError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showOpenUrl = false },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Edit URL",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Column {
                    Text(
                        "Opens in ${account.accountName}'s session, so this " +
                            "account's login and cookies apply.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = {
                            urlInput = it
                            urlError = null
                        },
                        label = { Text("Address") },
                        placeholder = { Text("example.com/page") },
                        singleLine = true,
                        isError = urlError != null,
                        supportingText = urlError?.let { { Text(it) } },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.accent,
                            unfocusedBorderColor = palette.border,
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary,
                            focusedLabelColor = palette.accent,
                            unfocusedLabelColor = palette.textSecondary
                        )
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = urlInput.isNotBlank(),
                    onClick = {
                        when (val result = UrlValidator.normalize(urlInput)) {
                            is UrlResult.Valid -> {
                                webView?.loadUrl(result.url)
                                showOpenUrl = false
                            }
                            is UrlResult.Invalid -> urlError = result.reason
                        }
                    }
                ) {
                    Text("Open", color = palette.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showOpenUrl = false }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        )
    }

    if (showUserAgentPicker) {
        val override = UserAgents.decodeSite(
            settings.siteUserAgents, website.id
        )
        // Explicit picker choice re-pins the session UA and
        // reloads; navigation alone never changes it.
        fun applyPickedUa(value: SiteUserAgent?) {
            desktopMode = false
            val encoded = UserAgents.encodeSite(
                settings.siteUserAgents, website.id, value
            )
            viewModel.updateSettings {
                it.copy(siteUserAgents = encoded)
            }
            webView?.let { view ->
                WebViewSetup.applyUserAgent(
                    view,
                    WebViewSetup.resolveUserAgent(
                        settings.copy(siteUserAgents = encoded),
                        false, website.id
                    ),
                    UserAgents.identityFor(
                        settings.userAgentPreset,
                        settings.userAgentCustom, false, value
                    )
                )
                view.reload()
            }
            showUserAgentPicker = false
        }
        UserAgentSheet(
            title = "User agent for ${website.name}",
            selectedPreset = override?.preset,
            customValue = override?.custom ?: settings.userAgentCustom,
            includeUseGlobal = true,
            globalLabel = UserAgentPreset
                .fromName(settings.userAgentPreset).label,
            onUseGlobal = { applyPickedUa(null) },
            onSelectPreset = { preset ->
                applyPickedUa(SiteUserAgent(preset))
            },
            onSelectCustom = { custom ->
                applyPickedUa(
                    SiteUserAgent(UserAgentPreset.CUSTOM, custom)
                )
            },
            onDismiss = { showUserAgentPicker = false }
        )
    }

    previewUrl?.let { url ->
        LinkPreviewSheet(
            url = url,
            profileId = account.profileId,
            devToolsKey = devToolsKey,
            settings = settings,
            desktopMode = desktopMode,
            websiteId = website.id,
            initialView = popupView,
            onExpand = { fullUrl ->
                previewUrl = null
                webView?.loadUrl(fullUrl)
            },
            onDismiss = {
                previewUrl = null
                popupView = null
            }
        )
    }

    compatPrompt?.let { (label, result) ->
        AlertDialog(
            onDismissRequest = {
                compatPrompt = null
                result(false)
            },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Website permission",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Text(
                    "This site wants to use $label.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    compatPrompt = null
                    result(true)
                }) { Text("Allow", color = palette.accent) }
            },
            dismissButton = {
                TextButton(onClick = {
                    compatPrompt = null
                    result(false)
                }) { Text("Deny", color = palette.textSecondary) }
            }
        )
    }

    customView?.let { (custom, callback) ->
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { callback.onCustomViewHidden() },
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false
            )
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color.Black)
            ) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = {
                        (custom.parent as? ViewGroup)?.removeView(custom)
                        custom
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    if (showDevTools) {
        DevToolsSheet(
            devToolsKey = devToolsKey,
            webView = { webView },
            consoleEntries = consoleEntries,
            networkEntries = networkEntries,
            preserveLog = settings.devtoolsPreserveLog,
            onPreserveLogChange = { enabled ->
                viewModel.updateSettings { it.copy(devtoolsPreserveLog = enabled) }
            },
            onClearConsole = { DevToolsStore.clearConsole(devToolsKey) },
            onClearNetwork = { DevToolsStore.clearNetwork(devToolsKey) },
            extraInfo = listOf(
                "Account" to account.accountName,
                "Website" to website.name,
                "Session isolation" to if (ProfileManager.isSupported) {
                    "Isolated profile"
                } else {
                    "Shared (WebView too old)"
                },
                "Desktop site" to if (desktopMode) "On" else "Off"
            ),
            erudaEnabled = settings.erudaEnabled,
            onErudaChange = { enabled ->
                viewModel.updateSettings { it.copy(erudaEnabled = enabled) }
                webView?.let { view ->
                    if (enabled) {
                        ErudaInjector.injectIfEnabled(view, true)
                    } else {
                        ErudaInjector.remove(view)
                    }
                }
            },
            onDismiss = { showDevTools = false }
        )
    }

    if (showSaveAccount) {
        AlertDialog(
            onDismissRequest = { showSaveAccount = false },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Save account",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Column {
                    Text(
                        if (detectingName) {
                            "Looking for your username on the page…"
                        } else if (saveName.isNotBlank()) {
                            "Detected from the page. You can rename it any time."
                        } else {
                            "Could not detect a username. Name this account yourself."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = saveName,
                        onValueChange = { saveName = it },
                        label = { Text("Account name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.accent,
                            unfocusedBorderColor = palette.border,
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary,
                            focusedLabelColor = palette.accent,
                            unfocusedLabelColor = palette.textSecondary
                        )
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = saveName.isNotBlank(),
                    onClick = {
                        viewModel.renameAccount(account, saveName.trim())
                        showSaveAccount = false
                        onAccountSaved()
                        Toast.makeText(
                            context, "Account saved", Toast.LENGTH_SHORT
                        ).show()
                    }
                ) {
                    Text("Save", color = palette.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveAccount = false }) {
                    Text("Not yet", color = palette.textSecondary)
                }
            }
        )
    }

    if (showExitNewAccount) {
        AlertDialog(
            onDismissRequest = { showExitNewAccount = false },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Leave new account?",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Text(
                    "Save the account to keep this session, or discard it to " +
                        "delete the session completely.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExitNewAccount = false
                        saveName = account.accountName
                        showSaveAccount = true
                    }
                ) { Text("Save account", color = palette.accent) }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showExitNewAccount = false
                            onDiscardNewAccount()
                        }
                    ) { Text("Discard", color = palette.danger) }
                    TextButton(onClick = { showExitNewAccount = false }) {
                        Text("Keep browsing", color = palette.textSecondary)
                    }
                }
            }
        )
    }

    sslErrorHost?.let { host ->
        AlertDialog(
            onDismissRequest = { sslErrorHost = null },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Connection is not private",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Text(
                    "The certificate for $host could not be verified, so " +
                        "Shanev Space stopped loading the page. This can happen " +
                        "on intercepted or misconfigured networks.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = { sslErrorHost = null }) {
                    Text("OK", color = palette.accent)
                }
            }
        )
    }

    safeBrowsingHost?.let { host ->
        AlertDialog(
            onDismissRequest = { safeBrowsingHost = null },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Dangerous site blocked",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Text(
                    "Safe Browsing flagged $host as deceptive or harmful, so " +
                        "the page was not loaded.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = { safeBrowsingHost = null }) {
                    Text("OK", color = palette.accent)
                }
            }
        )
    }

    jsDialog?.let { request ->
        AlertDialog(
            onDismissRequest = {
                request.result.cancel()
                jsDialog = null
            },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    UrlValidator.hostOf(currentUrl) ?: website.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary
                )
            },
            text = {
                Column {
                    Text(
                        request.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    if (request.kind == JsDialogRequest.Kind.PROMPT) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = jsPromptValue,
                            onValueChange = { jsPromptValue = it },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when (request.kind) {
                            JsDialogRequest.Kind.PROMPT ->
                                (request.result as? JsPromptResult)?.confirm(jsPromptValue)
                                    ?: request.result.confirm()
                            else -> request.result.confirm()
                        }
                        jsDialog = null
                    }
                ) { Text("OK", color = palette.accent) }
            },
            dismissButton = {
                if (request.kind != JsDialogRequest.Kind.ALERT) {
                    TextButton(
                        onClick = {
                            request.result.cancel()
                            jsDialog = null
                        }
                    ) { Text("Cancel", color = palette.textSecondary) }
                }
            }
        )
    }

    permissionRequest?.let { request ->
        val resources = request.resources.toList()
        val labels = resources.map { resource ->
            when (resource) {
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> "camera"
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> "microphone"
                PermissionRequest.RESOURCE_MIDI_SYSEX -> "MIDI devices"
                PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> "protected media"
                else -> resource
            }
        }
        AlertDialog(
            onDismissRequest = {
                id.web.shanev.space.browser.PermissionDiagnostics
                    .deny("viewer", request, "dismissed")
                permissionRequest = null
            },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Website permission",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Text(
                    "${UrlValidator.hostOf(request.origin.toString()) ?: "This site"} " +
                        "wants to use your ${labels.joinToString(" and ")}.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        permissionRequest = null
                        requestRuntimePermissions(
                            id.web.shanev.space.browser.PermissionLogic
                                .runtimePermissionsFor(resources)
                        ) { results ->
                            resolvePermissionRequest(request, results, true)
                        }
                    }
                ) { Text("Allow", color = palette.accent) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        id.web.shanev.space.browser
                            .PermissionDiagnostics
                            .deny("viewer", request, "user")
                        permissionRequest = null
                    }
                ) { Text("Deny", color = palette.textSecondary) }
            }
        )
    }

    geoRequest?.let { request ->
        AlertDialog(
            onDismissRequest = {
                request.callback.invoke(request.origin, false, false)
                geoRequest = null
            },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Share location?",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Text(
                    "${UrlValidator.hostOf(request.origin) ?: request.origin} " +
                        "wants to know your location.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        geoRequest = null
                        requestRuntimePermissions(
                            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
                        ) { results ->
                            val granted = results.values.all { it }
                            request.callback.invoke(
                                request.origin, granted, false
                            )
                        }
                    }
                ) { Text("Allow once", color = palette.accent) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        request.callback.invoke(request.origin, false, false)
                        geoRequest = null
                    }
                ) { Text("Deny", color = palette.textSecondary) }
            }
        )
    }

    httpAuthRequest?.let { request ->
        var username by remember(request) { mutableStateOf("") }
        var password by remember(request) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = {
                request.handler.cancel()
                httpAuthRequest = null
            },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Sign in to ${request.host}",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Column {
                    Text(
                        "The site is asking for HTTP authentication. " +
                            "Credentials are sent to the site and never stored.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        request.handler.proceed(username, password)
                        httpAuthRequest = null
                    }
                ) { Text("Sign in", color = palette.accent) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        request.handler.cancel()
                        httpAuthRequest = null
                    }
                ) { Text("Cancel", color = palette.textSecondary) }
            }
        )
    }
}

@Composable
private fun ToolbarButton(
    iconRes: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalShanevPalette.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 16.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        ShanevIcon(
            iconRes, label,
            tint = palette.textPrimary.copy(alpha = if (enabled) 1f else 0.3f),
            size = 23.dp
        )
    }
}

@Composable
private fun MenuRow(
    iconRes: Int,
    label: String,
    trailing: String? = null,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ShanevIcon(
            iconRes, null,
            tint = if (destructive) palette.danger else palette.accent,
            size = 20.dp
        )
        Spacer(Modifier.width(14.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (destructive) palette.danger else palette.textPrimary,
            modifier = Modifier.weight(1f)
        )
        if (trailing != null) {
            Text(
                trailing,
                style = MaterialTheme.typography.labelMedium,
                color = palette.accent
            )
        }
    }
}

@Composable
private fun InfoDialog(
    title: String,
    rows: List<Pair<String, String>>,
    onDismiss: () -> Unit
) {
    val palette = LocalShanevPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(title, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                rows.forEach { (label, value) ->
                    Text(
                        label,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary
                    )
                    Text(
                        value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textPrimary
                    )
                    Spacer(Modifier.height(10.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done", color = palette.accent)
            }
        }
    )
}
