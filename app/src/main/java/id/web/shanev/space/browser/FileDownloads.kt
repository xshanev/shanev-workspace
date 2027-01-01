package id.web.shanev.space.browser

import android.app.AlertDialog
import android.app.DownloadManager
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.FileProvider
import id.web.shanev.space.data.preferences.DownloadDestinationMode
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import id.web.shanev.space.MainActivity
import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.util.AppLog
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Universal WebView file handling, shared by every surface (account
 * viewer, Browser tab, link preview / popup). One implementation so
 * behaviour cannot drift between surfaces.
 *
 * Mechanisms covered, all through the website's own UI:
 * - HTML download links and DownloadListener GET downloads
 *   (DownloadManager, profile cookies, background-safe).
 * - Blob/data URLs: a document-start capture keeps a reference to the
 *   Blob object itself (plus the anchor's download name) before the
 *   site can revokeObjectURL it, then streams it in slices to native.
 *   Per-download IDs, so concurrent downloads never collide. No
 *   arbitrary size cap; data is streamed to MediaStore IS_PENDING.
 * - Authenticated endpoints: profile cookies on every surface.
 * - POST form downloads and fetch/XHR downloads carrying
 *   Authorization/custom headers: the capture records the request the
 *   page itself made; when a download for that URL starts, it is
 *   replayed once via OkHttp with method/body/headers, redirects
 *   followed manually and auth headers stripped cross-origin.
 *   POST is never auto-retried.
 * - multipart/form-data forms (file inputs included): field order,
 *   text values and File bytes (name/mime, chunked base64 into an
 *   app-private cache dir, 32 MB total cap) are captured at submit;
 *   replay happens once via OkHttp MultipartBody only after the
 *   confirmation dialog names the attached files, and the cache is
 *   deleted afterwards. Over-cap or incomplete captures are refused
 *   honestly, never replayed partial and never silently downgraded
 *   to a plain GET.
 * - Content-Disposition filename/filename* (RFC 5987), MIME ->
 *   extension correction, sanitised names.
 * - Optional ask-before-download dialog with a SAF "choose location"
 *   route; completion notification with an Open action.
 *
 * Diagnostics log stages (detected/captured/metadata/data/storage/
 * saved/failed:<stage>) without credentials or query strings.
 *
 * Lifecycle: HTTP downloads run in DownloadManager / OkHttp threads
 * and survive background/PiP. Blob capture is JS-driven, so it is
 * made as frame-death-proof as possible: a blob owned by an iframe
 * is structured-cloned to the top frame synchronously at click time
 * (postMessage), then streamed immediately -- before any approval
 * dialog is answered -- into an app-private cache file. Only the
 * final cache -> Downloads copy waits for approval, and that copy
 * is pure native, so closing the artifact panel/iframe mid-transfer
 * cannot stop it. If the whole page dies mid-capture the partial
 * cache is discarded and the entry errors/stalls honestly, never
 * reported as saved.
 */
object FileDownloads {

    const val BRIDGE_NAME = "ShanevDownload"

    /** Destination setting snapshot supplied by the surface. */
    data class DestinationConfig(
        val mode: DownloadDestinationMode =
            DownloadDestinationMode.AUTO,
        val folderUri: String = "",
        val folderLabel: String = ""
    )
    private const val CHANNEL_ID = "shanev_downloads"
    private val docStartInstalled: MutableSet<WebView> =
        Collections.newSetFromMap(WeakHashMap<WebView, Boolean>())

    // Shared across bridge instances: install() replaces the JS
    // bridge on pooled WebViews, and per-instance maps orphaned
    // in-flight downloads -- approval polling landed on the new
    // bridge, saw no state, and streaming never started while the
    // banner sat at Waiting until the stall detector fired.
    internal val sharedIds = AtomicLong(0)
    internal val sharedApprovals = ConcurrentHashMap<Long, Int>()
    internal val sharedBlobEntries = ConcurrentHashMap<Long, Long>()
    internal val sharedRecentBlobUrls = ConcurrentHashMap<String, Long>()
    internal val sharedSafTargets = ConcurrentHashMap<Long, Uri>()
    internal val sharedBeginSeen =
        Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())
    // Keyed by ENTRY id, not blob id: ack-retry creates a new blob
    // id for the same entry, so keying by blob id reset the count
    // every 3 s and looped Waiting forever (device: 1 minute).
    internal val sharedAckRetries = ConcurrentHashMap<Long, Int>()
    // REMOVE-AFTER-PROOF: parallel capture attempts per download
    // id, keyed "id:strategy". First verified-complete attempt is
    // promoted to sharedActive; the rest are cancelled/deleted.
    internal val sharedAttempts =
        ConcurrentHashMap<String, ActiveBlob>()
    internal val sharedExpected =
        ConcurrentHashMap<Long, Set<String>>()
    internal val sharedFailedStrategies =
        ConcurrentHashMap<Long, MutableSet<String>>()
    internal val sharedWinner = ConcurrentHashMap<Long, String>()
    // Blob ids whose approval dialog is on screen unsettled:
    // watchdog must error clearly, not auto-retry past consent.
    internal val sharedDiagLast = ConcurrentHashMap<String, Long>()
    internal val sharedDiagSuppressed =
        ConcurrentHashMap<String, Int>()
    internal val sharedDialogPending =
        Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())

    /**
     * Last explicit preview/download control the user tapped, per
     * WebView. A site's save flow often creates the bare blob
     * anchor/navigation asynchronously after the tap, and its
     * preview flow does the same after a Preview tap; this is how
     * native navigation / DownloadListener tell them apart.
     * Keyed by view (weak) so surfaces/accounts never share intent.
     */
    internal data class RecentIntent(
        val decision: DownloadLogic.BlobIntent,
        val reason: String,
        val at: Long
    )
    private val recentIntents: MutableMap<WebView, RecentIntent> =
        Collections.synchronizedMap(WeakHashMap())
    internal const val RECENT_INTENT_WINDOW_MS = 15_000L

    internal fun recordIntent(
        view: WebView,
        decision: DownloadLogic.BlobIntent,
        reason: String
    ) {
        recentIntents[view] = RecentIntent(
            decision, reason, System.currentTimeMillis()
        )
    }

    internal fun peekRecentIntent(view: WebView): RecentIntent? {
        val intent = recentIntents[view] ?: return null
        if (System.currentTimeMillis() - intent.at >
            RECENT_INTENT_WINDOW_MS
        ) {
            recentIntents.remove(view)
            return null
        }
        return intent
    }

    internal fun clearRecentIntent(view: WebView) {
        recentIntents.remove(view)
    }

    /** One log line for every preview-vs-download decision. */
    internal fun logIntent(
        decision: DownloadLogic.IntentDecision,
        via: String,
        host: String,
        surface: String? = null
    ) {
        log(
            "intent",
            "decision=" +
                decision.intent.name.lowercase() +
                " reason=${decision.reason} via=$via host=$host" +
                (surface?.let { " surface=$it" } ?: "")
        )
    }

    /**
     * Native main/subframe blob/data navigation decision. Subframe
     * (iframe src) is always the site's preview. Main frame is
     * preview unless the user just tapped an explicit download
     * control; a non-displayable result still reaches
     * DownloadListener, which is the download fallback.
     */
    internal fun navigationIntent(
        view: WebView,
        isForMainFrame: Boolean,
        hasGesture: Boolean,
        isRedirect: Boolean
    ): DownloadLogic.IntentDecision {
        if (!isForMainFrame) {
            return DownloadLogic.classifyBlobIntent(
                "navigation", isSubframe = true
            )
        }
        val recent = peekRecentIntent(view)
        val decision = DownloadLogic.classifyBlobIntent(
            "navigation",
            recentExplicitDownload = recent?.decision ==
                DownloadLogic.BlobIntent.DOWNLOAD,
            recentPreview = recent?.decision ==
                DownloadLogic.BlobIntent.PREVIEW
        )
        if (decision.intent ==
            DownloadLogic.BlobIntent.DOWNLOAD
        ) {
            // Consumed: one explicit tap, one download.
            clearRecentIntent(view)
        } else {
            // Record plain main-frame blob navigation as preview
            // intent: WebView may still fire DownloadListener when
            // it cannot render the type inline, and that listener
            // must not turn this preview into an auto-download
            // (device 20:50 name=file attempts, no intent line).
            recordIntent(view, decision.intent, decision.reason)
        }
        return decision
    }

    private fun log(stage: String, detail: String) {
        AppLog.log("download", "$stage $detail")
    }

    fun install(
        view: WebView,
        context: Context,
        profileIdProvider: () -> String?,
        sourceLabel: String,
        askBeforeDownload: () -> Boolean,
        destination: () -> DestinationConfig = { DestinationConfig() }
    ) {
        DownloadStore.init(context)
        cleanupStaleBlobCache(context)
        val bridge = FileDownloadBridge(
            view, context, profileIdProvider, sourceLabel,
            askBeforeDownload, destination
        )
        view.removeJavascriptInterface(BRIDGE_NAME)
        view.addJavascriptInterface(bridge, BRIDGE_NAME)
        if (WebViewFeature.isFeatureSupported(
                WebViewFeature.DOCUMENT_START_SCRIPT
            )
        ) {
            if (docStartInstalled.add(view)) {
                runCatching {
                    WebViewCompat.addDocumentStartJavaScript(
                        view, CAPTURE_SCRIPT, setOf("*")
                    )
                }
            }
        } else {
            runCatching { view.evaluateJavascript(CAPTURE_SCRIPT, null) }
        }
        view.setDownloadListener { url, userAgent, disposition, mime, _ ->
            bridge.onDownloadListener(url, userAgent, disposition, mime)
        }
        // Proof-of-install in latest.log: device evidence showed no
        // download entries at all, which could not distinguish
        // "listener never installed" from "click never reached us".
        log(
            "installed",
            "surface=$sourceLabel docStart=" +
                WebViewFeature.isFeatureSupported(
                    WebViewFeature.DOCUMENT_START_SCRIPT
                )
        )
    }

    /**
     * Delete blob capture cache files orphaned by process death.
     * Files belonging to in-flight captures are never touched
     * (install() runs again on pooled WebViews mid-download).
     */
    private fun cleanupStaleBlobCache(context: Context) {
        runCatching {
            val dir = File(context.cacheDir, "shanev-downloads")
            val activePaths = (sharedActive.values +
                sharedAttempts.values)
                .map { it.cacheFile.absolutePath }.toSet()
            val cutoff = System.currentTimeMillis() - 6 * 60 * 60 * 1000L
            dir.listFiles()?.forEach { file ->
                if (file.absolutePath !in activePaths &&
                    file.lastModified() < cutoff
                ) {
                    file.delete()
                }
            }
            // Multipart form captures orphaned by process death.
            // A live capture is replayable for <120 s and consumed
            // or discarded on every exit path, so anything this old
            // is abandoned upload data and must not linger.
            File(context.cacheDir, "shanev-form-capture")
                .listFiles()?.forEach { entry ->
                    if (entry.lastModified() < cutoff) {
                        entry.deleteRecursively()
                    }
                }
        }
    }

    /**
     * Route an already-decided blob/data DOWNLOAD into the shared
     * flow. Callers must have classified intent first (explicit
     * download control, attachment, DownloadListener fallback,
     * retry): plain blob navigation is preview and never lands
     * here. [reason] is logged as the intent decision.
     */
    fun requestBlob(
        view: WebView, url: String, name: String?,
        reason: String = "explicit-download"
    ) {
        // Hard gate: only explicit reasons may start a blob
        // download. Plain navigation/location/window-open and any
        // unknown caller are preview by default and stop here,
        // logged, instead of bypassing the classifier.
        if (!DownloadLogic.isExplicitDownloadReason(reason)) {
            logIntent(
                DownloadLogic.IntentDecision(
                    DownloadLogic.BlobIntent.PREVIEW,
                    "plain-navigation"
                ),
                "request-blob-gate",
                DownloadLogic.originOf(
                    url.removePrefix("blob:")
                )?.host ?: "page"
            )
            recordIntent(
                view, DownloadLogic.BlobIntent.PREVIEW,
                "plain-navigation"
            )
            return
        }
        logIntent(
            DownloadLogic.IntentDecision(
                DownloadLogic.BlobIntent.DOWNLOAD, reason
            ),
            "navigation",
            DownloadLogic.originOf(url.removePrefix("blob:"))
                ?.host ?: "page"
        )
        clearRecentIntent(view)
        // Start through the page-side capture so streaming happens in
        // the frame that owns the Blob registry. Evaluating a bare
        // bridge call here used to stream from the main frame even
        // when the blob was created in a (cross-origin) iframe --
        // registry miss + cross-origin fetch failure, the muse.ai
        // artifact-download symptom.
        AppLog.log(
            "download",
            "detected request-blob name=${name ?: "file"}"
        )
        inject(view)
        // Visible feedback immediately; the frame query below can
        // take ~1.5 s before a download id exists.
        DownloadStore.detected(
            name?.takeIf { it.isNotBlank() } ?: "file",
            "navigation", -1
        )
        view.evaluateJavascript(
            "(function(){if(window.__shanevStartBlobDownload){" +
                "var u=${JSONObject.quote(url)};" +
                "var n=${JSONObject.quote(name ?: "")};" +
                "if(window.__shanevHasBlob&&" +
                "window.__shanevHasBlob(u)){" +
                "__shanevStartBlobDownload(u,n,'explicit-navigation');" +
                "return 'started-registry';}" +
                // Blob owned by a (cross-origin) iframe: main
                // frame registry misses and fetch fails (device
                // 20:18, strategies B/C/E all dead). Ask every
                // subframe first; the owning frame claims it and
                // starts there (strategy A transfer to top), and
                // native URL dedupe then rejects this delayed
                // main-frame start. Only if nobody claims within
                // 1.5 s does the main frame try itself.
                "if(window.__shanevQueryFramesForBlob)" +
                "window.__shanevQueryFramesForBlob(u,n);" +
                "setTimeout(function(){" +
                "__shanevStartBlobDownload(u,n,'explicit-navigation');" +
                "},1500);" +
                "return 'started-query-frames';}" +
                "return 'missing-capture';})()"
        ) { result ->
            AppLog.log(
                "download",
                "detected request-blob result=$result"
            )
            if (result?.contains("missing") == true) {
                val entryId = DownloadStore.begin(
                    name?.takeIf { it.isNotBlank() } ?: "file",
                    "navigation",
                    waitingFor = "page capture script"
                )
                DownloadStore.error(
                    entryId, "captured",
                    "Page capture script is not running, so the " +
                        "file could not be read. Reload the page " +
                        "and try again."
                )
            }
        }
    }

    /** Re-inject capture after navigation (no document-start support). */
    fun inject(view: WebView) {
        runCatching { view.evaluateJavascript(CAPTURE_SCRIPT, null) }
    }

    internal fun toast(context: Context, message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Legacy completion notification removed: DownloadStore posts
     * exactly one notification per download and updates it in
     * place. This only cancels the old separate-tag entry so an
     * upgrade cannot leave a duplicate behind.
     */
    internal fun notifySaved(
        context: Context, fileName: String, uri: Uri?, mimeType: String
    ) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .cancel(
                    "shanev:download-file:" +
                        (uri?.toString() ?: fileName), 16
                )
        }
    }

    /**
     * One blob capture. Bytes land in an app-private cache file
     * first (fast local write, no MediaStore FUSE in the critical
     * path while the page frame must stay alive); the copy to
     * Downloads/SAF happens natively after capture + approval.
     */
    internal class ActiveBlob(
        val fileName: String, val mimeType: String,
        val cacheFile: File, val out: OutputStream,
        val entryId: Long, val totalBytes: Long,
        @Volatile var receivedBytes: Long = 0,
        @Volatile var chunkCount: Long = 0,
        @Volatile var lastLoggedBytes: Long = 0,
        @Volatile var captureDone: Boolean = false,
        @Volatile var saveStarted: Boolean = false,
        @Volatile var done: Boolean = false,
        @Volatile var safUri: Uri? = null,
        val strategy: String = "B",
        val startedAt: Long = System.currentTimeMillis()
    )

    internal val sharedActive = ConcurrentHashMap<Long, ActiveBlob>()

    internal class PendingFile(
        val uri: Uri?, val file: File?, val out: OutputStream,
        val displayPath: String
    )

    internal fun openDownloadsTarget(
        context: Context, fileName: String, mimeType: String
    ): PendingFile {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // MediaStore on some OEM builds rejects exotic MIME
            // types / duplicate display names at insert time even
            // though scoped storage needs no permission. Retry
            // with a clean MIME, then a unique name, before
            // giving up to the next fallback.
            val cleanMime = DownloadLogic.mediaStoreMime(mimeType)
            val attempts = listOf(
                fileName to cleanMime,
                fileName to "application/octet-stream",
                uniqueName(fileName) to cleanMime
            ).distinct()
            var lastError: Exception? = null
            for ((name, mime) in attempts) {
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(
                            MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS
                        )
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = context.contentResolver.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                    ) ?: error("insert returned null")
                    val out = context.contentResolver
                        .openOutputStream(uri, "wt")
                        ?: run {
                            runCatching {
                                context.contentResolver
                                    .delete(uri, null, null)
                            }
                            error("openOutputStream returned null")
                        }
                    log(
                        "storage",
                        "target=mediastore-downloads name=$name " +
                            "mime=$mime"
                    )
                    return PendingFile(uri, null, out, "Downloads/$name")
                } catch (e: Exception) {
                    lastError = e
                    log(
                        "storage",
                        "target=mediastore-downloads failed " +
                            "name=$name mime=$mime " +
                            "error=${e.javaClass.simpleName}:" +
                            "${e.message?.take(80)}"
                    )
                }
            }
            throw IllegalStateException(
                "storage: MediaStore Downloads refused the file",
                lastError
            )
        }
        return openAppExternalTarget(context, fileName)
    }

    private fun uniqueName(fileName: String): String {
        val base = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', "")
        val stamp = System.currentTimeMillis() % 100000
        return if (ext.isEmpty()) "$base ($stamp)"
        else "$base ($stamp).$ext"
    }

    /**
     * App-external Downloads: always writable without permission
     * on every Android/OEM. Not the public Downloads folder, so
     * the display path says so honestly; the file is openable via
     * FileProvider and survives in Android/data/<pkg>/files/Download.
     */
    internal fun openAppExternalTarget(
        context: Context, fileName: String
    ): PendingFile {
        val dir = context.getExternalFilesDir(
            Environment.DIRECTORY_DOWNLOADS
        ) ?: File(context.filesDir, "Download")
        dir.mkdirs()
        var target = File(dir, fileName)
        var counter = 1
        while (target.exists()) {
            val base = fileName.substringBeforeLast('.', fileName)
            val ext = fileName.substringAfterLast('.', "")
            target = File(
                dir,
                if (ext.isEmpty()) "$base ($counter)"
                else "$base ($counter).$ext"
            )
            counter++
        }
        val uri = runCatching {
            FileProvider.getUriForFile(
                context, context.packageName + ".fileprovider", target
            )
        }.getOrNull()
        log(
            "storage",
            "target=app-external-downloads name=${target.name}"
        )
        return PendingFile(
            uri, target, target.outputStream(),
            "App Downloads/${target.name} " +
                "(Android/data/${context.packageName}/files/Download)"
        )
    }

    /** Create a document inside the user's persisted SAF folder. */
    internal fun openFolderTarget(
        context: Context, treeUri: Uri, fileName: String,
        mimeType: String, folderLabel: String
    ): PendingFile {
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            treeUri, treeDocId
        )
        val created = DocumentsContract.createDocument(
            context.contentResolver, parent,
            DownloadLogic.mediaStoreMime(mimeType), fileName
        ) ?: error("storage: folder refused the file")
        val out = context.contentResolver.openOutputStream(created, "wt")
            ?: error("storage: could not open folder document")
        val label = folderLabel.ifBlank { "Chosen folder" }
        log("storage", "target=chosen-folder name=$fileName")
        return PendingFile(created, null, out, "$label/$fileName")
    }

    internal fun openChosenDocumentTarget(
        context: Context, uri: Uri, fileName: String
    ): PendingFile {
        val out = context.contentResolver.openOutputStream(uri, "wt")
            ?: error("storage: could not open chosen location")
        log("storage", "target=chosen-document name=$fileName")
        return PendingFile(uri, null, out, fileName)
    }

    internal fun finishTarget(context: Context, pending: PendingFile) {
        pending.out.flush()
        pending.out.close()
        if (pending.uri != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            pending.displayPath.startsWith("Downloads/")
        ) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            val rows = context.contentResolver
                .update(pending.uri, values, null, null)
            // A silently-ignored IS_PENDING clear leaves the file
            // invisible in Downloads -- treat it as a save failure
            // so the fallback chain runs with the cache intact.
            check(rows > 0) {
                "storage: IS_PENDING clear affected 0 rows"
            }
            log("storage", "target=mediastore-downloads published")
        }
    }

    internal fun discardTarget(context: Context, pending: PendingFile?) {
        if (pending == null) return
        runCatching { pending.out.close() }
        // FileProvider URIs are not deletable via ContentResolver;
        // the file branch below handles those.
        if (pending.file == null) {
            pending.uri?.let {
                runCatching {
                    context.contentResolver.delete(it, null, null)
                }
            }
        }
        pending.file?.let { runCatching { it.delete() } }
    }

    /**
     * Document-start capture. Keeps Blob objects alive in a registry so
     * revokeObjectURL cannot kill a download before it is read, records
     * anchor download names, and records page-made POST/header requests
     * so an attachment response can be replayed exactly once.
     */
    val CAPTURE_SCRIPT: String = """
(function(){
if(window.__shanevFileCapture) return;
if(!window.ShanevDownload) return; // do not latch the flag before
// the bridge exists: document-start can run before the JS interface
// is visible, and latching here would disable capture for the whole
// document with no log anywhere (the v1.0.22 device symptom).
window.__shanevFileCapture=true;
// Dynamic proxy: install() may replace the native bridge on a pooled
// WebView; the capture closure must always call the current bridge,
// or recorded requests land in a stale bridge the DownloadListener
// no longer consults.
var bridge={
  requestBlobDownload:function(u,n,v,z,st){
    return window.ShanevDownload.requestBlobDownload(u,n,v||'click',z||-1,st||'B,C'); },
  strategyDiag:function(i,st,ev,d){
    try{ window.ShanevDownload.strategyDiag(i,st,ev,d||''); }catch(e){} },
  strategyState:function(i,st){
    try{ return window.ShanevDownload.strategyState(i,st); }catch(e){ return 2; } },
  blobCaptureState:function(i){
    return window.ShanevDownload.blobCaptureState(i); },
  diag:function(k,d){
    try{ window.ShanevDownload.diag(k,d); }catch(e){} },
  recordRequest:function(u,m,h,b,c,s){
    window.ShanevDownload.recordRequest(u,m,h,b,c,s); },
  beginMultipartForm:function(id,u,p){
    return window.ShanevDownload.beginMultipartForm(id,u,p); },
  chunkMultipartFile:function(id,i,c,l){
    return window.ShanevDownload.chunkMultipartFile(id,i,c,l); },
  failMultipartForm:function(id){
    try{ window.ShanevDownload.failMultipartForm(id); }catch(e){} },
  recordFormCaptureFailure:function(u,k,t){
    try{ window.ShanevDownload.recordFormCaptureFailure(u,k,t); }
    catch(e){} },
  beginBlob:function(i,n,m,z,st){
    return window.ShanevDownload.beginBlob(i,n,m,z,st||'B'); },
  chunkBlob:function(i,c,l,st){
    return window.ShanevDownload.chunkBlob(i,c,l,st||'B'); },
  onBlobError:function(i,s,st,d){
    window.ShanevDownload.onBlobError(i,s,st||'B',d||''); },
  clickDetected:function(k,u,n,z){
    window.ShanevDownload.clickDetected(k,u,n,z||-1); },
  intentDecision:function(d,r,v,h,rec){
    try{ window.ShanevDownload.intentDecision(d,r,v,h,rec); }
    catch(e){} },
  recentIntent:function(){
    try{ return window.ShanevDownload.recentIntent()||''; }
    catch(e){ return ''; } },
  consumeIntent:function(){
    try{ window.ShanevDownload.consumeIntent(); }catch(e){} }
};
try{ bridge.diag('frame',
  (window.top===window?'top':'iframe')+' '+location.host); }catch(e){}
// ---- preview vs download intent ----
// A blob:/data: URL is not a download by itself: sites use blob
// URLs for in-page previews (iframe src, artifact/PDF/image
// viewer) as often as for saving. Download only on an explicit
// signal -- download attribute, explicit save/download/export
// control, save picker, retry, or a bare blob action shortly
// after such a control was tapped. Everything else is preview:
// do not intercept, let the WebView/site display it. Mirrors
// DownloadLogic.classifyBlobIntent; every decision is logged
// native-side as [download] intent decision=... reason=...
var lastIntent=null;
function isPreviewLabel(label){
  return /\b(preview|pratinjau|view|lihat|open|buka|tampilkan|show)\b/
    .test(String(label||'').toLowerCase().replace(/[_-]+/g,' '));
}
function isDownloadLabel(label){
  return /\b(download|unduh|save|simpan|export|ekspor)\b/
    .test(String(label||'').toLowerCase().replace(/[_-]+/g,' '));
}
function recentIntent(){
  if(lastIntent&&Date.now()-lastIntent.at<=15000)
    return lastIntent;
  lastIntent=null;
  try{
    var raw=bridge.recentIntent();
    if(raw){
      var parts=String(raw).split(':');
      return {decision:parts[0],reason:parts[1]||'',at:Date.now()};
    }
  }catch(e){}
  return null;
}
function recordDecision(decision,via,record){
  try{ bridge.intentDecision(decision.intent,decision.reason,
    via,location.host,record); }catch(e){}
  if(record>0) lastIntent={decision:decision.intent,
    reason:decision.reason,at:Date.now()};
  else if(record<0) lastIntent=null;
}
function classifyIntent(opts){
  opts=opts||{};
  var via=opts.via||'click';
  if(opts.hasDownload)
    return {intent:'download',reason:'download-attribute'};
  if(via==='save-picker')
    return {intent:'download',reason:'save-picker'};
  if(via==='retry')
    return {intent:'download',reason:'retry'};
  if(isPreviewLabel(opts.label))
    return {intent:'preview',reason:'preview-label'};
  if(isDownloadLabel(opts.label))
    return {intent:'download',reason:'explicit-label'};
  if(opts.isSubframe||via==='iframe-src'||via==='embed-src')
    return {intent:'preview',reason:'iframe-src'};
  var recent=recentIntent();
  if(recent&&recent.decision==='download')
    return {intent:'download',
      reason:'recent-explicit-download'};
  if(recent&&recent.decision==='preview')
    return {intent:'preview',reason:'recent-preview'};
  if(opts.target==='_blank'||via==='window-open')
    return {intent:'preview',reason:'window-open'};
  return {intent:'preview',reason:
    via==='click'?'plain-anchor':
    (via==='anchor-click'||via==='dispatch')?
      'plain-programmatic-anchor':
    (via==='location'||via==='navigation')?
      'plain-navigation':'plain-'+via};
}
window.__shanevClassifyBlobIntent=classifyIntent;
function consumeRecentIfUsed(decision){
  if(decision.reason==='recent-explicit-download'){
    lastIntent=null;
    try{ bridge.consumeIntent(); }catch(e){}
  }
}
function elementLabel(el){
  if(!el) return '';
  try{
    return String(
      (el.getAttribute&&(
        el.getAttribute('aria-label')||
        el.getAttribute('title')||
        el.getAttribute('data-action')||
        el.getAttribute('data-testid')))||
      el.innerText||el.textContent||el.value||''
    ).slice(0,120);
  }catch(e){ return ''; }
}
var blobs={}; var blobOrder=[]; var blobBytes=0;
var BLOB_RETAIN_CAP=512*1024*1024;
function forget(url){
  if(blobs[url]){ blobBytes-=blobs[url].size||0; delete blobs[url]; }
  var i=blobOrder.indexOf(url); if(i>=0) blobOrder.splice(i,1);
}
function remember(url,blob){
  if(blobs[url]) forget(url);
  blobOrder.push(url); blobs[url]=blob; blobBytes+=blob.size||0;
  // Retaining Blob objects defeats revokeObjectURL, but unbounded
  // retention is a memory leak: evict oldest past the cap, always
  // keeping the newest (the one a download click is about to use).
  while(blobOrder.length>1&&
      (blobOrder.length>24||blobBytes>BLOB_RETAIN_CAP)){
    forget(blobOrder[0]);
  }
}
try{
  var origCreate=URL.createObjectURL.bind(URL);
  var origRevoke=URL.revokeObjectURL.bind(URL);
  URL.createObjectURL=function(obj){
    var url=origCreate(obj);
    try{ if(obj instanceof Blob) remember(url,obj); }catch(e){}
    // Iframe-owned blob: pre-register the Blob object itself in
    // the top frame NOW, while this frame definitely lives. A
    // later top-level navigation to the blob URL is handled in
    // the main frame, whose registry would otherwise miss and
    // whose fetch fails cross-origin/after revoke (device
    // 20:18 htmlpreview iframe). Structured clone of a Blob is
    // a reference to the same data, not a byte copy; top-frame
    // retention is capped by remember() eviction.
    try{
      if(window.top!==window&&(obj instanceof Blob)&&
          obj.size<=268435456){
        window.top.postMessage({__shanevBlobRegister:1,
          url:url,blob:obj},'*');
      }
    }catch(e){}
    return url;
  };
  URL.revokeObjectURL=function(url){
    // Registry keeps the Blob object itself; revoking the URL string
    // no longer destroys the data before native reads it.
    try{ origRevoke(url); }catch(e){}
  };
  // Legacy alias used by older libraries (FileSaver.js et al.):
  // window.webkitURL may be a distinct object from URL.
  try{
    if(window.webkitURL&&window.webkitURL!==URL){
      window.webkitURL.createObjectURL=URL.createObjectURL;
      window.webkitURL.revokeObjectURL=URL.revokeObjectURL;
    }
  }catch(e){}
}catch(e){}
// Start a blob download from the frame that owns the Blob. Capture
// to native cache begins immediately (approval only gates the final
// copy to Downloads), and iframe-owned blobs are first transferred
// to the top frame (below) so panel teardown cannot kill the
// JS-driven chunk loop. The old flow had native evaluateJavascript
// the stream call in the MAIN frame: blobs created in iframes
// (artifact/file previews are cross-origin iframes on AI sites)
// were never found there.
var streamingIds={};
// REMOVE-AFTER-PROOF: redundant capture strategies raced in
// parallel, each into its own native cache file. First complete
// verified file wins; native cancels the losers and logs which
// strategy won/failed and why. Delete losing strategies once
// device logs prove the winner.
//   A transfer Blob to top frame, stream there
//   B stream resolved Blob object in originating frame
//   C independent fetch(blobUrl) immediately, stream result
//   D stream registry object (createObjectURL hook) directly
//   E anchor-click intercept (detection; logged, no bytes)
function strategyFail(id,st,reason){
  try{ bridge.onBlobError(id,'captured',st,String(reason||'failed').slice(0,120)); }catch(e){}
}
function transferToTop(id,url,name,via,blob){
  if(window.top===window){ strategyFail(id,'A','top-frame'); return false; }
  try{
    bridge.strategyDiag(id,'A','start','iframe-to-top');
    window.top.postMessage({__shanevBlobTransfer:1,id:id,url:url,
      name:name||'',via:via||'click',blob:blob,strategy:'A'},'*');
  }catch(e){ strategyFail(id,'A','postMessage:'+(e&&e.name)); return false; }
  setTimeout(function(){
    var state=2;
    try{ state=bridge.strategyState(id,'A'); }catch(e){}
    if(state===0) strategyFail(id,'A','no-ack-1500ms');
  },1500);
  return true;
}
window.__shanevHasBlob=function(url){ return !!blobs[url]; };
// Ask every subframe whether it owns this blob URL. The owning
// frame claims it via the message listener below and starts the
// download there, where registry/fetch actually work.
window.__shanevQueryFramesForBlob=function(url,name){
  function walk(w,depth){
    if(depth>4) return;
    var count=0;
    try{ count=w.frames.length; }catch(e){ return; }
    for(var i=0;i<count;i++){
      var f=null;
      try{ f=w.frames[i]; }catch(e){}
      if(!f) continue;
      try{ f.postMessage({__shanevBlobQuery:1,url:url,
        name:name||''},'*'); }catch(e){}
      walk(f,depth+1);
    }
  }
  walk(window,0);
};
// Iframe about to navigate/unload (e.g. location.href=blobUrl,
// which no hook intercepts): hand the newest registry blobs to
// the top frame before this document dies.
try{
  window.addEventListener('beforeunload',function(){
    if(window.top===window) return;
    blobOrder.slice(-3).forEach(function(u){
      try{ window.top.postMessage({__shanevBlobRegister:1,
        url:u,blob:blobs[u]},'*'); }catch(e){}
    });
  });
}catch(e){}
window.__shanevStartBlobDownload=function(url,name,via){
  // Executor gate: plain navigation/location/window-open/iframe
  // actions are preview unless a recent explicit download tap
  // says otherwise. Hooks classify before calling, but no caller
  // may bypass intent by invoking this executor directly.
  if(via==='navigation'||via==='location'||
      via==='window-open'||via==='iframe-src'){
    var gate=classifyIntent({via:via});
    recordDecision(gate,via,gate.intent==='preview'?1:-1);
    if(gate.intent!=='download') return;
    consumeRecentIfUsed(gate);
  }
  // save-picker/retry/explicit-navigation/iframe-query are
  // explicit by construction (native already classified and
  // logged) and log here. A final download supersedes any
  // remembered preview intent.
  if(via==='save-picker'||via==='retry'||
      via==='explicit-navigation'||via==='iframe-query')
    recordDecision({intent:'download',reason:via},via,-1);
  else { lastIntent=null; try{ bridge.consumeIntent(); }catch(e){} }
  var registryBlob=blobs[url]||null;
  var isIframe=window.top!==window;
  var expected=['B','C','E'];
  if(isIframe) expected.unshift('A');
  if(registryBlob) expected.push('D');
  var knownSize=(registryBlob&&registryBlob.size)||-1;
  // Strategy C fetch starts NOW, before native round-trip, so a
  // revoke/teardown right after the click races against an
  // already in-flight read. A second independent fetch feeds B/A
  // when there is no registry object.
  function fetchBlob(){
    return fetch(url).then(function(r){
      if(!r.ok) throw new Error('fetch-'+r.status);
      return r.blob();
    });
  }
  var fetchC=null, fetchB=null;
  try{ fetchC=fetchBlob(); fetchC.catch(function(){}); }catch(e){}
  if(!registryBlob){
    try{ fetchB=fetchBlob(); fetchB.catch(function(){}); }catch(e){}
  }
  var id;
  try{ id=bridge.requestBlobDownload(url,name||'',via||'click',
    knownSize,expected.join(',')); }
  catch(e){
    try{ bridge.diag('request-blob-threw',
      String((e&&e.name)||'error')+': '+
      String((e&&e.message)||'')+' | '+
      String((e&&e.stack)||'').split('\n').slice(0,3).join(' / '));
    }catch(_){}
    return;
  }
  if(!id||id<=0){
    bridge.diag(id===-2?'request-blob-failed-native'
      :'request-blob-deduped',location.host);
    return;
  }
  bridge.strategyDiag(id,'E','detected','via='+(via||'click'));
  // D: registry object, immediate, immune to revoke.
  if(registryBlob){
    bridge.strategyDiag(id,'D','start','registry-hit');
    window.__shanevStreamBlobObject(id,url,name||'',registryBlob,'D');
  }
  // C: independent fetch result.
  if(fetchC){
    bridge.strategyDiag(id,'C','start','fetch-immediate');
    fetchC.then(function(blob){
      window.__shanevStreamBlobObject(id,url,name||'',blob,'C');
    }).catch(function(e){ strategyFail(id,'C',e&&e.message); });
  } else strategyFail(id,'C','fetch-unavailable');
  // A+B: resolved object (registry or fetchB).
  function deliverAB(blob){
    if(isIframe) transferToTop(id,url,name,via,blob);
    bridge.strategyDiag(id,'B','start','origin-stream');
    window.__shanevStreamBlobObject(id,url,name||'',blob,'B');
  }
  if(registryBlob) deliverAB(registryBlob);
  else if(fetchB){
    fetchB.then(deliverAB).catch(function(e){
      if(isIframe) strategyFail(id,'A','resolve:'+(e&&e.message));
      strategyFail(id,'B','resolve:'+(e&&e.message));
    });
  } else {
    if(isIframe) strategyFail(id,'A','resolve-unavailable');
    strategyFail(id,'B','resolve-unavailable');
  }
};
// Top frame receives strategy-A blobs and streams them here.
try{
  window.addEventListener('message',function(ev){
    try{
      var d=ev&&ev.data;
      if(!d) return;
      if(d.__shanevBlobRegister===1){
        if(window.top!==window) return;
        var rb=d.blob;
        if(rb&&typeof rb.size==='number'&&d.url&&
            String(d.url).indexOf('blob:')===0){
          remember(String(d.url),rb);
          bridge.diag('blob-register',location.host);
        }
        return;
      }
      if(d.__shanevBlobQuery===1){
        if(window.top===window) return;
        var qurl=String(d.url||'');
        var qname=String(d.name||'');
        if(blobs[qurl]){
          bridge.diag('blob-query-hit',location.host);
          window.__shanevStartBlobDownload(qurl,qname,
            'iframe-query');
          return;
        }
        // Not in registry (created before capture, or worker):
        // fetch from THIS frame while the URL may still live --
        // blob URLs only resolve in their origin frame.
        try{
          var inner=qurl.indexOf('blob:')===0?
            qurl.slice(5):'';
          if(inner.indexOf(location.origin)===0){
            fetch(qurl).then(function(r){
              if(!r.ok) throw new Error('fetch-'+r.status);
              return r.blob();
            }).then(function(blob){
              remember(qurl,blob);
              bridge.diag('blob-query-fetch-hit',
                location.host);
              window.__shanevStartBlobDownload(qurl,qname,
                'iframe-query');
            }).catch(function(){
              bridge.diag('blob-query-miss',location.host);
            });
          }
        }catch(e){}
        return;
      }
      if(d.__shanevBlobTransfer!==1) return;
      if(window.top!==window) return;
      var blob=d.blob;
      if(!blob||typeof blob.size!=='number'||
          typeof blob.slice!=='function') return;
      if(!d.id||d.id<=0) return;
      bridge.strategyDiag(d.id,'A','recv','top-frame');
      if(d.url&&String(d.url).indexOf('blob:')===0)
        remember(String(d.url),blob);
      window.__shanevStreamBlobObject(d.id,String(d.url||''),
        String(d.name||''),blob,'A');
    }catch(e){}
  });
}catch(e){}
// Anchor blob/data: intent first. Plain anchor = preview (site
// displays it, we do not intercept); download attribute /
// explicit label / recent explicit tap = download, two-phase:
// capture records the candidate, bubble decides AFTER the site's
// own handlers run. Site preventDefault() = it took over saving
// itself and we stand down. Modified clicks open preview.
var pendingClicks=(typeof WeakMap!=='undefined')?new WeakMap():null;
function anchorOf(ev){
  try{
    var path=ev.composedPath?ev.composedPath():null;
    if(path) for(var i=0;i<path.length;i++){
      if(path[i]&&path[i].tagName==='A') return path[i];
    }
  }catch(e){}
  return ev.target&&ev.target.closest?ev.target.closest('a'):null;
}
function interactiveOf(ev){
  try{
    var path=ev.composedPath?ev.composedPath():null;
    if(path) for(var i=0;i<path.length;i++){
      var el=path[i];
      if(el&&(el.tagName==='A'||el.tagName==='BUTTON'||
          el.tagName==='INPUT'||
          (el.getAttribute&&
            el.getAttribute('role')==='button')))
        return el;
    }
  }catch(e){}
  var t=ev.target;
  return t&&t.closest?t.closest(
    'a,button,[role="button"],input[type="button"],'+
    'input[type="submit"]'):null;
}
function clickCapture(ev){
  try{
    var a=anchorOf(ev);
    var interactive=interactiveOf(ev);
    var label=elementLabel(interactive)||elementLabel(a);
    if(a&&a.href){
      var href=a.href;
      var isBlob=href.indexOf('blob:')===0;
      var isData=href.indexOf('data:')===0;
      if(isBlob||isData){
        var decision=classifyIntent({via:'click',
          hasDownload:a.hasAttribute('download'),
          label:label,
          target:a.target||
            (a.getAttribute&&a.getAttribute('target'))||''});
        // Preview is remembered so a following DownloadListener
        // for the same preview is suppressed; download clears it.
        recordDecision(decision,'click',
          decision.intent==='preview'?1:-1);
        if(decision.intent!=='download') return;
        consumeRecentIfUsed(decision);
        try{ bridge.clickDetected(
          isBlob?'blob':'data',href,
          a.getAttribute('download')||'',
          (blobs[href]&&blobs[href].size)||-1); }catch(e){}
        if(pendingClicks) pendingClicks.set(ev,{href:href,
          name:a.getAttribute('download')||''});
        return;
      }
      if(a.hasAttribute('download')){
        recordDecision({intent:'download',
          reason:'download-attribute'},'click',-1);
        try{ bridge.clickDetected('anchor',href,
          a.getAttribute('download')||''); }catch(e){}
        return;
      }
    }
    // Button / plain link with an explicit label: remember the
    // intent for the asynchronous blob anchor/navigation the
    // site is about to create. No anchor exists yet at tap time
    // on AI sites, so this is also the log evidence of the tap.
    if(isPreviewLabel(label))
      recordDecision({intent:'preview',
        reason:'preview-label'},'click',1);
    else if(isDownloadLabel(label))
      recordDecision({intent:'download',
        reason:'explicit-label'},'click',1);
  }catch(e){}
}
function clickBubble(ev){
  try{
    var cand=pendingClicks?pendingClicks.get(ev):null;
    if(!cand) return;
    pendingClicks.delete(ev);
    if(ev.defaultPrevented){
      bridge.diag('click-site-handled',location.host);
      return; // site handled it
    }
    if(ev.button!==0||ev.metaKey||ev.ctrlKey||ev.shiftKey||ev.altKey){
      recordDecision({intent:'preview',
        reason:'modified-click'},'click',1);
      return; // new-tab/window intent: browser/popup path
    }
    ev.preventDefault();
    window.__shanevStartBlobDownload(cand.href,cand.name,'click');
  }catch(e){}
}
document.addEventListener('click',clickCapture,true);
document.addEventListener('click',clickBubble,false);
// Closed shadow DOM: document listeners see a retargeted event whose
// composedPath stops at the host. Hook attachShadow so every root
// (open or closed) gets the same two-phase listeners inside, where
// the anchor is visible.
try{
  var origAttach=Element.prototype.attachShadow;
  Element.prototype.attachShadow=function(init){
    var root=origAttach.apply(this,arguments);
    try{
      root.addEventListener('click',clickCapture,true);
      root.addEventListener('click',clickBubble,false);
      bridge.diag('shadow-root',location.host);
    }catch(e){}
    return root;
  };
}catch(e){}
// Programmatic anchor clicks: the common AI-site download
// pattern is
//   var a=document.createElement('a'); a.href=blobUrl;
//   a.download=name; a.click(); URL.revokeObjectURL(blobUrl);
// Without download attribute / explicit context the same click
// is preview navigation and falls through to the real click.
// When the anchor is never appended to the document, the click
// event does not propagate to document listeners at all, and
// WebView may not fire DownloadListener for a blob: URL either --
// the download silently vanishes with no log. Intercepting
// HTMLAnchorElement.click catches exactly that pattern. Real user
// taps do not call this prototype method; they use the document
// listeners above, so there is no double handling.
try{
  var origAnchorClick=HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click=function(){
    try{
      var href=this.href||'';
      var isBlob=href.indexOf('blob:')===0;
      var isData=href.indexOf('data:')===0;
      var name=this.getAttribute('download')||'';
      if(isBlob||isData){
        var decision=classifyIntent({via:'anchor-click',
          hasDownload:this.hasAttribute('download'),
          label:elementLabel(this),
          target:this.target||''});
        recordDecision(decision,'anchor-click',
          decision.intent==='preview'?1:-1);
        if(decision.intent==='download'){
          consumeRecentIfUsed(decision);
          try{ bridge.clickDetected(
            isBlob?'blob':'data',href,name,
            (blobs[href]&&blobs[href].size)||-1); }catch(e){}
          window.__shanevStartBlobDownload(
            href,name,'anchor-click');
          return;
        }
        // Preview: fall through to the real click, which
        // navigates to the blob for display.
      } else if(this.hasAttribute('download')){
        recordDecision({intent:'download',
          reason:'download-attribute'},'anchor-click',-1);
        try{ bridge.clickDetected('anchor',href,name); }catch(e){}
      }
    }catch(e){}
    return origAnchorClick.apply(this,arguments);
  };
}catch(e){}
// dispatchEvent(new MouseEvent('click')) on a DETACHED anchor never
// reaches document listeners and does not call prototype.click().
// Run the site's own handlers first, then take over if unhandled.
try{
  var origDispatch=HTMLAnchorElement.prototype.dispatchEvent;
  HTMLAnchorElement.prototype.dispatchEvent=function(ev){
    var result=origDispatch.apply(this,arguments);
    try{
      var href=this.href||'';
      var isBlob=href.indexOf('blob:')===0;
      var isData=href.indexOf('data:')===0;
      if(ev&&ev.type==='click'&&!ev.defaultPrevented&&
          !this.isConnected&&(isBlob||isData)){
        var name=this.getAttribute('download')||'';
        var decision=classifyIntent({via:'dispatch',
          hasDownload:this.hasAttribute('download'),
          label:elementLabel(this),
          target:this.target||''});
        // Detached dispatch alone navigates nowhere, so a
        // preview decision is log-only, never remembered.
        recordDecision(decision,'dispatch',
          decision.intent==='download'?-1:0);
        if(decision.intent==='download'){
          consumeRecentIfUsed(decision);
          try{ bridge.clickDetected(
            isBlob?'blob':'data',href,name,
            (blobs[href]&&blobs[href].size)||-1); }catch(e){}
          window.__shanevStartBlobDownload(
            href,name,'dispatch');
        }
      }
    }catch(e){}
    return result;
  };
}catch(e){}
// window.open(blob:/data:) is preview by default (open in a new
// window/popup sheet for display). Only a just-tapped explicit
// download control turns it into a download here, where the
// originating frame's registry can still read the blob.
try{
  var origWindowOpen=window.open;
  window.open=function(url){
    try{
      var href=String(url||'');
      if(href.indexOf('blob:')===0||href.indexOf('data:')===0){
        var decision=classifyIntent({via:'window-open'});
        recordDecision(decision,'window-open',
          decision.intent==='preview'?1:-1);
        if(decision.intent==='download'){
          consumeRecentIfUsed(decision);
          try{ bridge.clickDetected(
            href.indexOf('blob:')===0?'blob':'data',href,'',
            (blobs[href]&&blobs[href].size)||-1); }catch(e){}
          window.__shanevStartBlobDownload(
            href,'','explicit-navigation');
          return null;
        }
      }
    }catch(e){}
    return origWindowOpen.apply(this,arguments);
  };
}catch(e){}
// location.assign/replace(blob:) is preview navigation by
// default. Only a just-tapped explicit download control turns
// it into a download; otherwise the WebView displays it and
// native navigationIntent agrees (plain navigation = preview).
try{
  ['assign','replace'].forEach(function(method){
    var orig=location[method].bind(location);
    location[method]=function(url){
      try{
        var href=String(url||'');
        if(href.indexOf('blob:')===0||href.indexOf('data:')===0){
          var decision=classifyIntent({via:'location'});
          recordDecision(decision,'location',
            decision.intent==='preview'?1:-1);
          if(decision.intent==='download'){
            consumeRecentIfUsed(decision);
            window.__shanevStartBlobDownload(
              href,'','explicit-navigation');
            return;
          }
        }
      }catch(e){}
      return orig(url);
    };
  });
}catch(e){}
// Iframe/embed/object src=blob:/data: is the site's preview
// frame. Never intercept it; only log the preview decision
// (native rate-limits repeats) so latest.log proves the blob
// was shown, not downloaded.
function noteEmbed(el){
  try{
    if(!el||!el.tagName) return;
    var tag=el.tagName;
    if(tag!=='IFRAME'&&tag!=='EMBED'&&tag!=='OBJECT') return;
    var src=String(el.src||el.data||
      (el.getAttribute&&(el.getAttribute('src')||
        el.getAttribute('data')))||'');
    if(src.indexOf('blob:')===0||src.indexOf('data:')===0)
      recordDecision({intent:'preview',reason:'iframe-src'},
        'iframe-src',0);
  }catch(e){}
}
window.__shanevNoteEmbed=noteEmbed;
try{
  if(window.top===window){
    var scanEmbeds=function(){
      try{
        var els=document.querySelectorAll(
          'iframe,embed,object');
        for(var i=0;i<els.length;i++) noteEmbed(els[i]);
      }catch(e){}
    };
    if(typeof MutationObserver!=='undefined'){
      var embedObserver=new MutationObserver(function(muts){
        for(var i=0;i<muts.length;i++){
          noteEmbed(muts[i].target);
          var added=muts[i].addedNodes||[];
          for(var j=0;j<added.length;j++){
            noteEmbed(added[j]);
            try{
              if(added[j].querySelectorAll){
                var inner=added[j].querySelectorAll(
                  'iframe,embed,object');
                for(var k=0;k<inner.length;k++)
                  noteEmbed(inner[k]);
              }
            }catch(e){}
          }
        }
      });
      var observeEmbeds=function(){
        try{
          embedObserver.observe(
            document.documentElement||document,
            {subtree:true,childList:true,attributes:true,
             attributeFilter:['src','data']});
        }catch(e){}
        scanEmbeds();
      };
      if(document.documentElement) observeEmbeds();
      else document.addEventListener(
        'DOMContentLoaded',observeEmbeds);
    } else {
      document.addEventListener('DOMContentLoaded',scanEmbeds);
    }
  }
}catch(e){}
// Worker-created blob URLs: capture cannot run inside workers, so a
// blob URL minted there is not in this registry. Page fetch of it
// still works while unrevoked (stream fallback); log worker creation
// so a later captured-stage failure is explainable from latest.log.
try{
  var OrigWorker=window.Worker;
  if(OrigWorker){
    window.Worker=function(scriptURL,opts){
      try{ bridge.diag('worker',location.host); }catch(e){}
      return new OrigWorker(scriptURL,opts);
    };
    window.Worker.prototype=OrigWorker.prototype;
  }
}catch(e){}
// Record page-made requests that may produce a download.
function recordRequest(url,method,headers,body,contentType,source){
  try{
    bridge.recordRequest(String(url),String(method||'GET'),
      JSON.stringify(headers||{}),body||'',contentType||'',
      source||'fetch');
  }catch(e){}
}
try{
  var origFetch=window.fetch;
  window.fetch=function(input,init){
    try{
      var url=typeof input==='string'?input:(input&&input.url)||'';
      var method=(init&&init.method)||(input&&input.method)||'GET';
      var headers={};
      var h=(init&&init.headers)||(input&&input.headers);
      if(h){
        if(typeof h.forEach==='function') h.forEach(function(v,k){headers[k]=v;});
        else for(var k in h) headers[k]=h[k];
      }
      var body='';
      var ct=headers['content-type']||headers['Content-Type']||'';
      if(init&&typeof init.body==='string') body=init.body;
      else if(init&&init.body instanceof URLSearchParams){
        body=init.body.toString();
        if(!ct) ct='application/x-www-form-urlencoded';
      }
      if(String(method).toUpperCase()!=='GET'||headers['authorization']||headers['Authorization'])
        recordRequest(new URL(url,location.href).href,method,headers,body,ct,'fetch');
    }catch(e){}
    return origFetch.apply(this,arguments);
  };
}catch(e){}
try{
  var XHR=window.XMLHttpRequest;
  var origOpen=XHR.prototype.open;
  var origSetHeader=XHR.prototype.setRequestHeader;
  var origSend=XHR.prototype.send;
  XHR.prototype.open=function(method,url){
    this.__shanevReq={method:method,url:new URL(url,location.href).href,headers:{}};
    return origOpen.apply(this,arguments);
  };
  XHR.prototype.setRequestHeader=function(k,v){
    if(this.__shanevReq) this.__shanevReq.headers[k]=v;
    return origSetHeader.apply(this,arguments);
  };
  XHR.prototype.send=function(body){
    try{
      var r=this.__shanevReq;
      if(r&&(String(r.method).toUpperCase()!=='GET'||
          r.headers['authorization']||r.headers['Authorization'])){
        var text=typeof body==='string'?body:'';
        recordRequest(r.url,r.method,r.headers,text,
          r.headers['content-type']||r.headers['Content-Type']||'','xhr');
      }
    }catch(e){}
    return origSend.apply(this,arguments);
  };
}catch(e){}
// Form submissions: two-phase like clicks. Capture records the
// candidate; bubble records it natively only if the site did not
// preventDefault (an AJAX-handled form never navigates, so there is
// no attachment navigation to replay for). Navigation itself is
// untouched. If the response is an attachment, DownloadListener
// fires and native may replay the recorded POST once, after asking
// the user, because the original POST already reached the server.
var pendingForms=(typeof WeakMap!=='undefined')?new WeakMap():null;
var MULTIPART_CAP=32*1024*1024; // mirror DownloadLogic cap
var formCaptureSeq=0;
// Stream one captured File to native cache in 256 KB base64 chunks
// (same slice/arrayBuffer/FileReader pattern as blob capture).
// Sequential per form: parts in field order, one chunk in flight,
// so native writes stay ordered and a false return stops cleanly.
function streamFormFiles(id,files,index){
  if(index>=files.length) return;
  var part=files[index]; var blob=part.blob;
  var CHUNK=256*1024; var offset=0;
  function fail(){ bridge.failMultipartForm(id); }
  function nextPart(){ streamFormFiles(id,files,index+1); }
  function next(){
    if(offset>=blob.size){
      var cont=false;
      try{ cont=bridge.chunkMultipartFile(id,part.index,'',true); }
      catch(e){ fail(); return; }
      if(cont) nextPart();
      return;
    }
    var slice=blob.slice(offset,offset+CHUNK);
    offset+=CHUNK;
    var readSlice=slice.arrayBuffer?slice.arrayBuffer():
      new Promise(function(resolve,reject){
        var reader=new FileReader();
        reader.onload=function(){ resolve(reader.result); };
        reader.onerror=function(){ reject(reader.error); };
        reader.readAsArrayBuffer(slice);
      });
    readSlice.then(function(buf){
      var bytes=new Uint8Array(buf); var bin='';
      for(var i=0;i<bytes.length;i+=8192){
        bin+=String.fromCharCode.apply(null,
          bytes.subarray(i,i+8192));
      }
      var last=offset>=blob.size;
      var cont=false;
      try{ cont=bridge.chunkMultipartFile(id,part.index,btoa(bin),last); }
      catch(e){ fail(); return; }
      if(!cont) return; // native discarded/failed the capture
      if(last) nextPart(); else next();
    }).catch(function(){ fail(); });
  }
  next();
}
document.addEventListener('submit',function(ev){
  try{
    var form=ev.target;
    var submitter=ev.submitter||null;
    function override(attr,fallback){
      var v=submitter&&submitter.getAttribute?
        submitter.getAttribute(attr):null;
      return (v===null||v===undefined||v==='')?fallback:v;
    }
    var method=String(override('formmethod',form.method||'get'))
      .toUpperCase();
    if(method!=='POST'||!pendingForms) return;
    var actionUrl=new URL(
      override('formaction',form.action||location.href),
      location.href);
    actionUrl.hash=''; // fragments never reach DownloadListener
    var action=actionUrl.href;
    var enctype=String(override('formenctype',form.enctype||''))
      .toLowerCase();
    var fd;
    try{ fd=submitter?new FormData(form,submitter):new FormData(form); }
    catch(e){ fd=new FormData(form); }
    if(enctype.indexOf('multipart/form-data')!==0){
      var params=new URLSearchParams();
      fd.forEach(function(v,k){
        if(typeof v==='string') params.append(k,v); });
      pendingForms.set(ev,{action:action,body:params.toString()});
      return;
    }
    // Multipart: snapshot field order + File objects synchronously
    // (the form may be mutated/reset right after submit). Bytes
    // stream only in the bubble phase, once the site has NOT
    // preventDefaulted -- an AJAX-handled upload never has its
    // files copied into native cache at all.
    var parts=[]; var files=[]; var total=0;
    fd.forEach(function(v,k){
      if(typeof v==='string'){
        parts.push({t:'text',n:k,v:v});
      }else{
        var size=(v&&typeof v.size==='number')?v.size:0;
        total+=size;
        parts.push({t:'file',n:k,f:(v&&v.name)||'',
          m:(v&&v.type)||'application/octet-stream',s:size});
        files.push({index:parts.length-1,blob:v});
      }
    });
    pendingForms.set(ev,{action:action,multipart:true,parts:parts,
      files:files,total:total,oversize:total>MULTIPART_CAP});
  }catch(e){}
},true);
document.addEventListener('submit',function(ev){
  try{
    var cand=pendingForms?pendingForms.get(ev):null;
    if(!cand) return;
    pendingForms.delete(ev);
    if(ev.defaultPrevented) return;
    if(!cand.multipart){
      recordRequest(cand.action,'POST',{},cand.body,
        'application/x-www-form-urlencoded','form');
      return;
    }
    if(cand.oversize){
      // Honest refusal marker: if the answer is an attachment,
      // native explains instead of replaying without the files.
      bridge.recordFormCaptureFailure(cand.action,'oversize',
        cand.total);
      return;
    }
    var id=Date.now()*1000+(++formCaptureSeq%1000);
    var accepted=false;
    try{
      accepted=bridge.beginMultipartForm(id,cand.action,
        JSON.stringify(cand.parts));
    }catch(e){}
    if(!accepted){
      bridge.recordFormCaptureFailure(cand.action,'capture',
        cand.total);
      return;
    }
    // The attachment response (if any) does not unload this
    // document, so streaming continues after submit; if the site
    // answers with a page navigation instead, the capture simply
    // never completes and native discards the partial cache.
    streamFormFiles(id,cand.files,0);
  }catch(e){}
},false);
// Stream one Blob object to native cache in 256 KB base64 chunks.
// The loop is promise-driven (no timers), so a merely hidden frame
// keeps flowing; native return values stop the loop promptly when
// the download was cancelled or another frame won the same id.
window.__shanevStreamBlobObject=function(id,url,name,blob,strategy){
  var st=strategy||'B';
  var key=id+':'+st;
  if(streamingIds[key]) return;
  streamingIds[key]=true;
  function fail(stage,reason){
    delete streamingIds[key];
    try{bridge.onBlobError(id,stage,st,String(reason||stage).slice(0,120));}catch(e){}
  }
  var mime=blob.type||'application/octet-stream';
  var fileName=name||blob.name||'';
  var accepted=false;
  try{ accepted=bridge.beginBlob(id,fileName,mime,blob.size,st); }
  catch(e){ fail('captured','begin:'+(e&&e.name)); return; }
  if(!accepted){ delete streamingIds[key]; return; }
  var CHUNK=256*1024; var offset=0;
  function finish(){
    delete streamingIds[key];
    if(url) forget(url);
  }
  function next(){
    if(offset>=blob.size){
      try{ bridge.chunkBlob(id,'',true,st); }catch(e){}
      finish();
      return;
    }
    var slice=blob.slice(offset,offset+CHUNK);
    offset+=CHUNK;
    var readSlice=slice.arrayBuffer?slice.arrayBuffer():
      new Promise(function(resolve,reject){
        var reader=new FileReader();
        reader.onload=function(){ resolve(reader.result); };
        reader.onerror=function(){ reject(reader.error); };
        reader.readAsArrayBuffer(slice);
      });
    readSlice.then(function(buf){
      var bytes=new Uint8Array(buf); var bin='';
      for(var i=0;i<bytes.length;i+=8192){
        bin+=String.fromCharCode.apply(null,
          bytes.subarray(i,i+8192));
      }
      var last=offset>=blob.size;
      var cont=false;
      try{ cont=bridge.chunkBlob(id,btoa(bin),last,st); }
      catch(e){ fail('data','chunk:'+(e&&e.name)); return; }
      if(last||!cont){ finish(); return; }
      next();
    }).catch(function(e){ fail('data','read:'+(e&&e.name)); });
  }
  if(blob.size===0){
    try{ bridge.chunkBlob(id,'',true,st); }catch(e){}
    finish();
  } else next();
};
// Native retry / DownloadListener path, evaluated in main frame:
// re-run the whole strategy race (native dedupe/arbitration makes
// already-running attempts harmless).
window.__shanevStreamBlob=function(id,url,name){
  window.__shanevStartBlobDownload(url,name,'retry');
};
})();
""".trimIndent()
}

class FileDownloadBridge(
    private val view: WebView,
    private val context: Context,
    private val profileIdProvider: () -> String?,
    private val sourceLabel: String,
    private val askBeforeDownload: () -> Boolean,
    private val destination: () -> FileDownloads.DestinationConfig =
        { FileDownloads.DestinationConfig() }
) {
    private val main = Handler(Looper.getMainLooper())
    private val ids = FileDownloads.sharedIds
    private val active = FileDownloads.sharedActive
    private val recorded = ConcurrentHashMap<String, RecordedRequest>()
    private val multipartCaptures =
        ConcurrentHashMap<Long, MultipartCapture>()

    private data class RecordedRequest(
        val method: String, val headers: Map<String, String>,
        val body: String, val contentType: String, val at: Long,
        val source: String,
        // Multipart form replay payload (files in app-private cache)
        // or, when capture was refused/failed, the honest reason a
        // download for this URL must NOT be attempted any other way.
        val multipart: MultipartCapture? = null,
        val captureFailure: String? = null
    )

    /** One ordered field of a captured multipart form. */
    private sealed class FormPart(val name: String) {
        class Text(name: String, val value: String) : FormPart(name)
        class FilePart(
            name: String, val fileName: String, val mimeType: String,
            val declaredBytes: Long, val cacheFile: File
        ) : FormPart(name) {
            var out: OutputStream? = null
            @Volatile var receivedBytes: Long = 0
            @Volatile var done: Boolean = false
        }
    }

    /**
     * A multipart form captured at submit time. File bytes live only
     * in [cacheDir] under the app-private cache; text values only in
     * memory. Neither is ever logged. [cleanup] is idempotent and
     * runs on every exit: replay done/failed, dialog cancelled,
     * capture expired, superseded, or refused.
     */
    private class MultipartCapture(
        val id: Long, val action: String,
        val parts: List<FormPart>, val cacheDir: File,
        val totalFileBytes: Long
    ) {
        @Volatile var failure: String? = null
        @Volatile var discarded: Boolean = false
        private val settled = CountDownLatch(1)

        val fileParts: List<FormPart.FilePart> =
            parts.filterIsInstance<FormPart.FilePart>()
        val complete: Boolean
            get() = failure == null && !discarded &&
                fileParts.all { it.done }
        val receivedBytes: Long
            get() = fileParts.sumOf { it.receivedBytes }

        fun fileSummary(): List<DownloadLogic.CapturedFilePart> =
            fileParts.map {
                DownloadLogic.CapturedFilePart(
                    it.fileName, it.declaredBytes
                )
            }

        fun awaitSettled(timeoutMs: Long): Boolean =
            runCatching {
                settled.await(timeoutMs, TimeUnit.MILLISECONDS)
            }.getOrDefault(false)

        fun markSettled() {
            if (complete || failure != null || discarded) {
                settled.countDown()
            }
        }

        @Synchronized
        fun cleanup() {
            discarded = true
            fileParts.forEach { part ->
                runCatching { part.out?.close() }
                part.out = null
            }
            runCatching { cacheDir.deleteRecursively() }
            settled.countDown()
        }
    }

    /** Drop a recorded request, deleting any captured form files. */
    private fun discardRecorded(url: String, rec: RecordedRequest?) {
        if (rec == null) return
        recorded.remove(url, rec)
        rec.multipart?.let {
            multipartCaptures.remove(it.id, it)
            it.cleanup()
        }
    }

    /**
     * Expire stale recorded requests (form captures especially:
     * their cache files hold user upload data and must not outlive
     * the 120 s replay window by more than this sweep).
     */
    private fun pruneRecorded() {
        val cutoff = System.currentTimeMillis() - 120_000
        recorded.entries.filter { it.value.at < cutoff }
            .forEach { discardRecorded(it.key, it.value) }
        while (recorded.size > 32) {
            val oldest = recorded.entries.minByOrNull { it.value.at }
                ?: break
            discardRecorded(oldest.key, oldest.value)
        }
    }

    private fun log(stage: String, detail: String) =
        AppLog.log("download", "$stage $detail")

    // Bridge methods run on the JavaBridge thread: touching
    // view.url there throws CalledFromWrongThreadException,
    // which JS saw as a bare "Error" from requestBlobDownload
    // AFTER the entry/diag were created but BEFORE the id
    // returned, so no strategy ever started (device 20:00,
    // 0 bytes, waiting timeout, every attempt). Derive the
    // host from the blob URL itself: blob:https://host/id.
    private fun hostOf(url: String): String =
        DownloadLogic.originOf(url.removePrefix("blob:"))
            ?.host ?: "page"

    /**
     * Every download-ish anchor click, logged at detection time so
     * latest.log always shows the attempt even if a later stage
     * fails or the site handles saving itself. Host + file name
     * only; never the full URL/query.
     */
    @JavascriptInterface
    fun clickDetected(kind: String?, url: String?, name: String?, size: Long) {
        val safeName = DownloadLogic.sanitiseFileName(name, null)
        log(
            "detected",
            "click kind=${kind ?: "anchor"} " +
                "host=${hostOf(url ?: "")} name=$safeName"
        )
        // Immediate visible feedback (<300 ms): WAITING banner entry
        // before approval/streaming. Adopted by requestBlobDownload /
        // DownloadListener; expires quietly if the site saves itself.
        DownloadStore.detected(
            safeName.ifBlank { "file" }, sourceLabel, size
        )
    }

    /** Sanitised diagnostics from capture script (frame/worker/etc). */
    @JavascriptInterface
    fun diag(kind: String?, detail: String?) {
        val safe = (detail ?: "")
            .take(if (kind == "request-blob-threw") 400 else 80)
            .replace(Regex("[^A-Za-z0-9._: /|()=-]"), "_")
        val k = kind ?: "?"
        // Spam kinds (every shadow root / iframe / worker on
        // heavy pages) flooded the ring buffer and evicted the
        // [download] evidence. Rate-limit per kind+detail to
        // 1/min with a suppressed-count summary; download-ish
        // kinds always pass.
        val spammy = k in setOf(
            "shadow-root", "frame", "worker", "blob-register"
        )
        if (spammy) {
            val key = "$k|$safe|$sourceLabel"
            val now = System.currentTimeMillis()
            val last = FileDownloads.sharedDiagLast[key] ?: 0
            if (now - last < 60_000) {
                FileDownloads.sharedDiagSuppressed
                    .merge(key, 1) { a, b -> a + b }
                return
            }
            FileDownloads.sharedDiagLast[key] = now
            val suppressed =
                FileDownloads.sharedDiagSuppressed.remove(key) ?: 0
            log(
                "diag",
                "$k $safe surface=$sourceLabel" +
                    if (suppressed > 0) {
                        " suppressed=$suppressed"
                    } else ""
            )
            return
        }
        log("diag", "$k $safe surface=$sourceLabel")
    }

    /**
     * Preview-vs-download decision from the capture script.
     * [record] 1 = remember as recent intent for the navigation /
     * listener that follows, 0 = log only, -1 = clear remembered
     * intent (a final download decision supersedes a preview tap).
     * Iframe-src previews are rate-limited like other diag spam.
     */
    @JavascriptInterface
    fun intentDecision(
        decision: String?, reason: String?, via: String?,
        host: String?, record: Int
    ) {
        val intent = if (decision == "download") {
            DownloadLogic.BlobIntent.DOWNLOAD
        } else DownloadLogic.BlobIntent.PREVIEW
        val safeReason = (reason ?: "plain")
            .replace(Regex("[^A-Za-z0-9._-]"), "_").take(48)
        val safeVia = (via ?: "click")
            .replace(Regex("[^A-Za-z0-9._-]"), "_").take(32)
        val safeHost = (host ?: "page")
            .replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        when {
            record > 0 -> FileDownloads.recordIntent(
                view, intent, safeReason
            )
            record < 0 -> FileDownloads.clearRecentIntent(view)
        }
        if (safeVia == "iframe-src" || safeVia == "embed-src") {
            val key = "intent|$safeVia|$safeHost|$sourceLabel"
            val now = System.currentTimeMillis()
            val last = FileDownloads.sharedDiagLast[key] ?: 0
            if (now - last < 60_000) {
                FileDownloads.sharedDiagSuppressed
                    .merge(key, 1) { a, b -> a + b }
                return
            }
            FileDownloads.sharedDiagLast[key] = now
            val suppressed =
                FileDownloads.sharedDiagSuppressed.remove(key) ?: 0
            FileDownloads.logIntent(
                DownloadLogic.IntentDecision(intent, safeReason),
                safeVia,
                safeHost +
                    if (suppressed > 0) {
                        " suppressed=$suppressed"
                    } else "",
                sourceLabel
            )
            return
        }
        FileDownloads.logIntent(
            DownloadLogic.IntentDecision(intent, safeReason),
            safeVia, safeHost, sourceLabel
        )
    }

    /** "download:reason" / "preview:reason" / "" for JS frames. */
    @JavascriptInterface
    fun recentIntent(): String {
        val intent = FileDownloads.peekRecentIntent(view)
            ?: return ""
        return intent.decision.name.lowercase() +
            ":" + intent.reason
    }

    @JavascriptInterface
    fun consumeIntent() {
        FileDownloads.clearRecentIntent(view)
    }

    // REMOVE-AFTER-PROOF: strategy race arbitration helpers.
    private fun attemptKey(id: Long, strategy: String) =
        "$id:$strategy"

    private fun diagEntry(id: Long, event: String) {
        blobEntries[id]?.let { DownloadStore.diag(it, event) }
            ?: log("diag", "blob id=$id $event")
    }

    private fun cancelAttempts(id: Long, except: String? = null) {
        FileDownloads.sharedAttempts.entries
            .filter { it.key.startsWith("$id:") &&
                it.value.strategy != except }
            .forEach { (key, attempt) ->
                FileDownloads.sharedAttempts.remove(key)
                synchronized(attempt) {
                    if (!attempt.captureDone) {
                        attempt.done = true
                        discardActive(attempt)
                    }
                }
                diagEntry(
                    id,
                    "strategy ${attempt.strategy} cancelled " +
                        "bytes=${attempt.receivedBytes}/" +
                        "${attempt.totalBytes} " +
                        "chunks=${attempt.chunkCount}"
                )
            }
    }

    /** Mark a strategy failed; final error only if all failed. */
    private fun strategyFailed(
        id: Long, strategy: String, stage: String, reason: String
    ) {
        if (FileDownloads.sharedWinner.containsKey(id)) {
            diagEntry(
                id,
                "strategy $strategy late-fail ignored " +
                    "winner=${FileDownloads.sharedWinner[id]} " +
                    "reason=$reason"
            )
            return
        }
        val failed = FileDownloads.sharedFailedStrategies
            .computeIfAbsent(id) {
                Collections.newSetFromMap(
                    ConcurrentHashMap<String, Boolean>()
                )
            }
        failed.add(strategy)
        diagEntry(
            id,
            "strategy $strategy FAILED stage=$stage reason=$reason " +
                "failed=${failed.sorted()} expected=" +
                "${FileDownloads.sharedExpected[id]?.sorted()}"
        )
        val expected = (FileDownloads.sharedExpected[id]
            ?: setOf("B", "C")) - "E"
        val activeAttempts = FileDownloads.sharedAttempts.keys
            .count { it.startsWith("$id:") }
        if (DownloadLogic.allStrategiesFailed(
                expected, failed, activeAttempts,
                FileDownloads.sharedWinner.containsKey(id)
            )
        ) {
            val entryId = blobEntries[id]
            diagEntry(id, "ALL strategies failed stage=$stage")
            entryId?.let {
                DownloadStore.error(
                    it, stage,
                    "All download strategies failed " +
                        "(${failed.sorted().joinToString(",")})"
                )
            }
            FileDownloads.toast(
                context, "Could not save the file ($stage stage)."
            )
        }
    }

    @JavascriptInterface
    fun strategyDiag(
        id: Long, strategy: String?, event: String?, detail: String?
    ) {
        val safe = (detail ?: "").take(100)
            .replace(Regex("[^A-Za-z0-9._: /=-]"), "_")
        diagEntry(
            id,
            "strategy ${strategy ?: "?"} ${event ?: "?"} $safe"
        )
    }

    @JavascriptInterface
    fun strategyState(id: Long, strategy: String?): Int = when {
        FileDownloads.sharedWinner[id] == strategy -> 1
        FileDownloads.sharedAttempts
            .containsKey(attemptKey(id, strategy ?: "B")) -> 1
        FileDownloads.sharedFailedStrategies[id]
            ?.contains(strategy) == true -> 2
        blobEntries.containsKey(id) -> 0
        else -> 2
    }

    // Save-approval state per blob download id: 0 decision pending
    // (dialog/SAF picker), 1 approved, -1 cancelled. Capture into
    // cache no longer waits for this: it starts at click time, in
    // parallel with the dialog, and only the native copy to
    // Downloads is gated. (The old design polled approval from JS
    // in the originating frame; a closing panel/hidden frame killed
    // that interval and the transfer never started or stopped.)
    private val approvals = FileDownloads.sharedApprovals
    private val blobEntries = FileDownloads.sharedBlobEntries
    private val recentBlobUrls = FileDownloads.sharedRecentBlobUrls

    /** Kept for documents still running the previous capture script. */
    @JavascriptInterface
    fun pollBlobApproval(id: Long): Int {
        val state = approvals[id] ?: return -1
        if (state != 0) approvals.remove(id)
        return state
    }

    /**
     * Capture state for the iframe->top transfer fallback and the
     * stream ack-retry: 0 nobody began, 1 begun (or finished --
     * beginSeen is retained, pruned by age, so a late timer in a
     * throttled frame cannot re-stream a completed download),
     * 2 cancelled/unknown.
     */
    @JavascriptInterface
    fun blobCaptureState(id: Long): Int = when {
        FileDownloads.sharedBeginSeen.contains(id) -> 1
        active.containsKey(id) -> 1
        approvals[id] == -1 -> 2
        blobEntries.containsKey(id) -> 0
        else -> 2
    }

    // ---- JS -> native: captured blob/data anchor download ----
    /**
     * Called from the frame that owns the blob. Returns the download
     * id (>0) for JS approval polling, or -1 when deduped: anchor
     * click capture AND DownloadListener both fire for the same blob
     * (device log showed download.png saved twice), so the same URL
     * within 3 s is one download.
     */
    @JavascriptInterface
    fun requestBlobDownload(
        url: String, suggestedName: String?, via: String?, size: Long
    ): Long = requestBlobDownload(url, suggestedName, via, size, "B,C")

    @JavascriptInterface
    fun requestBlobDownload(
        url: String, suggestedName: String?, via: String?, size: Long,
        strategies: String?
    ): Long = try {
        requestBlobDownloadInner(url, suggestedName, via, size, strategies)
    } catch (e: Throwable) {
        // A native throw here reaches JS as a bare "Error" and
        // kills every strategy before any byte moves (device
        // 20:00). Log class+message+top frames, fail the entry
        // clearly, return -2 so JS does not call it deduped.
        val frames = e.stackTrace.take(4)
            .joinToString(" / ") {
                "${it.className.substringAfterLast('.')}." +
                    "${it.methodName}:${it.lineNumber}"
            }
        log(
            "failed",
            "request-blob native-threw " +
                "${e.javaClass.simpleName}: ${e.message} | $frames"
        )
        runCatching {
            val entryId = DownloadStore.begin(
                suggestedName?.takeIf { it.isNotBlank() } ?: "file",
                sourceLabel, totalBytes = size,
                waitingFor = "page to send the file"
            )
            DownloadStore.error(
                entryId, "captured",
                "Download could not start " +
                    "(${e.javaClass.simpleName}). Tap Retry."
            )
        }
        -2
    }

    private fun requestBlobDownloadInner(
        url: String, suggestedName: String?, via: String?, size: Long,
        strategies: String?
    ): Long {
        val now = System.currentTimeMillis()
        val previous = recentBlobUrls.put(url, now)
        if (previous != null && now - previous < 3_000) {
            log("deduped", "blob via=${via ?: "click"}")
            return -1
        }
        if (recentBlobUrls.size > 64) {
            recentBlobUrls.entries
                .removeIf { now - it.value > 10_000 }
        }
        val id = ids.incrementAndGet()
        approvals[id] = 0
        val entryId = DownloadStore.begin(
            suggestedName?.takeIf { it.isNotBlank() } ?: "file",
            sourceLabel, totalBytes = size,
            waitingFor = "page to send the file"
        )
        blobEntries[id] = entryId
        // REMOVE-AFTER-PROOF: expected strategy set for race.
        FileDownloads.sharedExpected[id] =
            DownloadLogic.parseStrategies(strategies)
        DownloadStore.diag(
            entryId,
            "click detected via=${via ?: "click"} size=$size " +
                "strategies=" +
                "${FileDownloads.sharedExpected[id]?.sorted()}"
        )
        DownloadStore.registerCancel(entryId) {
            approvals[id] = -1
            cancelAttempts(id)
            active.remove(id)?.let { entry ->
                synchronized(entry) {
                    entry.done = true
                    discardActive(entry)
                }
            }
            log("cancelled", "blob id=$id by user")
        }
        DownloadStore.registerRetry(entryId) {
            recentBlobUrls.remove(url)
            main.post {
                FileDownloads.requestBlob(
                    view, url, suggestedName, "retry"
                )
            }
        }
        // 20 s WAITING watchdog: if no strategy produced a
        // winner (bridge dead, frame gone, dialog never settled),
        // retry once through another start path, then error
        // clearly. Cache/approval state is preserved for Retry.
        DownloadStore.registerWaitingWatchdog(entryId) { entry ->
            when {
                FileDownloads.sharedDialogPending.contains(id) -> {
                    FileDownloads.sharedDialogPending.remove(id)
                    DownloadStore.error(
                        entryId, "waiting",
                        "Download approval was not answered in " +
                            "20s. Tap Retry to try again."
                    )
                    true
                }
                FileDownloads.sharedWinner.containsKey(id) ||
                    active.containsKey(id) -> {
                    // Captured, waiting on approval/location:
                    // do not re-download; surface a clear error,
                    // cache kept, Retry reopens save choice.
                    DownloadStore.error(
                        entryId, "waiting",
                        "File captured but save was not confirmed " +
                            "in 20s. Tap Retry to choose where " +
                            "to save it."
                    )
                    true
                }
                entry.autoRetryCount <
                    DownloadStateLogic.MAX_AUTO_RETRIES -> {
                    log(
                        "waiting-timeout",
                        "blob id=$id retrying other strategy"
                    )
                    recentBlobUrls.remove(url)
                    approvals[id] = -1
                    cancelAttempts(id)
                    DownloadStore.retry(entryId, automatic = true)
                    true
                }
                else -> false
            }
        }
        log(
            "waiting",
            "blob id=$id via=${via ?: "click"} " +
                "host=${hostOf(url)} size=$size " +
                "ask=${askBeforeDownload()}"
        )
        // Capture starts as soon as this call returns to JS,
        // whichever way the save decision goes; the ack watchdog
        // therefore arms now, not after the dialog.
        scheduleAckWatchdog(id, url, suggestedName, entryId)
        val dest = destination()
        log(
            "storage",
            "destination mode=${dest.mode} blob id=$id"
        )
        if (dest.mode == DownloadDestinationMode.ASK) {
            // Capture first, ask where to put it afterwards --
            // exactly what the user asked for. Approval stays
            // pending; chunkBlob launches the SAF picker when
            // the bytes are safely in native cache.
            log("waiting", "blob id=$id destination=ask-after-capture")
            return id
        }
        if (!askBeforeDownload()) {
            approvals[id] = 1
            log("approved", "blob id=$id auto")
            return id
        }
        FileDownloads.sharedDialogPending.add(id)
        DownloadStore.stage(
            entryId, "waiting",
            waitingFor = "download approval"
        )
        main.post {
            confirmIfNeeded(
                suggestedName?.takeIf { it.isNotBlank() } ?: "file",
                onApproved = { chooseLocation ->
                    FileDownloads.sharedDialogPending.remove(id)
                    log("approved", "blob id=$id dialog")
                    if (chooseLocation) {
                        approveBlobToSaf(id, suggestedName)
                    } else {
                        approvals[id] = 1
                        maybeStartSave(id)
                    }
                },
                onCancelled = {
                    FileDownloads.sharedDialogPending.remove(id)
                    approvals[id] = -1
                    cancelAttempts(id)
                    active.remove(id)?.let { entry ->
                        synchronized(entry) {
                            entry.done = true
                            discardActive(entry)
                        }
                    }
                    DownloadStore.cancelled(entryId)
                    log("cancelled", "blob id=$id")
                }
            )
        }
        return id
    }

    /**
     * No beginBlob ack in 3 s (transfer lost AND originating frame
     * gone, or fetch hung): retry the start once from the main
     * frame (dedupe cleared), then fail the entry honestly instead
     * of leaving it at Waiting until a stall label. Runs on main.
     */
    private fun scheduleAckWatchdog(
        id: Long, url: String, name: String?, entryId: Long
    ) {
        main.postDelayed({
            if (FileDownloads.sharedBeginSeen.contains(id)) return@postDelayed
            val entry = DownloadStore.entry(entryId)
            if (entry == null || !entry.status.active) return@postDelayed
            val retries =
                FileDownloads.sharedAckRetries[entryId] ?: 0
            log(
                "ack-missing",
                "blob id=$id entry=$entryId retries=$retries"
            )
            if (retries < 1) {
                FileDownloads.sharedAckRetries[entryId] =
                    retries + 1
                recentBlobUrls.remove(url)
                // Retire the old id: if its frame later delivers
                // anyway, beginBlob rejects it instead of running
                // a second capture into the same entry.
                approvals[id] = -1
                FileDownloads.requestBlob(
                    view, url, name, "retry"
                )
            } else {
                approvals[id] = -1
                FileDownloads.sharedAckRetries.remove(entryId)
                DownloadStore.error(
                    entryId, "captured",
                    "The page did not start sending the file " +
                        "after a retry. Tap Retry or download " +
                        "it again from the page."
                )
            }
        }, 3_000)
    }

    private fun approveBlobToSaf(id: Long, name: String?) {
        val activity = context as? MainActivity
        if (activity == null) {
            // No picker possible: fall back to automatic saving
            // rather than stranding a captured file.
            log("storage", "saf picker unavailable blob id=$id auto")
            approvals[id] = 1
            maybeStartSave(id)
            return
        }
        val fileName = DownloadLogic.sanitiseFileName(name, null)
        DownloadStore.registerRetry(blobEntries[id] ?: -1) {
            approvals[id] = 0
            approveBlobToSaf(id, name)
        }
        activity.launchCreateDocument(fileName, "*/*") { uri ->
            if (uri == null) {
                // Picker cancelled: the captured cache is KEPT.
                // Retry reopens the picker; nothing is discarded
                // just because a location was not chosen yet.
                approvals[id] = 0
                blobEntries[id]?.let { entryId ->
                    DownloadStore.error(
                        entryId, "storage",
                        "No save location chosen. " +
                            "Tap Retry to choose where to save " +
                            fileName
                    )
                }
                log("waiting", "saf picker cancelled blob id=$id cache kept")
            } else {
                safTargets[id] = uri
                approvals[id] = 1
                log("approved", "blob id=$id saf")
                maybeStartSave(id)
            }
        }
    }

    private val safTargets = FileDownloads.sharedSafTargets

    /** Close + delete a capture cache file. Caller holds the lock. */
    private fun discardActive(entry: FileDownloads.ActiveBlob) {
        runCatching { entry.out.close() }
        runCatching { entry.cacheFile.delete() }
    }

    /**
     * JS (originating frame, or top frame after transfer) starts
     * capture. Returns false when JS must not stream: unknown or
     * retired id, cancelled, or another frame already capturing
     * this id/entry (transfer + local fallback race, ack-retry).
     * Bytes go to app-private cache, never straight to MediaStore:
     * the frame only has to survive a fast local write, and the
     * Downloads copy afterwards is pure native.
     */
    @JavascriptInterface
    fun beginBlob(
        id: Long, name: String?, mime: String?, size: Long
    ): Boolean = beginBlob(id, name, mime, size, "B")

    /**
     * REMOVE-AFTER-PROOF: one labelled capture attempt. Parallel
     * attempts each write their own cache file; first verified
     * complete attempt wins (see chunkBlob promotion).
     */
    @JavascriptInterface
    fun beginBlob(
        id: Long, name: String?, mime: String?, size: Long,
        strategy: String?
    ): Boolean {
        val st = strategy?.uppercase()
            ?.takeIf { it in DownloadLogic.CAPTURE_STRATEGIES } ?: "B"
        val entryId = blobEntries[id]
        if (entryId == null || approvals[id] == -1) {
            diagEntry(id, "strategy $st begin-rejected unknown/cancelled")
            return false
        }
        if (FileDownloads.sharedWinner.containsKey(id)) {
            diagEntry(
                id,
                "strategy $st begin-rejected winner=" +
                    "${FileDownloads.sharedWinner[id]}"
            )
            return false
        }
        val key = attemptKey(id, st)
        if (FileDownloads.sharedAttempts.containsKey(key)) {
            diagEntry(id, "strategy $st begin-duplicate")
            return false
        }
        FileDownloads.sharedBeginSeen.add(id)
        blobEntries[id]?.let {
            FileDownloads.sharedAckRetries.remove(it)
        }
        if (FileDownloads.sharedBeginSeen.size > 128) {
            FileDownloads.sharedBeginSeen.removeIf { it < id - 64 }
        }
        val mimeType = mime?.takeIf { it.isNotBlank() }
            ?: "application/octet-stream"
        val fileName = DownloadLogic.sanitiseFileName(name, mimeType)
        return runCatching {
            val dir = File(context.cacheDir, "shanev-downloads")
            dir.mkdirs()
            val cacheFile = File.createTempFile(
                "blob-$id-$st-", ".part", dir
            )
            val out = BufferedOutputStream(
                FileOutputStream(cacheFile), 256 * 1024
            )
            FileDownloads.sharedAttempts[key] =
                FileDownloads.ActiveBlob(
                    fileName, mimeType, cacheFile, out, entryId, size,
                    strategy = st
                )
            DownloadStore.rename(entryId, fileName, mimeType)
            DownloadStore.stage(
                entryId, "capture", "Downloads/$fileName"
            )
            DownloadStore.progress(entryId, 0, size, stage = "capture")
            diagEntry(
                id,
                "strategy $st begin name=$fileName mime=$mimeType " +
                    "size=$size"
            )
            true
        }.getOrElse { e ->
            diagEntry(
                id,
                "strategy $st begin FAILED " +
                    "${e.javaClass.simpleName}:${e.message?.take(80)}"
            )
            strategyFailed(id, st, "storage", "capture-cache")
            false
        }
    }

    @JavascriptInterface
    fun chunkBlob(
        id: Long, base64Chunk: String?, isLast: Boolean
    ): Boolean = chunkBlob(id, base64Chunk, isLast, "B")

    /**
     * REMOVE-AFTER-PROOF: chunk for one labelled attempt. First
     * byte, chunk count and completion are logged per strategy;
     * first complete+size-verified attempt is promoted to the
     * winner and every other attempt is cancelled/deleted.
     */
    @JavascriptInterface
    fun chunkBlob(
        id: Long, base64Chunk: String?, isLast: Boolean,
        strategy: String?
    ): Boolean {
        val st = strategy?.uppercase()
            ?.takeIf { it in DownloadLogic.CAPTURE_STRATEGIES } ?: "B"
        val key = attemptKey(id, st)
        val entry = FileDownloads.sharedAttempts[key] ?: run {
            // Winner already promoted: losers stop here.
            return false
        }
        synchronized(entry) {
            if (entry.done || entry.captureDone) return false
            return runCatching {
                if (!base64Chunk.isNullOrEmpty()) {
                    val bytes = Base64.decode(
                        base64Chunk, Base64.DEFAULT
                    )
                    entry.out.write(bytes)
                    entry.receivedBytes += bytes.size
                    entry.chunkCount++
                    DownloadStore.chunkSeen(entry.entryId)
                    DownloadStore.progress(
                        entry.entryId, entry.receivedBytes,
                        entry.totalBytes, stage = "capture"
                    )
                    if (entry.chunkCount == 1L) {
                        diagEntry(
                            id,
                            "strategy $st first-byte " +
                                "bytes=${entry.receivedBytes}/" +
                                "${entry.totalBytes}"
                        )
                    }
                    if (entry.chunkCount == 1L || isLast ||
                        entry.receivedBytes - entry.lastLoggedBytes >=
                        1024 * 1024
                    ) {
                        entry.lastLoggedBytes = entry.receivedBytes
                        diagEntry(
                            id,
                            "strategy $st streaming " +
                                "bytes=${entry.receivedBytes}/" +
                                "${entry.totalBytes} " +
                                "chunks=${entry.chunkCount}"
                        )
                    }
                }
                if (!isLast) return@runCatching true
                entry.captureDone = true
                entry.out.flush()
                entry.out.close()
                diagEntry(
                    id,
                    "strategy $st capture-done " +
                        "bytes=${entry.receivedBytes}/" +
                        "${entry.totalBytes} " +
                        "chunks=${entry.chunkCount}"
                )
                if (entry.totalBytes > 0 &&
                    entry.receivedBytes != entry.totalBytes
                ) {
                    FileDownloads.sharedAttempts.remove(key)
                    entry.done = true
                    discardActive(entry)
                    strategyFailed(
                        id, st, "data",
                        "incomplete ${entry.receivedBytes}/" +
                            "${entry.totalBytes}"
                    )
                    return@runCatching false
                }
                // Winner promotion: exactly one strategy wins.
                synchronized(FileDownloads.sharedWinner) {
                    if (FileDownloads.sharedWinner.containsKey(id)) {
                        FileDownloads.sharedAttempts.remove(key)
                        entry.done = true
                        discardActive(entry)
                        diagEntry(
                            id,
                            "strategy $st completed but lost to " +
                                "${FileDownloads.sharedWinner[id]}"
                        )
                        return@runCatching false
                    }
                    FileDownloads.sharedWinner[id] = st
                }
                FileDownloads.sharedAttempts.remove(key)
                active[id] = entry
                DownloadStore.strategyWinner(entry.entryId, st)
                diagEntry(
                    id,
                    "strategy $st WINNER bytes=${entry.receivedBytes} " +
                        "chunks=${entry.chunkCount} " +
                        "elapsedMs=" +
                        "${System.currentTimeMillis() - entry.startedAt}"
                )
                cancelAttempts(id, except = st)
                DownloadStore.registerRetry(entry.entryId) {
                    if (!entry.cacheFile.exists()) {
                        DownloadStore.error(
                            entry.entryId, "captured",
                            "Temporary file is gone; " +
                                "download it again from the page"
                        )
                        return@registerRetry
                    }
                    approvals[id] = 1
                    entry.saveStarted = false
                    entry.done = false
                    if (active[id] == null) active[id] = entry
                    maybeStartSave(id)
                }
                if (approvals[id] == 1) {
                    maybeStartSave(id)
                } else if (approvals[id] == 0 &&
                    destination().mode ==
                    DownloadDestinationMode.ASK
                ) {
                    DownloadStore.stage(
                        entry.entryId, "waiting",
                        waitingFor = "you to choose a save location"
                    )
                    diagEntry(id, "captured winner=$st asking destination")
                    main.post { approveBlobToSaf(id, entry.fileName) }
                } else if (approvals[id] == 0) {
                    DownloadStore.stage(
                        entry.entryId, "waiting",
                        waitingFor = "download approval"
                    )
                    diagEntry(
                        id,
                        "captured winner=$st waiting approval " +
                            "bytes=${entry.receivedBytes}"
                    )
                } else {
                    entry.done = true
                    active.remove(id)
                    discardActive(entry)
                }
                false
            }.getOrElse { e ->
                FileDownloads.sharedAttempts.remove(key)
                entry.done = true
                discardActive(entry)
                strategyFailed(
                    id, st, "data",
                    "${e.javaClass.simpleName}:" +
                        "${e.message?.take(80)} " +
                        "bytes=${entry.receivedBytes}/" +
                        "${entry.totalBytes} " +
                        "chunks=${entry.chunkCount}"
                )
                false
            }
        }
    }

    /** Start the native cache -> Downloads copy when both gates open. */
    private fun maybeStartSave(id: Long) {
        val entry = active[id] ?: return
        synchronized(entry) {
            if (!entry.captureDone || entry.saveStarted ||
                entry.done || approvals[id] != 1
            ) return
            entry.saveStarted = true
        }
        Thread { saveCapturedBlob(id, entry) }.start()
    }

    /**
     * Copy the captured cache file to Downloads (MediaStore
     * IS_PENDING) or the SAF-chosen document. Pure native: panel,
     * iframe and even the whole page may close during this phase.
     * On failure the cache file is kept so Retry re-copies without
     * needing the page again.
     */
    private fun saveCapturedBlob(
        id: Long, entry: FileDownloads.ActiveBlob
    ) {
        val safUri = entry.safUri ?: safTargets.remove(id)
            .also { entry.safUri = it }
        saveCacheFile(
            entryId = entry.entryId,
            fileName = entry.fileName,
            mimeType = entry.mimeType,
            cacheFile = entry.cacheFile,
            totalBytes = entry.receivedBytes,
            chosenDocument = safUri,
            isCancelled = { entry.done },
            onSaved = { copied, path, uri ->
                active.remove(id)
                discardActive(entry)
                log("saved", "blob id=$id ${entry.fileName} bytes=$copied path=$path")
                DownloadStore.done(
                    entry.entryId, path, uri, entry.mimeType, copied
                )
                FileDownloads.toast(
                    context, "Saved ${entry.fileName} to $path"
                )
            },
            onAskUser = {
                // Every automatic destination refused; cache is
                // intact, ask the user where to put it.
                entry.saveStarted = false
                approvals[id] = 0
                main.post {
                    showChooseLocationDialog(id, entry)
                }
            },
            onFailed = { message ->
                entry.saveStarted = false
                DownloadStore.error(entry.entryId, "storage", message)
                FileDownloads.toast(context, message)
            }
        )
        if (entry.done) {
            active.remove(id)
            discardActive(entry)
            log("cancelled", "blob id=$id during saving")
        }
    }

    /** Post-capture "choose where to save" dialog; cache kept. */
    private fun showChooseLocationDialog(
        id: Long, entry: FileDownloads.ActiveBlob
    ) {
        DownloadStore.stage(
            entry.entryId, "waiting",
            waitingFor = "you to choose a save location"
        )
        DownloadStore.registerRetry(entry.entryId) {
            approvals[id] = 0
            approveBlobToSaf(id, entry.fileName)
        }
        var settled = false
        runCatching {
            AlertDialog.Builder(context)
                .setTitle("Choose where to save")
                .setMessage(
                    "${entry.fileName} is downloaded but could " +
                        "not be saved to Downloads automatically. " +
                        "Choose a location to finish saving it."
                )
                .setPositiveButton("Choose location") { _, _ ->
                    if (!settled) {
                        settled = true
                        approveBlobToSaf(id, entry.fileName)
                    }
                }
                .setNegativeButton("Later") { _, _ ->
                    if (!settled) {
                        settled = true
                        DownloadStore.error(
                            entry.entryId, "storage",
                            "Not saved yet. Tap Retry to choose " +
                                "where to save ${entry.fileName}"
                        )
                    }
                }
                .setOnCancelListener {
                    if (!settled) {
                        settled = true
                        DownloadStore.error(
                            entry.entryId, "storage",
                            "Not saved yet. Tap Retry to choose " +
                                "where to save ${entry.fileName}"
                        )
                    }
                }
                .show()
        }.onFailure {
            // No window: go straight to the SAF picker queue.
            approveBlobToSaf(id, entry.fileName)
        }
    }

    /**
     * Copy a captured cache file through the layered destination
     * chain. Each attempt is logged with its target and result;
     * a failed attempt deletes only its own partial target, never
     * the cache. ASK_USER is reported via [onAskUser] with the
     * cache intact. Runs on a worker thread.
     */
    private fun saveCacheFile(
        entryId: Long, fileName: String, mimeType: String,
        cacheFile: File, totalBytes: Long, chosenDocument: Uri?,
        isCancelled: () -> Boolean,
        onSaved: (Long, String, Uri?) -> Unit,
        onAskUser: () -> Unit,
        onFailed: (String) -> Unit
    ) {
        val dest = destination()
        val folderUri = dest.folderUri.takeIf { it.isNotBlank() }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val attempts = DownloadLogic.saveAttempts(
            dest.mode.name, chosenDocument != null, folderUri != null
        )
        log(
            "storage",
            "save file=$fileName bytes=$totalBytes mode=${dest.mode} " +
                "attempts=${attempts.joinToString(",")}"
        )
        // REMOVE-AFTER-PROOF: save attempts labelled S1..Sn in
        // order; keep only the destination that proves to work.
        DownloadStore.diag(
            entryId,
            "save start file=$fileName bytes=$totalBytes " +
                "mode=${dest.mode} attempts=" +
                attempts.mapIndexed { i, a -> "S${i + 1}=$a" }
                    .joinToString(",")
        )
        var lastError: String? = null
        for ((attemptIndex, attempt) in attempts.withIndex()) {
            val label = "S${attemptIndex + 1}"
            if (isCancelled()) return
            if (attempt == DownloadLogic.SaveAttempt.ASK_USER) {
                DownloadStore.diag(
                    entryId, "save $label=$attempt ask-user"
                )
                onAskUser()
                return
            }
            var pending: FileDownloads.PendingFile? = null
            val result = runCatching {
                val target = when (attempt) {
                    DownloadLogic.SaveAttempt.CHOSEN_DOCUMENT ->
                        FileDownloads.openChosenDocumentTarget(
                            context, chosenDocument!!, fileName
                        )
                    DownloadLogic.SaveAttempt.CHOSEN_FOLDER ->
                        FileDownloads.openFolderTarget(
                            context, folderUri!!, fileName,
                            mimeType, dest.folderLabel
                        )
                    DownloadLogic.SaveAttempt.MEDIASTORE_DOWNLOADS ->
                        FileDownloads.openDownloadsTarget(
                            context, fileName, mimeType
                        )
                    DownloadLogic.SaveAttempt.APP_EXTERNAL_DOWNLOADS ->
                        FileDownloads.openAppExternalTarget(
                            context, fileName
                        )
                    DownloadLogic.SaveAttempt.ASK_USER ->
                        error("unreachable")
                }
                pending = target
                DownloadStore.stage(entryId, "saving", target.displayPath)
                DownloadStore.savingProgress(entryId, 0, totalBytes)
                var copied = 0L
                var lastLogged = 0L
                FileInputStream(cacheFile).use { input ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        if (isCancelled()) error("cancelled")
                        val read = input.read(buffer)
                        if (read < 0) break
                        target.out.write(buffer, 0, read)
                        copied += read
                        DownloadStore.savingProgress(
                            entryId, copied, totalBytes
                        )
                        if (copied - lastLogged >= 1024 * 1024 ||
                            copied == totalBytes
                        ) {
                            lastLogged = copied
                            DownloadStore.diag(
                                entryId,
                                "save $label=$attempt " +
                                    "bytes=$copied/$totalBytes " +
                                    "path=${target.displayPath}"
                            )
                        }
                    }
                }
                check(copied == totalBytes || totalBytes <= 0) {
                    "storage: copied $copied of $totalBytes bytes"
                }
                FileDownloads.finishTarget(context, target)
                pending = null
                Triple(copied, target.displayPath, target.uri)
            }
            result.onSuccess { (copied, path, uri) ->
                DownloadStore.diag(
                    entryId,
                    "save $label=$attempt SAVED path=$path " +
                        "bytes=$copied"
                )
                onSaved(copied, path, uri)
                return
            }.onFailure { e ->
                FileDownloads.discardTarget(context, pending)
                if (isCancelled()) return
                lastError = e.message
                DownloadStore.diag(
                    entryId,
                    "save $label=$attempt FAILED " +
                        "${e.javaClass.simpleName}:" +
                        "${e.message?.take(100)}"
                )
            }
        }
        onFailed(
            "Could not save $fileName to any location" +
                (lastError?.let { " ($it)" } ?: "")
        )
    }

    @JavascriptInterface
    fun onBlobError(id: Long, stage: String?) =
        onBlobError(id, stage, "B", "")

    /**
     * REMOVE-AFTER-PROOF: one strategy failed. Other attempts keep
     * racing; final error only when every expected strategy has
     * failed (see strategyFailed).
     */
    @JavascriptInterface
    fun onBlobError(
        id: Long, stage: String?, strategy: String?, detail: String?
    ) {
        val st = strategy?.uppercase()
            ?.takeIf { it in DownloadLogic.CAPTURE_STRATEGIES } ?: "B"
        val key = attemptKey(id, st)
        val attempt = FileDownloads.sharedAttempts.remove(key)
        if (attempt != null) {
            synchronized(attempt) {
                if (!attempt.captureDone) {
                    attempt.done = true
                    discardActive(attempt)
                }
            }
        }
        val safe = (detail ?: "").take(100)
            .replace(Regex("[^A-Za-z0-9._: /=-]"), "_")
        strategyFailed(
            id, st, stage ?: "captured",
            safe.ifBlank { "js-error" } +
                " bytes=${attempt?.receivedBytes ?: 0}/" +
                "${attempt?.totalBytes ?: -1} " +
                "chunks=${attempt?.chunkCount ?: 0}"
        )
    }

    // ---- JS -> native: recorded page request (POST / auth headers) ----
    @JavascriptInterface
    fun recordRequest(
        url: String, method: String, headersJson: String,
        body: String?, contentType: String?, source: String?
    ) {
        runCatching {
            val json = JSONObject(headersJson)
            val headers = mutableMapOf<String, String>()
            json.keys().forEach { key ->
                // Never store hop-by-hop / cookie headers from the page;
                // cookies come from the profile jar only.
                if (!key.equals("cookie", true) &&
                    !key.equals("host", true) &&
                    !key.equals("content-length", true)
                ) headers[key] = json.optString(key)
            }
            pruneRecorded()
            val replaced = recorded.put(
                url,
                RecordedRequest(
                    method.uppercase(), headers, body ?: "",
                    contentType ?: "", System.currentTimeMillis(),
                    source ?: "fetch"
                )
            )
            // A superseded capture's files are deleted, not orphaned.
            replaced?.multipart?.let {
                multipartCaptures.remove(it.id, it)
                it.cleanup()
            }
            pruneRecorded()
        }
    }

    // ---- JS -> native: multipart form capture ----
    /**
     * A multipart POST form was submitted (not preventDefaulted).
     * [partsJson] is the ordered field list; file parts declare
     * name/mime/size and their bytes follow via chunkMultipartFile.
     * Returns false when capture is refused (over the 32 MB cap,
     * malformed, duplicate id, storage failure); JS then records an
     * honest failure marker so a resulting attachment download is
     * explained instead of replayed incomplete. Field names/values
     * and file names are never logged.
     */
    @JavascriptInterface
    fun beginMultipartForm(
        captureId: Long, action: String, partsJson: String
    ): Boolean {
        if (multipartCaptures.containsKey(captureId)) return false
        if (partsJson.length > 4 * 1024 * 1024) return false
        pruneRecorded()
        val capture = runCatching {
            val array = JSONArray(partsJson)
            require(array.length() in 0..512)
            val dir = File(
                File(context.cacheDir, "shanev-form-capture"),
                captureId.toString()
            )
            // Same id after process death: never mix orphan bytes
            // from a previous capture into this one.
            if (dir.exists()) dir.deleteRecursively()
            dir.mkdirs()
            var total = 0L
            val parts = mutableListOf<FormPart>()
            try {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val name = obj.optString("n")
                    when (obj.optString("t")) {
                        "text" -> parts += FormPart.Text(
                            name, obj.optString("v")
                        )
                        "file" -> {
                            val size = obj.optLong("s", -1)
                            require(size >= 0)
                            total += size
                            require(
                                DownloadLogic
                                    .multipartCaptureAllowed(total)
                            )
                            val cacheFile = File(dir, "part-$i.part")
                            cacheFile.createNewFile()
                            parts += FormPart.FilePart(
                                name,
                                DownloadLogic
                                    .sanitiseMultipartFileName(
                                        obj.optString("f")
                                    ),
                                obj.optString("m").takeIf {
                                    it.isNotBlank() &&
                                        it.length <= 127 &&
                                        it.none { c -> c.code < 32 }
                                } ?: "application/octet-stream",
                                size, cacheFile
                            ).also { part ->
                                // Zero-size parts still wait for
                                // JS's final chunk as the
                                // completion signal.
                                part.out = BufferedOutputStream(
                                    FileOutputStream(cacheFile),
                                    256 * 1024
                                )
                            }
                        }
                        else -> error("unknown part type")
                    }
                }
            } catch (e: Exception) {
                parts.filterIsInstance<FormPart.FilePart>()
                    .forEach { runCatching { it.out?.close() } }
                runCatching { dir.deleteRecursively() }
                throw e
            }
            MultipartCapture(captureId, action, parts, dir, total)
        }.getOrElse {
            log(
                "failed:captured",
                "multipart form host=${hostOf(action)} refused"
            )
            return false
        }
        multipartCaptures[captureId] = capture
        val rec = RecordedRequest(
            "POST", emptyMap(), "", "multipart/form-data",
            System.currentTimeMillis(), "form", multipart = capture
        )
        val replaced = recorded.put(action, rec)
        replaced?.multipart?.takeIf { it !== capture }?.let {
            multipartCaptures.remove(it.id, it)
            it.cleanup()
        }
        pruneRecorded()
        // If no attachment download consumes this capture within
        // the replay window (normal page navigation, or the user
        // never downloads), delete the uploaded bytes. Consumed
        // captures are already out of the map, so this no-ops for
        // a dialog/replay still in progress.
        main.postDelayed({
            if (recorded[action] === rec) {
                discardRecorded(action, rec)
                log(
                    "diag",
                    "multipart capture expired host=${hostOf(action)}"
                )
            }
        }, 150_000)
        capture.markSettled() // text-only forms complete immediately
        log(
            "captured",
            "multipart form host=${hostOf(action)} " +
                "files=${capture.fileParts.size} " +
                "bytes=${capture.totalFileBytes}"
        )
        return true
    }

    /**
     * One base64 chunk of one captured file part. Returns false to
     * stop JS streaming: unknown/discarded capture, part already
     * done, or bytes beyond what was declared / the cap (the whole
     * capture then fails honestly and its cache is deleted).
     */
    @JavascriptInterface
    fun chunkMultipartFile(
        captureId: Long, partIndex: Int,
        base64Chunk: String?, isLast: Boolean
    ): Boolean {
        val capture = multipartCaptures[captureId] ?: return false
        val part = capture.parts.getOrNull(partIndex)
            as? FormPart.FilePart ?: return false
        synchronized(capture) {
            if (capture.discarded || capture.failure != null ||
                part.done
            ) return false
            return runCatching {
                if (!base64Chunk.isNullOrEmpty()) {
                    val bytes = Base64.decode(
                        base64Chunk, Base64.DEFAULT
                    )
                    require(
                        DownloadLogic.multipartChunkFits(
                            part.receivedBytes, bytes.size.toLong(),
                            part.declaredBytes, capture.receivedBytes
                        )
                    ) { "chunk beyond declared size" }
                    val out = part.out ?: error("capture closed")
                    out.write(bytes)
                    part.receivedBytes += bytes.size
                }
                if (isLast) {
                    require(part.receivedBytes == part.declaredBytes) {
                        "incomplete file part"
                    }
                    part.out?.flush()
                    part.out?.close()
                    part.out = null
                    part.done = true
                    capture.markSettled()
                    if (capture.complete) {
                        log(
                            "captured",
                            "multipart form complete " +
                                "host=${hostOf(capture.action)} " +
                                "bytes=${capture.totalFileBytes}"
                        )
                    }
                }
                true
            }.getOrElse {
                capture.failure =
                    "The attached file could not be captured " +
                        "completely, so the form was not sent again."
                // Bytes are useless now; delete immediately but keep
                // the failure marker for the download path. cleanup()
                // also flips discarded, so re-arm the marker after.
                val failure = capture.failure
                capture.cleanup()
                capture.failure = failure
                log(
                    "failed:captured",
                    "multipart form host=${hostOf(capture.action)} " +
                        "bytes=${capture.receivedBytes}/" +
                        capture.totalFileBytes
                )
                false
            }
        }
    }

    /** JS could not read a captured File (page dying, read error). */
    @JavascriptInterface
    fun failMultipartForm(captureId: Long) {
        val capture = multipartCaptures[captureId] ?: return
        synchronized(capture) {
            if (capture.complete || capture.discarded) return
            capture.failure =
                "The attached file could not be captured " +
                    "completely, so the form was not sent again."
            val failure = capture.failure
            capture.cleanup()
            capture.failure = failure
        }
        log(
            "failed:captured",
            "multipart form host=${hostOf(capture.action)} read"
        )
    }

    /**
     * Capture refused before it began (over cap / begin failed).
     * Records only a marker: the original submission is untouched,
     * but if it answers with an attachment we explain rather than
     * replay without the files or fall back to a plain GET.
     * [kind] is mapped to fixed native text; nothing page-supplied
     * is shown or logged beyond host + total size.
     */
    @JavascriptInterface
    fun recordFormCaptureFailure(
        action: String, kind: String?, totalBytes: Long
    ) {
        pruneRecorded()
        val message = if (kind == "oversize") {
            "This form has " +
                DownloadLogic.formatCaptureBytes(totalBytes) +
                " of attached files, over the " +
                DownloadLogic.formatCaptureBytes(
                    DownloadLogic.MULTIPART_CAPTURE_CAP_BYTES
                ) + " limit for downloading its result. " +
                "The form was sent once by the page, but it cannot " +
                "be sent again to fetch the file."
        } else {
            "The attached file could not be captured, so the form " +
                "cannot be sent again to fetch the download."
        }
        val rec = RecordedRequest(
            "POST", emptyMap(), "", "multipart/form-data",
            System.currentTimeMillis(), "form",
            captureFailure = message
        )
        val replaced = recorded.put(action, rec)
        replaced?.multipart?.let {
            multipartCaptures.remove(it.id, it)
            it.cleanup()
        }
        pruneRecorded()
        main.postDelayed({
            if (recorded[action] === rec) {
                recorded.remove(action, rec)
            }
        }, 150_000)
        log(
            "failed:captured",
            "multipart form host=${hostOf(action)} " +
                "kind=${if (kind == "oversize") "oversize" else "capture"} " +
                "bytes=$totalBytes"
        )
    }

    // ---- DownloadListener (all surfaces) ----
    fun onDownloadListener(
        url: String, userAgent: String?,
        contentDisposition: String?, mimeType: String?
    ) {
        log("detected", "listener host=${hostOf(url)}")
        // Intent gate: attachment always downloads; an explicit
        // download tap downloads; a preview tap must not turn into
        // an auto-download just because WebView cannot render the
        // type inline. With no explicit intent, DownloadListener
        // itself is the browser fallback for non-displayable
        // content and downloads.
        val recent = FileDownloads.peekRecentIntent(view)
        val decision = DownloadLogic.classifyBlobIntent(
            "download-listener",
            contentDisposition = contentDisposition,
            recentExplicitDownload = recent?.decision ==
                DownloadLogic.BlobIntent.DOWNLOAD,
            recentPreview = recent?.decision ==
                DownloadLogic.BlobIntent.PREVIEW &&
                !DownloadLogic.isAttachmentDisposition(
                    contentDisposition
                )
        )
        // classifyBlobIntent puts attachment/download-listener
        // ahead of recent-preview; re-check preview explicitly so
        // a Preview tap is never auto-downloaded.
        val suppressForPreview = recent?.decision ==
            DownloadLogic.BlobIntent.PREVIEW &&
            !DownloadLogic.isAttachmentDisposition(
                contentDisposition
            )
        FileDownloads.logIntent(
            // Blob/data reaching the listener with no attachment and
        // no recent explicit download tap is a preview WebView
        // could not render inline, not a save request. Suppress
        // it (logged) instead of auto-downloading; the site's
        // explicit Save/Download control still downloads.
        val suppressBlobNoExplicit =
            (url.startsWith("blob:") || url.startsWith("data:")) &&
            decision.reason == "download-listener"
        if (suppressBlobNoExplicit) {
            FileDownloads.logIntent(
                DownloadLogic.IntentDecision(
                    DownloadLogic.BlobIntent.PREVIEW,
                    "listener-no-explicit-intent"
                ),
                "download-listener", hostOf(url), sourceLabel
            )
            log(
                "diag",
                "listener suppressed blob/data preview " +
                    "mime=${mimeType ?: "?"}"
            )
            return
        }
        if (suppressForPreview) {
                DownloadLogic.IntentDecision(
                    DownloadLogic.BlobIntent.PREVIEW,
                    "recent-preview"
                )
            } else decision,
            "download-listener", hostOf(url), sourceLabel
        )
        // Blob/data reaching the listener with no attachment and
        // no recent explicit download tap is a preview WebView
        // could not render inline, not a save request. Suppress
        // it (logged) instead of auto-downloading; the site's
        // explicit Save/Download control still downloads.
        val suppressBlobNoExplicit =
            (url.startsWith("blob:") || url.startsWith("data:")) &&
            decision.reason == "download-listener"
        if (suppressBlobNoExplicit) {
            FileDownloads.logIntent(
                DownloadLogic.IntentDecision(
                    DownloadLogic.BlobIntent.PREVIEW,
                    "listener-no-explicit-intent"
                ),
                "download-listener", hostOf(url), sourceLabel
            )
            log(
                "diag",
                "listener suppressed blob/data preview " +
                    "mime=${mimeType ?: "?"}"
            )
            return
        }
        if (suppressForPreview) {
            FileDownloads.clearRecentIntent(view)
            log(
                "diag",
                "listener suppressed for preview " +
                    "mime=${mimeType ?: "?"} previewable=" +
                    DownloadLogic.isPreviewableMime(mimeType)
            )
            return
        }
        FileDownloads.clearRecentIntent(view)
        when {
            url.startsWith("blob:") || url.startsWith("data:") -> {
                val name = DownloadLogic
                    .parseContentDisposition(contentDisposition)
                main.postDelayed({
                    val last = recentBlobUrls[url]
                    if (last != null &&
                        System.currentTimeMillis() - last < 3_000
                    ) {
                        log("deduped", "listener blob")
                    } else {
                        log("diag", "listener-only blob, main-frame stream")
                        FileDownloads.requestBlob(
                            view, url, name, decision.reason
                        )
                    }
                }, 450)
            }
            url.startsWith("http://") || url.startsWith("https://") -> {
                val fileName = DownloadLogic.resolveFileName(
                    null, url, contentDisposition, mimeType
                )
                val entryId = DownloadStore.begin(
                    fileName, sourceLabel,
                    waitingFor = if (askBeforeDownload()) {
                        "download approval"
                    } else "server to respond"
                )
                DownloadStore.registerRetry(entryId) {
                    main.post {
                        startHttp(
                            url, userAgent, contentDisposition,
                            mimeType, fileName, false, entryId
                        )
                    }
                }
                if (askBeforeDownload()) {
                    // Never auto-retry past an unanswered
                    // approval dialog.
                    DownloadStore.registerWaitingWatchdog(
                        entryId
                    ) { entry ->
                        if (entry.waitingFor ==
                            "download approval"
                        ) {
                            DownloadStore.error(
                                entryId, "waiting",
                                "Download approval was not " +
                                    "answered in 20s. Tap " +
                                    "Retry to try again."
                            )
                            true
                        } else false
                    }
                }
                main.post {
                    confirmIfNeeded(
                        fileName,
                        onApproved = { chooseLocation ->
                            startHttp(
                                url, userAgent, contentDisposition,
                                mimeType, fileName, chooseLocation, entryId
                            )
                        },
                        onCancelled = {
                            // User declined the download: a pending
                            // form capture for it is deleted now,
                            // not left to expire with upload bytes.
                            recorded[url]?.takeIf {
                                it.source == "form"
                            }?.let { discardRecorded(url, it) }
                            DownloadStore.cancelled(entryId)
                            log("cancelled", "http $fileName")
                        }
                    )
                }
            }
            else -> {
                log("failed:detected", "unsupported scheme")
                val entryId = DownloadStore.begin("file", sourceLabel)
                DownloadStore.error(
                    entryId, "detected", "Unsupported download link"
                )
                FileDownloads.toast(context, "Unsupported download link.")
            }
        }
    }

    private fun confirmIfNeeded(
        fileName: String,
        onApproved: (chooseLocation: Boolean) -> Unit,
        onCancelled: () -> Unit
    ) {
        if (!askBeforeDownload()) {
            onApproved(false)
            return
        }
        var settled = false
        fun settle(action: () -> Unit) {
            if (!settled) {
                settled = true
                action()
            }
        }
        runCatching {
        AlertDialog.Builder(context)
            .setTitle("Download file?")
            .setMessage("$fileName\nFrom $sourceLabel")
            .setPositiveButton("Download") { _, _ ->
                FileDownloads.logIntent(
                    DownloadLogic.IntentDecision(
                        DownloadLogic.BlobIntent.DOWNLOAD,
                        "user-choice"
                    ),
                    "approval-dialog", "page", sourceLabel
                )
                settle { onApproved(false) }
            }
            .setNeutralButton("Choose location") { _, _ ->
                FileDownloads.logIntent(
                    DownloadLogic.IntentDecision(
                        DownloadLogic.BlobIntent.DOWNLOAD,
                        "user-choice"
                    ),
                    "approval-dialog", "page", sourceLabel
                )
                settle { onApproved(true) }
            }
            .setNegativeButton("Cancel") { _, _ -> settle(onCancelled) }
            .setOnCancelListener { settle(onCancelled) }
            .show()
        }.onFailure {
            // No usable activity/window for the dialog: the user
            // already tapped download, so approve rather than leave
            // the entry at Waiting forever.
            log("approved", "dialog unavailable, auto-approve")
            settle { onApproved(false) }
        }
    }

    /**
     * Replay policy, the duplicate-request guard:
     * - fetch/XHR non-GET is NEVER replayed. The page already executed
     *   it and holds the response; a file it produced reaches us as a
     *   blob download. Replaying would repeat a non-idempotent call.
     * - GET with Authorization may replay: GET is safe/idempotent by
     *   HTTP semantics, and a navigation cannot carry the header.
     * - Form POST may replay only fresh (<120 s), single-use, and
     *   only after explicit user confirmation, because the original
     *   form navigation already sent that POST once and WebView
     *   discarded the attachment body.
     */
    private fun replayCandidate(url: String): RecordedRequest? {
        val rec = recorded[url] ?: return null
        val fresh = System.currentTimeMillis() - rec.at < 120_000
        val eligible = fresh && when {
            rec.method == "GET" -> rec.headers.keys.any {
                it.equals("authorization", true)
            }
            rec.source == "form" -> true
            else -> false
        }
        if (!eligible) {
            // A stale form capture must never degrade into a plain
            // GET of the action URL (a different request entirely):
            // keep it so startHttp can refuse honestly. Other stale
            // records are dropped, deleting any captured files.
            if (!fresh && rec.source != "form") {
                discardRecorded(url, rec)
            }
            return if (!fresh && rec.source == "form") rec else null
        }
        return rec
    }

    private fun startHttp(
        url: String, userAgent: String?, contentDisposition: String?,
        mimeType: String?, fileName: String, chooseLocation: Boolean,
        entryId: Long
    ) {
        val rec = replayCandidate(url)
        if (rec != null) recorded.remove(url, rec)
        if (rec != null) {
            // Single-use: whatever happens next, the banner Retry
            // must never silently re-send this request -- nor fall
            // back to a plain GET of the same URL. The user submits
            // the form again on the page if they want another try.
            DownloadStore.registerRetry(entryId) {
                DownloadStore.error(
                    entryId, "captured",
                    "This download came from a form, so it is never " +
                        "resent automatically. Submit the form again " +
                        "on the page to retry."
                )
            }
        }
        if (rec == null || rec.method == "GET") {
            proceedHttp(
                url, userAgent, mimeType, fileName,
                chooseLocation, rec, entryId
            )
            return
        }
        // Form POST from here. Every refusal below is honest and
        // sends nothing: no incomplete replay, no plain-GET fallback.
        fun refuse(message: String) {
            rec.multipart?.let {
                multipartCaptures.remove(it.id, it)
                it.cleanup()
            }
            log("failed:captured", "form-replay host=${hostOf(url)}")
            DownloadStore.error(entryId, "captured", message)
            FileDownloads.toast(context, message)
        }
        if (System.currentTimeMillis() - rec.at >= 120_000) {
            refuse(
                "The captured form expired before the download " +
                    "started. Submit the form again on the page."
            )
            return
        }
        rec.captureFailure?.let { refuse(it); return }
        val capture = rec.multipart
        if (capture?.failure != null) {
            refuse(capture.failure!!)
            return
        }
        if (capture != null && !capture.complete) {
            // The attachment answer beat the file capture (fast
            // server, large file). The document stays alive for an
            // attachment response, so streaming is still running:
            // wait for it, visibly, instead of replaying partial.
            log(
                "waiting",
                "multipart capture host=${hostOf(url)} " +
                    "bytes=${capture.receivedBytes}/" +
                    capture.totalFileBytes
            )
            DownloadStore.stage(entryId, "capture")
            DownloadStore.registerCancel(entryId) {
                multipartCaptures.remove(capture.id, capture)
                capture.cleanup()
            }
            Thread {
                val deadline = System.currentTimeMillis() + 60_000
                while (!capture.complete && capture.failure == null &&
                    !capture.discarded &&
                    System.currentTimeMillis() < deadline
                ) {
                    DownloadStore.progress(
                        entryId, capture.receivedBytes,
                        capture.totalFileBytes, stage = "capture"
                    )
                    capture.awaitSettled(500)
                }
                main.post {
                    if (DownloadStore.entry(entryId)?.status ==
                        DownloadStatus.CANCELLED
                    ) {
                        multipartCaptures.remove(capture.id, capture)
                        capture.cleanup()
                        return@post
                    }
                    when {
                        capture.complete -> confirmFormReplay(
                            url, userAgent, mimeType, fileName,
                            chooseLocation, rec, entryId
                        )
                        capture.failure != null ->
                            refuse(capture.failure!!)
                        else -> refuse(
                            "The attached file was not captured in " +
                                "time, so the form was not sent " +
                                "again. Submit it again on the page."
                        )
                    }
                }
            }.start()
            return
        }
        confirmFormReplay(
            url, userAgent, mimeType, fileName,
            chooseLocation, rec, entryId
        )
    }

    /**
     * Explicit confirmation before any form is sent a second time.
     * For multipart forms the dialog names every attached file (and
     * size) that would be uploaded again. Cancelling deletes the
     * captured cache; nothing is sent.
     */
    private fun confirmFormReplay(
        url: String, userAgent: String?, mimeType: String?,
        fileName: String, chooseLocation: Boolean,
        rec: RecordedRequest, entryId: Long
    ) {
        DownloadStore.stage(
            entryId, "waiting",
            waitingFor = "form resend approval"
        )
        DownloadStore.registerWaitingWatchdog(entryId) { entry ->
            if (entry.waitingFor == "form resend approval") {
                DownloadStore.error(
                    entryId, "waiting",
                    "Form resend approval was not answered " +
                        "in 20s; the form was not sent again."
                )
                true
            } else false
        }
        val attachments = rec.multipart?.let {
            DownloadLogic.multipartAttachmentSummary(it.fileSummary())
        }.orEmpty()
        val message = buildString {
            append(fileName)
            append(
                "\nThe website answered your form with a file, " +
                    "but Android WebView cannot hand that file to " +
                    "the app. Downloading sends the same form once " +
                    "more."
            )
            if (attachments.isNotEmpty()) {
                append(
                    "\n\nThis form has attached file(s) that " +
                        "would be uploaded again:\n"
                )
                append(attachments)
            }
            append(
                "\n\nContinue only if submitting it twice is safe."
            )
        }
        var settled = false
        fun cancel() {
            if (settled) return
            settled = true
            rec.multipart?.let {
                multipartCaptures.remove(it.id, it)
                it.cleanup()
            }
            DownloadStore.cancelled(entryId)
            log("cancelled", "post-replay $fileName")
        }
        runCatching {
            AlertDialog.Builder(context)
                .setTitle("Send form again to download?")
                .setMessage(message)
                .setPositiveButton("Send again") { _, _ ->
                    if (!settled) {
                        settled = true
                        proceedHttp(
                            url, userAgent, mimeType, fileName,
                            chooseLocation, rec, entryId
                        )
                    }
                }
                .setNegativeButton("Cancel") { _, _ -> cancel() }
                .setOnCancelListener { cancel() }
                .show()
        }.onFailure {
            // No usable window for the confirmation: a form must
            // NEVER be resent without it, so refuse, don't approve.
            log("failed:captured", "post-replay dialog unavailable")
            cancel()
            DownloadStore.error(
                entryId, "captured",
                "Could not ask for confirmation, so the form was " +
                    "not sent again."
            )
        }
    }

    private fun proceedHttp(
        url: String, userAgent: String?, mimeType: String?,
        fileName: String, chooseLocation: Boolean,
        rec: RecordedRequest?, entryId: Long
    ) {
        val needsReplay = rec != null
        val dest = destination()
        log("storage", "destination mode=${dest.mode} http $fileName")
        if (chooseLocation ||
            dest.mode == DownloadDestinationMode.ASK
        ) {
            val activity = context as? MainActivity
            if (activity != null) {
                DownloadStore.stage(
                    entryId, "waiting",
                    waitingFor = "you to choose a save location"
                )
                activity.launchCreateDocument(
                    fileName, mimeType ?: "*/*"
                ) { uri ->
                    if (uri == null) {
                        rec?.multipart?.let {
                            multipartCaptures.remove(it.id, it)
                            it.cleanup()
                        }
                        DownloadStore.cancelled(entryId)
                        log("cancelled", "saf http $fileName")
                    } else {
                        Thread {
                            streamHttp(
                                url, userAgent, rec, mimeType,
                                fileName, uri, entryId
                            )
                        }.start()
                    }
                }
                return
            }
        }
        if (dest.mode == DownloadDestinationMode.FOLDER) {
            Thread {
                streamHttp(
                    url, userAgent, rec, mimeType, fileName, null, entryId
                )
            }.start()
            return
        }
        if (needsReplay && rec != null) {
            log("captured", "replay ${rec.method} host=${hostOf(url)}")
            Thread {
                streamHttp(
                    url, userAgent, rec, mimeType, fileName, null, entryId
                )
            }.start()
            return
        }
        // Plain GET: DownloadManager (background-safe), profile cookies.
        runCatching {
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                setDescription("Downloading from $sourceLabel")
                // Our own single in-place notification reports
                // progress/completion; the system one on top of
                // it was half the shade spam.
                setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE
                )
                setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS, fileName
                )
                userAgent?.let { addRequestHeader("User-Agent", it) }
                profileIdProvider()?.let { profileId ->
                    ProfileManager.cookieManagerFor(profileId)
                        .getCookie(url)
                        ?.let { addRequestHeader("Cookie", it) }
                }
                mimeType?.let { setMimeType(it) }
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
            }
            val dm = context.getSystemService(DownloadManager::class.java)
            val dmId = dm.enqueue(request)
            log("storage", "downloadmanager $fileName")
            DownloadStore.stage(entryId, "data", "Downloads/$fileName")
            DownloadStore.registerCancel(entryId) {
                runCatching { dm.remove(dmId) }
            }
            Thread { pollDownloadManager(dm, dmId, entryId, fileName) }
                .start()
            FileDownloads.toast(context, "Downloading $fileName")
        }.onFailure {
            // DownloadManager refused (destination/OEM): fall
            // back to native streaming into cache + layered save
            // instead of failing the download outright.
            log(
                "storage",
                "downloadmanager failed, native fallback $fileName"
            )
            Thread {
                streamHttp(
                    url, userAgent, rec, mimeType, fileName, null,
                    entryId
                )
            }.start()
        }
    }

    /** Ask where to save an already-captured HTTP cache file. */
    private fun showChooseLocationForCache(
        entryId: Long, fileName: String, mimeType: String,
        cacheFile: File, totalBytes: Long
    ) {
        fun pick() {
            val activity = context as? MainActivity
            if (activity == null) {
                DownloadStore.error(
                    entryId, "storage",
                    "Downloaded but not saved. Tap Retry to " +
                        "choose where to save $fileName"
                )
                return
            }
            activity.launchCreateDocument(fileName, "*/*") { uri ->
                if (uri == null) {
                    DownloadStore.error(
                        entryId, "storage",
                        "No save location chosen. Tap Retry to " +
                            "choose where to save $fileName"
                    )
                } else {
                    Thread {
                        saveCacheFile(
                            entryId, fileName, mimeType, cacheFile,
                            totalBytes, uri,
                            isCancelled = { false },
                            onSaved = { copied, path, savedUri ->
                                runCatching { cacheFile.delete() }
                                DownloadStore.done(
                                    entryId, path, savedUri,
                                    mimeType, copied
                                )
                            },
                            onAskUser = {
                                main.post {
                                    showChooseLocationForCache(
                                        entryId, fileName, mimeType,
                                        cacheFile, totalBytes
                                    )
                                }
                            },
                            onFailed = { message ->
                                DownloadStore.error(
                                    entryId, "storage", message
                                )
                            }
                        )
                    }.start()
                }
            }
        }
        DownloadStore.stage(
            entryId, "waiting",
            waitingFor = "you to choose a save location"
        )
        DownloadStore.registerRetry(entryId) { main.post { pick() } }
        var settled = false
        runCatching {
            AlertDialog.Builder(context)
                .setTitle("Choose where to save")
                .setMessage(
                    "$fileName is downloaded but could not be " +
                        "saved automatically. Choose a location " +
                        "to finish saving it."
                )
                .setPositiveButton("Choose location") { _, _ ->
                    if (!settled) { settled = true; pick() }
                }
                .setNegativeButton("Later") { _, _ ->
                    if (!settled) {
                        settled = true
                        DownloadStore.error(
                            entryId, "storage",
                            "Not saved yet. Tap Retry to choose " +
                                "where to save $fileName"
                        )
                    }
                }
                .setOnCancelListener {
                    if (!settled) {
                        settled = true
                        DownloadStore.error(
                            entryId, "storage",
                            "Not saved yet. Tap Retry to choose " +
                                "where to save $fileName"
                        )
                    }
                }
                .show()
        }.onFailure { pick() }
    }

    /**
     * OkHttp streaming download for POST/auth/SAF cases. Redirects are
     * followed manually: auth headers only to the original origin,
     * cookies re-read per URL from the profile jar. POST body is sent
     * once; on redirect 301/302/303 it becomes GET (browser rules),
     * 307/308 keeps method+body. No automatic retry.
     */
    private fun streamHttp(
        originalUrl: String, userAgent: String?,
        rec: RecordedRequest?, mimeHint: String?,
        suggestedName: String, safUri: Uri?, entryId: Long
    ) {
        DownloadStore.stage(entryId, "data", "Downloads/$suggestedName")
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        var url = originalUrl
        var method = rec?.method ?: "GET"
        var body = rec?.body ?: ""
        // Multipart replay payload; dropped (and cache deleted)
        // when a 301/302/303 turns the request into a GET, kept
        // for 307/308 which resend method+body per browser rules.
        var multipart = rec?.multipart
        var httpCacheFile: File? = null
        try {
            var hops = 0
            while (true) {
                val builder = Request.Builder().url(url)
                userAgent?.let { builder.header("User-Agent", it) }
                profileIdProvider()?.let { profileId ->
                    ProfileManager.cookieManagerFor(profileId)
                        .getCookie(url)
                        ?.let { builder.header("Cookie", it) }
                }
                if (rec != null &&
                    DownloadLogic.mayForwardAuthHeaders(originalUrl, url)
                ) {
                    rec.headers.forEach { (k, v) ->
                        if (!k.equals("content-type", true)) {
                            builder.header(k, v)
                        }
                    }
                }
                if (method == "GET" || method == "HEAD") {
                    builder.get()
                } else if (multipart != null) {
                    // Rebuilt per hop from the cache files (file
                    // request bodies are repeatable), preserving
                    // field order, duplicate names, empty-file
                    // parts and each file's name/mime exactly as
                    // captured. OkHttp sets the boundary
                    // Content-Type itself.
                    if (multipart.parts.isEmpty()) {
                        // OkHttp refuses a zero-part MultipartBody;
                        // send the empty multipart body a browser
                        // would send for a field-less form.
                        builder.method(
                            method,
                            "--shanev-boundary--\r\n".toRequestBody(
                                ("multipart/form-data; " +
                                    "boundary=shanev-boundary")
                                    .toMediaTypeOrNull()
                            )
                        )
                    } else {
                    val formBody = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                    multipart.parts.forEach { part ->
                        when (part) {
                            is FormPart.Text -> formBody
                                .addFormDataPart(part.name, part.value)
                            is FormPart.FilePart -> formBody
                                .addFormDataPart(
                                    part.name, part.fileName,
                                    part.cacheFile.asRequestBody(
                                        part.mimeType
                                            .toMediaTypeOrNull()
                                            ?: "application/octet-stream"
                                                .toMediaTypeOrNull()
                                    )
                                )
                        }
                    }
                    builder.method(method, formBody.build())
                    }
                } else {
                    builder.method(
                        method,
                        body.toRequestBody(
                            (rec?.contentType?.takeIf { it.isNotBlank() }
                                ?: "application/x-www-form-urlencoded")
                                .toMediaTypeOrNull()
                        )
                    )
                }
                val call = client.newCall(builder.build())
                DownloadStore.registerCancel(entryId) {
                    runCatching { call.cancel() }
                }
                call.execute().use { response ->
                    val location = response.header("Location")
                    if (response.code in 301..308 && location != null &&
                        hops < 10
                    ) {
                        hops++
                        val next = response.request.url.resolve(location)
                            ?.toString() ?: error("metadata: bad redirect")
                        if (response.code in listOf(301, 302, 303) &&
                            method != "GET"
                        ) {
                            method = "GET"
                            body = ""
                            // Body no longer sent: uploaded bytes
                            // are deleted now, not after the GET.
                            multipart?.let {
                                multipartCaptures.remove(it.id, it)
                                it.cleanup()
                            }
                            multipart = null
                        }
                        url = next
                        return@use
                    }
                    if (!response.isSuccessful) {
                        error("data: HTTP ${response.code}")
                    }
                    val mimeType = response.header("Content-Type")
                        ?.substringBefore(';')?.trim()
                        ?: mimeHint ?: "application/octet-stream"
                    val fileName = DownloadLogic.resolveFileName(
                        suggestedName, url,
                        response.header("Content-Disposition"), mimeType
                    )
                    log(
                        "metadata",
                        "http name=$fileName mime=$mimeType host=${hostOf(url)}"
                    )
                    // Cache first, then the layered save chain:
                    // a refused destination can no longer lose a
                    // fully downloaded response body.
                    val cacheDir = File(
                        context.cacheDir, "shanev-downloads"
                    ).apply { mkdirs() }
                    val cacheFile = File.createTempFile(
                        "http-$entryId-", ".part", cacheDir
                    )
                    httpCacheFile = cacheFile
                    log("storage", "http $fileName capture-cache")
                    DownloadStore.rename(entryId, fileName, mimeType)
                    DownloadStore.stage(
                        entryId, "data", "Downloads/$fileName"
                    )
                    val total = response.body?.contentLength() ?: -1
                    DownloadStore.progress(entryId, 0, total)
                    val source = response.body?.byteStream()
                        ?: error("data: empty body")
                    var received = 0L
                    source.use { input ->
                        BufferedOutputStream(
                            FileOutputStream(cacheFile), 256 * 1024
                        ).use { out ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                out.write(buffer, 0, read)
                                received += read
                                DownloadStore.progress(
                                    entryId, received, total
                                )
                            }
                        }
                    }
                    saveCacheFile(
                        entryId = entryId,
                        fileName = fileName,
                        mimeType = mimeType,
                        cacheFile = cacheFile,
                        totalBytes = received,
                        chosenDocument = safUri,
                        isCancelled = {
                            DownloadStore.entry(entryId)?.status ==
                                DownloadStatus.CANCELLED
                        },
                        onSaved = { copied, path, uri ->
                            runCatching { cacheFile.delete() }
                            log("saved", "http $fileName path=$path")
                            DownloadStore.done(
                                entryId, path, uri, mimeType, copied
                            )
                            FileDownloads.toast(
                                context,
                                "Saved $fileName to $path"
                            )
                        },
                        onAskUser = {
                            main.post {
                                showChooseLocationForCache(
                                    entryId, fileName, mimeType,
                                    cacheFile, received
                                )
                            }
                        },
                        onFailed = { message ->
                            DownloadStore.error(
                                entryId, "storage", message
                            )
                            FileDownloads.toast(context, message)
                        }
                    )
                    return
                }
            }
        } catch (e: Exception) {
            // Capture-phase failure: partial cache is useless.
            // Save-phase failures never reach here (saveCacheFile
            // reports them with the cache kept for the picker).
            httpCacheFile?.let { runCatching { it.delete() } }
            val stage = e.message?.substringBefore(':')
                ?.takeIf { it in listOf("metadata", "data", "storage") }
                ?: "data"
            log("failed:$stage", "http host=${hostOf(originalUrl)}")
            if (DownloadStore.entry(entryId)?.status !=
                DownloadStatus.CANCELLED
            ) {
                DownloadStore.error(
                    entryId, stage,
                    e.message?.substringAfter(": ")?.take(120)
                        ?: "Download failed"
                )
            }
            FileDownloads.toast(
                context, "Download failed ($stage stage)."
            )
        } finally {
            // The captured form (upload bytes included) exists for
            // exactly one replay attempt: success, failure and
            // cancellation all delete it. No automatic retry.
            rec?.multipart?.let {
                multipartCaptures.remove(it.id, it)
                it.cleanup()
            }
        }
    }

    /**
     * DownloadManager runs in the system process; poll its cursor so
     * the banner/notification show real bytes, percent and the final
     * saved location instead of silence until the system toast.
     */
    private fun pollDownloadManager(
        dm: DownloadManager, dmId: Long, entryId: Long, fileName: String
    ) {
        while (true) {
            val entry = DownloadStore.entry(entryId) ?: return
            if (!entry.status.active) return
            val cursor = runCatching {
                dm.query(DownloadManager.Query().setFilterById(dmId))
            }.getOrNull()
            if (cursor == null || !cursor.moveToFirst()) {
                cursor?.close()
                if (entry.status.active) {
                    DownloadStore.error(
                        entryId, "data", "Download was removed"
                    )
                }
                return
            }
            val status = cursor.getInt(
                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            )
            val downloaded = cursor.getLong(
                cursor.getColumnIndexOrThrow(
                    DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR
                )
            )
            val total = cursor.getLong(
                cursor.getColumnIndexOrThrow(
                    DownloadManager.COLUMN_TOTAL_SIZE_BYTES
                )
            )
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val localUri = runCatching {
                        cursor.getString(
                            cursor.getColumnIndexOrThrow(
                                DownloadManager.COLUMN_LOCAL_URI
                            )
                        )
                    }.getOrNull()
                    val mime = runCatching {
                        cursor.getString(
                            cursor.getColumnIndexOrThrow(
                                DownloadManager.COLUMN_MEDIA_TYPE
                            )
                        )
                    }.getOrNull() ?: "application/octet-stream"
                    cursor.close()
                    log("saved", "downloadmanager $fileName")
                    DownloadStore.done(
                        entryId, "Downloads/$fileName",
                        localUri?.let { Uri.parse(it) }, mime,
                        if (total > 0) total else downloaded
                    )
                    return
                }
                DownloadManager.STATUS_FAILED -> {
                    val reason = cursor.getInt(
                        cursor.getColumnIndexOrThrow(
                            DownloadManager.COLUMN_REASON
                        )
                    )
                    cursor.close()
                    log("failed:data", "downloadmanager reason=$reason")
                    DownloadStore.error(
                        entryId, "data",
                        "Download failed (system code $reason)"
                    )
                    return
                }
                DownloadManager.STATUS_PAUSED -> {
                    // Reason from system (waiting network etc.);
                    // WAITING watchdog bounds this too instead
                    // of polling PAUSED forever.
                    val reason = runCatching {
                        cursor.getInt(
                            cursor.getColumnIndexOrThrow(
                                DownloadManager.COLUMN_REASON
                            )
                        )
                    }.getOrDefault(0)
                    DownloadStore.stage(
                        entryId, "waiting",
                        waitingFor = "system download to resume " +
                            "(paused code $reason)"
                    )
                }
                else -> DownloadStore.progress(entryId, downloaded, total)
            }
            cursor.close()
            Thread.sleep(500)
        }
    }
}
