package id.web.shanev.space.browser

import android.webkit.WebView
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.util.Collections
import java.util.WeakHashMap

/**
 * One captured network request, Chrome-DevTools-Network shaped.
 * Payload/response bodies exist only in native memory (never logged,
 * never persisted), capped per entry; see DevToolsStore caps.
 */
data class NetworkEntry(
    val id: Long,
    @Volatile var method: String,
    @Volatile var url: String,
    val isMainFrame: Boolean,
    @Volatile var requestHeaders: Map<String, String> = emptyMap(),
    val startedAt: Long = System.currentTimeMillis(),
    @Volatile var statusCode: Int? = null,
    @Volatile var statusText: String? = null,
    @Volatile var durationMs: Long? = null,
    @Volatile var transferSize: Long? = null,
    @Volatile var encodedSize: Long? = null,
    @Volatile var decodedSize: Long? = null,
    @Volatile var initiatorType: String? = null,
    /** fetch | xhr | websocket | beacon | document | script | style | img | font | other */
    @Volatile var type: String = "other",
    @Volatile var requestBody: String? = null,
    @Volatile var requestTruncated: Boolean = false,
    @Volatile var responseHeaders: Map<String, String> = emptyMap(),
    @Volatile var responseBody: String? = null,
    @Volatile var responseTruncated: Boolean = false,
    @Volatile var mimeType: String? = null,
    @Volatile var protocol: String? = null,
    @Volatile var fromCache: Boolean = false,
    @Volatile var initiatorStack: String? = null,
    @Volatile var error: String? = null,
    @Volatile var timingDetail: String? = null,
    /** WebSocket frames, newest last, capped. */
    val frames: MutableList<String> =
        Collections.synchronizedList(mutableListOf()),
    @Volatile var frameCount: Int = 0,
    /** JS capture id when this entry came from the page-side wrap. */
    @Volatile var captureId: String? = null,
    @Volatile var mergedNative: Boolean = false
) {
    val displayType: String
        get() = when {
            type in setOf("fetch", "xhr", "websocket", "beacon") -> type
            isMainFrame -> "document"
            initiatorType == "script" || urlPathEnds(".js", ".mjs") -> "script"
            initiatorType == "link" && urlPathEnds(".css") -> "style"
            initiatorType == "css" -> "style"
            initiatorType == "img" || initiatorType == "image" ||
                urlPathEnds(".png", ".jpg", ".jpeg", ".gif", ".webp",
                    ".svg", ".avif", ".ico") -> "img"
            urlPathEnds(".woff", ".woff2", ".ttf", ".otf") -> "font"
            initiatorType == "fetch" || initiatorType == "xmlhttprequest" ->
                "fetch"
            else -> type
        }

    private fun urlPathEnds(vararg suffixes: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return suffixes.any { path.endsWith(it) }
    }
}

data class WebDiagnostic(
    val lastLifecycle: String = "-",
    val lastMainFrameError: String = "-",
    val progress: Int = 0,
    val currentUrl: String = "-"
)

/**
 * Preserved devtools logs keyed by session ("account:<id>" / "browser" /
 * preview). Entries live in native memory only: they survive navigation
 * while Preserve log is on, and payloads are never written to disk or
 * AppLog. Caps: 500 entries, 32K chars per body (JS-enforced, re-capped
 * here), 50 WebSocket frames per entry.
 */
object DevToolsStore {

    private val diagnostics =
        mutableMapOf<String, androidx.compose.runtime.MutableState<WebDiagnostic>>()

    fun diagnosticState(
        key: String
    ): androidx.compose.runtime.MutableState<WebDiagnostic> =
        synchronized(this) {
            diagnostics.getOrPut(key) {
                androidx.compose.runtime.mutableStateOf(WebDiagnostic())
            }
        }

    fun updateDiagnostic(key: String, update: (WebDiagnostic) -> WebDiagnostic) {
        val state = diagnosticState(key)
        state.value = update(state.value)
    }

    private const val MAX_ENTRIES = 500
    private const val MAX_BODY_CHARS = 32768
    private const val MAX_FRAMES = 50
    private const val MERGE_WINDOW_MS = 6000L
    private var nextId = 1L

    private val consoleByKey = mutableMapOf<String, SnapshotStateList<ConsoleEntry>>()
    private val networkByKey = mutableMapOf<String, SnapshotStateList<NetworkEntry>>()
    private val pending = mutableListOf<Pair<String, NetworkEntry>>()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var flushScheduled = false

    private fun scheduleFlush() {
        synchronized(pending) {
            if (flushScheduled) return
            flushScheduled = true
        }
        mainHandler.postDelayed({
            val batch = synchronized(pending) {
                flushScheduled = false
                pending.toList().also { pending.clear() }
            }
            for ((key, entry) in batch) {
                val list = network(key)
                synchronized(list) {
                    if (list.size >= MAX_ENTRIES) list.removeAt(0)
                    if (!list.contains(entry)) list.add(entry)
                }
            }
        }, 400)
    }

    @Synchronized
    fun console(key: String): SnapshotStateList<ConsoleEntry> =
        consoleByKey.getOrPut(key) { mutableStateListOf() }

    @Synchronized
    fun network(key: String): SnapshotStateList<NetworkEntry> =
        networkByKey.getOrPut(key) { mutableStateListOf() }

    fun addConsole(key: String, entry: ConsoleEntry) {
        val list = console(key)
        synchronized(list) {
            if (list.size >= MAX_ENTRIES) list.removeAt(0)
            list.add(entry)
        }
    }

    private fun allEntries(key: String): List<NetworkEntry> {
        val listed = synchronized(network(key)) { network(key).toList() }
        val queued = synchronized(pending) {
            pending.filter { it.first == key }.map { it.second }
        }
        return listed + queued
    }

    private fun enqueue(key: String, entry: NetworkEntry) {
        synchronized(pending) { pending.add(key to entry) }
        scheduleFlush()
    }

    /**
     * Native intercept sighting (shouldInterceptRequest, returns null --
     * observation only, the real Chromium pipeline loads the resource).
     * Merges into a JS-captured entry for the same request instead of
     * duplicating fetch/XHR rows.
     */
    fun addRequest(
        key: String,
        method: String,
        url: String,
        isMainFrame: Boolean,
        requestHeaders: Map<String, String> = emptyMap()
    ): NetworkEntry? {
        if (url.startsWith("data:") || url.startsWith("blob:") ||
            url.startsWith("about:")
        ) return null
        val now = System.currentTimeMillis()
        val jsMatch = allEntries(key).firstOrNull {
            it.captureId != null && !it.mergedNative &&
                it.method.equals(method, true) && it.url == url &&
                now - it.startedAt in 0..MERGE_WINDOW_MS
        }
        if (jsMatch != null) {
            jsMatch.mergedNative = true
            if (requestHeaders.isNotEmpty()) {
                // Native headers include Cookie (main-frame/non-GET);
                // JS headers include Authorization set by the page.
                jsMatch.requestHeaders = requestHeaders + jsMatch.requestHeaders
            }
            return jsMatch
        }
        val entry = synchronized(this) {
            NetworkEntry(
                id = nextId++, method = method, url = url,
                isMainFrame = isMainFrame, requestHeaders = requestHeaders,
                type = if (isMainFrame) "document" else "other"
            )
        }
        enqueue(key, entry)
        return entry
    }

    /** Resource Timing completion for subresources/bundles. */
    fun completeRequest(
        key: String,
        url: String,
        statusCode: Int?,
        durationMs: Long?,
        transferSize: Long?,
        initiatorType: String?,
        encodedSize: Long? = null,
        decodedSize: Long? = null,
        protocol: String? = null,
        timingDetail: String? = null
    ) {
        val entry = allEntries(key).lastOrNull {
            it.url == url && it.durationMs == null
        } ?: allEntries(key).lastOrNull { it.url == url } ?: return
        if (statusCode != null && statusCode > 0 &&
            entry.statusCode == null
        ) entry.statusCode = statusCode
        if (durationMs != null && entry.durationMs == null) {
            entry.durationMs = durationMs
        }
        if (transferSize != null && transferSize >= 0) {
            entry.transferSize = transferSize
        }
        if (encodedSize != null && encodedSize > 0) entry.encodedSize = encodedSize
        if (decodedSize != null && decodedSize > 0) entry.decodedSize = decodedSize
        if (!protocol.isNullOrBlank()) entry.protocol = protocol
        if (!timingDetail.isNullOrBlank()) entry.timingDetail = timingDetail
        if (!initiatorType.isNullOrBlank() && entry.initiatorType == null) {
            entry.initiatorType = initiatorType
        }
        // transferSize 0 with a decoded body = served from cache.
        if (transferSize == 0L && (decodedSize ?: 0) > 0) {
            entry.fromCache = true
        }
    }

    private fun headersFrom(json: JSONObject?): Map<String, String> {
        if (json == null) return emptyMap()
        val out = linkedMapOf<String, String>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k.take(128)] = json.optString(k).take(4096)
            if (out.size >= 64) break
        }
        return out
    }

    /** One JSON event from the page-side capture wrap. */
    fun postCapture(key: String, json: String) {
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return
        val captureId = obj.optString("id").takeIf { it.isNotBlank() } ?: return
        val phase = obj.optString("phase")
        var entry = allEntries(key).firstOrNull { it.captureId == captureId }
        if (entry == null) {
            if (phase != "start") return
            val method = obj.optString("method", "GET").uppercase()
            val url = obj.optString("url").take(4096)
            if (url.isBlank()) return
            val now = System.currentTimeMillis()
            // Upgrade the native-intercept row for this same request.
            entry = allEntries(key).firstOrNull {
                it.captureId == null && it.method.equals(method, true) &&
                    it.url == url && now - it.startedAt in 0..MERGE_WINDOW_MS
            }
            if (entry == null) {
                entry = synchronized(this) {
                    NetworkEntry(
                        id = nextId++, method = method, url = url,
                        isMainFrame = false
                    )
                }
                enqueue(key, entry)
            } else {
                entry.mergedNative = true
            }
            entry.captureId = captureId
            entry.type = obj.optString("type", "fetch")
            val jsHeaders = headersFrom(obj.optJSONObject("requestHeaders"))
            if (jsHeaders.isNotEmpty()) {
                entry.requestHeaders = entry.requestHeaders + jsHeaders
            }
            entry.initiatorStack =
                obj.optString("initiator").take(1200).ifBlank { null }
            entry.initiatorType = entry.type
            return
        }
        when (phase) {
            "payload" -> {
                entry.requestBody =
                    obj.optString("requestBody").take(MAX_BODY_CHARS)
                entry.requestTruncated = obj.optBoolean("requestTruncated")
            }
            "response", "complete" -> {
                val status = obj.optInt("status", 0)
                if (status > 0) entry.statusCode = status
                obj.optString("statusText").ifBlank { null }
                    ?.let { entry.statusText = it }
                val rh = headersFrom(obj.optJSONObject("responseHeaders"))
                if (rh.isNotEmpty()) entry.responseHeaders = rh
                obj.optString("mime").ifBlank { null }
                    ?.let { entry.mimeType = it }
                obj.optString("url").ifBlank { null }?.let { entry.url = it }
                if (obj.has("durationMs")) {
                    entry.durationMs = obj.optLong("durationMs")
                }
                if (obj.has("responseBody")) {
                    entry.responseBody =
                        obj.optString("responseBody").take(MAX_BODY_CHARS)
                    entry.responseTruncated =
                        obj.optBoolean("responseTruncated")
                    if (entry.transferSize == null) {
                        entry.transferSize =
                            entry.responseBody?.length?.toLong()
                    }
                }
            }
            "error" -> {
                entry.error = obj.optString("error").take(512)
                if (obj.has("durationMs")) {
                    entry.durationMs = obj.optLong("durationMs")
                }
            }
            "frame" -> {
                entry.frameCount++
                synchronized(entry.frames) {
                    if (entry.frames.size >= MAX_FRAMES) {
                        entry.frames.removeAt(0)
                    }
                    entry.frames.add(
                        (if (obj.optString("direction") == "out") "▲ "
                        else "▼ ") + obj.optString("data").take(4096)
                    )
                }
            }
        }
    }

    fun clearConsole(key: String) {
        val list = console(key)
        synchronized(list) { list.clear() }
    }

    fun clearNetwork(key: String) {
        val list = network(key)
        synchronized(list) { list.clear() }
        synchronized(pending) { pending.removeAll { it.first == key } }
    }

    /**
     * Page-side capture: fetch/XHR/WebSocket/sendBeacon wraps plus a
     * Resource Timing observer, installed at document start so bundles
     * and early API calls are seen like in desktop Chrome. Wraps call
     * through untouched (same arguments, same promise/response object);
     * bodies are read from clones/slices only.
     */
    val CAPTURE_SCRIPT: String = """
(function(){
${CaptchaHosts.JS_GUARD}
  if(window.__shanevNetCapture) return;
  var bridge=null;
  try{ bridge=window.ShanevDevTools||null; }catch(e){}
  if(!bridge || !bridge.postCapture) return; // retry on later inject
  window.__shanevNetCapture=true;
  var seq=0, CAP=32768, FCAP=4096;
  function post(o){ try{ bridge.postCapture(JSON.stringify(o)); }catch(e){} }
  function cap(s,n){ s=String(s==null?'':s); return s.length>(n||CAP)?s.slice(0,n||CAP):s; }
  function trunc(s,n){ return String(s==null?'':s).length>(n||CAP); }
  function stack(){ try{ return cap((new Error()).stack||'',1200); }catch(e){ return ''; } }
  function headersObj(h){ var o={}; try{
    if(!h) return o;
    if(typeof Headers!=='undefined' && h instanceof Headers){ h.forEach(function(v,k){o[k]=v;}); }
    else if(Array.isArray(h)){ h.forEach(function(p){ if(p&&p.length>1)o[String(p[0])]=String(p[1]); }); }
    else if(typeof h==='object'){ Object.keys(h).forEach(function(k){o[k]=String(h[k]);}); }
  }catch(e){} return o; }
  function textual(ct){ ct=String(ct||'').toLowerCase();
    return !ct || /text|json|xml|javascript|ecmascript|form-urlencoded|graphql|csv|html/.test(ct); }
  function bodyText(body,cb){
    try{
      if(body==null) return cb('');
      if(typeof body==='string') return cb(body);
      if(typeof URLSearchParams!=='undefined' && body instanceof URLSearchParams) return cb(body.toString());
      if(typeof FormData!=='undefined' && body instanceof FormData){
        var parts=[]; body.forEach(function(v,k){ parts.push(k+'='+(typeof v==='string'?v:'[file '+(v&&v.name||'')+' '+(v&&v.size||0)+'B]')); });
        return cb(parts.join('&'));
      }
      if(typeof Blob!=='undefined' && body instanceof Blob){
        if(!textual(body.type)) return cb('[binary '+body.size+'B '+(body.type||'')+']');
        body.slice(0,CAP).text().then(cb,function(){cb('[blob '+body.size+'B]');}); return;
      }
      if(body instanceof ArrayBuffer) return cb('[binary '+body.byteLength+'B]');
      if(ArrayBuffer.isView && ArrayBuffer.isView(body)) return cb('[binary '+body.byteLength+'B]');
      if(typeof ReadableStream!=='undefined' && body instanceof ReadableStream) return cb('[stream]');
      return cb(String(body));
    }catch(e){ cb(''); }
  }
  function readCapped(resp,cb){
    try{
      var ct=resp.headers&&resp.headers.get?resp.headers.get('content-type'):'';
      if(/event-stream/.test(String(ct||''))) return cb('[streaming response: body not buffered]',false);
      if(!textual(ct)) return cb('[binary response '+(ct||'')+']',false);
      var clone=resp.clone();
      if(clone.body && clone.body.getReader){
        var reader=clone.body.getReader(), chunks=[], total=0, dec=new TextDecoder();
        (function pump(){ reader.read().then(function(r){
          if(r.done){ cb(chunks.join(''),false); return; }
          total+=r.value.byteLength;
          chunks.push(dec.decode(r.value,{stream:true}));
          if(total>=CAP){ try{reader.cancel();}catch(e){} cb(cap(chunks.join('')),true); return; }
          pump();
        },function(){ cb(cap(chunks.join('')),false); }); })();
      } else {
        clone.text().then(function(t){ cb(cap(t),trunc(t)); },function(){cb('',false);});
      }
    }catch(e){ cb('',false); }
  }
  // ---- fetch ----
  if(window.fetch){
    var origFetch=window.fetch;
    window.fetch=function(input,init){
      var id='f'+(++seq)+'-'+Date.now(), t0=performance.now();
      var method='GET', url='', hdrs={}, reqBody=null, hasBody=false;
      try{
        if(typeof Request!=='undefined' && input instanceof Request){
          method=input.method||'GET'; url=input.url; hdrs=headersObj(input.headers);
          if(init&&init.method) method=init.method;
          if(init&&init.headers) hdrs=Object.assign(hdrs,headersObj(init.headers));
          if(init&&'body' in init){ reqBody=init.body; hasBody=true; }
          else if(method!=='GET'&&method!=='HEAD'){
            var c=input.clone(); c.text().then(function(t){
              post({phase:'payload',id:id,requestBody:cap(t),requestTruncated:trunc(t)});
            },function(){});
          }
        } else {
          url=String(input&&input.url||input||'');
          try{ url=new URL(url,location.href).href; }catch(e){}
          if(init){ method=init.method||'GET'; hdrs=headersObj(init.headers);
            if('body' in init){ reqBody=init.body; hasBody=true; } }
        }
      }catch(e){}
      post({phase:'start',id:id,type:'fetch',method:String(method).toUpperCase(),
        url:url,requestHeaders:hdrs,initiator:stack()});
      if(hasBody) bodyText(reqBody,function(t){
        post({phase:'payload',id:id,requestBody:cap(t),requestTruncated:trunc(t)}); });
      var p;
      try{ p=origFetch.apply(this,arguments); }
      catch(err){ post({phase:'error',id:id,error:String(err&&err.message||err),
        durationMs:Math.round(performance.now()-t0)}); throw err; }
      return Promise.resolve(p).then(function(resp){
        var rh={}; try{ resp.headers.forEach(function(v,k){rh[k]=v;}); }catch(e){}
        post({phase:'response',id:id,status:resp.status,statusText:resp.statusText||'',
          responseHeaders:rh,mime:(rh['content-type']||'').split(';')[0],
          durationMs:Math.round(performance.now()-t0),url:resp.url||url});
        readCapped(resp,function(t,tr){
          post({phase:'complete',id:id,responseBody:t,responseTruncated:tr,
            durationMs:Math.round(performance.now()-t0)}); });
        return resp;
      },function(err){
        post({phase:'error',id:id,error:String(err&&err.message||err),
          durationMs:Math.round(performance.now()-t0)}); throw err;
      });
    };
  }
  // ---- XHR ----
  if(window.XMLHttpRequest){
    var X=window.XMLHttpRequest, xo=X.prototype.open, xs=X.prototype.send,
        xh=X.prototype.setRequestHeader;
    X.prototype.open=function(method,url){
      this.__sh={id:'x'+(++seq)+'-'+Date.now(),method:String(method||'GET').toUpperCase(),
        url:'' ,headers:{},t0:0};
      try{ this.__sh.url=new URL(String(url),location.href).href; }
      catch(e){ this.__sh.url=String(url||''); }
      return xo.apply(this,arguments);
    };
    X.prototype.setRequestHeader=function(k,v){
      if(this.__sh) this.__sh.headers[String(k)]=String(v);
      return xh.apply(this,arguments);
    };
    X.prototype.send=function(body){
      var sh=this.__sh, self=this;
      if(sh){
        sh.t0=performance.now();
        post({phase:'start',id:sh.id,type:'xhr',method:sh.method,url:sh.url,
          requestHeaders:sh.headers,initiator:stack()});
        if(body!=null) bodyText(body,function(t){
          post({phase:'payload',id:sh.id,requestBody:cap(t),requestTruncated:trunc(t)}); });
        var done=false;
        var finish=function(){
          if(done) return; done=true;
          var rh={};
          try{ String(self.getAllResponseHeaders()||'').split(/\r?\n/).forEach(function(l){
            var i=l.indexOf(':'); if(i>0) rh[l.slice(0,i).trim()]=l.slice(i+1).trim(); }); }catch(e){}
          var rb='',rt=false;
          try{
            if(!self.responseType||self.responseType==='text'){ rb=cap(self.responseText||''); rt=trunc(self.responseText||''); }
            else if(self.responseType==='json'){ var s=JSON.stringify(self.response); rb=cap(s||''); rt=trunc(s||''); }
            else rb='['+self.responseType+' response]';
          }catch(e){}
          post({phase:'complete',id:sh.id,status:self.status||0,
            statusText:self.statusText||'',responseHeaders:rh,
            mime:(rh['content-type']||rh['Content-Type']||'').split(';')[0],
            responseBody:rb,responseTruncated:rt,
            durationMs:Math.round(performance.now()-sh.t0),
            url:self.responseURL||sh.url});
        };
        this.addEventListener('loadend',finish);
        this.addEventListener('error',function(){
          post({phase:'error',id:sh.id,error:'network error',
            durationMs:Math.round(performance.now()-sh.t0)}); });
        this.addEventListener('abort',function(){
          post({phase:'error',id:sh.id,error:'aborted',
            durationMs:Math.round(performance.now()-sh.t0)}); });
      }
      return xs.apply(this,arguments);
    };
  }
  // ---- WebSocket ----
  if(window.WebSocket){
    var OrigWS=window.WebSocket;
    var Wrapped=function(url,protocols){
      var ws=protocols!==undefined?new OrigWS(url,protocols):new OrigWS(url);
      var id='w'+(++seq)+'-'+Date.now(), t0=performance.now();
      post({phase:'start',id:id,type:'websocket',method:'WS',url:String(url||''),
        requestHeaders:protocols?{'Sec-WebSocket-Protocol':[].concat(protocols).join(', ')}:{},
        initiator:stack()});
      ws.addEventListener('open',function(){
        post({phase:'response',id:id,status:101,statusText:'Switching Protocols',
          durationMs:Math.round(performance.now()-t0)}); });
      ws.addEventListener('message',function(ev){
        var d=ev.data;
        post({phase:'frame',id:id,direction:'in',
          data:typeof d==='string'?cap(d,FCAP):'[binary '+(d&&d.size||d&&d.byteLength||0)+'B]'}); });
      ws.addEventListener('error',function(){
        post({phase:'error',id:id,error:'websocket error',
          durationMs:Math.round(performance.now()-t0)}); });
      ws.addEventListener('close',function(ev){
        post({phase:'complete',id:id,status:ev.code||0,
          statusText:'closed '+(ev.reason||''),
          durationMs:Math.round(performance.now()-t0)}); });
      var origSend=ws.send.bind(ws);
      ws.send=function(data){
        post({phase:'frame',id:id,direction:'out',
          data:typeof data==='string'?cap(data,FCAP):
            '[binary '+(data&&data.size||data&&data.byteLength||0)+'B]'});
        return origSend(data);
      };
      return ws;
    };
    Wrapped.prototype=OrigWS.prototype;
    Wrapped.CONNECTING=OrigWS.CONNECTING; Wrapped.OPEN=OrigWS.OPEN;
    Wrapped.CLOSING=OrigWS.CLOSING; Wrapped.CLOSED=OrigWS.CLOSED;
    window.WebSocket=Wrapped;
  }
  // ---- sendBeacon ----
  try{
    if(navigator.sendBeacon){
      var origBeacon=navigator.sendBeacon.bind(navigator);
      navigator.sendBeacon=function(url,data){
        var id='b'+(++seq)+'-'+Date.now();
        var u=''; try{u=new URL(String(url),location.href).href;}catch(e){u=String(url||'');}
        post({phase:'start',id:id,type:'beacon',method:'POST',url:u,
          requestHeaders:{},initiator:stack()});
        if(data!=null) bodyText(data,function(t){
          post({phase:'payload',id:id,requestBody:cap(t),requestTruncated:trunc(t)}); });
        var ok=origBeacon(url,data);
        post({phase:'complete',id:id,status:ok?204:0,durationMs:0});
        return ok;
      };
    }
  }catch(e){}
  // ---- Resource timing (subresources incl. bundles) ----
  try{
    if(!window.__shanevNetObserver){
      window.__shanevNetObserver=true;
      var queue=[],timer=null;
      var flush=function(){ timer=null;
        queue.splice(0,queue.length).forEach(function(en){
          try{ bridge.postResource(String(en.name||''),
            Number(en.responseStatus||0),Math.round(en.duration||0),
            Number(en.transferSize||0),String(en.initiatorType||''),
            Number(en.encodedBodySize||0),Number(en.decodedBodySize||0),
            String(en.nextHopProtocol||''),
            JSON.stringify({dns:Math.round((en.domainLookupEnd||0)-(en.domainLookupStart||0)),
              connect:Math.round((en.connectEnd||0)-(en.connectStart||0)),
              tls:en.secureConnectionStart?Math.round(en.connectEnd-en.secureConnectionStart):0,
              ttfb:Math.round((en.responseStart||0)-(en.requestStart||0)),
              download:Math.round((en.responseEnd||0)-(en.responseStart||0)),
              start:Math.round(en.startTime||0)}));
          }catch(e){}
        }); };
      var obs=new PerformanceObserver(function(list){
        list.getEntries().forEach(function(en){
          if(queue.length<300) queue.push(en);
          if(!timer) timer=setTimeout(flush,700);
        }); });
      obs.observe({type:'resource',buffered:true});
    }
  }catch(e){}
})();

    """.trimIndent()

    /** Back-compat name; the capture script includes resource timing. */
    val RESOURCE_TIMING_SCRIPT: String get() = CAPTURE_SCRIPT
}

/**
 * Bridge exposed as `ShanevDevTools`. Receives capture events for
 * requests the page itself made; exposes nothing back to the page.
 * Payloads stay in DevTools memory -- never logged or persisted.
 */
class DevToolsBridge(private val storeKey: String) {

    @android.webkit.JavascriptInterface
    fun postCapture(json: String?) {
        val clean = json?.take(262144) ?: return
        DevToolsStore.postCapture(storeKey, clean)
    }

    @android.webkit.JavascriptInterface
    fun postResource(
        url: String?,
        statusCode: Int,
        durationMs: Int,
        transferSize: Double,
        initiatorType: String?,
        encodedSize: Double,
        decodedSize: Double,
        protocol: String?,
        timingDetail: String?
    ) {
        val cleanUrl = url?.take(4096) ?: return
        DevToolsStore.completeRequest(
            key = storeKey, url = cleanUrl, statusCode = statusCode,
            durationMs = durationMs.toLong(),
            transferSize = transferSize.toLong(),
            initiatorType = initiatorType,
            encodedSize = encodedSize.toLong(),
            decodedSize = decodedSize.toLong(),
            protocol = protocol, timingDetail = timingDetail?.take(512)
        )
    }

    companion object {
        const val BRIDGE_NAME = "ShanevDevTools"

        private val docStartInstalled: MutableSet<WebView> =
            Collections.newSetFromMap(WeakHashMap<WebView, Boolean>())

        /**
         * Install bridge + document-start capture. Call before load /
         * before popup transport so the first document is captured.
         * Re-installing swaps the bridge (pooled WebView, new account);
         * the document-start script itself is registered once per view
         * and reads the current bridge dynamically via window lookup
         * at document start of each navigation.
         */
        fun install(view: WebView, storeKey: String) {
            view.removeJavascriptInterface(BRIDGE_NAME)
            view.addJavascriptInterface(DevToolsBridge(storeKey), BRIDGE_NAME)
            if (WebViewFeature.isFeatureSupported(
                    WebViewFeature.DOCUMENT_START_SCRIPT
                ) && docStartInstalled.add(view)
            ) {
                runCatching {
                    WebViewCompat.addDocumentStartJavaScript(
                        view, DevToolsStore.CAPTURE_SCRIPT, setOf("*")
                    )
                }
            }
        }

        /** Fallback re-inject after navigation (no document-start). */
        fun inject(view: WebView) {
            if (CaptchaHosts.isCaptchaUrl(view.url)) return
            runCatching {
                view.evaluateJavascript(DevToolsStore.CAPTURE_SCRIPT, null)
            }
        }
    }
}
