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
import id.web.shanev.space.browser.ConsoleEntry
import id.web.shanev.space.browser.WebViewSetup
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
    settings: AppSettings,
    desktopMode: Boolean,
    onExpand: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalShanevPalette.current
    val context = LocalContext.current
    var title by remember(url) { mutableStateOf("") }
    var currentUrl by remember(url) { mutableStateOf(url) }
    var progress by remember(url) { mutableIntStateOf(0) }
    var previewView by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(url) {
        onDispose {
            previewView?.let { view ->
                (view.parent as? android.view.ViewGroup)?.removeView(view)
                view.stopLoading()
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
                        val view = WebView(ctx)
                        if (profileId != null) {
                            ProfileManager.attach(view, profileId)
                        }
                        WebViewSetup.configure(view, settings, desktopMode, profileId)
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

                            override fun onPageStarted(
                                view: WebView,
                                url: String?,
                                favicon: android.graphics.Bitmap?
                            ) {
                                if (url != null) currentUrl = url
                            }
                        }
                        view.webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(
                                view: WebView,
                                newProgress: Int
                            ) {
                                progress = newProgress
                            }

                            override fun onReceivedTitle(
                                view: WebView,
                                pageTitle: String?
                            ) {
                                title = pageTitle ?: ""
                            }
                        }
                        previewView = view
                        view.loadUrl(url)
                        view
                    },
                    modifier = Modifier.fillMaxSize()
                )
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
    webView: () -> WebView?,
    consoleEntries: List<ConsoleEntry>,
    extraInfo: List<Pair<String, String>>,
    onDismiss: () -> Unit
) {
    val palette = LocalShanevPalette.current
    var tab by remember { mutableIntStateOf(0) }
    var jsInput by remember { mutableStateOf("") }
    val evalResults = remember { mutableStateListOf<String>() }
    var source by remember { mutableStateOf<String?>(null) }
    var loadingSource by remember { mutableStateOf(false) }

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
            Spacer(Modifier.height(10.dp))
            Row {
                listOf("Console", "Source", "Info").forEachIndexed { index, label ->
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
            Spacer(Modifier.height(12.dp))

            when (tab) {
                0 -> {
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
}
