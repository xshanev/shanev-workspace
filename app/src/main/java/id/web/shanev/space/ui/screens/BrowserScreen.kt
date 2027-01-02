package id.web.shanev.space.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Message
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import id.web.shanev.space.R
import id.web.shanev.space.browser.CaptchaHosts
import id.web.shanev.space.browser.ConsoleEntry
import id.web.shanev.space.browser.DevToolsBridge
import id.web.shanev.space.browser.DevToolsStore
import id.web.shanev.space.browser.ErudaInjector
import id.web.shanev.space.browser.PageErrorInfo
import id.web.shanev.space.browser.PageErrors
import id.web.shanev.space.browser.WebNavigation
import id.web.shanev.space.browser.WebViewSetup
import id.web.shanev.space.util.AppLog
import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.browser.proxy.ProxyCoreController
import id.web.shanev.space.browser.proxy.ProxyLocation
import id.web.shanev.space.data.preferences.AppSettings
import id.web.shanev.space.domain.AccountAutoAllowOverride
import id.web.shanev.space.domain.AiSiteConfig
import id.web.shanev.space.domain.AiUsage
import id.web.shanev.space.domain.AiUsageBridge
import id.web.shanev.space.domain.AutoApproveBridge
import id.web.shanev.space.domain.BrowserDataCodec
import id.web.shanev.space.domain.BrowserShortcut
import id.web.shanev.space.domain.SearchEngine
import id.web.shanev.space.domain.SiteAutoAllow
import id.web.shanev.space.domain.SiteUserAgent
import id.web.shanev.space.domain.UsageSnapshot
import id.web.shanev.space.domain.UrlResult
import id.web.shanev.space.domain.UrlValidator
import id.web.shanev.space.domain.UserAgentPreset
import id.web.shanev.space.domain.UserAgents
import id.web.shanev.space.ui.SpaceViewModel
import id.web.shanev.space.ui.components.ConfirmationDialog
import id.web.shanev.space.ui.components.DevToolsSheet
import id.web.shanev.space.ui.components.IconCircleButton
import id.web.shanev.space.ui.components.LinkPreviewSheet
import id.web.shanev.space.ui.components.PageErrorView
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.components.UserAgentSheet
import id.web.shanev.space.ui.components.WebsiteAvatar
import id.web.shanev.space.ui.components.liquidGlass
import id.web.shanev.space.ui.theme.LocalShanevPalette

/** Dedicated profile for browser mode, separate from every account. */
const val BROWSER_PROFILE_ID = "shanev_browser_main"

/** Keeps the browser WebView alive across tab switches. */
private object BrowserHolder {
    var webView: WebView? = null
}

// -- Per-host Browser overrides ----------------------------------------------
// The viewer stores auto-allow per website+account and user agent per
// website. The Browser has neither, so its overrides are keyed by host
// inside the same encoded settings strings, under a "browser|<host>"
// namespace that can never collide with the viewer's numeric website
// ids / "w<id>a<id>" account keys. Both codecs preserve unknown entries
// when rewriting, so viewer and Browser entries coexist untouched and
// no SettingsStore schema change (or duplicate mapping) is needed.
private fun browserHostKey(host: String): String =
    "browser|" + host.lowercase().removePrefix("www.")

/**
 * Host override for [host], falling back to a parent domain's entry
 * (an override set on example.com also covers sub.example.com, the
 * same same-site rule the viewer applies), or null when none is set.
 */
private fun decodeBrowserAutoAllow(
    encoded: String,
    host: String
): AccountAutoAllowOverride? {
    val entries = encoded.split(';').filter { it.isNotBlank() }
    var candidate = host.lowercase().removePrefix("www.")
    while (true) {
        val key = browserHostKey(candidate)
        val entry = entries.firstOrNull {
            it.substringBefore(':') == key
        }
        if (entry != null) {
            val flags = entry.substringAfter(':', "").split(',').toSet()
            fun tri(on: String, off: String): Boolean? = when {
                on in flags -> true
                off in flags -> false
                else -> null
            }
            return AccountAutoAllowOverride(
                microphone = tri("mic", "nomic"),
                camera = tri("camera", "nocamera"),
                location = tri("loc", "noloc"),
                notifications = tri("notif", "nonotif"),
                autoApprovePrompts = tri("approve", "noapprove")
            )
        }
        val parent = candidate.substringAfter('.', "")
        // Stop before a bare TLD: "com" must never carry an override.
        if (!parent.contains('.')) return null
        candidate = parent
    }
}

private fun encodeBrowserAutoAllow(
    encoded: String,
    host: String,
    value: AccountAutoAllowOverride
): String {
    val key = browserHostKey(host)
    val flags = buildList {
        fun addTri(v: Boolean?, on: String, off: String) {
            if (v == true) add(on) else if (v == false) add(off)
        }
        addTri(value.microphone, "mic", "nomic")
        addTri(value.camera, "camera", "nocamera")
        addTri(value.location, "loc", "noloc")
        addTri(value.notifications, "notif", "nonotif")
        addTri(value.autoApprovePrompts, "approve", "noapprove")
    }
    val rest = encoded.split(';')
        .filter { it.isNotBlank() && it.substringBefore(':') != key }
    val mine = if (flags.isEmpty()) emptyList()
        else listOf("$key:${flags.joinToString(",")}")
    return (rest + mine).joinToString(";")
}

/** Effective Browser auto-allow: per-host override > global default. */
private fun effectiveBrowserAutoAllow(
    settings: AppSettings,
    host: String?
): SiteAutoAllow = AiSiteConfig.resolve(
    AiSiteConfig.decodeGlobal(settings.autoAllowDefault),
    null,
    host?.let {
        decodeBrowserAutoAllow(settings.accountAutoAllow, it)
    } ?: AccountAutoAllowOverride()
)

private fun decodeBrowserUserAgent(
    encoded: String,
    host: String
): SiteUserAgent? {
    val key = browserHostKey(host)
    val entry = encoded.split(';')
        .firstOrNull { it.substringBefore('=') == key } ?: return null
    val value = entry.substringAfter('=', "")
    val preset = UserAgentPreset.entries
        .firstOrNull { it.name == value.substringBefore('~') }
        ?: return null
    val custom = if (preset == UserAgentPreset.CUSTOM) {
        runCatching {
            String(
                android.util.Base64.decode(
                    value.substringAfter('~', ""),
                    android.util.Base64.URL_SAFE or
                        android.util.Base64.NO_WRAP
                ),
                Charsets.UTF_8
            )
        }.getOrDefault("")
    } else ""
    return SiteUserAgent(preset, custom)
}

/** Pass null value to clear the host override (back to global). */
private fun encodeBrowserUserAgent(
    encoded: String,
    host: String,
    value: SiteUserAgent?
): String {
    val key = browserHostKey(host)
    val rest = encoded.split(';')
        .filter {
            it.isNotBlank() && it.substringBefore('=') != key
        }
    val mine = if (value == null) {
        emptyList()
    } else if (value.preset == UserAgentPreset.CUSTOM) {
        val encodedUa = android.util.Base64.encodeToString(
            value.custom.trim().toByteArray(Charsets.UTF_8),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP
        )
        listOf("$key=CUSTOM~$encodedUa")
    } else {
        listOf("$key=${value.preset.name}")
    }
    return (rest + mine).joinToString(";")
}

/**
 * Shortcuts double as Browser bookmarks. An empty list must not encode
 * to blank: decodeShortcuts treats blank as "use the defaults", so a
 * tab-only sentinel (dropped by the decoder) keeps "deleted all"
 * deleted instead of resurrecting the defaults.
 */
private fun encodeShortcutsOrEmpty(items: List<BrowserShortcut>): String =
    if (items.isEmpty()) "\t" else BrowserDataCodec.encodeShortcuts(items)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun BrowserScreen(
    viewModel: SpaceViewModel,
    initialUrl: String?,
    onInitialUrlConsumed: () -> Unit,
    onAddAsWebsite: (String, String) -> Unit,
    onExitBrowser: () -> Unit = {},
    onOpenVpnStatus: () -> Unit = {}
) {
    val palette = LocalShanevPalette.current
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val websites by viewModel.websites.collectAsState()

    var webView by remember { mutableStateOf<WebView?>(null) }
    var address by remember { mutableStateOf(TextFieldValue("")) }
    var editingAddress by remember { mutableStateOf(false) }
    var barVisible by remember { mutableStateOf(true) }
    var showAddShortcut by remember { mutableStateOf(false) }
    val addressFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val engine = SearchEngine.fromName(settings.searchEngine)
    val shortcuts = BrowserDataCodec.decodeShortcuts(settings.browserShortcuts)
    val historyEntries = BrowserDataCodec.decodeHistory(settings.browserHistory)
    var currentUrl by remember { mutableStateOf<String?>(null) }
    var pageTitle by remember { mutableStateOf("") }
    var progress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var pageError by remember { mutableStateOf<PageErrorInfo?>(null) }
    var canGoForward by remember { mutableStateOf(false) }
    var desktopMode by remember { mutableStateOf(settings.desktopSiteByDefault) }
    var showMore by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    var showDevTools by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showSiteInfo by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showUserAgentPicker by remember { mutableStateOf(false) }
    var showUsage by remember { mutableStateOf(false) }
    var usageLoading by remember { mutableStateOf(false) }
    var usageSnapshot by remember { mutableStateOf<UsageSnapshot?>(null) }
    var usageError by remember { mutableStateOf<String?>(null) }
    var usageStage by remember { mutableStateOf("") }
    var fullscreen by remember { mutableStateOf(false) }
    val activity = context as? android.app.Activity
    var previewUrl by remember { mutableStateOf<String?>(null) }
    var permissionRequest by remember {
        mutableStateOf<android.webkit.PermissionRequest?>(null)
    }
    val cancelledPermissionRequests = remember {
        java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<android.webkit.PermissionRequest, Boolean>()
        )
    }
    var geoRequest by remember {
        mutableStateOf<Pair<String, android.webkit.GeolocationPermissions.Callback>?>(null)
    }

    // Permission-request notification: shown while the dialog is up,
    // cancelled the moment it resolves (allow/deny/dismiss/cancel/
    // teardown) so it never piles up in the shade. 60s timeout in
    // NotificationPoster covers a dialog left open.
    DisposableEffect(permissionRequest, geoRequest) {
        val perm = permissionRequest
        val geo = geoRequest
        val key = when {
            perm != null -> "browser:" +
                System.identityHashCode(perm)
            geo != null -> "browser-geo:" +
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
    var recreateCounter by remember { mutableIntStateOf(0) }
    var compatPrompt by remember {
        mutableStateOf<Pair<String, (Boolean) -> Unit>?>(null)
    }
    var customView by remember {
        mutableStateOf<Pair<android.view.View,
            WebChromeClient.CustomViewCallback>?>(null)
    }
    var popupView by remember { mutableStateOf<WebView?>(null) }
    var jsDialog by remember {
        mutableStateOf<Triple<String, String,
            android.webkit.JsResult>?>(null)
    }
    var pendingInitialUrl by remember { mutableStateOf<String?>(null) }
    var browserFileCallback by remember {
        mutableStateOf<android.webkit.ValueCallback<Array<android.net.Uri>>?>(null)
    }
    val devToolsKey = "browser"
    val consoleEntries = DevToolsStore.console(devToolsKey)
    val networkEntries = DevToolsStore.network(devToolsKey)
    val latestSettings by rememberUpdatedState(settings)

    // Live AI usage, read in-page from the Browser profile's own
    // session exactly like the viewer does for an account profile.
    fun refreshUsage() {
        val view = webView ?: run {
            usageError = "Page not ready yet (stage: start)"; return
        }
        usageLoading = true
        usageError = null
        usageStage = "start"
        AiUsage.fetch(
            view, UrlValidator.hostOf(view.url ?: currentUrl),
            onStage = { usageStage = it }
        ) { result ->
            usageLoading = false
            result.onSuccess { usageSnapshot = it }
                .onFailure { e ->
                    usageError =
                        (e as? id.web.shanev.space.domain.UsageException)
                            ?.detail() ?: e.message
                            ?: "Usage unavailable"
                }
        }
    }

    // Settle a permission request after the Android runtime check,
    // shared by the Allow dialog and the per-host auto-allow path.
    // A request the page cancelled meanwhile is never granted.
    fun resolveBrowserPermission(
        request: android.webkit.PermissionRequest,
        runtimeResults: Map<String, Boolean>
    ) {
        if (cancelledPermissionRequests.remove(request)) {
            id.web.shanev.space.browser.PermissionDiagnostics
                .cancelled("browser", request)
            return
        }
        id.web.shanev.space.browser.PermissionDiagnostics
            .runtimeResult("browser", request, runtimeResults)
        val grantable = id.web.shanev.space.browser.PermissionLogic
            .grantableResources(
                request.resources.toList(),
                runtimeResults.filterValues { it }.keys,
                userApproved = true
            )
        id.web.shanev.space.browser.PermissionDiagnostics
            .settle("browser", request, grantable)
    }

    fun refreshNav(view: WebView) {
        canGoBack = view.canGoBack()
        canGoForward = view.canGoForward()
        if (!editingAddress) address = TextFieldValue(view.url ?: "")
    }

    fun navigate(raw: String) {
        val input = raw.trim()
        if (input.isEmpty()) return
        editingAddress = false
        barVisible = true
        keyboard?.hide()
        when (val action =
            id.web.shanev.space.domain.AddressInput.resolve(input)) {
            is id.web.shanev.space.domain.AddressAction.Load ->
                webView?.loadUrl(action.url)
            is id.web.shanev.space.domain.AddressAction.External ->
                webView?.let { view ->
                    val handled = id.web.shanev.space.browser
                        .WebNavigation.handleScheme(
                            context, view,
                            android.net.Uri.parse(action.uri)
                        )
                    // Blob/data typed in the address bar is
                    // preview: handleScheme logged it and
                    // returned false, so display it.
                    if (!handled) view.loadUrl(action.uri)
                }
            is id.web.shanev.space.domain.AddressAction.Search ->
                webView?.loadUrl(engine.searchUrl(action.query))
        }
    }

    fun goHome() {
        val home = settings.browserHomepage.ifBlank { engine.homeUrl }
        editingAddress = false
        barVisible = true
        webView?.loadUrl(home)
    }

    fun showStartPage() {
        webView?.loadUrl("about:blank")
        currentUrl = null
        address = TextFieldValue("")
        pageTitle = ""
        editingAddress = false
        barVisible = true
    }

    fun startEditing() {
        val text = currentUrl?.takeIf { it != "about:blank" } ?: ""
        address = TextFieldValue(text, TextRange(0, text.length))
        editingAddress = true
        barVisible = true
    }

    LaunchedEffect(editingAddress) {
        if (editingAddress) {
            runCatching { addressFocus.requestFocus() }
            keyboard?.show()
        }
    }

    // Per-host adaptations of the viewer's per-website/account state.
    val currentHost = UrlValidator.hostOf(currentUrl)
    val browserAutoAllowOverride = currentHost?.let {
        decodeBrowserAutoAllow(settings.accountAutoAllow, it)
    } ?: AccountAutoAllowOverride()
    val browserAutoAllow = effectiveBrowserAutoAllow(settings, currentHost)
    fun setBrowserAutoAllow(value: AccountAutoAllowOverride) {
        val host = currentHost ?: return
        viewModel.updateSettings {
            it.copy(
                accountAutoAllow = encodeBrowserAutoAllow(
                    it.accountAutoAllow, host, value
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
    // Reads latestSettings + the view's live URL, so the WebViewClient
    // closure installed once in the factory never sees stale values.
    fun applyAutoApprove(view: WebView?) {
        // Actual loaded URL only (see WebsiteViewer): evaluating
        // START before the page commits lands in about:blank with
        // an empty hostname. onPageFinished re-applies.
        val host = UrlValidator.hostOf(view?.url)
        val enabled = effectiveBrowserAutoAllow(latestSettings, host)
            .autoApprovePrompts && AiSiteConfig.isKnownAiHost(host)
        if (enabled) {
            view?.evaluateJavascript(
                AutoApproveBridge.startScript(host), null
            )
        } else if (host != null) {
            view?.evaluateJavascript(AutoApproveBridge.STOP_SCRIPT, null)
        }
    }
    LaunchedEffect(browserAutoAllow.autoApprovePrompts, currentHost) {
        // Host or override change: start/stop the observer for the
        // host now showing, never leaking it to the next site.
        applyAutoApprove(webView)
    }

    // Fullscreen hides our chrome and the navigation bar, but the
    // status bar (clock/battery) stays, like the viewer.
    LaunchedEffect(fullscreen) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = androidx.core.view.WindowCompat
            .getInsetsController(window, window.decorView)
        if (fullscreen) {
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

    // Picture in picture, same treatment as the viewer: manual entry
    // from the menu, auto entry on leave only when the user enabled
    // it in Settings, and the page re-layouts for the small window.
    val inPip by id.web.shanev.space.browser.PipState.inPip
    LaunchedEffect(inPip) {
        webView?.let { view ->
            view.settings.textZoom = if (inPip) 80 else 100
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
    DisposableEffect(Unit) {
        id.web.shanev.space.browser.PipState.viewerOpen = true
        onDispose {
            id.web.shanev.space.browser.PipState.viewerOpen = false
        }
    }

    val browserUaOverride = currentHost?.let {
        decodeBrowserUserAgent(settings.siteUserAgents, it)
    }
    fun resolveBrowserUa(desktop: Boolean): String = UserAgents.resolve(
        globalPreset = settings.userAgentPreset,
        globalCustom = settings.userAgentCustom,
        desktopMode = desktop,
        siteOverride = browserUaOverride
    )
    // The UA is pinned per WebView session (WebViewSetup) and is
    // NOT re-resolved when the host changes: swapping identity
    // mid-session (per-host override, Google-auth desktop UA) is
    // what made Turnstile fail with 600010. Only the desktop
    // toggle and the UA picker re-pin it, with a reload.

    LaunchedEffect(initialUrl) {
        if (initialUrl != null) {
            // The WebView may not exist yet on first composition
            // (external link / share target); hold until it does.
            pendingInitialUrl = initialUrl
            onInitialUrlConsumed()
        }
    }
    LaunchedEffect(pendingInitialUrl, webView) {
        val target = pendingInitialUrl ?: return@LaunchedEffect
        val view = webView ?: return@LaunchedEffect
        pendingInitialUrl = null
        view.loadUrl(target)
    }

    DisposableEffect(Unit) {
        onDispose {
            webView?.let { BrowserHolder.webView = it }
        }
    }
    // Returning to foreground: the internal page was never
    // cleared, so just resume it and persist cookies on pause.
    val browserLifecycleOwner =
        androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(browserLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver {
                _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME ->
                    webView?.let { view ->
                        view.onResume()
                        view.resumeTimers()
                        view.invalidate()
                    }
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE ->
                    WebViewSetup.flushCookies(BROWSER_PROFILE_ID)
                else -> Unit
            }
        }
        browserLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            browserLifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    BackHandler(enabled = editingAddress) {
        editingAddress = false
        keyboard?.hide()
        address = TextFieldValue(currentUrl ?: "")
    }
    BackHandler(enabled = !editingAddress && canGoBack) {
        webView?.goBack()
    }
    BackHandler(enabled = !editingAddress && !canGoBack) {
        onExitBrowser()
    }
    // Registered last so Back leaves fullscreen before navigating.
    BackHandler(enabled = fullscreen) {
        fullscreen = false
        barVisible = true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .imePadding()
    ) {
        if (progress in 1..99 && currentUrl != null) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp),
                color = palette.accent,
                trackColor = Color.Transparent
            )
        }

        if (showFind) {
            id.web.shanev.space.ui.components.FindInPageBar(
                webView = webView,
                onClose = { showFind = false }
            )
        }
        Box(modifier = Modifier.weight(1f)) {
          androidx.compose.runtime.key(recreateCounter) {
            AndroidView(
                factory = { ctx ->
                    val view = BrowserHolder.webView?.also { held ->
                        (held.parent as? android.view.ViewGroup)?.removeView(held)
                    } ?: WebView(ctx).also { fresh ->
                        ProfileManager.attach(fresh, BROWSER_PROFILE_ID)
                    }
                    WebViewSetup.configure(
                        view, settings, desktopMode, BROWSER_PROFILE_ID,
                        siteUaOverride = browserUaOverride
                    )
                    view.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest
                        ): Boolean {
                            val scheme = request.url.scheme?.lowercase()
                            if (scheme != "http" && scheme != "https") {
                                return WebNavigation.handleScheme(
                                    context, view, request.url,
                                    request.isForMainFrame,
                                    request.hasGesture(),
                                    request.isRedirect
                                )
                            }
                            WebViewSetup.onCaptchaSeen(
                                view, request.url.toString(),
                                BROWSER_PROFILE_ID
                            )
                            // Link preview panel, same rule as the
                            // viewer: a tapped main-frame link that
                            // leaves the current site opens in the
                            // preview sheet instead of replacing the
                            // page. Sign-in flows stay in the main
                            // frame so OAuth can complete, and the
                            // first navigation from the start page
                            // (no current host) never previews.
                            val targetHost = request.url.host?.lowercase()
                            val showingHost =
                                UrlValidator.hostOf(currentUrl)
                            val leavesSite = targetHost != null &&
                                showingHost != null &&
                                targetHost != showingHost &&
                                !targetHost.endsWith(".$showingHost") &&
                                !showingHost.endsWith(".$targetHost")
                            return if (request.isForMainFrame &&
                                request.hasGesture() &&
                                leavesSite &&
                                !WebNavigation.isAuthHost(targetHost) &&
                                !CaptchaHosts.isCaptchaUrl(
                                    request.url.toString()
                                ) &&
                                latestSettings.linkPreviewEnabled
                            ) {
                                previewUrl = request.url.toString()
                                true
                            } else {
                                false
                            }
                        }

                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest
                        ): android.webkit.WebResourceResponse? {
                            WebViewSetup.onCaptchaSeen(
                                view, request.url.toString(),
                                BROWSER_PROFILE_ID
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
                                            ProfileManager.cookieManagerFor(BROWSER_PROFILE_ID)
                                                .getCookie(request.url.toString())
                                        }.getOrNull()
                                    } else null
                                    if (!cookie.isNullOrBlank()) {
                                        put("Cookie", cookie)
                                    }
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
                                BROWSER_PROFILE_ID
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
                            }
                        }

                        override fun onPageStarted(
                            view: WebView,
                            url: String?,
                            favicon: android.graphics.Bitmap?
                        ) {
                            if (!latestSettings.devtoolsPreserveLog) {
                                DevToolsStore.clearConsole(devToolsKey)
                                DevToolsStore.clearNetwork(devToolsKey)
                            }
                            WebViewSetup.onCaptchaSeen(
                                view, url, BROWSER_PROFILE_ID
                            )
                            currentUrl = url
                            pageError = null
                            DevToolsStore.updateDiagnostic(devToolsKey) {
                                it.copy(
                                    lastLifecycle = "onPageStarted",
                                    currentUrl = url ?: it.currentUrl,
                                    progress = 0
                                )
                            }
                            refreshNav(view)
                        }

                        override fun onPageFinished(view: WebView, url: String?) {
                            progress = 100
                            currentUrl = url
                            DevToolsStore.updateDiagnostic(devToolsKey) {
                                it.copy(
                                    lastLifecycle = "onPageFinished",
                                    currentUrl = url ?: view.url
                                        ?: it.currentUrl,
                                    progress = 100
                                )
                            }
                            refreshNav(view)
                            WebViewSetup.flushCookies(BROWSER_PROFILE_ID)
                            id.web.shanev.space.browser.FileDownloads.inject(view)
                            if (url != null) {
                                val recorded = BrowserDataCodec.pushHistory(
                                    latestSettings.browserHistory,
                                    view.title ?: "",
                                    url
                                )
                                if (recorded != latestSettings.browserHistory) {
                                    viewModel.updateSettings {
                                        it.copy(browserHistory = recorded)
                                    }
                                }
                            }
                            ErudaInjector.injectIfEnabled(
                                view, latestSettings.erudaEnabled
                            )
                            id.web.shanev.space.browser.WebCompat
                                .inject(view)
                            applyAutoApprove(view)
                            view.evaluateJavascript(
                                DevToolsStore.RESOURCE_TIMING_SCRIPT, null
                            )
                        }

                        override fun doUpdateVisitedHistory(
                            view: WebView,
                            url: String?,
                            isReload: Boolean
                        ) {
                            super.doUpdateVisitedHistory(view, url, isReload)
                            currentUrl = url
                            refreshNav(view)
                            ErudaInjector.injectIfEnabled(
                                view, latestSettings.erudaEnabled
                            )
                        }

                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: android.webkit.WebResourceError
                        ) {
                            WebViewSetup.onCaptchaFailure(
                                view, request.url.toString(),
                                CaptchaHosts.classifyNetwork(
                                    request.url.toString(),
                                    request.isForMainFrame
                                ),
                                "network-" + error.errorCode,
                                BROWSER_PROFILE_ID
                            )
                            if (PageErrors.shouldShow(request.isForMainFrame)) {
                                progress = 100
                                pageError = PageErrors.network(
                                    request.url.toString(),
                                    error.errorCode,
                                    error.description?.toString()
                                )
                                AppLog.log(
                                    "browser",
                                    "main-frame error ${error.errorCode} " +
                                        "${request.url.host}"
                                )
                            }
                        }

                        override fun onReceivedSslError(
                            view: WebView,
                            handler: android.webkit.SslErrorHandler,
                            error: android.net.http.SslError
                        ) {
                            // Never bypass certificate validation.
                            handler.cancel()
                            progress = 100
                            AppLog.log(
                                "browser",
                                "ssl error ${error.url}"
                            )
                            pageError = PageErrors.ssl(
                                error.url, error.primaryError
                            )
                        }

                        override fun onSafeBrowsingHit(
                            view: WebView,
                            request: WebResourceRequest,
                            threatType: Int,
                            callback: android.webkit.SafeBrowsingResponse
                        ) {
                            callback.backToSafety(true)
                            pageError = PageErrors.safeBrowsing(
                                request.url.toString(), threatType
                            )
                        }

                        override fun onRenderProcessGone(
                            view: WebView,
                            detail: android.webkit.RenderProcessGoneDetail
                        ): Boolean {
                            // Returning false here kills the whole app.
                            AppLog.log(
                                "browser",
                                "renderer gone crash=${detail.didCrash()}"
                            )
                            permissionRequest?.let {
                                id.web.shanev.space.browser
                                    .PermissionDiagnostics
                                    .deny("browser", it, "renderer-gone")
                            }
                            permissionRequest = null
                            BrowserHolder.webView = null
                            webView = null
                            currentUrl = null
                            recreateCounter++
                            Toast.makeText(
                                context,
                                "Page renderer restarted.",
                                Toast.LENGTH_SHORT
                            ).show()
                            return true
                        }
                    }
                    view.webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(
                            view: WebView,
                            newProgress: Int
                        ) {
                            progress = newProgress
                            refreshNav(view)
                        }

                        override fun onReceivedTitle(
                            view: WebView,
                            title: String?
                        ) {
                            pageTitle = title ?: ""
                        }

                        override fun onShowFileChooser(
                            webView: WebView,
                            filePathCallback:
                                android.webkit.ValueCallback<Array<android.net.Uri>>,
                            fileChooserParams: FileChooserParams
                        ): Boolean {
                            browserFileCallback = filePathCallback
                            id.web.shanev.space.browser
                                .FileChooserController.begin(filePathCallback)
                            val intent = runCatching {
                                fileChooserParams.createIntent()
                            }.getOrElse {
                                Intent(Intent.ACTION_GET_CONTENT)
                                    .apply { type = "*/*" }
                            }.apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                addFlags(
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                                )
                                putExtra(
                                    Intent.EXTRA_ALLOW_MULTIPLE,
                                    fileChooserParams.mode ==
                                        FileChooserParams.MODE_OPEN_MULTIPLE
                                )
                            }
                            return runCatching {
                                val launched = (context as?
                                    id.web.shanev.space.MainActivity)
                                    ?.launchFilePicker(intent) ?: false
                                if (!launched) error("picker unavailable")
                                true
                            }.getOrElse {
                                browserFileCallback = null
                                id.web.shanev.space.browser
                                    .FileChooserController.complete(null)
                                false
                            }
                        }

                        override fun onConsoleMessage(
                            message: ConsoleMessage
                        ): Boolean {
                            WebViewSetup.onCaptchaConsole(
                                view, message.sourceId(),
                                message.message(),
                                BROWSER_PROFILE_ID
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

                        override fun onPermissionRequest(
                            request: android.webkit.PermissionRequest
                        ) {
                            id.web.shanev.space.browser
                                .PermissionDiagnostics
                                .requested("browser", request)
                            // Per-host auto-allow (More menu): only
                            // when the user enabled it for this exact
                            // host (or a parent domain) and every
                            // requested resource is covered. Android
                            // runtime permission is still requested
                            // if missing; it cannot be bypassed.
                            val resources = request.resources.toList()
                            val originHost = request.origin.host
                            val covered = id.web.shanev.space.browser
                                .PermissionLogic.autoAllowCovers(
                                    resources,
                                    effectiveBrowserAutoAllow(
                                        latestSettings, originHost
                                    ),
                                    originHost,
                                    originHost
                                )
                            if (covered) {
                                val mainActivity = context as?
                                    id.web.shanev.space.MainActivity
                                if (mainActivity == null) {
                                    // Never grant without the
                                    // runtime check.
                                    id.web.shanev.space.browser
                                        .PermissionDiagnostics
                                        .deny(
                                            "browser", request,
                                            "no-activity"
                                        )
                                } else {
                                    mainActivity
                                        .requestRuntimePermissions(
                                            id.web.shanev.space.browser
                                                .PermissionLogic
                                                .runtimePermissionsFor(
                                                    resources
                                                )
                                                .toTypedArray()
                                        ) { results ->
                                            resolveBrowserPermission(
                                                request, results
                                            )
                                        }
                                }
                            } else {
                                // Ask first; never grant camera/mic
                                // silently. Deny a still-open earlier
                                // request instead of orphaning it.
                                permissionRequest?.let {
                                    id.web.shanev.space.browser
                                        .PermissionDiagnostics
                                        .deny(
                                            "browser", it, "superseded"
                                        )
                                }
                                permissionRequest = request
                            }
                        }

                        override fun onPermissionRequestCanceled(
                            request: android.webkit.PermissionRequest
                        ) {
                            id.web.shanev.space.browser.PermissionDiagnostics
                                    .cancelled("browser", request)
                                cancelledPermissionRequests.add(request)
                            if (permissionRequest == request) {
                                permissionRequest = null
                            }
                        }

                        override fun onGeolocationPermissionsShowPrompt(
                            origin: String,
                            callback:
                                android.webkit.GeolocationPermissions.Callback
                        ) {
                            val originHost = UrlValidator.hostOf(origin)
                            if (id.web.shanev.space.browser.PermissionLogic
                                    .autoAllowLocation(
                                        effectiveBrowserAutoAllow(
                                            latestSettings, originHost
                                        ),
                                        originHost,
                                        originHost
                                    )
                            ) {
                                // retain=false always: the toggle is
                                // our persistence, re-checked with
                                // fresh Android permission each time.
                                val mainActivity = context as?
                                    id.web.shanev.space.MainActivity
                                if (mainActivity == null) {
                                    callback.invoke(origin, false, false)
                                } else {
                                    mainActivity
                                        .requestRuntimePermissions(
                                            arrayOf(
                                                android.Manifest.permission
                                                    .ACCESS_FINE_LOCATION
                                            )
                                        ) { results ->
                                            val granted = results.values
                                                .all { it }
                                            callback.invoke(
                                                origin, granted, false
                                            )
                                        }
                                }
                            } else {
                                geoRequest?.let { (o, cb) ->
                                    cb.invoke(o, false, false)
                                }
                                geoRequest = origin to callback
                            }
                        }

                        override fun onCloseWindow(window: WebView) {
                            if (window === view) onExitBrowser()
                        }

                        override fun onCreateWindow(
                            view: WebView,
                            isDialog: Boolean,
                            isUserGesture: Boolean,
                            resultMsg: Message
                        ): Boolean {
                            // Live popup into the preview sheet so
                            // window.opener/postMessage survive.
                            val temp = WebView(context)
                            ProfileManager.attach(temp, BROWSER_PROFILE_ID)
                            WebViewSetup.configure(
                                temp, latestSettings, desktopMode,
                                BROWSER_PROFILE_ID,
                                siteUaOverride = browserUaOverride
                            )
                            WebViewSetup.inheritUserAgent(view, temp)
                            // Bridges before transport load; see
                            // WebsiteViewer popup.
                            DevToolsBridge.install(temp, devToolsKey)
                AiUsageBridge.install(temp)
                            id.web.shanev.space.browser.WebCompat
                                .install(temp, context)
                            id.web.shanev.space.browser.FileDownloads
                                .install(
                                    temp, context,
                                    profileIdProvider = {
                                        BROWSER_PROFILE_ID
                                    },
                                    sourceLabel = "Browser",
                                    askBeforeDownload = {
                                        latestSettings
                                            .askBeforeDownload
                                    },
                                    destination = {
                                        id.web.shanev.space.browser
                                            .FileDownloads
                                            .DestinationConfig(
                                                latestSettings
                                                    .downloadDestinationMode,
                                                latestSettings
                                                    .downloadFolderUri,
                                                latestSettings
                                                    .downloadFolderLabel
                                            )
                                    }
                                )
                            popupView = temp
                            previewUrl = "about:blank"
                            val transport =
                                resultMsg.obj as WebView.WebViewTransport
                            transport.webView = temp
                            resultMsg.sendToTarget()
                            return true
                        }

                        override fun onShowCustomView(
                            custom: android.view.View,
                            callback: CustomViewCallback
                        ) {
                            customView = custom to callback
                        }

                        override fun onHideCustomView() {
                            customView = null
                        }

                        override fun onJsAlert(
                            view: WebView,
                            url: String?,
                            message: String?,
                            result: android.webkit.JsResult
                        ): Boolean {
                            jsDialog = Triple(
                                "alert", message ?: "", result
                            )
                            return true
                        }

                        override fun onJsConfirm(
                            view: WebView,
                            url: String?,
                            message: String?,
                            result: android.webkit.JsResult
                        ): Boolean {
                            jsDialog = Triple(
                                "confirm", message ?: "", result
                            )
                            return true
                        }

                        override fun onJsBeforeUnload(
                            view: WebView,
                            url: String?,
                            message: String?,
                            result: android.webkit.JsResult
                        ): Boolean {
                            jsDialog = Triple(
                                "confirm",
                                message ?: "Leave this page?",
                                result
                            )
                            return true
                        }
                    }
                    DevToolsBridge.install(view, devToolsKey)
        AiUsageBridge.install(view)
                    // Auto-approve observer bridge: the page can only
                    // report that a button was clicked, for a toast.
                    // The observer itself only runs on known AI hosts
                    // with the per-host toggle on (applyAutoApprove).
                    view.removeJavascriptInterface(
                        AutoApproveBridge.BRIDGE_NAME
                    )
                    view.addJavascriptInterface(
                        AutoApproveBridge { label ->
                            android.os.Handler(
                                android.os.Looper.getMainLooper()
                            ).post {
                                Toast.makeText(
                                    context,
                                    "Auto-approved in-page prompt" +
                                        if (label.isBlank()) ""
                                        else " ($label)",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        AutoApproveBridge.BRIDGE_NAME
                    )
                    id.web.shanev.space.browser.WebCompat.install(
                        view, context,
                        id.web.shanev.space.browser.WebCompatCallbacks(
                            onSensorRequest = { result ->
                                compatPrompt = "motion sensors" to result
                            },
                            onClipboardReadRequest = { result ->
                                compatPrompt =
                                    "read your clipboard" to result
                            },
                            onFullscreenRequest = { enter ->
                                fullscreen = enter
                                barVisible = !enter
                            },
                            onPipRequest = {
                                (context as? android.app.Activity)?.let {
                                    id.web.shanev.space.browser.PipState
                                        .enter(it)
                                }
                            },
                            onMicrophoneRequest = { result ->
                                val activity = context as?
                                    id.web.shanev.space.MainActivity
                                if (activity == null) {
                                    result(false)
                                } else {
                                    activity.requestRuntimePermissions(
                                        arrayOf(
                                            android.Manifest.permission
                                                .RECORD_AUDIO
                                        )
                                    ) { results ->
                                        result(results.values.all { it })
                                    }
                                }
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
                                // Per-host in-page notifications
                                // toggle (More menu); default on.
                                if (effectiveBrowserAutoAllow(
                                        latestSettings,
                                        UrlValidator.hostOf(currentUrl)
                                    ).notifications
                                ) {
                                id.web.shanev.space.notification.NotificationPoster
                                    .post(
                                        context,
                                        id.web.shanev.space.data.database
                                            .NotificationEntity(
                                                websiteId = 0L,
                                                accountId = 0L,
                                                title = title.ifBlank { "New activity" },
                                                body = body,
                                                sourceUrl = currentUrl,
                                                source = "web",
                                                receivedAt = System.currentTimeMillis()
                                            ),
                                        "Browser",
                                        "",
                                        latestSettings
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
                    id.web.shanev.space.browser.FileDownloads.install(
                        view, context,
                        profileIdProvider = { BROWSER_PROFILE_ID },
                        sourceLabel = "Browser",
                        askBeforeDownload = {
                            latestSettings.askBeforeDownload
                        },
                        destination = {
                            id.web.shanev.space.browser.FileDownloads
                                .DestinationConfig(
                                    latestSettings
                                        .downloadDestinationMode,
                                    latestSettings.downloadFolderUri,
                                    latestSettings
                                        .downloadFolderLabel
                                )
                        }
                    )
                    // Safari behaviour: hide the floating bar while
                    // scrolling down, reveal it scrolling up / at top.
                    var lastScrollY = view.scrollY
                    view.setOnScrollChangeListener { _, _, scrollY, _, _ ->
                        val delta = scrollY - lastScrollY
                        if (!editingAddress) {
                            when {
                                scrollY < 40 -> barVisible = true
                                delta > 24 -> barVisible = false
                                delta < -24 -> barVisible = true
                            }
                        }
                        if (kotlin.math.abs(delta) > 24 || scrollY < 40) {
                            lastScrollY = scrollY
                        }
                    }
                    webView = view
                    currentUrl = view.url
                    if (view.url == null) {
                        initialUrl?.let {
                            view.loadUrl(it)
                        }
                    }
                    refreshNav(view)
                    view
                },
                update = { view ->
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

            if (currentUrl == null || currentUrl == "about:blank") {
                // Safari-style start page: search, shortcuts, privacy note.
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.background)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 18.dp)
                ) {
                    Text(
                        "Browser",
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Search with ${engine.label}, or enter an address below.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(18.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .shadow(10.dp, RoundedCornerShape(999.dp))
                            .liquidGlass(
                                RoundedCornerShape(999.dp),
                                palette.surfaceRaised, 0.72f
                            )
                            .border(
                                1.dp, palette.border.copy(alpha = 0.7f),
                                RoundedCornerShape(999.dp)
                            )
                            .clickable { startEditing() }
                            .padding(horizontal = 18.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ShanevIcon(
                            R.drawable.ic_search, null,
                            tint = palette.textSecondary, size = 18.dp
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Search or enter address",
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.textSecondary
                        )
                    }

                    Spacer(Modifier.height(26.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "FAVOURITES",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "Long-press to remove",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    val shortcutRows = (shortcuts + BrowserShortcut("", ""))
                        .chunked(4)
                    shortcutRows.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            rowItems.forEach { shortcut ->
                                if (shortcut.url.isEmpty()) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable { showAddShortcut = true }
                                            .padding(vertical = 4.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(56.dp)
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(
                                                    palette.surfaceRaised
                                                        .copy(alpha = 0.6f)
                                                )
                                                .border(
                                                    1.dp, palette.border,
                                                    RoundedCornerShape(16.dp)
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            ShanevIcon(
                                                R.drawable.ic_plus, "Add shortcut",
                                                tint = palette.accent, size = 22.dp
                                            )
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            "Add",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = palette.textSecondary,
                                            maxLines = 1
                                        )
                                    }
                                } else {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .combinedClickable(
                                                onClick = { navigate(shortcut.url) },
                                                onLongClick = {
                                                    val next = shortcuts - shortcut
                                                    viewModel.updateSettings {
                                                        it.copy(
                                                            browserShortcuts =
                                                                BrowserDataCodec
                                                                    .encodeShortcuts(next)
                                                        )
                                                    }
                                                    Toast.makeText(
                                                        context,
                                                        "Shortcut removed",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            )
                                            .padding(vertical = 4.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(56.dp)
                                                .liquidGlass(
                                                    RoundedCornerShape(16.dp),
                                                    palette.surfaceRaised, 0.66f
                                                )
                                                .border(
                                                    1.dp,
                                                    palette.border.copy(alpha = 0.7f),
                                                    RoundedCornerShape(16.dp)
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                shortcut.name.take(1).uppercase(),
                                                style = MaterialTheme.typography
                                                    .titleLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = palette.accent
                                            )
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            shortcut.name,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            repeat(4 - rowItems.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }

                    if (websites.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "YOUR WEBSITES",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary
                        )
                        Spacer(Modifier.height(10.dp))
                        websites.forEach { website ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(palette.surface)
                                    .clickable { navigate(website.url) }
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                WebsiteAvatar(website, size = 38.dp, cornerRadius = 11.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        website.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        UrlValidator.hostOf(website.url) ?: website.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                ShanevIcon(
                                    R.drawable.ic_chevron_right, null,
                                    tint = palette.textSecondary, size = 18.dp
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }

                    Spacer(Modifier.height(18.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(palette.surface.copy(alpha = 0.7f))
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ShanevIcon(
                            R.drawable.ic_shield_check, null,
                            tint = palette.success, size = 20.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "The Browser has its own session, separate from " +
                                "your account workspaces. Search goes to " +
                                "${engine.label}; change it in Settings > Browser.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary
                        )
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }

            if (fullscreen) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                ) {
                    GlassCircleButton(
                        R.drawable.ic_x, "Exit fullscreen", true
                    ) {
                        fullscreen = false
                        barVisible = true
                    }
                }
            }
        }

        // Safari-style floating bottom address bar. It lives in its own
        // strip above the app navigation, so it never covers page content;
        // scrolling down collapses it and the page reclaims the space.
        val barStripHeight by animateDpAsState(
            targetValue = if ((barVisible || editingAddress) &&
                !fullscreen
            ) 64.dp else 0.dp,
            animationSpec = tween(240),
            label = "browserBarStrip"
        )
        if (editingAddress) {
            val query = address.text.trim()
            val matches = if (query.isEmpty()) {
                historyEntries.take(5)
            } else {
                historyEntries.filter {
                    it.first.contains(query, ignoreCase = true) ||
                        it.second.contains(query, ignoreCase = true)
                }.take(5)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .shadow(14.dp, RoundedCornerShape(22.dp))
                    .liquidGlass(RoundedCornerShape(22.dp), palette.surface, 0.88f)
                    .border(
                        1.dp, palette.border.copy(alpha = 0.7f),
                        RoundedCornerShape(22.dp)
                    )
                    .padding(vertical = 6.dp)
            ) {
                if (query.isNotEmpty()) {
                    SuggestionRow(
                        R.drawable.ic_search,
                        "Search ${engine.label} for \"$query\"",
                        null
                    ) { navigate(engine.searchUrl(query)) }
                    when (val result = UrlValidator.normalize(query)) {
                        is UrlResult.Valid -> SuggestionRow(
                            R.drawable.ic_globe, "Visit ${result.host}", result.url
                        ) { navigate(result.url) }
                        is UrlResult.Invalid -> Unit
                    }
                }
                matches.forEach { (title, url) ->
                    SuggestionRow(R.drawable.ic_history, title, url) {
                        navigate(url)
                    }
                }
                if (query.isEmpty() && matches.isEmpty()) {
                    Text(
                        "Type an address or search ${engine.label}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(barStripHeight)
                .clip(RoundedCornerShape(0.dp))
        ) {
            if (barVisible || editingAddress || barStripHeight > 0.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (!editingAddress) {
                        GlassCircleButton(
                            R.drawable.ic_arrow_left, "Back", canGoBack
                        ) { webView?.goBack() }
                    }
                    // Address pill
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .shadow(14.dp, RoundedCornerShape(999.dp))
                            .liquidGlass(
                                RoundedCornerShape(999.dp),
                                palette.surfaceRaised, 0.72f
                            )
                            .border(
                                1.dp, palette.border.copy(alpha = 0.75f),
                                RoundedCornerShape(999.dp)
                            )
                            .then(
                                if (editingAddress) Modifier
                                else Modifier.clickable { startEditing() }
                            )
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (editingAddress) {
                            BasicTextField(
                                value = address,
                                onValueChange = { address = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium
                                    .copy(color = palette.textPrimary),
                                cursorBrush = SolidColor(palette.accent),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Go,
                                ),
                                keyboardActions = KeyboardActions(
                                    onGo = { navigate(address.text) }
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(addressFocus),
                                decorationBox = { inner ->
                                    if (address.text.isEmpty()) {
                                        Text(
                                            "Search or enter address",
                                            style = MaterialTheme.typography
                                                .bodyMedium,
                                            color = palette.textSecondary
                                        )
                                    }
                                    inner()
                                }
                            )
                            if (address.text.isNotEmpty()) {
                                ShanevIcon(
                                    R.drawable.ic_x, "Clear",
                                    tint = palette.textSecondary, size = 16.dp,
                                    modifier = Modifier.clickable {
                                        address = TextFieldValue("")
                                    }
                                )
                            }
                        } else {
                            ShanevIcon(
                                if (currentUrl?.startsWith("https://") == true) {
                                    R.drawable.ic_lock
                                } else {
                                    R.drawable.ic_search
                                },
                                null,
                                tint = if (
                                    currentUrl?.startsWith("https://") == true
                                ) palette.success else palette.textSecondary,
                                size = 15.dp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                when {
                                    currentUrl == null ||
                                        currentUrl == "about:blank" ->
                                        "Search or enter address"
                                    else -> UrlValidator.hostOf(currentUrl!!)
                                        ?: currentUrl!!
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = androidx.compose.ui.text.style
                                    .TextAlign.Center,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            if (progress in 1..99) {
                                ShanevIcon(
                                    R.drawable.ic_x, "Stop loading",
                                    tint = palette.textSecondary, size = 16.dp,
                                    modifier = Modifier.clickable {
                                        webView?.stopLoading()
                                    }
                                )
                            } else if (currentUrl != null &&
                                currentUrl != "about:blank"
                            ) {
                                ShanevIcon(
                                    R.drawable.ic_rotate_cw, "Reload",
                                    tint = palette.textSecondary, size = 16.dp,
                                    modifier = Modifier.clickable {
                                        webView?.reload()
                                    }
                                )
                            } else {
                                Spacer(Modifier.width(16.dp))
                            }
                        }
                    }
                    if (editingAddress) {
                        Text(
                            "Cancel",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = palette.accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    editingAddress = false
                                    keyboard?.hide()
                                    address = TextFieldValue(currentUrl ?: "")
                                }
                                .padding(horizontal = 6.dp, vertical = 10.dp)
                        )
                    } else {
                        GlassCircleButton(
                            R.drawable.ic_layout_grid,
                            "Back to Shanev Space", true
                        ) { onExitBrowser() }
                        GlassCircleButton(
                            R.drawable.ic_layers, "History", true
                        ) { showHistory = true }
                        GlassCircleButton(
                            R.drawable.ic_ellipsis, "Browser options", true
                        ) { showMore = true }
                    }
                }
            }
        }
        // App bottom nav is hidden in Browser; only system bar inset.
        Spacer(
            Modifier.height(
                androidx.compose.foundation.layout.WindowInsets
                    .navigationBars
                    .asPaddingValues()
                    .calculateBottomPadding()
            )
        )
    }

    if (showAddShortcut) {
        var shortcutName by remember { mutableStateOf("") }
        var shortcutUrl by remember { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showAddShortcut = false },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Add shortcut",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Column {
                    BasicTextField(
                        value = shortcutName,
                        onValueChange = { shortcutName = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge
                            .copy(color = palette.textPrimary),
                        cursorBrush = SolidColor(palette.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.surface)
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        decorationBox = { inner ->
                            if (shortcutName.isEmpty()) {
                                Text(
                                    "Name",
                                    color = palette.textSecondary,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                            }
                            inner()
                        }
                    )
                    Spacer(Modifier.height(10.dp))
                    BasicTextField(
                        value = shortcutUrl,
                        onValueChange = { shortcutUrl = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge
                            .copy(color = palette.textPrimary),
                        cursorBrush = SolidColor(palette.accent),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.surface)
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        decorationBox = { inner ->
                            if (shortcutUrl.isEmpty()) {
                                Text(
                                    "example.com",
                                    color = palette.textSecondary,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                            }
                            inner()
                        }
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    val normalized = UrlValidator.normalize(shortcutUrl)
                    if (normalized is UrlResult.Valid) {
                        val name = shortcutName.ifBlank {
                            normalized.host
                        }
                        viewModel.updateSettings {
                            it.copy(
                                browserShortcuts = BrowserDataCodec
                                    .encodeShortcuts(
                                        shortcuts + BrowserShortcut(
                                            name, normalized.url
                                        )
                                    )
                            )
                        }
                        showAddShortcut = false
                    } else {
                        Toast.makeText(
                            context, "Enter a valid address",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }) { Text("Add", color = palette.accent) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { showAddShortcut = false }
                ) { Text("Cancel", color = palette.textSecondary) }
            }
        )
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
                    AiSiteConfig.usageUrlFor(currentHost)
                        ?.let { previewUrl = it }
                }) { Text("Open official usage page") }
                Spacer(Modifier.height(14.dp))
            }
        }
    }

    // -- More menu --------------------------------------------------------------
    // Same items, order and grouping as the Space viewer's menu,
    // adapted where the viewer is account-bound: auto-allow and user
    // agent are per host, bookmarks are the Browser favourites, and
    // account rows (account info / switch account) do not exist here.
    if (showMore) {
        val hasPage = currentUrl != null && currentUrl != "about:blank"
        val host = currentHost
        ModalBottomSheet(
            onDismissRequest = { showMore = false },
            sheetState = rememberModalBottomSheetState(
                skipPartiallyExpanded = true
            ),
            containerColor = palette.surface
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
            ) {
                item(key = "browser-more-0") {
                    Text(
                        pageTitle.ifBlank { "Browser" },
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                item(key = "browser-more-1") {
                    Text(
                        if (hasPage) currentUrl!! else "No page open",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasPage) palette.accent
                            else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (hasPage) {
                            Modifier.clickable {
                                showMore = false
                                fullscreen = false
                                startEditing()
                            }
                        } else {
                            Modifier
                        }
                    )
                }
                item(key = "browser-more-2") {
                    Spacer(Modifier.height(14.dp))
                }
                item(key = "browser-more-3") {
                    BrowserMenuRow(R.drawable.ic_search, "Find in page") {
                        showMore = false
                        showFind = true
                    }
                }
                item(key = "browser-more-4") {
                    BrowserMenuRow(R.drawable.ic_download, "Downloads") {
                        showMore = false
                        showDownloads = true
                    }
                }
                item(key = "browser-more-5") {
                    BrowserMenuRow(R.drawable.ic_history, "History") {
                        showMore = false
                        showHistory = true
                    }
                }
                item(key = "browser-more-6") {
                    BrowserMenuRow(
                        R.drawable.ic_copy, "Copy URL",
                        enabled = hasPage
                    ) {
                        val clipboard = context.getSystemService(
                            ClipboardManager::class.java
                        )
                        clipboard.setPrimaryClip(
                            ClipData.newPlainText("URL", currentUrl ?: "")
                        )
                        Toast.makeText(
                            context, "URL copied", Toast.LENGTH_SHORT
                        ).show()
                        showMore = false
                    }
                }
                item(key = "browser-more-7") {
                    BrowserMenuRow(
                        R.drawable.ic_pencil, "Edit URL",
                        enabled = hasPage
                    ) {
                        showMore = false
                        fullscreen = false
                        startEditing()
                    }
                }
                item(key = "browser-more-8") {
                    BrowserMenuRow(
                        R.drawable.ic_share_2, "Share URL",
                        enabled = hasPage
                    ) {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, currentUrl ?: "")
                            putExtra(Intent.EXTRA_SUBJECT, pageTitle)
                        }
                        context.startActivity(
                            Intent.createChooser(intent, "Share URL")
                        )
                        showMore = false
                    }
                }
                item(key = "browser-more-9") {
                    BrowserMenuRow(
                        R.drawable.ic_external_link,
                        "Open in external browser",
                        enabled = hasPage
                    ) {
                        currentUrl?.let { url ->
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                )
                            }
                        }
                        showMore = false
                    }
                }
                item(key = "browser-more-10") {
                    BrowserMenuRow(
                        if (desktopMode) R.drawable.ic_smartphone
                            else R.drawable.ic_monitor,
                        if (desktopMode) "Mobile site" else "Desktop site",
                        trailing = if (desktopMode) "On" else null
                    ) {
                        val nextDesktop = !desktopMode
                        desktopMode = nextDesktop
                        webView?.let { view ->
                            // Explicit user change: re-pin + reload.
                            WebViewSetup.applyUserAgent(
                                view, resolveBrowserUa(nextDesktop),
                                UserAgents.identityFor(
                                    settings.userAgentPreset,
                                    settings.userAgentCustom,
                                    nextDesktop, browserUaOverride
                                )
                            )
                            view.reload()
                        }
                        showMore = false
                    }
                }
                item(key = "browser-more-11") {
                    BrowserMenuRow(
                        R.drawable.ic_smartphone,
                        "User agent",
                        trailing = UserAgents.labelFor(
                            settings.userAgentPreset,
                            browserUaOverride
                        )
                    ) {
                        showMore = false
                        showUserAgentPicker = true
                    }
                }
                item(key = "browser-more-12") {
                    BrowserMenuRow(
                        R.drawable.ic_bookmark, "Add bookmark",
                        enabled = hasPage
                    ) {
                        val url = currentUrl
                        showMore = false
                        if (url != null) {
                            if (shortcuts.any { it.url == url }) {
                                Toast.makeText(
                                    context,
                                    "Already in bookmarks",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                val name = pageTitle.ifBlank {
                                    UrlValidator.hostOf(url) ?: "Bookmark"
                                }
                                viewModel.updateSettings {
                                    it.copy(
                                        browserShortcuts =
                                            BrowserDataCodec.encodeShortcuts(
                                                shortcuts +
                                                    BrowserShortcut(name, url)
                                            )
                                    )
                                }
                                Toast.makeText(
                                    context,
                                    "Bookmark saved",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }
                item(key = "browser-more-13") {
                    BrowserMenuRow(R.drawable.ic_star, "Bookmarks") {
                        showMore = false
                        showBookmarks = true
                    }
                }
                item(key = "browser-more-14") {
                    BrowserMenuRow(R.drawable.ic_house, "Home") {
                        showMore = false
                        goHome()
                    }
                }
                item(key = "browser-more-15") {
                    BrowserMenuRow(R.drawable.ic_compass, "Start page") {
                        showMore = false
                        showStartPage()
                    }
                }
                item(key = "browser-more-16") {
                    BrowserMenuRow(
                        R.drawable.ic_info, "Website information",
                        enabled = hasPage
                    ) {
                        showMore = false
                        showSiteInfo = true
                    }
                }
                item(key = "browser-more-17") {
                    BrowserMenuRow(
                        R.drawable.ic_refresh_ccw, "Reload",
                        enabled = hasPage
                    ) {
                        webView?.reload()
                        showMore = false
                    }
                }
                item(key = "browser-more-18") {
                    BrowserMenuRow(
                        R.drawable.ic_arrow_right, "Forward",
                        enabled = canGoForward
                    ) {
                        showMore = false
                        if (canGoForward) webView?.goForward()
                    }
                }
                item(key = "browser-more-19") {
                    BrowserMenuRow(
                        R.drawable.ic_picture_in_picture_2,
                        "Picture in picture"
                    ) {
                        showMore = false
                        id.web.shanev.space.browser.PipState.enter(activity)
                    }
                }
                item(key = "browser-more-20") {
                    BrowserMenuRow(
                        R.drawable.ic_maximize_2, "Fullscreen",
                        trailing = if (fullscreen) "On" else null
                    ) {
                        fullscreen = !fullscreen
                        if (fullscreen) barVisible = false
                        showMore = false
                    }
                }
                item(key = "browser-more-21") {
                    BrowserMenuRow(
                        R.drawable.ic_history,
                        "Hard reload (clear cache)",
                        enabled = hasPage
                    ) {
                        webView?.clearCache(true)
                        webView?.reload()
                        showMore = false
                    }
                }
                item(key = "browser-more-22") {
                    BrowserMenuRow(
                        R.drawable.ic_plus, "Add as website",
                        enabled = hasPage
                    ) {
                        val url = currentUrl
                        showMore = false
                        if (url != null) {
                            onAddAsWebsite(
                                pageTitle.ifBlank {
                                    UrlValidator.hostOf(url) ?: "Website"
                                },
                                url
                            )
                        }
                    }
                }
                item(key = "browser-more-23") {
                    BrowserMenuRow(
                        R.drawable.ic_terminal, "Developer tools"
                    ) {
                        showMore = false
                        showDevTools = true
                    }
                }
                item(key = "browser-more-24") {
                    BrowserMenuRow(
                        R.drawable.ic_bug,
                        "Eruda overlay",
                        trailing = if (settings.erudaEnabled) "On" else "Off"
                    ) {
                        val next = !settings.erudaEnabled
                        viewModel.updateSettings {
                            it.copy(erudaEnabled = next)
                        }
                        webView?.let { view ->
                            if (next) {
                                ErudaInjector.injectIfEnabled(view, true)
                            } else {
                                ErudaInjector.remove(view)
                            }
                        }
                    }
                }
                item(key = "browser-more-25") {
                    BrowserMenuRow(
                        R.drawable.ic_panel_bottom_open,
                        "Link preview panel",
                        trailing = if (settings.linkPreviewEnabled) {
                            "On"
                        } else {
                            "Off"
                        }
                    ) {
                        viewModel.updateSettings {
                            it.copy(
                                linkPreviewEnabled =
                                    !it.linkPreviewEnabled
                            )
                        }
                    }
                }
                item(key = "browser-more-26") {
                    val proxyState by ProxyCoreController.state
                        .collectAsState()
                    BrowserMenuRow(
                        R.drawable.ic_shield,
                        "Proxy (all spaces)",
                        trailing = when (proxyState) {
                            ProxyCoreController.State.ON -> "On"
                            ProxyCoreController.State.STARTING -> "Starting…"
                            else -> "Off"
                        }
                    ) {
                        val next =
                            proxyState != ProxyCoreController.State.ON &&
                                proxyState !=
                                    ProxyCoreController.State.STARTING
                        viewModel.updateSettings {
                            it.copy(proxyEnabled = next)
                        }
                        if (next) {
                            ProxyCoreController.enable(
                                context,
                                runCatching {
                                    ProxyLocation.valueOf(
                                        settings.proxyLocation
                                    )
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
                            ProxyCoreController.disable {
                                webView?.reload()
                            }
                        }
                        showMore = false
                    }
                }
                item(key = "browser-more-27") {
                    BrowserMenuRow(R.drawable.ic_activity, "VPN status") {
                        showMore = false
                        onOpenVpnStatus()
                    }
                }
                item(key = "browser-more-28") {
                    // -- AI site / auto-allow (per host) ----------------
                    val knownAi = AiSiteConfig.isKnownAiHost(host)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        when {
                            host == null -> "Auto-allow"
                            knownAi -> "AI site · auto-allow for $host"
                            else -> "Auto-allow for $host"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.accent
                    )
                    if (host == null) {
                        Text(
                            "Open a website to set auto-allow for its " +
                                "host in the Browser profile.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary
                        )
                    } else {
                        Text(
                            "Per host in the Browser profile: tap to " +
                                "cycle Default / On / Off. Default " +
                                "comes from Settings. Android may " +
                                "still ask once for the system " +
                                "permission.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary
                        )
                        BrowserMenuRow(
                            R.drawable.ic_mic, "Auto-allow microphone",
                            trailing = triLabel(
                                browserAutoAllowOverride.microphone,
                                browserAutoAllow.microphone
                            )
                        ) {
                            setBrowserAutoAllow(
                                browserAutoAllowOverride.copy(
                                    microphone = cycle(
                                        browserAutoAllowOverride.microphone
                                    )
                                )
                            )
                        }
                        BrowserMenuRow(
                            R.drawable.ic_video, "Auto-allow camera",
                            trailing = triLabel(
                                browserAutoAllowOverride.camera,
                                browserAutoAllow.camera
                            )
                        ) {
                            setBrowserAutoAllow(
                                browserAutoAllowOverride.copy(
                                    camera = cycle(
                                        browserAutoAllowOverride.camera
                                    )
                                )
                            )
                        }
                        BrowserMenuRow(
                            R.drawable.ic_map_pin, "Auto-allow location",
                            trailing = triLabel(
                                browserAutoAllowOverride.location,
                                browserAutoAllow.location
                            )
                        ) {
                            setBrowserAutoAllow(
                                browserAutoAllowOverride.copy(
                                    location = cycle(
                                        browserAutoAllowOverride.location
                                    )
                                )
                            )
                        }
                        BrowserMenuRow(
                            R.drawable.ic_bell, "In-page notifications",
                            trailing = triLabel(
                                browserAutoAllowOverride.notifications,
                                browserAutoAllow.notifications
                            )
                        ) {
                            setBrowserAutoAllow(
                                browserAutoAllowOverride.copy(
                                    notifications = cycle(
                                        browserAutoAllowOverride
                                            .notifications
                                    )
                                )
                            )
                        }
                        if (knownAi) {
                            BrowserMenuRow(
                                R.drawable.ic_check,
                                "Auto-approve in-page prompts",
                                trailing = triLabel(
                                    browserAutoAllowOverride
                                        .autoApprovePrompts,
                                    browserAutoAllow.autoApprovePrompts
                                )
                            ) {
                                val nextOverride = cycle(
                                    browserAutoAllowOverride
                                        .autoApprovePrompts
                                )
                                setBrowserAutoAllow(
                                    browserAutoAllowOverride.copy(
                                        autoApprovePrompts = nextOverride
                                    )
                                )
                                val next = nextOverride
                                    ?: AiSiteConfig.decodeGlobal(
                                        settings.autoAllowDefault
                                    ).autoApprovePrompts
                                if (next) {
                                    Toast.makeText(
                                        context,
                                        "Warning: Shanev will click " +
                                            "Approve/Allow/Setuju " +
                                            "buttons in approval " +
                                            "dialogs for you. Turn " +
                                            "this off if unsure.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    webView?.evaluateJavascript(
                                        AutoApproveBridge.startScript(host),
                                        null
                                    )
                                } else {
                                    webView?.evaluateJavascript(
                                        AutoApproveBridge.STOP_SCRIPT,
                                        null
                                    )
                                }
                            }
                            if (AiSiteConfig.usageUrlFor(host) != null) {
                                BrowserMenuRow(
                                    R.drawable.ic_gauge, "Usage / limits"
                                ) {
                                    showMore = false
                                    showUsage = true
                                    refreshUsage()
                                }
                                Text(
                                    "Live % used, remaining and reset " +
                                        "for this Browser session, " +
                                        "read from the site itself.",
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = palette.textSecondary,
                                    modifier = Modifier
                                        .padding(horizontal = 10.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                item(key = "browser-more-29") {
                    BrowserMenuRow(
                        R.drawable.ic_trash_2, "Clear browser data",
                        destructive = true
                    ) {
                        showMore = false
                        showClearConfirm = true
                    }
                }
                item(key = "browser-more-30") {
                    Spacer(Modifier.height(14.dp))
                }
            }
        }
    }

    if (showBookmarks) {
        ModalBottomSheet(
            onDismissRequest = { showBookmarks = false },
            sheetState = rememberModalBottomSheetState(
                skipPartiallyExpanded = true
            ),
            containerColor = palette.surface
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
            ) {
                item(key = "bookmarks-header") {
                    Text(
                        "Bookmarks · Browser",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary
                    )
                    Spacer(Modifier.height(10.dp))
                    if (shortcuts.isEmpty()) {
                        Text(
                            "No bookmarks yet. Use More → Add bookmark " +
                                "while browsing.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                    }
                }
                itemsIndexed(
                    shortcuts,
                    key = { index, shortcut ->
                        "bookmark-$index-${shortcut.url}"
                    }
                ) { _, shortcut ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                showBookmarks = false
                                navigate(shortcut.url)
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
                                shortcut.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                shortcut.url,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconCircleButton(
                            resId = R.drawable.ic_trash_2,
                            contentDescription = "Delete bookmark",
                            onClick = {
                                val next = shortcuts - shortcut
                                viewModel.updateSettings {
                                    it.copy(
                                        browserShortcuts =
                                            encodeShortcutsOrEmpty(next)
                                    )
                                }
                            }
                        )
                    }
                }
                item(key = "bookmarks-footer") {
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }

    if (showSiteInfo) {
        BrowserInfoDialog(
            title = "Website information",
            rows = listOf(
                "Website" to pageTitle.ifBlank {
                    currentHost ?: "Browser"
                },
                "Address" to (currentUrl ?: "—"),
                "Host" to (currentHost ?: "—"),
                "Connection" to if (
                    currentUrl?.startsWith("https://") == true
                ) {
                    "Encrypted (HTTPS)"
                } else {
                    "Not encrypted (HTTP)"
                },
                "Session isolation" to if (ProfileManager.isSupported) {
                    "Isolated Browser profile, separate from accounts"
                } else {
                    "Shared profile (WebView too old)"
                },
                "JavaScript" to if (settings.javaScriptEnabled) {
                    "On"
                } else {
                    "Off"
                },
                "Desktop site" to if (desktopMode) "On" else "Off",
                "User agent" to UserAgents.labelFor(
                    settings.userAgentPreset, browserUaOverride
                ),
                "Third-party cookies" to if (
                    settings.thirdPartyCookies
                ) {
                    "Allowed"
                } else {
                    "Blocked"
                },
                "Proxy (all spaces)" to when (
                    ProxyCoreController.state.value
                ) {
                    ProxyCoreController.State.ON -> "On"
                    ProxyCoreController.State.STARTING -> "Starting…"
                    else -> "Off"
                }
            ),
            onDismiss = { showSiteInfo = false }
        )
    }

    if (showClearConfirm) {
        ConfirmationDialog(
            title = "Clear browser data?",
            message = "Cookies, storage, cache and history for the " +
                "Browser profile will be deleted and you will be " +
                "logged out of sites opened in the Browser. Account " +
                "workspaces are not affected.",
            confirmLabel = "Clear data",
            destructive = true,
            onConfirm = {
                showClearConfirm = false
                ProfileManager.clearProfileData(BROWSER_PROFILE_ID)
                webView?.clearCache(true)
                webView?.clearHistory()
                Toast.makeText(
                    context, "Browser data cleared", Toast.LENGTH_SHORT
                ).show()
            },
            onDismiss = { showClearConfirm = false }
        )
    }

    if (showUserAgentPicker) {
        val host = currentHost
        // Explicit picker choice re-pins the session UA and
        // reloads. Navigating to another host never does this,
        // even if that host has a saved override: the override
        // applies when the user picks it here (or in a fresh
        // session), not mid-session.
        fun applyPickedUa(
            ua: String, override: SiteUserAgent?,
            globalPreset: String = settings.userAgentPreset,
            globalCustom: String = settings.userAgentCustom
        ) {
            desktopMode = false
            webView?.let { view ->
                // Identity recorded so a later Settings change is
                // followed by configure(); an identity-less
                // explicit pin stayed on the old preset forever.
                WebViewSetup.applyUserAgent(
                    view, ua,
                    UserAgents.identityFor(
                        globalPreset, globalCustom, false, override
                    )
                )
                view.reload()
            }
            showUserAgentPicker = false
        }
        fun uaFor(override: SiteUserAgent?): String =
            UserAgents.resolve(
                globalPreset = settings.userAgentPreset,
                globalCustom = settings.userAgentCustom,
                desktopMode = false,
                siteOverride = override
            )
        UserAgentSheet(
            title = if (host != null) {
                "User agent for $host"
            } else {
                "User agent (global)"
            },
            selectedPreset = browserUaOverride?.preset
                ?: if (host == null) {
                    UserAgentPreset.fromName(settings.userAgentPreset)
                } else {
                    null
                },
            customValue = browserUaOverride?.custom
                ?: settings.userAgentCustom,
            includeUseGlobal = host != null,
            globalLabel = UserAgentPreset
                .fromName(settings.userAgentPreset).label,
            onUseGlobal = {
                if (host != null) {
                    viewModel.updateSettings {
                        it.copy(
                            siteUserAgents = encodeBrowserUserAgent(
                                it.siteUserAgents, host, null
                            )
                        )
                    }
                }
                applyPickedUa(uaFor(null), null)
            },
            onSelectPreset = { preset ->
                if (host != null) {
                    viewModel.updateSettings {
                        it.copy(
                            siteUserAgents = encodeBrowserUserAgent(
                                it.siteUserAgents, host,
                                SiteUserAgent(preset)
                            )
                        )
                    }
                    applyPickedUa(
                        uaFor(SiteUserAgent(preset)),
                        SiteUserAgent(preset)
                    )
                } else {
                    viewModel.updateSettings {
                        it.copy(userAgentPreset = preset.name)
                    }
                    applyPickedUa(
                        UserAgents.resolve(
                            globalPreset = preset.name,
                            globalCustom = settings.userAgentCustom,
                            desktopMode = false,
                            siteOverride = null
                        ),
                        null, globalPreset = preset.name
                    )
                }
            },
            onSelectCustom = { custom ->
                val chosen = SiteUserAgent(
                    UserAgentPreset.CUSTOM, custom
                )
                if (host != null) {
                    viewModel.updateSettings {
                        it.copy(
                            siteUserAgents = encodeBrowserUserAgent(
                                it.siteUserAgents, host, chosen
                            )
                        )
                    }
                    applyPickedUa(uaFor(chosen), chosen)
                } else {
                    viewModel.updateSettings {
                        it.copy(
                            userAgentPreset = UserAgentPreset.CUSTOM.name,
                            userAgentCustom = custom
                        )
                    }
                    applyPickedUa(
                        UserAgents.resolve(
                            globalPreset =
                                UserAgentPreset.CUSTOM.name,
                            globalCustom = custom,
                            desktopMode = false,
                            siteOverride = null
                        ),
                        null,
                        globalPreset = UserAgentPreset.CUSTOM.name,
                        globalCustom = custom
                    )
                }
            },
            onDismiss = { showUserAgentPicker = false }
        )
    }

    if (showHistory) {
        val history = webView?.copyBackForwardList()
        ModalBottomSheet(
            onDismissRequest = { showHistory = false },
            sheetState = rememberModalBottomSheetState(),
            containerColor = palette.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
            ) {
                Text(
                    "History",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(12.dp))
                if (history == null || history.size == 0) {
                    Text(
                        "Nothing here yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                } else {
                    LazyColumn {
                        items((0 until history.size).toList().reversed()) { index ->
                            val item = history.getItemAtIndex(index)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val steps = index - history.currentIndex
                                        if (steps != 0) {
                                            webView?.goBackOrForward(steps)
                                        }
                                        showHistory = false
                                    }
                                    .padding(vertical = 10.dp)
                            ) {
                                Text(
                                    item.title ?: item.url ?: "",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (index == history.currentIndex) {
                                        palette.accent
                                    } else {
                                        palette.textPrimary
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    item.url ?: "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }

    permissionRequest?.let { request ->
        val names = request.resources.joinToString(", ") { resource ->
            when (resource) {
                android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                    "camera"
                android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                    "microphone"
                android.webkit.PermissionRequest.RESOURCE_MIDI_SYSEX ->
                    "MIDI devices"
                android.webkit.PermissionRequest
                    .RESOURCE_PROTECTED_MEDIA_ID -> "protected media"
                else -> resource
            }
        }
        AlertDialog(
            onDismissRequest = {
                id.web.shanev.space.browser.PermissionDiagnostics
                    .deny("browser", request, "dismissed")
                permissionRequest = null
            },
            title = { Text("Website permission") },
            text = {
                Text(
                    "${request.origin.host} wants to use: $names. " +
                        "Android will also ask for the system permission."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    permissionRequest = null
                    val mainActivity = context as?
                        id.web.shanev.space.MainActivity
                    val runtime = id.web.shanev.space.browser
                        .PermissionLogic.runtimePermissionsFor(
                            request.resources.toList()
                        )
                    if (mainActivity == null) {
                        // Never grant without the runtime check.
                        id.web.shanev.space.browser
                            .PermissionDiagnostics
                            .deny("browser", request, "no-activity")
                    } else {
                        mainActivity.requestRuntimePermissions(
                            runtime.toTypedArray()
                        ) { results ->
                            resolveBrowserPermission(request, results)
                        }
                    }
                }) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = {
                    id.web.shanev.space.browser.PermissionDiagnostics
                    .deny("browser", request, "dismissed")
                permissionRequest = null
                }) { Text("Deny") }
            }
        )
    }

    geoRequest?.let { (origin, callback) ->
        AlertDialog(
            onDismissRequest = {
                callback.invoke(origin, false, false); geoRequest = null
            },
            title = { Text("Location permission") },
            text = { Text("$origin wants your location.") },
            confirmButton = {
                TextButton(onClick = {
                    geoRequest = null
                    val activity = context as?
                        id.web.shanev.space.MainActivity
                    if (activity == null) {
                        callback.invoke(origin, false, false)
                    } else {
                        activity.requestRuntimePermissions(
                            arrayOf(
                                android.Manifest.permission
                                    .ACCESS_FINE_LOCATION
                            )
                        ) { results ->
                            val granted = results.values.all { it }
                            callback.invoke(origin, granted, false)
                        }
                    }
                }) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = {
                    callback.invoke(origin, false, false)
                    geoRequest = null
                }) { Text("Deny") }
            }
        )
    }

    compatPrompt?.let { (label, result) ->
        AlertDialog(
            onDismissRequest = {
                compatPrompt = null
                result(false)
            },
            title = { Text("Website permission") },
            text = { Text("This site wants to use $label.") },
            confirmButton = {
                TextButton(onClick = {
                    compatPrompt = null
                    result(true)
                }) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = {
                    compatPrompt = null
                    result(false)
                }) { Text("Deny") }
            }
        )
    }

    jsDialog?.let { (kind, message, result) ->
        AlertDialog(
            onDismissRequest = {
                jsDialog = null
                result.cancel()
            },
            title = { Text(currentUrl?.let {
                id.web.shanev.space.domain.UrlValidator.hostOf(it)
            } ?: "Website") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = {
                    jsDialog = null
                    result.confirm()
                }) { Text("OK") }
            },
            dismissButton = if (kind == "confirm") {
                {
                    TextButton(onClick = {
                        jsDialog = null
                        result.cancel()
                    }) { Text("Cancel") }
                }
            } else null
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
                    .background(
                        androidx.compose.ui.graphics.Color.Black
                    )
            ) {
                AndroidView(
                    factory = {
                        (custom.parent as? android.view.ViewGroup)
                            ?.removeView(custom)
                        custom
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    previewUrl?.let { url ->
        LinkPreviewSheet(
            url = url,
            profileId = BROWSER_PROFILE_ID,
            devToolsKey = devToolsKey,
            settings = settings,
            desktopMode = desktopMode,
            initialView = popupView,
            onExpand = { fullUrl ->
                previewUrl = null
                popupView = null
                webView?.loadUrl(fullUrl)
            },
            onDismiss = {
                previewUrl = null
                popupView = null
            }
        )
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
                "Session" to "Browser profile (separate from accounts)",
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
}

@Composable
private fun GlassCircleButton(
    iconRes: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalShanevPalette.current
    Box(
        modifier = Modifier
            .size(48.dp)
            .shadow(12.dp, androidx.compose.foundation.shape.CircleShape)
            .liquidGlass(
                androidx.compose.foundation.shape.CircleShape,
                palette.surfaceRaised, 0.72f
            )
            .border(
                1.dp, palette.border.copy(alpha = 0.75f),
                androidx.compose.foundation.shape.CircleShape
            )
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        ShanevIcon(
            iconRes, label,
            tint = palette.textPrimary.copy(alpha = if (enabled) 1f else 0.3f),
            size = 20.dp
        )
    }
}

@Composable
private fun SuggestionRow(
    iconRes: Int,
    title: String,
    subtitle: String?,
    onClick: () -> Unit
) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ShanevIcon(iconRes, null, tint = palette.textSecondary, size = 18.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun BrowserMenuRow(
    iconRes: Int,
    label: String,
    trailing: String? = null,
    destructive: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val palette = LocalShanevPalette.current
    val alpha = if (enabled) 1f else 0.35f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ShanevIcon(
            iconRes, null,
            tint = (if (destructive) palette.danger else palette.accent)
                .copy(alpha = alpha),
            size = 20.dp
        )
        Spacer(Modifier.width(14.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = (if (destructive) palette.danger
                else palette.textPrimary).copy(alpha = alpha),
            modifier = Modifier.weight(1f)
        )
        if (trailing != null) {
            Text(
                trailing,
                style = MaterialTheme.typography.labelMedium,
                color = palette.accent.copy(alpha = alpha)
            )
        }
    }
}

@Composable
private fun BrowserInfoDialog(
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
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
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
