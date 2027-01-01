package id.web.shanev.space.browser

import android.app.AlertDialog
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.core.app.NotificationCompat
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
    internal val sharedAckRetries = ConcurrentHashMap<Long, Int>()

    private fun log(stage: String, detail: String) {
        AppLog.log("download", "$stage $detail")
    }

    fun install(
        view: WebView,
        context: Context,
        profileIdProvider: () -> String?,
        sourceLabel: String,
        askBeforeDownload: () -> Boolean
    ) {
        DownloadStore.init(context)
        cleanupStaleBlobCache(context)
        val bridge = FileDownloadBridge(
            view, context, profileIdProvider, sourceLabel, askBeforeDownload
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
            val activePaths = sharedActive.values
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

    /** Route a top-level blob:/data: navigation into the shared flow. */
    fun requestBlob(view: WebView, url: String, name: String?) {
        // Start through the page-side capture so streaming happens in
        // the frame that owns the Blob registry. Evaluating a bare
        // bridge call here used to stream from the main frame even
        // when the blob was created in a (cross-origin) iframe --
        // registry miss + cross-origin fetch failure, the muse.ai
        // artifact-download symptom.
        inject(view)
        view.evaluateJavascript(
            "window.__shanevStartBlobDownload&&" +
                "__shanevStartBlobDownload(${JSONObject.quote(url)}," +
                "${JSONObject.quote(name ?: "")},'navigation')",
            null
        )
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

    internal fun notifySaved(
        context: Context, fileName: String, uri: Uri?, mimeType: String
    ) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID, "Downloads",
                        NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
            }
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Download complete")
                .setContentText(fileName)
                .setAutoCancel(true)
            if (uri != null) {
                val open = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mimeType)
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_ACTIVITY_NEW_TASK
                    )
                }
                builder.setContentIntent(
                    PendingIntent.getActivity(
                        context, fileName.hashCode(), open,
                        PendingIntent.FLAG_UPDATE_CURRENT or
                            PendingIntent.FLAG_IMMUTABLE
                    )
                )
            }
            manager.notify(
                "shanev:download-file:" + (uri?.toString() ?: fileName),
                16, builder.build()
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
        @Volatile var safUri: Uri? = null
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
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS
                )
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
            ) ?: error("storage: could not create Downloads entry")
            val out = context.contentResolver.openOutputStream(uri)
                ?: run {
                    runCatching {
                        context.contentResolver.delete(uri, null, null)
                    }
                    error("storage: could not open Downloads entry")
                }
            return PendingFile(uri, null, out, "Downloads/$fileName")
        }
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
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
        return PendingFile(
            null, target, target.outputStream(), target.absolutePath
        )
    }

    internal fun finishTarget(context: Context, pending: PendingFile) {
        pending.out.flush()
        pending.out.close()
        if (pending.uri != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        ) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            context.contentResolver.update(pending.uri, values, null, null)
        }
    }

    internal fun discardTarget(context: Context, pending: PendingFile?) {
        if (pending == null) return
        runCatching { pending.out.close() }
        pending.uri?.let {
            runCatching { context.contentResolver.delete(it, null, null) }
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
  requestBlobDownload:function(u,n,v,z){
    return window.ShanevDownload.requestBlobDownload(u,n,v||'click',z||-1); },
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
  beginBlob:function(i,n,m,z){
    return window.ShanevDownload.beginBlob(i,n,m,z); },
  chunkBlob:function(i,c,l){
    return window.ShanevDownload.chunkBlob(i,c,l); },
  onBlobError:function(i,s){
    window.ShanevDownload.onBlobError(i,s); },
  clickDetected:function(k,u,n,z){
    window.ShanevDownload.clickDetected(k,u,n,z||-1); }
};
try{ bridge.diag('frame',
  (window.top===window?'top':'iframe')+' '+location.host); }catch(e){}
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
var pendingResolved={};
var streamingIds={};
// Hand the Blob itself to the top frame, synchronously, at click
// time. The chunk loop is JS-driven (slice -> arrayBuffer -> next),
// so it dies with its frame: AI sites close the artifact panel /
// remove the cross-origin iframe right after a download click, and
// a stream running in that iframe stops mid-file with the banner
// stuck (the v1.0.26 device symptom: approval and beginBlob ack
// were fixed, chunks still stopped). A Blob is structured-cloneable,
// so one postMessage call enqueues ownership transfer to the
// long-lived top frame; even if this iframe is removed in the same
// task, the queued message still delivers and the top frame streams
// from its own capture script. Returns true when handed off.
function transferToTop(id,url,name,via,blob){
  if(window.top===window) return false;
  try{
    window.top.postMessage({__shanevBlobTransfer:1,id:id,url:url,
      name:name||'',via:via||'click',blob:blob},'*');
    bridge.diag('blob-transfer-send',location.host);
  }catch(e){ return false; }
  // If the top frame has no capture script (loaded before install,
  // no document-start), nobody begins the capture. While this frame
  // is still alive, fall back to streaming locally after 1.5 s;
  // native beginBlob/chunkBlob return values arbitrate any race
  // where both frames stream the same id.
  setTimeout(function(){
    var state=0;
    try{ state=bridge.blobCaptureState(id); }catch(e){}
    if(state===0){
      bridge.diag('blob-transfer-noack',String(id));
      window.__shanevStreamBlobObject(id,url,name||'',blob);
    }
  },1500);
  return true;
}
window.__shanevStartBlobDownload=function(url,name,via){
  // Resolve the Blob NOW, at click time. Registry hits are already
  // safe from revokeObjectURL; a registry miss (worker/iframe-minted
  // or pre-capture blob) is fetched immediately, before the site
  // revokes the URL or tears the frame down.
  var resolved=null;
  try{
    if(blobs[url]) resolved=blobs[url];
    else resolved=fetch(url).then(function(r){
      if(!r.ok) throw new Error('blob fetch '+r.status);
      return r.blob();
    });
    if(resolved&&resolved.catch) resolved.catch(function(){});
  }catch(e){}
  var knownSize=(blobs[url]&&blobs[url].size)||-1;
  var id;
  try{ id=bridge.requestBlobDownload(url,name||'',via||'click',knownSize); }
  catch(e){ return; }
  if(!id||id<=0) return; // deduped natively
  // Capture starts immediately, in parallel with any approval
  // dialog: native streams into app-private cache and only the
  // final copy to Downloads waits for the user's decision. The old
  // flow polled approval on a 150 ms interval in this frame, so a
  // dialog (or a hidden/dying frame throttling that interval) held
  // the whole transfer hostage.
  function deliver(blob){
    if(transferToTop(id,url,name,via,blob)) return;
    window.__shanevStreamBlobObject(id,url,name||'',blob);
  }
  if(resolved&&typeof resolved.then==='function'){
    pendingResolved[id]=resolved;
    resolved.then(function(blob){
      delete pendingResolved[id];
      deliver(blob);
    }).catch(function(){
      delete pendingResolved[id];
      try{ bridge.onBlobError(id,'captured'); }catch(e){}
    });
  } else if(resolved){
    deliver(resolved);
  } else {
    try{ bridge.onBlobError(id,'captured'); }catch(e){}
  }
};
// Top frame receives blobs transferred out of dying iframes and
// streams them from here. Duck-typed Blob check: a structured
// clone arrives as this realm's Blob, but instanceof across realms
// is not guaranteed. A forged message gains a site nothing it
// could not already do with a programmatic anchor click, and
// native only accepts ids it allocated itself.
try{
  window.addEventListener('message',function(ev){
    try{
      var d=ev&&ev.data;
      if(!d||d.__shanevBlobTransfer!==1) return;
      if(window.top!==window) return;
      var blob=d.blob;
      if(!blob||typeof blob.size!=='number'||
          typeof blob.slice!=='function') return;
      if(!d.id||d.id<=0) return;
      bridge.diag('blob-transfer-recv',location.host);
      // Keep the blob in the top registry under its URL so a
      // native retry (evaluated in the main frame) can re-stream
      // it even though the originating iframe is gone.
      if(d.url&&String(d.url).indexOf('blob:')===0)
        remember(String(d.url),blob);
      window.__shanevStreamBlobObject(d.id,String(d.url||''),
        String(d.name||''),blob);
    }catch(e){}
  });
}catch(e){}
// Anchor downloads (blob:/data:): two-phase. Capture phase only
// records the candidate (href+name as clicked); the bubble phase at
// document decides AFTER the site's own handlers and delegation have
// run. If the site preventDefault()s, it took over saving itself and
// we stand down. Modified/middle clicks are left to the browser.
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
function clickCapture(ev){
  try{
    var a=anchorOf(ev);
    if(!a||!a.href||!pendingClicks) return;
    var href=a.href;
    var isBlob=href.indexOf('blob:')===0;
    var isData=href.indexOf('data:')===0;
    if(a.hasAttribute('download')||isBlob){
      try{ bridge.clickDetected(
        isBlob?'blob':(isData?'data':'anchor'),href,
        a.getAttribute('download')||'',
        (blobs[href]&&blobs[href].size)||-1); }catch(e){}
    }
    if((isBlob||isData)&&(a.hasAttribute('download')||isBlob)){
      pendingClicks.set(ev,{href:href,
        name:a.getAttribute('download')||''});
    }
  }catch(e){}
}
function clickBubble(ev){
  try{
    var cand=pendingClicks?pendingClicks.get(ev):null;
    if(!cand) return;
    pendingClicks.delete(ev);
    if(ev.defaultPrevented) return; // site handled it
    if(ev.button!==0||ev.metaKey||ev.ctrlKey||ev.shiftKey||ev.altKey)
      return; // new-tab/window intent: browser/popup path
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
// Programmatic anchor clicks: the common AI-site pattern is
//   var a=document.createElement('a'); a.href=blobUrl;
//   a.download=name; a.click(); URL.revokeObjectURL(blobUrl);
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
      if((isBlob||isData)&&(this.hasAttribute('download')||isBlob)){
        try{ bridge.clickDetected(
          isBlob?'blob':'data',href,name,
          (blobs[href]&&blobs[href].size)||-1); }catch(e){}
        window.__shanevStartBlobDownload(href,name,'anchor-click');
        return;
      }
      if(this.hasAttribute('download')){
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
          !this.isConnected&&(isBlob||isData)&&
          (this.hasAttribute('download')||isBlob)){
        var name=this.getAttribute('download')||'';
        try{ bridge.clickDetected(
          isBlob?'blob':'data',href,name,
          (blobs[href]&&blobs[href].size)||-1); }catch(e){}
        window.__shanevStartBlobDownload(href,name,'dispatch');
      }
    }catch(e){}
    return result;
  };
}catch(e){}
// window.open(blob:/data:) -- a popup WebView cannot resolve a blob
// URL owned by this frame's registry, and DownloadListener may not
// fire for it. Download it here instead; returning null is what a
// popup blocker does, sites already handle that.
try{
  var origOpen=window.open;
  window.open=function(url){
    try{
      var href=String(url||'');
      if(href.indexOf('blob:')===0||href.indexOf('data:')===0){
        bridge.diag('window-open-blob',location.host);
        try{ bridge.clickDetected(
          href.indexOf('blob:')===0?'blob':'data',href,'',
          (blobs[href]&&blobs[href].size)||-1); }catch(e){}
        window.__shanevStartBlobDownload(href,'','window-open');
        return null;
      }
    }catch(e){}
    return origOpen.apply(this,arguments);
  };
}catch(e){}
// location.assign/replace(blob:) -- top-level navigation to a blob
// the popup/DownloadListener paths may miss. Wrap when writable;
// native shouldOverrideUrlLoading remains the backstop.
try{
  ['assign','replace'].forEach(function(method){
    var orig=location[method].bind(location);
    location[method]=function(url){
      try{
        var href=String(url||'');
        if(href.indexOf('blob:')===0||href.indexOf('data:')===0){
          bridge.diag('location-'+method,location.host);
          window.__shanevStartBlobDownload(href,'','location');
          return;
        }
      }catch(e){}
      return orig(url);
    };
  });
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
window.__shanevStreamBlobObject=function(id,url,name,blob){
  if(streamingIds[id]) return; // one stream per id per frame
  streamingIds[id]=true;
  function fail(stage){
    delete streamingIds[id];
    try{bridge.onBlobError(id,stage);}catch(e){}
  }
  var mime=blob.type||'application/octet-stream';
  // File objects carry their own name when the anchor has none.
  var fileName=name||blob.name||'';
  var accepted=false;
  try{ accepted=bridge.beginBlob(id,fileName,mime,blob.size); }
  catch(e){ fail('captured'); return; }
  if(!accepted){ delete streamingIds[id]; return; }
  var CHUNK=256*1024; var offset=0;
  function finish(){
    delete streamingIds[id];
    if(url) forget(url);
  }
  function next(){
    if(offset>=blob.size){
      try{ bridge.chunkBlob(id,'',true); }catch(e){}
      finish();
      return;
    }
    var slice=blob.slice(offset,offset+CHUNK);
    offset+=CHUNK;
    // arrayBuffer() is missing on older WebViews; FileReader is
    // the community fallback for reading blob bytes in-page.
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
      try{ cont=bridge.chunkBlob(id,btoa(bin),last); }
      catch(e){ fail('data'); return; }
      if(last||!cont){ finish(); return; }
      next();
    }).catch(function(){ fail('data'); });
  }
  if(blob.size===0){
    try{ bridge.chunkBlob(id,'',true); }catch(e){}
    finish();
  } else next();
};
// Native asks JS to stream a captured blob/data URL by download id
// (retry / DownloadListener-only path, evaluated in the main frame).
window.__shanevStreamBlob=function(id,url,name){
  function fail(stage){ try{bridge.onBlobError(id,stage);}catch(e){} }
  var began=false;
  function stream(blob){
    if(began) return; // ack-retry must never double-stream
    began=true;
    window.__shanevStreamBlobObject(id,url,name,blob);
  }
  setTimeout(function(){
    if(began) return;
    var state=0;
    try{ state=bridge.blobCaptureState(id); }catch(e){}
    if(state!==0) return;
    // No beginBlob ack within 3 s: the prefetch promise hung or the
    // frame lost the blob. Retry once from registry/fetch; native
    // watchdog errors the entry if this also produces nothing.
    try{ bridge.diag('stream-ack-retry',String(id)); }catch(e){}
    try{
      if(blobs[url]){ stream(blobs[url]); return; }
      fetch(url).then(function(r){return r.blob();})
        .then(stream).catch(function(){ fail('captured'); });
    }catch(e){ fail('captured'); }
  },3000);
  try{
    var pre=pendingResolved[id];
    if(pre){
      delete pendingResolved[id];
      if(typeof pre.then!=='function'){ stream(pre); return; }
      pre.then(stream).catch(function(){ fail('captured'); });
      return;
    }
    if(blobs[url]){ stream(blobs[url]); return; }
    fetch(url).then(function(r){return r.blob();})
      .then(stream).catch(function(){ fail('captured'); });
  }catch(e){ fail('captured'); }
};
})();
""".trimIndent()
}

class FileDownloadBridge(
    private val view: WebView,
    private val context: Context,
    private val profileIdProvider: () -> String?,
    private val sourceLabel: String,
    private val askBeforeDownload: () -> Boolean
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

    private fun hostOf(url: String): String =
        DownloadLogic.originOf(url)?.host ?: "page"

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
                "host=${hostOf(view.url ?: "")} name=$safeName"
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
        val safe = (detail ?: "").take(80)
            .replace(Regex("[^A-Za-z0-9._: /-]"), "_")
        log("diag", "${kind ?: "?"} $safe surface=$sourceLabel")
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
            sourceLabel, totalBytes = size
        )
        blobEntries[id] = entryId
        DownloadStore.registerCancel(entryId) {
            approvals[id] = -1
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
                FileDownloads.requestBlob(view, url, suggestedName)
            }
        }
        log(
            "waiting",
            "blob id=$id via=${via ?: "click"} " +
                "host=${hostOf(view.url ?: "")} size=$size " +
                "ask=${askBeforeDownload()}"
        )
        // Capture starts as soon as this call returns to JS,
        // whichever way the save decision goes; the ack watchdog
        // therefore arms now, not after the dialog.
        scheduleAckWatchdog(id, url, suggestedName, entryId)
        if (!askBeforeDownload()) {
            approvals[id] = 1
            log("approved", "blob id=$id auto")
            return id
        }
        main.post {
            confirmIfNeeded(
                suggestedName?.takeIf { it.isNotBlank() } ?: "file",
                onApproved = { chooseLocation ->
                    log("approved", "blob id=$id dialog")
                    if (chooseLocation) {
                        approveBlobToSaf(id, suggestedName)
                    } else {
                        approvals[id] = 1
                        maybeStartSave(id)
                    }
                },
                onCancelled = {
                    approvals[id] = -1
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
            val retries = FileDownloads.sharedAckRetries[id] ?: 0
            log("ack-missing", "blob id=$id retries=$retries")
            if (retries < 1) {
                FileDownloads.sharedAckRetries[id] = retries + 1
                recentBlobUrls.remove(url)
                // Retire the old id: if its frame later delivers
                // anyway, beginBlob rejects it instead of running
                // a second capture into the same entry.
                approvals[id] = -1
                FileDownloads.requestBlob(view, url, name)
            } else {
                approvals[id] = -1
                DownloadStore.error(
                    entryId, "captured",
                    "The page did not start sending the file"
                )
            }
        }, 3_000)
    }

    private fun approveBlobToSaf(id: Long, name: String?) {
        val activity = context as? MainActivity
        if (activity == null) {
            approvals[id] = 1
            maybeStartSave(id)
            return
        }
        val fileName = DownloadLogic.sanitiseFileName(name, null)
        activity.launchCreateDocument(fileName, "*/*") { uri ->
            if (uri == null) {
                approvals[id] = -1
                active.remove(id)?.let { entry ->
                    synchronized(entry) {
                        entry.done = true
                        discardActive(entry)
                    }
                }
                blobEntries[id]?.let { DownloadStore.cancelled(it) }
                log("cancelled", "saf blob id=$id")
            } else {
                safTargets[id] = uri
                approvals[id] = 1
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
    ): Boolean {
        val entryId = blobEntries[id]
        if (entryId == null || approvals[id] == -1) {
            log("diag", "begin-unknown blob id=$id")
            return false
        }
        if (active.containsKey(id) ||
            active.values.any { it.entryId == entryId && !it.done }
        ) {
            log("diag", "begin-duplicate blob id=$id")
            return false
        }
        FileDownloads.sharedBeginSeen.add(id)
        // Prune retained begin acks by age (ids are monotonic).
        if (FileDownloads.sharedBeginSeen.size > 128) {
            FileDownloads.sharedBeginSeen.removeIf { it < id - 64 }
        }
        val mimeType = mime?.takeIf { it.isNotBlank() }
            ?: "application/octet-stream"
        val fileName = DownloadLogic.sanitiseFileName(name, mimeType)
        log(
            "metadata",
            "blob id=$id name=$fileName mime=$mimeType size=$size"
        )
        return runCatching {
            val dir = File(context.cacheDir, "shanev-downloads")
            dir.mkdirs()
            val cacheFile = File.createTempFile(
                "blob-$id-", ".part", dir
            )
            val out = BufferedOutputStream(
                FileOutputStream(cacheFile), 256 * 1024
            )
            active[id] = FileDownloads.ActiveBlob(
                fileName, mimeType, cacheFile, out, entryId, size
            )
            DownloadStore.rename(entryId, fileName, mimeType)
            DownloadStore.stage(
                entryId, "capture", "Downloads/$fileName"
            )
            DownloadStore.progress(entryId, 0, size, stage = "capture")
            log(
                "streaming",
                "blob id=$id stage=capture bytes=0/$size chunks=0"
            )
            true
        }.getOrElse {
            log("failed:storage", "blob id=$id capture-cache")
            DownloadStore.error(
                entryId, "storage",
                "Could not create the temporary file"
            )
            FileDownloads.toast(
                context, "Could not save the file (storage)."
            )
            false
        }
    }

    /**
     * One base64 chunk from JS. Returns whether JS should keep
     * sending (false: cancelled, superseded, or final chunk).
     * Byte log is throttled -- first chunk, every 1 MB, last -- so
     * latest.log proves whether chunks flowed and where they
     * stopped, without flooding on large files.
     */
    @JavascriptInterface
    fun chunkBlob(
        id: Long, base64Chunk: String?, isLast: Boolean
    ): Boolean {
        val entry = active[id] ?: return false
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
                    if (entry.chunkCount == 1L || isLast ||
                        entry.receivedBytes - entry.lastLoggedBytes >=
                        1024 * 1024
                    ) {
                        entry.lastLoggedBytes = entry.receivedBytes
                        log(
                            "streaming",
                            "blob id=$id stage=capture " +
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
                log(
                    "captured",
                    "blob id=$id stage=capture " +
                        "bytes=${entry.receivedBytes}/" +
                        "${entry.totalBytes} " +
                        "chunks=${entry.chunkCount}"
                )
                if (entry.totalBytes > 0 &&
                    entry.receivedBytes != entry.totalBytes
                ) {
                    // Truncated stream (frame died but a final
                    // chunk still arrived, or JS bug): never save
                    // a partial file as if it were complete.
                    entry.done = true
                    active.remove(id)
                    discardActive(entry)
                    log(
                        "failed:data",
                        "blob id=$id incomplete " +
                            "${entry.receivedBytes}/${entry.totalBytes}"
                    )
                    DownloadStore.error(
                        entry.entryId, "data",
                        "The page sent an incomplete file " +
                            "(${entry.receivedBytes} of " +
                            "${entry.totalBytes} bytes)"
                    )
                    FileDownloads.toast(
                        context,
                        "Could not save the file (incomplete)."
                    )
                    return@runCatching false
                }
                // Retry from cache from now on: the page/frame may
                // be long gone, the bytes are already native.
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
                } else if (approvals[id] == 0) {
                    // Captured, waiting on the dialog/SAF picker.
                    // WAITING never stall-labels; the dialog owns
                    // this state.
                    DownloadStore.stage(entry.entryId, "waiting")
                    log(
                        "waiting",
                        "blob id=$id stage=approval " +
                            "bytes=${entry.receivedBytes}"
                    )
                } else {
                    entry.done = true
                    active.remove(id)
                    discardActive(entry)
                }
                false
            }.getOrElse {
                entry.done = true
                active.remove(id)
                discardActive(entry)
                DownloadStore.error(
                    entry.entryId, "data",
                    "Data transfer from the page failed"
                )
                log(
                    "failed:data",
                    "blob id=$id bytes=${entry.receivedBytes}/" +
                        "${entry.totalBytes} " +
                        "chunks=${entry.chunkCount}"
                )
                FileDownloads.toast(
                    context,
                    "Could not save the file (data transfer)."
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
        var pending: FileDownloads.PendingFile? = null
        var savedUri: Uri? = null
        var savedPath = "Downloads/${entry.fileName}"
        var lastLogged = 0L
        val result = runCatching {
            val safUri = entry.safUri ?: safTargets.remove(id)
                .also { entry.safUri = it }
            val target = if (safUri != null) {
                val out = context.contentResolver
                    .openOutputStream(safUri, "wt")
                    ?: error("storage: could not open chosen location")
                FileDownloads.PendingFile(
                    safUri, null, out, entry.fileName
                )
            } else {
                FileDownloads.openDownloadsTarget(
                    context, entry.fileName, entry.mimeType
                )
            }
            pending = target
            savedUri = target.uri
            savedPath = target.displayPath
            DownloadStore.stage(
                entry.entryId, "saving", target.displayPath
            )
            DownloadStore.savingProgress(
                entry.entryId, 0, entry.receivedBytes
            )
            log(
                "saving",
                "blob id=$id stage=saving " +
                    "bytes=0/${entry.receivedBytes}"
            )
            var copied = 0L
            FileInputStream(entry.cacheFile).use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    if (entry.done) error("cancelled")
                    val read = input.read(buffer)
                    if (read < 0) break
                    target.out.write(buffer, 0, read)
                    copied += read
                    DownloadStore.savingProgress(
                        entry.entryId, copied, entry.receivedBytes
                    )
                    if (copied - lastLogged >= 1024 * 1024 ||
                        copied == entry.receivedBytes
                    ) {
                        lastLogged = copied
                        log(
                            "saving",
                            "blob id=$id stage=saving " +
                                "bytes=$copied/" +
                                "${entry.receivedBytes}"
                        )
                    }
                }
            }
            FileDownloads.finishTarget(context, target)
            pending = null
            copied
        }
        if (entry.done) {
            // Cancelled mid-copy: remove partial target + cache,
            // entry already reads CANCELLED.
            FileDownloads.discardTarget(context, pending)
            active.remove(id)
            discardActive(entry)
            log("cancelled", "blob id=$id during saving")
            return
        }
        result.onSuccess { copied ->
            active.remove(id)
            discardActive(entry)
            log(
                "saved",
                "blob id=$id ${entry.fileName} bytes=$copied"
            )
            // DONE only now: file is in storage.
            DownloadStore.done(
                entry.entryId, savedPath,
                savedUri ?: entry.safUri, entry.mimeType, copied
            )
            FileDownloads.toast(
                context,
                "Saved ${entry.fileName} to $savedPath"
            )
        }.onFailure {
            FileDownloads.discardTarget(context, pending)
            entry.saveStarted = false
            log(
                "failed:storage",
                "blob id=$id saving bytes=${entry.receivedBytes}"
            )
            DownloadStore.error(
                entry.entryId, "storage",
                "Could not finish writing the file"
            )
            FileDownloads.toast(
                context, "Could not save the file (storage)."
            )
        }
    }

    @JavascriptInterface
    fun onBlobError(id: Long, stage: String?) {
        val entry = active[id]
        if (entry != null && (entry.captureDone || entry.done)) {
            // Capture already completed natively; a late JS error
            // (e.g. from the frame that lost the transfer race)
            // must not kill a file we already hold.
            log("diag", "late-error blob id=$id stage=${stage ?: "?"}")
            return
        }
        active.remove(id)
        if (entry != null) {
            synchronized(entry) {
                entry.done = true
                discardActive(entry)
            }
        }
        val entryId = entry?.entryId ?: blobEntries[id]
        // A superseded id (watchdog retry) must not error the entry
        // its replacement is now capturing into.
        if (entryId != null && active.values.any {
                it.entryId == entryId && !it.done
            }
        ) {
            log("diag", "superseded-error blob id=$id")
            return
        }
        log(
            "failed:${stage ?: "captured"}",
            "blob id=$id bytes=${entry?.receivedBytes ?: 0}/" +
                "${entry?.totalBytes ?: -1} " +
                "chunks=${entry?.chunkCount ?: 0}"
        )
        entryId?.let {
            DownloadStore.error(
                it, stage ?: "captured",
                "The page could not provide the file " +
                    "(${stage ?: "capture"} stage)"
            )
        }
        FileDownloads.toast(
            context,
            "Could not save the file (${stage ?: "capture"} stage)."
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
                        FileDownloads.requestBlob(view, url, name)
                    }
                }, 450)
            }
            url.startsWith("http://") || url.startsWith("https://") -> {
                val fileName = DownloadLogic.resolveFileName(
                    null, url, contentDisposition, mimeType
                )
                val entryId = DownloadStore.begin(fileName, sourceLabel)
                DownloadStore.registerRetry(entryId) {
                    main.post {
                        startHttp(
                            url, userAgent, contentDisposition,
                            mimeType, fileName, false, entryId
                        )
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
                settle { onApproved(false) }
            }
            .setNeutralButton("Choose location") { _, _ ->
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
        if (chooseLocation) {
            val activity = context as? MainActivity
            if (activity != null) {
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
                setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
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
            log("failed:storage", "downloadmanager $fileName")
            DownloadStore.error(
                entryId, "storage", "Download could not start"
            )
            FileDownloads.toast(context, "Download could not start.")
        }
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
        var pending: FileDownloads.PendingFile? = null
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
                    val target = if (safUri != null) {
                        val out = context.contentResolver
                            .openOutputStream(safUri)
                            ?: error("storage: could not open location")
                        FileDownloads.PendingFile(safUri, null, out, fileName)
                    } else {
                        FileDownloads.openDownloadsTarget(
                            context, fileName, mimeType
                        )
                    }
                    pending = target
                    log("storage", "http $fileName started")
                    DownloadStore.rename(entryId, fileName, mimeType)
                    DownloadStore.stage(
                        entryId, "data", target.displayPath
                    )
                    val total = response.body?.contentLength() ?: -1
                    DownloadStore.progress(entryId, 0, total)
                    val source = response.body?.byteStream()
                        ?: error("data: empty body")
                    var received = 0L
                    source.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            target.out.write(buffer, 0, read)
                            received += read
                            DownloadStore.progress(
                                entryId, received, total
                            )
                        }
                    }
                    DownloadStore.stage(entryId, "saving")
                    FileDownloads.finishTarget(context, target)
                    pending = null
                    log("saved", "http $fileName")
                    DownloadStore.done(
                        entryId, target.displayPath, target.uri,
                        mimeType, received
                    )
                    FileDownloads.toast(
                        context,
                        "Saved $fileName to ${target.displayPath}"
                    )
                    return
                }
            }
        } catch (e: Exception) {
            FileDownloads.discardTarget(context, pending)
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
                    DownloadStore.stage(entryId, "waiting")
                    DownloadStore.progress(entryId, downloaded, total)
                }
                else -> DownloadStore.progress(entryId, downloaded, total)
            }
            cursor.close()
            Thread.sleep(500)
        }
    }
}
