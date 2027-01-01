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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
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
 * - Content-Disposition filename/filename* (RFC 5987), MIME ->
 *   extension correction, sanitised names.
 * - Optional ask-before-download dialog with a SAF "choose location"
 *   route; completion notification with an Open action.
 *
 * Diagnostics log stages (detected/captured/metadata/data/storage/
 * saved/failed:<stage>) without credentials or query strings.
 *
 * Lifecycle: HTTP downloads run in DownloadManager / OkHttp threads
 * and survive background/PiP. Blob streaming depends on the page's JS
 * staying alive; if Android suspends the renderer in background the
 * transfer pauses and the stage log shows where it stopped — the
 * partial MediaStore entry is removed, never reported as saved.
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

    /** Opens a MediaStore Downloads entry for streaming writes. */
    internal class ActiveBlob(
        val fileName: String, val mimeType: String,
        val pending: PendingFile,
        val entryId: Long, val totalBytes: Long,
        @Volatile var receivedBytes: Long = 0,
        @Volatile var done: Boolean = false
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
  pollBlobApproval:function(i){
    return window.ShanevDownload.pollBlobApproval(i); },
  diag:function(k,d){
    try{ window.ShanevDownload.diag(k,d); }catch(e){} },
  recordRequest:function(u,m,h,b,c,s){
    window.ShanevDownload.recordRequest(u,m,h,b,c,s); },
  beginBlob:function(i,n,m,z){
    window.ShanevDownload.beginBlob(i,n,m,z); },
  chunkBlob:function(i,c,l){
    window.ShanevDownload.chunkBlob(i,c,l); },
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
// Start a blob download FROM THIS FRAME. Native approval (dialog /
// SAF picker) is asynchronous, but only this frame holds the Blob
// registry, so JS polls the bridge for the decision and then streams
// from here. The old flow had native evaluateJavascript the stream
// call in the MAIN frame: blobs created in iframes (artifact/file
// previews are cross-origin iframes on AI sites) were never found.
var pendingResolved={};
window.__shanevStartBlobDownload=function(url,name,via){
  // Community-proven pattern (fetch started before revoke still gets
  // the file): resolve the Blob NOW, at click time. Registry hits
  // are already safe, but a registry miss (worker/iframe-minted or
  // pre-capture blob) would otherwise fetch only after the native
  // approval dialog, by which time the site has revoked the URL.
  var resolved=null;
  try{
    // Registry hit stays a raw Blob so an auto-approved download
    // begins synchronously, not even a microtask later.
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
  if(resolved) pendingResolved[id]=resolved;
  // Ask-before-download OFF is approved synchronously natively, so
  // check BEFORE arming the interval: streaming then starts in this
  // same task, in this frame, even if the site immediately tears
  // down the iframe/panel after the click (the stalled-at-waiting
  // device symptom: interval polling in a dying frame never ran).
  var settled=false;
  function checkApproval(){
    var state=0;
    try{ state=bridge.pollBlobApproval(id); }catch(e){}
    if(state===1){
      settled=true;
      window.__shanevStreamBlob(id,url,name||'');
      return true;
    }
    if(state<0){ settled=true; return true; }
    return false;
  }
  if(checkApproval()) return;
  var waited=0; var slowLogged=false;
  var timer=setInterval(function(){
    waited+=150;
    if(checkApproval()){ clearInterval(timer); return; }
    if(waited>=3000&&!slowLogged){
      slowLogged=true;
      bridge.diag('approval-slow',String(id));
    }
    if(waited>180000){
      clearInterval(timer);
      bridge.diag('approval-timeout',String(id));
    }
  },150);
};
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
document.addEventListener('submit',function(ev){
  try{
    var form=ev.target;
    var method=(form.method||'get').toUpperCase();
    if(method!=='POST'||!pendingForms) return;
    var action=new URL(form.action||location.href,location.href).href;
    var params=new URLSearchParams();
    var fd=new FormData(form);
    fd.forEach(function(v,k){ if(typeof v==='string') params.append(k,v); });
    pendingForms.set(ev,{action:action,body:params.toString()});
  }catch(e){}
},true);
document.addEventListener('submit',function(ev){
  try{
    var cand=pendingForms?pendingForms.get(ev):null;
    if(!cand) return;
    pendingForms.delete(ev);
    if(ev.defaultPrevented) return;
    recordRequest(cand.action,'POST',{},cand.body,
      'application/x-www-form-urlencoded','form');
  }catch(e){}
},false);
// Native asks JS to stream a captured blob/data URL by download id.
window.__shanevStreamBlob=function(id,url,name){
  function fail(stage){ try{bridge.onBlobError(id,stage);}catch(e){} }
  function stream(blob){
    var mime=blob.type||'application/octet-stream';
    // File objects carry their own name when the anchor has none.
    var fileName=name||blob.name||'';
    try{ bridge.beginBlob(id,fileName,mime,blob.size); }
    catch(e){ fail('captured'); return; }
    var CHUNK=256*1024; var offset=0;
    function next(){
      if(offset>=blob.size){
        try{ bridge.chunkBlob(id,'',true); }catch(e){}
        forget(url);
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
        try{ bridge.chunkBlob(id,btoa(bin),last); }
        catch(e){ fail('data'); return; }
        if(last) forget(url); else next();
      }).catch(function(){ fail('data'); });
    }
    if(blob.size===0){
      try{ bridge.chunkBlob(id,'',true); }catch(e){}
      forget(url);
    } else next();
  }
  var began=false;
  var origStream=stream;
  stream=function(blob){ began=true; origStream(blob); };
  setTimeout(function(){
    if(began) return;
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
      if(pre instanceof Blob){ stream(pre); return; }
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

    private data class RecordedRequest(
        val method: String, val headers: Map<String, String>,
        val body: String, val contentType: String, val at: Long,
        val source: String
    )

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

    // Approval state per blob download id: 0 pending, 1 approved
    // (stream now, from the requesting frame), -1 cancelled. JS in
    // the originating frame polls this; native cannot evaluate JS
    // into an iframe, which is why the old main-frame stream call
    // missed iframe-created blobs.
    private val approvals = FileDownloads.sharedApprovals
    private val blobEntries = FileDownloads.sharedBlobEntries
    private val recentBlobUrls = FileDownloads.sharedRecentBlobUrls

    @JavascriptInterface
    fun pollBlobApproval(id: Long): Int {
        val state = approvals[id] ?: return -1
        if (state != 0) approvals.remove(id)
        return state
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
                    FileDownloads.discardTarget(context, entry.pending)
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
        if (!askBeforeDownload()) {
            // Synchronous approval: JS polls once immediately after
            // this call returns and streams in the same task, in the
            // originating frame. The old main.post + 150 ms interval
            // lost the race when the site tore down its iframe/panel
            // right after the click -- banner stuck at Waiting.
            approvals[id] = 1
            log("approved", "blob id=$id auto")
            scheduleAckWatchdog(id, url, suggestedName, entryId)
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
                    }
                    scheduleAckWatchdog(id, url, suggestedName, entryId)
                },
                onCancelled = {
                    approvals[id] = -1
                    DownloadStore.cancelled(entryId)
                    log("cancelled", "blob id=$id")
                }
            )
        }
        return id
    }

    /**
     * Approved but no beginBlob ack in 3 s: retry the start once
     * (dedupe cleared), then fail the entry honestly instead of
     * leaving it at Waiting until a stall label. Runs on main.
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
                approvals.remove(id)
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
            return
        }
        val fileName = DownloadLogic.sanitiseFileName(name, null)
        activity.launchCreateDocument(fileName, "*/*") { uri ->
            if (uri == null) {
                approvals[id] = -1
                blobEntries[id]?.let { DownloadStore.cancelled(it) }
                log("cancelled", "saf blob id=$id")
            } else {
                safTargets[id] = uri
                approvals[id] = 1
            }
        }
    }

    private val safTargets = FileDownloads.sharedSafTargets

    @JavascriptInterface
    fun beginBlob(id: Long, name: String?, mime: String?, size: Long) {
        FileDownloads.sharedBeginSeen.add(id)
        log("streaming", "blob id=$id bytes=0/$size")
        val mimeType = mime?.takeIf { it.isNotBlank() }
            ?: "application/octet-stream"
        val fileName = DownloadLogic.sanitiseFileName(name, mimeType)
        log("metadata", "blob id=$id name=$fileName mime=$mimeType size=$size")
        runCatching {
            val safUri = safTargets.remove(id)
            val pending = if (safUri != null) {
                val out = context.contentResolver.openOutputStream(safUri)
                    ?: error("storage: could not open chosen location")
                FileDownloads.PendingFile(
                    safUri, null, out, fileName
                )
            } else {
                FileDownloads.openDownloadsTarget(context, fileName, mimeType)
            }
            val entryId = blobEntries[id]
                ?: DownloadStore.begin(fileName, sourceLabel)
                    .also { blobEntries[id] = it }
            active[id] = FileDownloads.ActiveBlob(
                fileName, mimeType, pending, entryId, size
            )
            DownloadStore.rename(entryId, fileName, mimeType)
            DownloadStore.stage(
                entryId, "data", pending.displayPath
            )
            DownloadStore.progress(entryId, 0, size)
            log("storage", "blob id=$id started")
        }.onFailure {
            log("failed:storage", "blob id=$id")
            blobEntries[id]?.let {
                DownloadStore.error(
                    it, "storage",
                    "Could not create the file in Downloads"
                )
            }
            FileDownloads.toast(context, "Could not save the file (storage).")
        }
    }

    @JavascriptInterface
    fun chunkBlob(id: Long, base64Chunk: String?, isLast: Boolean) {
        val entry = active[id] ?: return
        synchronized(entry) {
            if (entry.done) return
            runCatching {
                if (!base64Chunk.isNullOrEmpty()) {
                    val bytes = Base64.decode(
                        base64Chunk, Base64.DEFAULT
                    )
                    entry.pending.out.write(bytes)
                    val firstChunk = entry.receivedBytes == 0L
                    entry.receivedBytes += bytes.size
                    if (firstChunk) {
                        log(
                            "streaming",
                            "blob id=$id bytes=" +
                                "${entry.receivedBytes}/${entry.totalBytes}"
                        )
                    }
                    DownloadStore.progress(
                        entry.entryId, entry.receivedBytes,
                        entry.totalBytes
                    )
                }
                if (isLast) {
                    entry.done = true
                    active.remove(id)
                    Thread {
                        val result = runCatching {
                            FileDownloads.finishTarget(context, entry.pending)
                        }
                        if (result.isSuccess) {
                            FileDownloads.sharedBeginSeen.remove(id)
                            log("saved", "blob id=$id ${entry.fileName}")
                            // DONE only now: file is in storage.
                            DownloadStore.done(
                                entry.entryId,
                                entry.pending.displayPath,
                                entry.pending.uri, entry.mimeType,
                                entry.receivedBytes
                            )
                            FileDownloads.toast(
                                context,
                                "Saved ${entry.fileName} to " +
                                    entry.pending.displayPath
                            )
                        } else {
                            log("failed:storage", "blob id=$id finish")
                            FileDownloads.discardTarget(context, entry.pending)
                            DownloadStore.error(
                                entry.entryId, "storage",
                                "Could not finish writing the file"
                            )
                            FileDownloads.toast(
                                context, "Could not save the file (storage)."
                            )
                        }
                    }.start()
                }
            }.onFailure {
                entry.done = true
                active.remove(id)
                FileDownloads.discardTarget(context, entry.pending)
                DownloadStore.error(
                    entry.entryId, "data",
                    "Data transfer from the page failed"
                )
                log("failed:data", "blob id=$id")
                FileDownloads.toast(
                    context, "Could not save the file (data transfer)."
                )
            }
        }
    }

    @JavascriptInterface
    fun onBlobError(id: Long, stage: String?) {
        val entry = active.remove(id)
        if (entry != null) {
            synchronized(entry) {
                entry.done = true
                FileDownloads.discardTarget(context, entry.pending)
            }
        }
        FileDownloads.sharedBeginSeen.remove(id)
        log("failed:${stage ?: "captured"}", "blob id=$id")
        (entry?.entryId ?: blobEntries[id])?.let {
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
            recorded[url] = RecordedRequest(
                method.uppercase(), headers, body ?: "",
                contentType ?: "", System.currentTimeMillis(),
                source ?: "fetch"
            )
            if (recorded.size > 32) {
                recorded.entries.minByOrNull { it.value.at }
                    ?.let { recorded.remove(it.key) }
            }
        }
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
            if (!fresh) recorded.remove(url)
            return null
        }
        return rec
    }

    private fun startHttp(
        url: String, userAgent: String?, contentDisposition: String?,
        mimeType: String?, fileName: String, chooseLocation: Boolean,
        entryId: Long
    ) {
        val rec = replayCandidate(url)?.also { recorded.remove(url) }
        val needsReplay = rec != null
        if (rec != null && rec.method != "GET") {
            // Explicit confirmation: this sends the form a second time.
            var settled = false
            AlertDialog.Builder(context)
                .setTitle("Send form again to download?")
                .setMessage(
                    "$fileName\nThe website answered your form with a " +
                        "file, but Android WebView cannot hand that " +
                        "file to the app. Downloading sends the same " +
                        "form once more. Continue only if submitting " +
                        "it twice is safe."
                )
                .setPositiveButton("Send again") { _, _ ->
                    if (!settled) {
                        settled = true
                        proceedHttp(
                            url, userAgent, mimeType, fileName,
                            chooseLocation, rec, entryId
                        )
                    }
                }
                .setNegativeButton("Cancel") { _, _ ->
                    if (!settled) {
                        settled = true
                        DownloadStore.cancelled(entryId)
                        log("cancelled", "post-replay $fileName")
                    }
                }
                .setOnCancelListener {
                    if (!settled) {
                        settled = true
                        DownloadStore.cancelled(entryId)
                        log("cancelled", "post-replay $fileName")
                    }
                }
                .show()
            return
        }
        proceedHttp(
            url, userAgent, mimeType, fileName, chooseLocation, rec, entryId
        )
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
