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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import id.web.shanev.space.R
import id.web.shanev.space.browser.ConsoleEntry
import id.web.shanev.space.browser.DevToolsBridge
import id.web.shanev.space.browser.DevToolsStore
import id.web.shanev.space.browser.ErudaInjector
import id.web.shanev.space.browser.WebViewSetup
import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.domain.UrlResult
import id.web.shanev.space.domain.UrlValidator
import id.web.shanev.space.ui.SpaceViewModel
import id.web.shanev.space.ui.components.DevToolsSheet
import id.web.shanev.space.ui.components.IconCircleButton
import id.web.shanev.space.ui.components.LinkPreviewSheet
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.components.WebsiteAvatar
import id.web.shanev.space.ui.theme.LocalShanevPalette
import java.net.URLEncoder

/** Dedicated profile for browser mode, separate from every account. */
const val BROWSER_PROFILE_ID = "shanev_browser_main"

/** Keeps the browser WebView alive across tab switches. */
private object BrowserHolder {
    var webView: WebView? = null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    viewModel: SpaceViewModel,
    initialUrl: String?,
    onInitialUrlConsumed: () -> Unit,
    onAddAsWebsite: (String, String) -> Unit
) {
    val palette = LocalShanevPalette.current
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val websites by viewModel.websites.collectAsState()

    var webView by remember { mutableStateOf<WebView?>(null) }
    var address by remember { mutableStateOf("") }
    var editingAddress by remember { mutableStateOf(false) }
    var currentUrl by remember { mutableStateOf<String?>(null) }
    var pageTitle by remember { mutableStateOf("") }
    var progress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var desktopMode by remember { mutableStateOf(settings.desktopSiteByDefault) }
    var showMore by remember { mutableStateOf(false) }
    var showDevTools by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var previewUrl by remember { mutableStateOf<String?>(null) }
    var browserFileCallback by remember {
        mutableStateOf<android.webkit.ValueCallback<Array<android.net.Uri>>?>(null)
    }
    val devToolsKey = "browser"
    val consoleEntries = DevToolsStore.console(devToolsKey)
    val networkEntries = DevToolsStore.network(devToolsKey)
    val latestSettings by rememberUpdatedState(settings)

    fun refreshNav(view: WebView) {
        canGoBack = view.canGoBack()
        canGoForward = view.canGoForward()
        if (!editingAddress) address = view.url ?: ""
    }

    fun navigate(raw: String) {
        val input = raw.trim()
        if (input.isEmpty()) return
        val target = when (val result = UrlValidator.normalize(input)) {
            is UrlResult.Valid -> result.url
            is UrlResult.Invalid ->
                "https://www.google.com/search?q=" +
                    URLEncoder.encode(input, "UTF-8")
        }
        editingAddress = false
        webView?.loadUrl(target)
    }

    LaunchedEffect(initialUrl) {
        if (initialUrl != null) {
            webView?.loadUrl(initialUrl)
            onInitialUrlConsumed()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webView?.let { BrowserHolder.webView = it }
        }
    }

    BackHandler(enabled = canGoBack) {
        webView?.goBack()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .imePadding()
    ) {
        // Address bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.surface)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ShanevIcon(
                    if (currentUrl?.startsWith("https://") == true) {
                        R.drawable.ic_lock
                    } else {
                        R.drawable.ic_globe
                    },
                    null,
                    tint = if (currentUrl?.startsWith("https://") == true) {
                        palette.success
                    } else {
                        palette.textSecondary
                    },
                    size = 16.dp
                )
                Spacer(Modifier.width(10.dp))
                BasicTextField(
                    value = address,
                    onValueChange = {
                        address = it
                        editingAddress = true
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = palette.textPrimary
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go
                    ),
                    keyboardActions = KeyboardActions(
                        onGo = { navigate(address) }
                    ),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (address.isEmpty()) {
                            Text(
                                "Search or enter address",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                        }
                        inner()
                    }
                )
                if (address.isNotEmpty()) {
                    ShanevIcon(
                        R.drawable.ic_x, "Clear",
                        tint = palette.textSecondary, size = 16.dp,
                        modifier = Modifier.clickable {
                            address = ""
                            editingAddress = true
                        }
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            IconCircleButton(
                resId = R.drawable.ic_ellipsis,
                contentDescription = "Browser options",
                onClick = { showMore = true }
            )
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

        Box(modifier = Modifier.weight(1f)) {
            AndroidView(
                factory = { ctx ->
                    val view = BrowserHolder.webView?.also { held ->
                        (held.parent as? android.view.ViewGroup)?.removeView(held)
                    } ?: WebView(ctx).also { fresh ->
                        ProfileManager.attach(fresh, BROWSER_PROFILE_ID)
                    }
                    WebViewSetup.configure(
                        view, settings, desktopMode, BROWSER_PROFILE_ID
                    )
                    view.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest
                        ): Boolean {
                            val scheme = request.url.scheme?.lowercase()
                            return if (scheme == "http" || scheme == "https") {
                                false
                            } else {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, request.url)
                                    )
                                }
                                true
                            }
                        }

                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest
                        ): android.webkit.WebResourceResponse? {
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
                            DevToolsStore.completeRequest(
                                devToolsKey,
                                request.url.toString(),
                                errorResponse.statusCode,
                                null, null, null
                            )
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
                            currentUrl = url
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
                            ErudaInjector.injectIfEnabled(
                                view, latestSettings.erudaEnabled
                            )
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

                        override fun onCreateWindow(
                            view: WebView,
                            isDialog: Boolean,
                            isUserGesture: Boolean,
                            resultMsg: Message
                        ): Boolean {
                            val temp = WebView(context)
                            ProfileManager.attach(temp, BROWSER_PROFILE_ID)
                            temp.webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest
                                ): Boolean {
                                    previewUrl = request.url.toString()
                                    temp.destroy()
                                    return true
                                }

                                override fun onPageStarted(
                                    view: WebView,
                                    url: String?,
                                    favicon: android.graphics.Bitmap?
                                ) {
                                    if (url != null && url != "about:blank") {
                                        previewUrl = url
                                        temp.destroy()
                                    }
                                }
                            }
                            val transport =
                                resultMsg.obj as WebView.WebViewTransport
                            transport.webView = temp
                            resultMsg.sendToTarget()
                            return true
                        }
                    }
                    view.removeJavascriptInterface(DevToolsBridge.BRIDGE_NAME)
                    view.addJavascriptInterface(
                        DevToolsBridge(devToolsKey), DevToolsBridge.BRIDGE_NAME
                    )
                    view.removeJavascriptInterface(
                        id.web.shanev.space.browser.BlobDownload.BRIDGE_NAME
                    )
                    view.addJavascriptInterface(
                        id.web.shanev.space.browser.BlobDownloadBridge(context),
                        id.web.shanev.space.browser.BlobDownload.BRIDGE_NAME
                    )
                    view.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                        when {
                            url.startsWith("blob:") || url.startsWith("data:") -> {
                                android.widget.Toast.makeText(
                                    context, "Saving to Downloads…",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                id.web.shanev.space.browser.BlobDownload.start(
                                    view, url, contentDisposition, mimeType
                                )
                            }
                            url.startsWith("http://") || url.startsWith("https://") -> {
                                runCatching {
                                    val fileName = android.webkit.URLUtil.guessFileName(
                                        url, contentDisposition, mimeType
                                    )
                                    val request = android.app.DownloadManager.Request(
                                        android.net.Uri.parse(url)
                                    ).apply {
                                        setTitle(fileName)
                                        setNotificationVisibility(
                                            android.app.DownloadManager.Request
                                                .VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                                        )
                                        setDestinationInExternalPublicDir(
                                            android.os.Environment.DIRECTORY_DOWNLOADS,
                                            fileName
                                        )
                                        userAgent?.let { addRequestHeader("User-Agent", it) }
                                        mimeType?.let { setMimeType(it) }
                                    }
                                    context.getSystemService(
                                        android.app.DownloadManager::class.java
                                    ).enqueue(request)
                                    android.widget.Toast.makeText(
                                        context, "Downloading $fileName",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }.onFailure {
                                    android.widget.Toast.makeText(
                                        context, "Could not start the download.",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                            else -> android.widget.Toast.makeText(
                                context, "Unsupported download link.",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }

                    webView = view
                    currentUrl = view.url
                    if (view.url == null) {
                        initialUrl?.let { view.loadUrl(it) }
                    }
                    refreshNav(view)
                    view
                },
                update = { view ->
                    if (webView !== view) webView = view
                },
                modifier = Modifier.fillMaxSize()
            )

            if (currentUrl == null) {
                // Browser start page with workspace shortcuts.
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.background)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                ) {
                    Text(
                        "Browser",
                        style = MaterialTheme.typography.headlineMedium,
                        color = palette.textPrimary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "A regular browser with its own session, separate " +
                            "from your account workspaces. Links that open " +
                            "new windows appear as a preview panel.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    if (websites.isNotEmpty()) {
                        Spacer(Modifier.height(20.dp))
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
                }
            }
        }

        // Browser toolbar (above the app bottom navigation)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surface)
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .padding(bottom = 74.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BrowserToolButton(R.drawable.ic_arrow_left, "Back", canGoBack) {
                webView?.goBack()
            }
            BrowserToolButton(R.drawable.ic_arrow_right, "Forward", canGoForward) {
                webView?.goForward()
            }
            BrowserToolButton(R.drawable.ic_rotate_cw, "Reload", currentUrl != null) {
                webView?.reload()
            }
            BrowserToolButton(R.drawable.ic_house, "Browser home", true) {
                webView?.loadUrl("about:blank")
                currentUrl = null
                address = ""
                pageTitle = ""
            }
            BrowserToolButton(R.drawable.ic_history, "History", true) {
                showHistory = true
            }
            BrowserToolButton(R.drawable.ic_terminal, "Developer tools", true) {
                showDevTools = true
            }
        }
    }

    if (showMore) {
        ModalBottomSheet(
            onDismissRequest = { showMore = false },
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
                    pageTitle.ifBlank { "Browser" },
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    currentUrl ?: "No page open",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(12.dp))
                BrowserMenuRow(R.drawable.ic_plus, "Add as website") {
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
                BrowserMenuRow(
                    if (desktopMode) R.drawable.ic_smartphone else R.drawable.ic_monitor,
                    if (desktopMode) "Mobile site" else "Desktop site"
                ) {
                    desktopMode = !desktopMode
                    webView?.let { view ->
                        view.settings.userAgentString = if (desktopMode) {
                            WebViewSetup.DESKTOP_UA
                        } else {
                            WebViewSetup.chromeLikeUserAgent(context)
                        }
                        view.reload()
                    }
                    showMore = false
                }
                BrowserMenuRow(R.drawable.ic_terminal, "Developer tools") {
                    showMore = false
                    showDevTools = true
                }
                BrowserMenuRow(R.drawable.ic_copy, "Copy URL") {
                    val clipboard =
                        context.getSystemService(ClipboardManager::class.java)
                    clipboard.setPrimaryClip(
                        ClipData.newPlainText("URL", currentUrl ?: "")
                    )
                    Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                    showMore = false
                }
                BrowserMenuRow(R.drawable.ic_share_2, "Share URL") {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, currentUrl ?: "")
                    }
                    context.startActivity(Intent.createChooser(intent, "Share URL"))
                    showMore = false
                }
                BrowserMenuRow(R.drawable.ic_external_link, "Open in external browser") {
                    currentUrl?.let { url ->
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            )
                        }
                    }
                    showMore = false
                }
                BrowserMenuRow(R.drawable.ic_trash_2, "Clear browser data") {
                    ProfileManager.clearProfileData(BROWSER_PROFILE_ID)
                    webView?.clearCache(true)
                    webView?.clearHistory()
                    Toast.makeText(
                        context, "Browser data cleared", Toast.LENGTH_SHORT
                    ).show()
                    showMore = false
                }
                Spacer(Modifier.height(14.dp))
            }
        }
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

    previewUrl?.let { url ->
        LinkPreviewSheet(
            url = url,
            profileId = BROWSER_PROFILE_ID,
            devToolsKey = devToolsKey,
            settings = settings,
            desktopMode = desktopMode,
            onExpand = { fullUrl ->
                previewUrl = null
                webView?.loadUrl(fullUrl)
            },
            onDismiss = { previewUrl = null }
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
private fun androidx.compose.foundation.layout.RowScope.BrowserToolButton(
    iconRes: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalShanevPalette.current
    Box(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        ShanevIcon(
            iconRes, label,
            tint = palette.textPrimary.copy(alpha = if (enabled) 1f else 0.3f),
            size = 21.dp
        )
    }
}

@Composable
private fun BrowserMenuRow(iconRes: Int, label: String, onClick: () -> Unit) {
    val palette = LocalShanevPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ShanevIcon(iconRes, null, tint = palette.textPrimary, size = 20.dp)
        Spacer(Modifier.width(14.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textPrimary
        )
    }
}
