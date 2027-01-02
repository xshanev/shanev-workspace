package id.web.shanev.space.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import id.web.shanev.space.R
import id.web.shanev.space.browser.CaptchaHosts
import id.web.shanev.space.browser.ConsoleEntry
import id.web.shanev.space.browser.DevToolsBridge
import id.web.shanev.space.browser.DevToolsStore
import id.web.shanev.space.browser.NetworkEntry
import id.web.shanev.space.browser.PageErrorInfo
import id.web.shanev.space.browser.PageErrors
import id.web.shanev.space.browser.NetworkExport
import id.web.shanev.space.browser.WebDiagnostic
import id.web.shanev.space.browser.WebNavigation
import id.web.shanev.space.browser.WebViewSetup
import id.web.shanev.space.util.AppLog
import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.data.preferences.AppSettings
import id.web.shanev.space.domain.UrlValidator
import id.web.shanev.space.ui.theme.LocalShanevPalette

/**
 * Link preview panel: a page opened from a link appears as a bottom-sheet
 * window (like a browser preview) instead of replacing the current page.
 * It runs in the same account profile, so the session applies. The expand
 * action promotes it to a full page in the main viewer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkPreviewSheet(
    url: String,
    profileId: String?,
    devToolsKey: String = "preview",
    settings: AppSettings,
    desktopMode: Boolean,
    websiteId: Long? = null,
    /** Live popup WebView from window.open; loaded by its opener. */
    initialView: WebView? = null,
    onExpand: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalShanevPalette.current
    val context = LocalContext.current
    var title by remember(url) { mutableStateOf("") }
    var currentUrl by remember(url) { mutableStateOf(url) }
    var progress by remember(url) { mutableIntStateOf(0) }
    var previewView by remember { mutableStateOf<WebView?>(null) }
    var pageError by remember(url) { mutableStateOf<PageErrorInfo?>(null) }
    var compatPrompt by remember {
        mutableStateOf<Pair<String, (Boolean) -> Unit>?>(null)
    }
    var permissionRequest by remember {
        mutableStateOf<android.webkit.PermissionRequest?>(null)
    }
    val cancelledPermissionRequests = remember {
        java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<android.webkit.PermissionRequest, Boolean>()
        )
    }
    var geoRequest by remember {
        mutableStateOf<Pair<String,
            android.webkit.GeolocationPermissions.Callback>?>(null)
    }

    // Permission-request notification: shown while the dialog is up,
    // cancelled the moment it resolves (allow/deny/dismiss/cancel/
    // teardown) so it never piles up in the shade. 60s timeout in
    // NotificationPoster covers a dialog left open.
    DisposableEffect(permissionRequest, geoRequest) {
        val perm = permissionRequest
        val geo = geoRequest
        val key = when {
            perm != null -> "preview:" +
                System.identityHashCode(perm)
            geo != null -> "preview-geo:" +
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
    var jsDialog by remember {
        mutableStateOf<Triple<String, String,
            android.webkit.JsResult>?>(null)
    }
    var customView by remember {
        mutableStateOf<Pair<android.view.View,
            WebChromeClient.CustomViewCallback>?>(null)
    }

    DisposableEffect(url) {
        onDispose {
            // Settle pending permission/geo/js callbacks before
            // destroying the WebView; granting into a dead frame is
            // a native-crash path.
            permissionRequest?.let {
                id.web.shanev.space.browser.PermissionDiagnostics
                    .deny("preview", it, "teardown")
            }
            permissionRequest = null
            geoRequest?.let { (origin, callback) ->
                runCatching { callback.invoke(origin, false, false) }
            }
            geoRequest = null
            jsDialog?.let { (_, _, result) ->
                runCatching { result.cancel() }
            }
            jsDialog = null
            previewView?.let { view ->
                (view.parent as? android.view.ViewGroup)?.removeView(view)
                view.stopLoading()
                view.webChromeClient = null
                view.webViewClient = WebViewClient()
                view.destroy()
            }
            previewView = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        containerColor = palette.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        title.ifBlank { UrlValidator.hostOf(currentUrl) ?: "Preview" },
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        currentUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconCircleButton(
                    resId = R.drawable.ic_maximize_2,
                    contentDescription = "Open full page",
                    onClick = { onExpand(currentUrl) }
                )
                Spacer(Modifier.width(8.dp))
                IconCircleButton(
                    resId = R.drawable.ic_external_link,
                    contentDescription = "Open in external browser",
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl))
                            )
                        }
                    }
                )
                Spacer(Modifier.width(8.dp))
                IconCircleButton(
                    resId = R.drawable.ic_x,
                    contentDescription = "Close preview",
                    onClick = onDismiss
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

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.background)
            ) {
                AndroidView(
                    factory = { ctx ->
                        val view = initialView?.also { popup ->
                            (popup.parent as? android.view.ViewGroup)
                                ?.removeView(popup)
                        } ?: WebView(ctx).also { fresh ->
                            if (profileId != null) {
                                ProfileManager.attach(fresh, profileId)
                            }
                        }
                        WebViewSetup.configure(view, settings, desktopMode, profileId, websiteId)
                        DevToolsBridge.install(view, devToolsKey)
                        id.web.shanev.space.browser.WebCompat.install(
                            view, context,
                            id.web.shanev.space.browser
                                .WebCompatCallbacks(
                                    onSensorRequest = { result ->
                                        compatPrompt =
                                            "motion sensors" to result
                                    },
                                    onClipboardReadRequest = { result ->
                                        compatPrompt =
                                            "read your clipboard" to
                                                result
                                    },
                                    onFullscreenRequest = { enter ->
                                        if (enter) onExpand(currentUrl)
                                    },
                                    onMicrophoneRequest = { result ->
                                        val activity = context as?
                                            id.web.shanev.space
                                                .MainActivity
                                        if (activity == null) {
                                            result(false)
                                        } else {
                                            activity
                                                .requestRuntimePermissions(
                                                    arrayOf(
                                                        android.Manifest
                                                            .permission
                                                            .RECORD_AUDIO
                                                    )
                                                ) { results ->
                                                    result(
                                                        results.values
                                                            .all { it }
                                                    )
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
                                                "Preview",
                                                "",
                                                settings
                                            )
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
                            profileIdProvider = { profileId },
                            sourceLabel = "Preview",
                            askBeforeDownload = { settings.askBeforeDownload },
                            destination = {
                                id.web.shanev.space.browser
                                    .FileDownloads.DestinationConfig(
                                        settings.downloadDestinationMode,
                                        settings.downloadFolderUri,
                                        settings.downloadFolderLabel
                                    )
                            }
                        )
                        view.webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView,
                                request: WebResourceRequest
                            ): android.webkit.WebResourceResponse? {
                                WebViewSetup.onCaptchaSeen(
                                    view, request.url.toString(),
                                    profileId
                                )
                                DevToolsStore.addRequest(
                                    devToolsKey,
                                    request.method ?: "GET",
                                    request.url.toString(),
                                    request.isForMainFrame,
                                    requestHeaders = buildMap {
                                        putAll(request.requestHeaders ?: emptyMap())
                                        // See WebsiteViewer: getCookie blocks
                                        // the network thread; main-frame and
                                        // non-GET requests only.
                                        val cookie = if (request.isForMainFrame ||
                                            (request.method ?: "GET") != "GET"
                                        ) {
                                            runCatching {
                                                profileId?.let {
                                                    ProfileManager.cookieManagerFor(it)
                                                        .getCookie(request.url.toString())
                                                }
                                            }.getOrNull()
                                        } else null
                                        if (!cookie.isNullOrBlank()) {
                                            put("Cookie", cookie)
                                        }
                                    }
                                )
                                return null
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest
                            ): Boolean {
                                if (request.isForMainFrame) {
                                    WebViewSetup
                                        .prepareForNavigation(
                                            view,
                                            request.url.toString()
                                        )
                                }
                                WebViewSetup.onCaptchaSeen(
                                    view, request.url.toString(),
                                    profileId
                                )
                                return WebNavigation.handleScheme(
                                    context, view, request.url,
                                    request.isForMainFrame,
                                    request.hasGesture(),
                                    request.isRedirect
                                )
                            }

                            override fun onPageStarted(
                                view: WebView,
                                url: String?,
                                favicon: android.graphics.Bitmap?
                            ) {
                                WebViewSetup.onCaptchaSeen(
                                    view, url, profileId
                                )
                                if (url != null) currentUrl = url
                                pageError = null
                            }

                            override fun onReceivedHttpError(
                                view: WebView,
                                request: WebResourceRequest,
                                errorResponse:
                                    android.webkit.WebResourceResponse
                            ) {
                            WebViewSetup.onCaptchaFailure(
                                view, request.url.toString(),
                                CaptchaHosts.classifyHttp(
                                    request.url.toString(),
                                    request.isForMainFrame,
                                    errorResponse.statusCode
                                ),
                                "http-" + errorResponse.statusCode,
                                profileId
                            )
                                DevToolsStore.completeRequest(
                                    devToolsKey,
                                    request.url.toString(),
                                    errorResponse.statusCode,
                                    null, null, null
                                )
                                if (PageErrors.shouldShow(
                                        request.isForMainFrame
                                    ) && errorResponse.statusCode >= 400
                                ) {
                                    pageError = PageErrors.http(
                                        request.url.toString(),
                                        errorResponse.statusCode,
                                        errorResponse.reasonPhrase
                                    )
                                    progress = 100
                                }
                            }

                            override fun onPageFinished(
                                view: WebView,
                                url: String?
                            ) {
                                if (url != null && url != "about:blank") {
                                    currentUrl = url
                                }
                                WebViewSetup.flushCookies(profileId)
                                DevToolsBridge.inject(view)
                                id.web.shanev.space.browser.WebCompat
                                    .inject(view)
                                id.web.shanev.space.browser.FileDownloads
                                    .inject(view)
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
                                profileId
                            )
                                if (PageErrors.shouldShow(
                                        request.isForMainFrame
                                    )
                                ) {
                                    progress = 100
                                    pageError = PageErrors.network(
                                        request.url.toString(),
                                        error.errorCode,
                                        error.description?.toString()
                                    )
                                    AppLog.log(
                                        "preview",
                                        "main-frame error " +
                                            "${error.errorCode} " +
                                            "${request.url.host}"
                                    )
                                }
                            }

                            override fun onReceivedSslError(
                                view: WebView,
                                handler: android.webkit.SslErrorHandler,
                                error: android.net.http.SslError
                            ) {
                                handler.cancel()
                                progress = 100
                                pageError = PageErrors.ssl(
                                    error.url, error.primaryError
                                )
                            }

                            override fun onSafeBrowsingHit(
                                view: WebView,
                                request: WebResourceRequest,
                                threatType: Int,
                                callback:
                                    android.webkit.SafeBrowsingResponse
                            ) {
                                callback.backToSafety(true)
                                pageError = PageErrors.safeBrowsing(
                                    request.url.toString(), threatType
                                )
                            }

                            override fun onRenderProcessGone(
                                view: WebView,
                                detail:
                                    android.webkit.RenderProcessGoneDetail
                            ): Boolean {
                                // Returning false kills the whole app.
                                AppLog.log(
                                    "preview",
                                    "renderer gone " +
                                        "crash=${detail.didCrash()}"
                                )
                                permissionRequest?.let {
                                    id.web.shanev.space.browser
                                        .PermissionDiagnostics
                                        .deny(
                                            "preview", it,
                                            "renderer-gone"
                                        )
                                }
                                permissionRequest = null
                                Toast.makeText(
                                    context,
                                    "Preview page crashed and was closed.",
                                    Toast.LENGTH_SHORT
                                ).show()
                                onDismiss()
                                return true
                            }
                        }
                        view.webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(
                                view: WebView,
                                newProgress: Int
                            ) {
                                progress = newProgress
                                if (newProgress == 100) {
                                    id.web.shanev.space.browser.ErudaInjector
                                        .injectIfEnabled(view, settings.erudaEnabled)
                                    view.evaluateJavascript(
                                        DevToolsStore.RESOURCE_TIMING_SCRIPT, null
                                    )
                                }
                            }

                            override fun onReceivedTitle(
                                view: WebView,
                                pageTitle: String?
                            ) {
                                title = pageTitle ?: ""
                            }

                            override fun onShowFileChooser(
                                webView: WebView,
                                filePathCallback:
                                    android.webkit.ValueCallback<
                                        Array<Uri>>,
                                fileChooserParams: FileChooserParams
                            ): Boolean {
                                id.web.shanev.space.browser
                                    .FileChooserController
                                    .begin(filePathCallback)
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
                                            FileChooserParams
                                                .MODE_OPEN_MULTIPLE
                                    )
                                }
                                return runCatching {
                                    val launched = (context as?
                                        id.web.shanev.space.MainActivity)
                                        ?.launchFilePicker(intent) ?: false
                                    if (!launched) error("picker unavailable")
                                    true
                                }.getOrElse {
                                    id.web.shanev.space.browser
                                        .FileChooserController.complete(null)
                                    false
                                }
                            }

                            override fun onPermissionRequest(
                                request:
                                    android.webkit.PermissionRequest
                            ) {
                                // Ask, like the full surfaces; never
                                // grant camera/mic silently. Deny a
                                // still-open earlier request instead of
                                // orphaning it unresolved.
                                id.web.shanev.space.browser
                                    .PermissionDiagnostics
                                    .requested("preview", request)
                                permissionRequest?.let {
                                    id.web.shanev.space.browser
                                        .PermissionDiagnostics
                                        .deny("preview", it, "superseded")
                                }
                                permissionRequest = request
                            }

                            override fun onPermissionRequestCanceled(
                                request:
                                    android.webkit.PermissionRequest
                            ) {
                                id.web.shanev.space.browser.PermissionDiagnostics
                                    .cancelled("preview", request)
                                cancelledPermissionRequests.add(request)
                                if (permissionRequest == request) {
                                    permissionRequest = null
                                }
                            }

                            override fun onGeolocationPermissionsShowPrompt(
                                origin: String,
                                callback: android.webkit
                                    .GeolocationPermissions.Callback
                            ) {
                                geoRequest?.let { (o, cb) -> cb.invoke(o, false, false) }
                            geoRequest = origin to callback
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

                            override fun onCreateWindow(
                                view: WebView,
                                isDialog: Boolean,
                                isUserGesture: Boolean,
                                resultMsg: android.os.Message
                            ): Boolean {
                                // Nested popup loads in this preview
                                // instead of being dropped.
                                val temp = WebView(context)
                                if (profileId != null) {
                                    ProfileManager.attach(temp, profileId)
                                }
                                WebViewSetup.configure(
                                    temp, settings, desktopMode,
                                    profileId, websiteId
                                )
                                WebViewSetup.inheritUserAgent(view, temp)
                                temp.webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView,
                                        request: WebResourceRequest
                                    ): Boolean {
                                        currentUrl =
                                            request.url.toString()
                                        // Blob/data popup is preview
                                        // by default: route through
                                        // the shared intent gate
                                        // (logs decision, records
                                        // preview so the listener
                                        // cannot auto-download)
                                        // instead of loadUrl bypass.
                                        val target = previewView
                                        val handled = if (target != null) {
                                            WebNavigation.handleScheme(
                                                context, target,
                                                request.url,
                                                request.isForMainFrame,
                                                request.hasGesture(),
                                                request.isRedirect
                                            )
                                        } else false
                                        if (!handled) {
                                            previewView?.loadUrl(
                                                currentUrl
                                            )
                                        }
                                        temp.destroy()
                                        return true
                                    }

                                    override fun onPageStarted(
                                        view: WebView,
                                        url: String?,
                                        favicon: android.graphics.Bitmap?
                                    ) {
                                        if (url != null &&
                                            url != "about:blank"
                                        ) {
                                            currentUrl = url
                                            val target = previewView
                                            val handled =
                                                if (target != null) {
                                                    WebNavigation
                                                        .handleScheme(
                                                            context,
                                                            target,
                                                            android.net.Uri
                                                                .parse(url),
                                                            true, false,
                                                            false
                                                        )
                                                } else false
                                            if (!handled) {
                                                previewView?.loadUrl(url)
                                            }
                                            temp.destroy()
                                        }
                                    }
                                }
                                val transport = resultMsg.obj as
                                    WebView.WebViewTransport
                                transport.webView = temp
                                resultMsg.sendToTarget()
                                return true
                            }

                            override fun onCloseWindow(window: WebView) {
                                if (window === view) onDismiss()
                            }
                        }
                        previewView = view
                        // A popup view is already loading from its
                        // opener; only fresh previews load here.
                        if (initialView == null) view.loadUrl(url)
                        view
                    },
                    modifier = Modifier.fillMaxSize()
                )
                pageError?.let { error ->
                    PageErrorView(
                        error = error,
                        onRetry = {
                            pageError = null
                            previewView?.reload()
                        },
                        onBack = onDismiss,
                        onDismiss = { pageError = null }
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { onExpand(currentUrl) }) {
                    ShanevIcon(
                        R.drawable.ic_maximize_2, null,
                        tint = palette.accent, size = 16.dp
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Full page", color = palette.accent)
                }
                TextButton(onClick = {
                    val clipboard =
                        context.getSystemService(ClipboardManager::class.java)
                    clipboard.setPrimaryClip(ClipData.newPlainText("URL", currentUrl))
                    Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                }) {
                    Text("Copy URL", color = palette.textSecondary)
                }
                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, currentUrl)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share URL"))
                }) {
                    Text("Share", color = palette.textSecondary)
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { previewView?.reload() }) {
                    Text("Reload", color = palette.textSecondary)
                }
            }
        }
    }

    compatPrompt?.let { (label, result) ->
        androidx.compose.material3.AlertDialog(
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
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                id.web.shanev.space.browser.PermissionDiagnostics
                    .deny("preview", request, "dismissed")
                permissionRequest = null
            },
            title = { Text("Website permission") },
            text = {
                Text("${request.origin.host} wants to use: $names.")
            },
            confirmButton = {
                TextButton(onClick = {
                    permissionRequest = null
                    val activity = context as?
                        id.web.shanev.space.MainActivity
                    val runtime = id.web.shanev.space.browser
                        .PermissionLogic.runtimePermissionsFor(
                            request.resources.toList()
                        )
                    if (activity == null) {
                        // Never grant without the runtime check.
                        id.web.shanev.space.browser
                            .PermissionDiagnostics
                            .deny("preview", request, "no-activity")
                    } else {
                        activity.requestRuntimePermissions(
                            runtime.toTypedArray()
                        ) { results ->
                            if (!cancelledPermissionRequests
                                    .remove(request)
                            ) {
                                id.web.shanev.space.browser
                                    .PermissionDiagnostics
                                    .runtimeResult(
                                        "preview", request, results
                                    )
                                val grantable = id.web.shanev.space
                                    .browser.PermissionLogic
                                    .grantableResources(
                                        request.resources.toList(),
                                        results.filterValues { it }.keys,
                                        userApproved = true
                                    )
                                id.web.shanev.space.browser
                                    .PermissionDiagnostics
                                    .settle("preview", request, grantable)
                            }
                        }
                    }
                }) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = {
                    id.web.shanev.space.browser
                        .PermissionDiagnostics
                        .deny("preview", request, "user")
                    permissionRequest = null
                }) { Text("Deny") }
            }
        )
    }

    geoRequest?.let { (origin, callback) ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                callback.invoke(origin, false, false)
                geoRequest = null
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

    jsDialog?.let { (kind, message, result) ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                jsDialog = null
                result.cancel()
            },
            title = { Text("Website") },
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
}

/**
 * Developer tools for the current page: console output, a JavaScript
 * evaluator running in the page's own session, page source, and page info.
 * Chrome extensions cannot run inside Android WebView; this panel is the
 * practical equivalent for inspecting pages.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevToolsSheet(
    devToolsKey: String,
    webView: () -> WebView?,
    consoleEntries: List<ConsoleEntry>,
    extraInfo: List<Pair<String, String>>,
    networkEntries: List<NetworkEntry> = emptyList(),
    preserveLog: Boolean = true,
    onPreserveLogChange: (Boolean) -> Unit = {},
    onClearConsole: () -> Unit = {},
    onClearNetwork: () -> Unit = {},
    erudaEnabled: Boolean = false,
    onErudaChange: (Boolean) -> Unit = {},
    onDismiss: () -> Unit
) {
    val palette = LocalShanevPalette.current
    var tab by remember { mutableIntStateOf(0) }
    var jsInput by remember { mutableStateOf("") }
    val evalResults = remember { mutableStateListOf<String>() }
    var source by remember { mutableStateOf<String?>(null) }
    var selectedEntry by remember { mutableStateOf<NetworkEntry?>(null) }
    val context = LocalContext.current
    var loadingSource by remember { mutableStateOf(false) }

    // Copies carry real header values (masking is display-only),
    // so warn when the copied text contains credentials.
    fun copyNetwork(
        label: String,
        text: String,
        entry: NetworkEntry? = null
    ) {
        if (text.isEmpty()) return
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(label, text))
        val sensitive = entry != null &&
            NetworkExport.hasSensitiveHeaders(entry) &&
            label != "Copy payload" && label != "Copy response" &&
            label != "Copy URL"
        Toast.makeText(
            context,
            if (sensitive) {
                "$label copied - contains " +
                    NetworkExport.sensitiveHeaderNames(entry!!)
                        .joinToString(", ") +
                    ", treat as credentials"
            } else {
                "$label copied"
            },
            if (sensitive) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
        ).show()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.85f)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ShanevIcon(
                    R.drawable.ic_terminal, null,
                    tint = palette.accent, size = 20.dp
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "Developer tools",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                IconCircleButton(
                    resId = R.drawable.ic_x,
                    contentDescription = "Close devtools",
                    onClick = onDismiss
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surfaceRaised)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Eruda overlay",
                        style = MaterialTheme.typography.bodyLarge,
                        color = palette.textPrimary
                    )
                    Text(
                        "Floating devtools button that stays across " +
                            "page changes",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
                androidx.compose.material3.Switch(
                    checked = erudaEnabled,
                    onCheckedChange = onErudaChange
                )
            }
            Spacer(Modifier.height(10.dp))
            Row {
                listOf("Console", "Network", "Source", "Info").forEachIndexed { index, label ->
                    val selected = tab == index
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (selected) palette.accent
                                else palette.surfaceRaised
                            )
                            .clickable { tab = index }
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) {
                                androidx.compose.ui.graphics.Color.White
                            } else {
                                palette.textSecondary
                            }
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Checkbox(
                    checked = preserveLog,
                    onCheckedChange = onPreserveLogChange
                )
                Text(
                    "Preserve log",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary
                )
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = {
                        if (tab == 1) onClearNetwork() else onClearConsole()
                    }
                ) {
                    Text("Clear", color = palette.textSecondary)
                }
            }
            Spacer(Modifier.height(6.dp))

            when (tab) {
                0 -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            enabled = consoleEntries.isNotEmpty(),
                            onClick = {
                                val text = consoleEntries.joinToString("\n") {
                                    "[${it.level}] ${it.message}" +
                                        if (it.source.isNotBlank()) {
                                            " (${it.source}:${it.line})"
                                        } else {
                                            ""
                                        }
                                }
                                val clipboard = context.getSystemService(
                                    ClipboardManager::class.java
                                )
                                clipboard.setPrimaryClip(
                                    ClipData.newPlainText("Console", text)
                                )
                                Toast.makeText(
                                    context, "Console copied", Toast.LENGTH_SHORT
                                ).show()
                            }
                        ) {
                            Text("Copy console", color = palette.accent)
                        }
                        TextButton(
                            enabled = consoleEntries.isNotEmpty(),
                            onClick = {
                                val text = consoleEntries.joinToString("\n") {
                                    "[${it.level}] ${it.message}" +
                                        if (it.source.isNotBlank()) {
                                            " (${it.source}:${it.line})"
                                        } else {
                                            ""
                                        }
                                }
                                runCatching {
                                    NetworkExport.saveTextToDownloads(
                                        context, "shanev-console.log", text
                                    )
                                }.onSuccess { path ->
                                    Toast.makeText(
                                        context, "Saved to $path",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }.onFailure {
                                    Toast.makeText(
                                        context, "Could not save file",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        ) {
                            Text("Save .log", color = palette.accent)
                        }
                    }
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        if (consoleEntries.isEmpty() && evalResults.isEmpty()) {
                            item {
                                Text(
                                    "No console output yet. Errors and logs " +
                                        "from the page appear here.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary
                                )
                            }
                        }
                        items(consoleEntries) { entry ->
                            Text(
                                "[${entry.level}] ${entry.message}" +
                                    if (entry.source.isNotBlank()) {
                                        "\n  ${entry.source}:${entry.line}"
                                    } else {
                                        ""
                                    },
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = when (entry.level.lowercase()) {
                                    "error" -> palette.danger
                                    "warning" -> palette.accent
                                    else -> palette.textPrimary
                                },
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                        items(evalResults) { result ->
                            Text(
                                result,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = palette.accent,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(vertical = 8.dp)
                    ) {
                        OutlinedTextField(
                            value = jsInput,
                            onValueChange = { jsInput = it },
                            placeholder = { Text("JavaScript, e.g. document.title") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = palette.accent,
                                unfocusedBorderColor = palette.border,
                                focusedTextColor = palette.textPrimary,
                                unfocusedTextColor = palette.textPrimary
                            )
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            enabled = jsInput.isNotBlank(),
                            onClick = {
                                val code = jsInput
                                evalResults.add("> $code")
                                webView()?.evaluateJavascript(code) { result ->
                                    evalResults.add("< ${result ?: "undefined"}")
                                } ?: evalResults.add("< no page open")
                                jsInput = ""
                            }
                        ) {
                            Text("Run", color = palette.accent)
                        }
                    }
                }
                1 -> {
                    var filter by remember { mutableStateOf("") }
                    var typeFilter by remember { mutableStateOf("all") }
                    OutlinedTextField(
                        value = filter,
                        onValueChange = { filter = it },
                        placeholder = { Text("Filter requests") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.accent,
                            unfocusedBorderColor = palette.border,
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary
                        )
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(
                            rememberScrollState()
                        )
                    ) {
                        listOf(
                            "all", "fetch", "xhr", "websocket", "document",
                            "script", "style", "img", "font", "other"
                        ).forEach { type ->
                            val selected = typeFilter == type
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (selected) palette.accent
                                        else palette.surfaceRaised
                                    )
                                    .clickable { typeFilter = type }
                                    .padding(
                                        horizontal = 12.dp, vertical = 6.dp
                                    )
                            ) {
                                Text(
                                    type,
                                    style = MaterialTheme.typography
                                        .labelMedium,
                                    color = if (selected) {
                                        androidx.compose.ui.graphics
                                            .Color.White
                                    } else {
                                        palette.textSecondary
                                    }
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            enabled = networkEntries.isNotEmpty(),
                            onClick = {
                                val clipboard = context.getSystemService(
                                    ClipboardManager::class.java
                                )
                                clipboard.setPrimaryClip(
                                    ClipData.newPlainText(
                                        "cURL",
                                        NetworkExport.allAsCurl(networkEntries)
                                    )
                                )
                                Toast.makeText(
                                    context,
                                    "All requests copied as cURL",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        ) {
                            Text("Copy all as cURL", color = palette.accent)
                        }
                        TextButton(
                            enabled = networkEntries.isNotEmpty(),
                            onClick = {
                                runCatching {
                                    NetworkExport.saveHarToDownloads(
                                        context, networkEntries
                                    )
                                }.onSuccess { path ->
                                    Toast.makeText(
                                        context,
                                        "HAR saved to $path",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }.onFailure {
                                    Toast.makeText(
                                        context,
                                        "Could not save HAR file",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        ) {
                            Text("Export HAR", color = palette.accent)
                        }
                    }
                    val shown = networkEntries.filter { entry ->
                        (typeFilter == "all" ||
                            entry.displayType == typeFilter) &&
                            (filter.isBlank() ||
                                entry.url.contains(filter, true) ||
                                entry.method.contains(filter, true) ||
                                entry.displayType.contains(filter, true) ||
                                (entry.mimeType ?: "")
                                    .contains(filter, true) ||
                                (entry.statusCode?.toString() ?: "")
                                    .contains(filter))
                    }.asReversed()
                    if (shown.isEmpty()) {
                        Text(
                            "No requests captured yet. Requests are kept " +
                                "across page changes while Preserve log is on.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                    }
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(shown, key = { it.id }) { entry ->
                          Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { selectedEntry = entry }
                                    .padding(vertical = 5.dp, horizontal = 6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        entry.method,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = FontFamily.Monospace,
                                        color = palette.accent
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        entry.statusCode?.toString() ?: "…",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = FontFamily.Monospace,
                                        color = when {
                                            (entry.statusCode ?: 0) >= 400 ->
                                                palette.danger
                                            (entry.statusCode ?: 0) >= 300 ->
                                                palette.textSecondary
                                            entry.statusCode != null ->
                                                palette.success
                                            else -> palette.textSecondary
                                        }
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        listOfNotNull(
                                            entry.displayType,
                                            if (entry.fromCache) "cache"
                                            else null,
                                            entry.protocol,
                                            entry.error,
                                            if (entry.frameCount > 0)
                                                "${entry.frameCount} frames"
                                            else null,
                                            entry.durationMs?.let { "${it}ms" },
                                            entry.transferSize?.let {
                                                if (it >= 1024) {
                                                    "${it / 1024} KB"
                                                } else {
                                                    "$it B"
                                                }
                                            },
                                            if (entry.isMainFrame) "document" else null
                                        ).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    entry.url,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = palette.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Box {
                                var rowMenu by remember(entry.id) {
                                    mutableStateOf(false)
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable { rowMenu = true }
                                        .padding(8.dp)
                                ) {
                                    ShanevIcon(
                                        R.drawable.ic_ellipsis,
                                        "Copy options",
                                        tint = palette.textSecondary,
                                        size = 18.dp
                                    )
                                }
                                DropdownMenu(
                                    expanded = rowMenu,
                                    onDismissRequest = { rowMenu = false }
                                ) {
                                    val payload =
                                        NetworkExport.payloadText(entry)
                                    listOf(
                                        "Copy payload" to payload,
                                        "Copy full request" to
                                            NetworkExport
                                                .fullRequest(entry),
                                        "Copy response" to
                                            entry.responseBody
                                                ?.takeIf {
                                                    it.isNotEmpty()
                                                },
                                        "Copy as cURL" to
                                            NetworkExport.asCurl(entry),
                                        "Copy as fetch" to
                                            NetworkExport.asFetch(entry),
                                        "Copy URL" to entry.url
                                    ).forEach { (label, text) ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    if (text == null) {
                                                        "$label (none)"
                                                    } else {
                                                        label
                                                    }
                                                )
                                            },
                                            enabled = text != null,
                                            onClick = {
                                                rowMenu = false
                                                copyNetwork(
                                                    label, text ?: "",
                                                    entry
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                          }
                        }
                    }
                }
                2 -> {
                    if (source == null && !loadingSource) {
                        loadingSource = true
                        webView()?.evaluateJavascript(
                            "document.documentElement.outerHTML.slice(0, 60000)"
                        ) { result ->
                            source = result
                                ?.removeSurrounding("\"")
                                ?.replace("\\u003C", "<")
                                ?.replace("\\n", "\n")
                                ?.replace("\\\"", "\"")
                                ?: "(no source)"
                            loadingSource = false
                        } ?: run {
                            source = "(no page open)"
                            loadingSource = false
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            enabled = source != null,
                            onClick = {
                                val clipboard = context.getSystemService(
                                    ClipboardManager::class.java
                                )
                                clipboard.setPrimaryClip(
                                    ClipData.newPlainText("Source", source ?: "")
                                )
                                Toast.makeText(
                                    context, "Source copied", Toast.LENGTH_SHORT
                                ).show()
                            }
                        ) {
                            Text("Copy source", color = palette.accent)
                        }
                        TextButton(
                            enabled = source != null,
                            onClick = {
                                runCatching {
                                    NetworkExport.saveTextToDownloads(
                                        context, "shanev-page-source.html",
                                        source ?: ""
                                    )
                                }.onSuccess { path ->
                                    Toast.makeText(
                                        context, "Saved to $path",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }.onFailure {
                                    Toast.makeText(
                                        context, "Could not save file",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        ) {
                            Text("Save .html", color = palette.accent)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                    ) {
                        Text(
                            source ?: "Loading source…",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = palette.textPrimary
                        )
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                    ) {
                        val view = webView()
                        val rows = listOf(
                            "URL" to (view?.url ?: "-"),
                            "Title" to (view?.title ?: "-"),
                            "User agent" to (view?.settings?.userAgentString ?: "-"),
                            "JavaScript" to
                                if (view?.settings?.javaScriptEnabled == true) {
                                    "On"
                                } else {
                                    "Off"
                                },
                            "DOM storage" to
                                if (view?.settings?.domStorageEnabled == true) {
                                    "On"
                                } else {
                                    "Off"
                                }
                        ) + extraInfo
                        rows.forEach { (label, value) ->
                            Text(
                                label,
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textSecondary
                            )
                            Text(
                                value,
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textPrimary,
                                modifier = Modifier.padding(bottom = 12.dp)
                            )
                        }
                        val diagnostic by DevToolsStore
                            .diagnosticState(devToolsKey)
                        val liveView = webView()
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "Navigation diagnostics",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary
                        )
                        Spacer(Modifier.height(8.dp))
                        listOf(
                            "Current URL" to diagnostic.currentUrl,
                            "Progress" to "${diagnostic.progress}%",
                            "Last lifecycle" to diagnostic.lastLifecycle,
                            "Last main-frame error" to
                                diagnostic.lastMainFrameError,
                            "WebView attached" to
                                "${liveView?.isAttachedToWindow}",
                            "WebView visibility" to when (liveView?.visibility) {
                                android.view.View.VISIBLE -> "VISIBLE"
                                android.view.View.INVISIBLE -> "INVISIBLE"
                                android.view.View.GONE -> "GONE"
                                else -> "-"
                            },
                            "WebView size" to
                                "${liveView?.width ?: 0} x ${liveView?.height ?: 0}",
                            "Layout params" to
                                "${liveView?.layoutParams?.width} x " +
                                    "${liveView?.layoutParams?.height} " +
                                    "(-1 = MATCH_PARENT)"
                        ).forEach { (label, value) ->
                            Row(modifier = Modifier.padding(vertical = 3.dp)) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                    modifier = Modifier.width(150.dp)
                                )
                                Text(
                                    value,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = palette.textPrimary
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Chrome extensions cannot run inside Android " +
                                "WebView, so they are not supported. The " +
                                "console, source view, and JS evaluator " +
                                "above cover page inspection.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary
                        )
                    }
                }
            }
        }
    }
    selectedEntry?.let { entry ->
        var detailTab by remember(entry.id) { mutableIntStateOf(0) }
        fun masked(name: String, value: String): String =
            if (name.equals("Authorization", true) ||
                name.equals("Cookie", true) ||
                name.equals("Set-Cookie", true) ||
                name.contains("token", true) ||
                name.contains("api-key", true)
            ) {
                // Masked on screen; Copy as cURL/fetch/HAR include the
                // real values like desktop DevTools -- treat as secrets.
                value.take(12) + "… (" + value.length + " chars)"
            } else value
        @Composable
        fun mono(text: String) {
            Text(
                text, style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = palette.textPrimary,
                modifier = Modifier.padding(vertical = 2.dp)
            )
        }
        @Composable
        fun section(title: String) {
            Spacer(Modifier.height(12.dp))
            Text(
                title, style = MaterialTheme.typography.labelLarge,
                color = palette.textSecondary
            )
            Spacer(Modifier.height(4.dp))
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { selectedEntry = null },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "${entry.method} ${entry.statusCode ?: ""} " +
                        entry.displayType,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Column(modifier = Modifier.height(480.dp)) {
                    Row(
                        modifier = Modifier.horizontalScroll(
                            rememberScrollState()
                        )
                    ) {
                        listOf(
                            "Headers", "Payload", "Preview", "Response",
                            "Timing"
                        ).forEachIndexed { index, label ->
                            val selected = detailTab == index
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (selected) palette.accent
                                        else palette.surface
                                    )
                                    .clickable { detailTab = index }
                                    .padding(
                                        horizontal = 12.dp, vertical = 6.dp
                                    )
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography
                                        .labelMedium,
                                    color = if (selected) {
                                        androidx.compose.ui.graphics
                                            .Color.White
                                    } else palette.textSecondary
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                    ) {
                        when (detailTab) {
                            0 -> {
                                mono(entry.url)
                                section("General")
                                mono("Status: ${entry.statusCode ?: "…"} " +
                                    (entry.statusText ?: ""))
                                mono("Type: ${entry.displayType}" +
                                    (entry.mimeType?.let { " · $it" } ?: ""))
                                mono("Protocol: ${entry.protocol ?: "-"}")
                                mono("Cache: " +
                                    if (entry.fromCache) "from cache"
                                    else "network")
                                entry.error?.let { mono("Error: $it") }
                                section("Request headers")
                                if (entry.requestHeaders.isEmpty()) {
                                    mono("(none captured)")
                                }
                                entry.requestHeaders.forEach { (n, v) ->
                                    mono("$n: ${masked(n, v)}")
                                }
                                section("Response headers")
                                if (entry.responseHeaders.isEmpty()) {
                                    mono("(not captured for this type)")
                                }
                                entry.responseHeaders.forEach { (n, v) ->
                                    mono("$n: ${masked(n, v)}")
                                }
                                section("Initiator")
                                mono(entry.initiatorStack
                                    ?: entry.initiatorType ?: "-")
                            }
                            1 -> {
                                val query = entry.url
                                    .substringAfter('?', "")
                                    .substringBefore('#')
                                if (query.isNotBlank()) {
                                    section("Query string")
                                    query.split('&').forEach {
                                        mono(it.replace('=', ' '))
                                    }
                                }
                                section("Request payload")
                                val payload =
                                    NetworkExport.payloadText(entry)
                                mono(payload ?: "(no payload)")
                                if (entry.requestTruncated) {
                                    mono("… truncated at 32K chars")
                                }
                                Row {
                                    TextButton(
                                        enabled = payload != null,
                                        onClick = {
                                            copyNetwork(
                                                "Copy payload",
                                                payload ?: "", entry
                                            )
                                        }
                                    ) {
                                        Text(
                                            if (payload == null) {
                                                "Copy payload (none)"
                                            } else {
                                                "Copy payload"
                                            },
                                            color = palette.accent
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            copyNetwork(
                                                "Copy full request",
                                                NetworkExport
                                                    .fullRequest(entry),
                                                entry
                                            )
                                        }
                                    ) {
                                        Text(
                                            "Copy full request",
                                            color = palette.accent
                                        )
                                    }
                                }
                                if (NetworkExport
                                        .hasSensitiveHeaders(entry)
                                ) {
                                    mono(
                                        "Full request includes " +
                                            NetworkExport
                                                .sensitiveHeaderNames(
                                                    entry
                                                ).joinToString(", ") +
                                            " - treat as credentials."
                                    )
                                }
                            }
                            2 -> {
                                section("Preview")
                                val body = entry.responseBody
                                mono(when {
                                    body == null ->
                                        "(no response body captured)"
                                    body.trimStart().startsWith("{") ||
                                        body.trimStart().startsWith("[") ->
                                        runCatching {
                                            org.json.JSONObject(body)
                                                .toString(2)
                                        }.getOrElse {
                                            runCatching {
                                                org.json.JSONArray(body)
                                                    .toString(2)
                                            }.getOrElse { body }
                                        }
                                    else -> body
                                })
                                if (entry.frames.isNotEmpty()) {
                                    section("WebSocket frames")
                                    synchronized(entry.frames) {
                                        entry.frames.toList()
                                    }.forEach { mono(it) }
                                }
                            }
                            3 -> {
                                section("Response")
                                mono(entry.responseBody
                                    ?: "(no response body captured)")
                                if (entry.responseTruncated) {
                                    mono("… truncated at 32K chars")
                                }
                            }
                            else -> {
                                section("Timing")
                                mono("Duration: " +
                                    (entry.durationMs?.let { "${it}ms" }
                                        ?: "-"))
                                mono("Transfer: " +
                                    (entry.transferSize?.let { "${it} B" }
                                        ?: "-"))
                                mono("Encoded: " +
                                    (entry.encodedSize?.let { "${it} B" }
                                        ?: "-"))
                                mono("Decoded: " +
                                    (entry.decodedSize?.let { "${it} B" }
                                        ?: "-"))
                                entry.timingDetail?.let {
                                    section("Phases (ms)")
                                    mono(it)
                                }
                            }
                        }
                    }
                    listOf(
                        "Copy payload" to
                            NetworkExport.payloadText(entry),
                        "Copy full request" to
                            NetworkExport.fullRequest(entry),
                        "Copy response" to entry.responseBody
                            ?.takeIf { it.isNotEmpty() },
                        "Copy as cURL" to NetworkExport.asCurl(entry),
                        "Copy as fetch" to NetworkExport.asFetch(entry),
                        "Copy URL" to entry.url
                    ).forEach { (label, text) ->
                        TextButton(
                            enabled = text != null,
                            onClick = {
                                copyNetwork(label, text ?: "", entry)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (text == null) "$label (none)"
                                else label,
                                color = palette.accent,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedEntry = null }) {
                    Text("Close", color = palette.accent)
                }
            }
        )
    }
}
