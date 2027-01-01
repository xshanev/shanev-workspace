package id.web.shanev.space.browser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.print.PrintManager
import android.util.Base64
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import java.util.Locale
import android.view.DragEvent
import android.view.WindowManager
import androidx.core.content.FileProvider
import java.io.File
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import id.web.shanev.space.notification.NotificationPoster
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * Callbacks a surface supplies for compat features that need the user.
 * Defaults deny / no-op so a surface that does not wire them stays safe.
 */
class WebCompatCallbacks(
    /** Ask the user before streaming motion sensors to the page. */
    val onSensorRequest: ((Boolean) -> Unit) -> Unit = { it(false) },
    /** Ask the user before letting the page read the clipboard. */
    val onClipboardReadRequest: ((Boolean) -> Unit) -> Unit = { it(false) },
    val onFullscreenRequest: (Boolean) -> Unit = {},
    val onPipRequest: () -> Unit = {},
    /** Request Android RECORD_AUDIO; result true when granted. */
    val onMicrophoneRequest: ((Boolean) -> Unit) -> Unit = { it(false) },
    /**
     * Request Android POST_NOTIFICATIONS for Notification
     * .requestPermission(); result true when granted. The old stub
     * always answered denied without prompting, which is exactly
     * what permission.site reported.
     */
    val onNotificationRequest: ((Boolean) -> Unit) -> Unit = { it(false) },
    /** A page constructed new Notification(title, body). */
    val onWebNotification: (String, String) -> Unit = { _, _ -> },
    /**
     * SAF directory picker for showDirectoryPicker(); result is a
     * JSON tree description, or null when the user cancels.
     */
    val onDirectoryPickerRequest: ((String?) -> Unit) -> Unit =
        { it(null) }
)

/**
 * Maximum-compatibility Web API layer installed on every WebView surface
 * (account viewer, Browser tab, link preview).
 *
 * Android WebView lacks several APIs Chrome has (Web Share, async
 * clipboard in many contexts, Wake Lock, DeviceOrientation permission
 * flow, element fullscreen, video PiP). Each is backed by a real native
 * implementation here, never a fake success:
 * - navigator.share -> Android share sheet
 * - navigator.clipboard.writeText -> system clipboard;
 *   readText -> user-approved system clipboard read
 * - navigator.vibrate -> Vibrator (capped)
 * - navigator.wakeLock -> FLAG_KEEP_SCREEN_ON while held
 * - DeviceOrientation/DeviceMotion -> SensorManager events, only after
 *   the user approves, throttled, stopped when listeners go away
 * - Element.requestFullscreen / video.requestPictureInPicture ->
 *   surface callbacks (viewer fullscreen / activity PiP)
 * - navigator.permissions.query -> honest prompt/granted states
 * - document.requestStorageAccess -> resolves (third-party cookies are
 *   already governed by the profile setting)
 * - Notification.requestPermission -> Android POST_NOTIFICATIONS
 *   prompt on every surface, state from Android truth; constructor
 *   forwards to the surface (account notification center in the
 *   viewer). Never a hard-coded denied stub.
 * - showDirectoryPicker -> SAF ACTION_OPEN_DOCUMENT_TREE with real
 *   FileSystemDirectoryHandle values backed by DocumentsContract.
 * - getDisplayMedia -> present but honestly rejecting
 *   NotSupportedError (MediaProjection capture is not wired into
 *   WebView; "not a function" broke feature detection).
 *
 * What this cannot fix is documented in
 * docs/webview-compatibility-audit.md (site Permissions-Policy headers,
 * FedCM, Web Push while closed, Bluetooth/USB/HID/Serial APIs).
 */
object WebCompat {

    const val BRIDGE_NAME = "ShanevCompat"

    private val docStartInstalled: MutableSet<WebView> =
        Collections.newSetFromMap(WeakHashMap<WebView, Boolean>())

    fun install(
        view: WebView,
        context: Context,
        callbacks: WebCompatCallbacks = WebCompatCallbacks()
    ) {
        view.removeJavascriptInterface(BRIDGE_NAME)
        view.addJavascriptInterface(
            WebCompatBridge(view, context, callbacks), BRIDGE_NAME
        )
        installDragDrop(view, context)
        if (WebViewFeature.isFeatureSupported(
                WebViewFeature.DOCUMENT_START_SCRIPT
            ) && docStartInstalled.add(view)
        ) {
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(
                    view, SHIM_SCRIPT, setOf("*")
                )
            }
        }
    }

    /**
     * Files/text dragged from another app (split screen, floating
     * window) into the page: native drag events become HTML5
     * dragover/drop with real File objects, which WebView alone
     * never delivers from external drags.
     */
    private fun installDragDrop(view: WebView, context: Context) {
        view.setOnDragListener { v, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED ->
                    event.clipDescription?.let {
                        it.hasMimeType("*/*") ||
                            it.hasMimeType("text/plain")
                    } ?: false
                DragEvent.ACTION_DRAG_ENTERED,
                DragEvent.ACTION_DRAG_LOCATION -> true
                DragEvent.ACTION_DROP -> {
                    val activity = generateSequence(context) {
                        (it as? ContextWrapper)?.baseContext
                    }.filterIsInstance<Activity>().firstOrNull()
                    val permission = activity
                        ?.requestDragAndDropPermissions(event)
                    val clip = event.clipData
                    val x = event.x / v.resources.displayMetrics.density
                    val y = event.y / v.resources.displayMetrics.density
                    Thread {
                        val files = JSONArray()
                        var text = ""
                        runCatching {
                            if (clip != null) {
                                for (i in 0 until clip.itemCount) {
                                    val item = clip.getItemAt(i)
                                    val uri = item.uri
                                    if (uri != null) {
                                        val type = context.contentResolver
                                            .getType(uri)
                                            ?: "application/octet-stream"
                                        val name = uri.lastPathSegment
                                            ?.substringAfterLast('/')
                                            ?: "file"
                                        val bytes = context.contentResolver
                                            .openInputStream(uri)?.use {
                                                it.readBytes()
                                            }
                                        if (bytes != null &&
                                            bytes.size <= 16 * 1024 * 1024
                                        ) {
                                            files.put(JSONObject()
                                                .put("name", name)
                                                .put("type", type)
                                                .put(
                                                    "base64",
                                                    Base64.encodeToString(
                                                        bytes,
                                                        Base64.NO_WRAP
                                                    )
                                                ))
                                        }
                                    } else {
                                        text = item.coerceToText(context)
                                            ?.toString() ?: text
                                    }
                                }
                            }
                        }
                        permission?.release()
                        val js = "window.__shanevDrop&&" +
                            "__shanevDrop(${files}," +
                            "${JSONObject.quote(text)},$x,$y)"
                        Handler(Looper.getMainLooper()).post {
                            (v as? WebView)?.evaluateJavascript(js, null)
                        }
                    }.start()
                    true
                }
                else -> true
            }
        }
    }

    /** Re-inject after navigation for WebViews without document-start. */
    fun inject(view: WebView) {
        // Never inject into a captcha main frame (the JS guard
        // covers captcha iframes under a normal page).
        if (CaptchaHosts.isCaptchaUrl(view.url)) return
        runCatching { view.evaluateJavascript(SHIM_SCRIPT, null) }
    }

    val SHIM_SCRIPT: String = """
(function(){
${CaptchaHosts.JS_GUARD}
if(window.__shanevCompatInstalled) return;
if(!window.ShanevCompat) return; // retry on later inject; do not
// latch the installed flag before the bridge exists, or the shim
// would never install in this document.
window.__shanevCompatInstalled=true;
// Dynamic proxy: pooled WebViews get a fresh native bridge (new
// callbacks/surface) while this document-start script runs once;
// always forward to the CURRENT bridge, never a captured stale one.
var bridge={};
['share','shareFiles','clipboardWrite','clipboardRead',
 'clipboardWriteRich','clipboardReadRich','vibrate','wakeLock',
 'sensorStart','sensorStop','fullscreen','pip','printPage',
 'speak','speakCancel','recognize','mediaSession',
 'mediaSessionState','notificationState','notificationRequest',
 'postWebNotification','directoryPicker','readDocument']
 .forEach(function(m){
  bridge[m]=function(){
    var b=window.ShanevCompat;
    return b[m].apply(b,arguments);
  };
});
var pending={};
var seq=0;
window.__shanevCompatResolve=function(id,ok,value){
  var p=pending[id]; if(!p) return; delete pending[id];
  if(ok) p.resolve(value); else p.reject(new DOMException(String(value||'denied'),'NotAllowedError'));
};
function callNative(fn){
  return new Promise(function(resolve,reject){
    var id='c'+(++seq);
    pending[id]={resolve:resolve,reject:reject};
    try{ fn(id); }catch(e){ delete pending[id]; reject(e); }
    setTimeout(function(){
      if(pending[id]){ delete pending[id];
        reject(new DOMException('timed out','AbortError')); }
    },120000);
  });
}
function define(obj,name,value){
  try{ Object.defineProperty(obj,name,
    {value:value,configurable:true,writable:true}); }catch(e){
    try{ obj[name]=value; }catch(e2){}
  }
}
// Web Share
function blobToBase64(blob){
  return blob.arrayBuffer().then(function(buf){
    var bytes=new Uint8Array(buf); var bin='';
    for(var i=0;i<bytes.length;i+=8192){
      bin+=String.fromCharCode.apply(null,bytes.subarray(i,i+8192));
    }
    return btoa(bin);
  });
}
function base64ToBlob(b64,type){
  var bin=atob(b64); var bytes=new Uint8Array(bin.length);
  for(var i=0;i<bin.length;i++) bytes[i]=bin.charCodeAt(i);
  return new Blob([bytes],{type:type});
}
define(navigator,'canShare',function(data){
  return !!(data&&(data.url||data.text||data.title||
    (data.files&&data.files.length)));
});
define(navigator,'share',function(data){
  data=data||{};
  if(data.files&&data.files.length){
    var total=0;
    return Promise.all(Array.prototype.map.call(data.files,
      function(f){
        total+=f.size||0;
        return blobToBase64(f).then(function(b64){
          return {name:f.name||'file',
            type:f.type||'application/octet-stream',base64:b64};
        });
      })).then(function(files){
        if(total>32*1024*1024) throw new DOMException(
          'files too large to share','NotSupportedError');
        bridge.shareFiles(JSON.stringify(files),
          String(data.title||''),String(data.text||''));
      });
  }
  bridge.share(String(data.title||''),String(data.text||''),
    String(data.url||''));
  return Promise.resolve();
});
// Async clipboard backed by the system clipboard
var clipboard={
  writeText:function(text){
    bridge.clipboardWrite(String(text==null?'':text));
    return Promise.resolve();
  },
  readText:function(){
    return callNative(function(id){ bridge.clipboardRead(id); });
  },
  write:function(items){
    var first=items&&items[0];
    if(!first||!first.getType) return Promise.reject(
      new DOMException('no clipboard item','NotSupportedError'));
    var types=first.types||['text/plain'];
    return Promise.all(types.map(function(type){
      return first.getType(type).then(function(blob){
        if(type.indexOf('image/')===0){
          return blobToBase64(blob).then(function(b64){
            return {type:type,base64:b64};
          });
        }
        return blob.text().then(function(text){
          return {type:type,text:text};
        });
      }).catch(function(){ return null; });
    })).then(function(parts){
      parts=parts.filter(Boolean);
      if(!parts.length) throw new DOMException(
        'unsupported clipboard types','NotSupportedError');
      bridge.clipboardWriteRich(JSON.stringify(parts));
    });
  },
  read:function(){
    return callNative(function(id){
      bridge.clipboardReadRich(id);
    }).then(function(json){
      if(typeof ClipboardItem==='undefined'){
        throw new DOMException('ClipboardItem unavailable',
          'NotSupportedError');
      }
      var parts=JSON.parse(json||'[]');
      if(!parts.length) return [];
      var item={};
      parts.forEach(function(part){
        item[part.type]=part.base64?
          base64ToBlob(part.base64,part.type):
          new Blob([part.text||''],{type:part.type});
      });
      return [new ClipboardItem(item)];
    });
  }
};
define(navigator,'clipboard',clipboard);
// Vibrate
define(navigator,'vibrate',function(pattern){
  var list=Array.isArray(pattern)?pattern:[pattern];
  bridge.vibrate(list.join(','));
  return true;
});
// Wake Lock
define(navigator,'wakeLock',{
  request:function(type){
    if(type&&type!=='screen'){
      return Promise.reject(new DOMException(
        'only screen wake lock','NotSupportedError'));
    }
    bridge.wakeLock(true);
    var sentinel={type:'screen',released:false,
      release:function(){
        if(!sentinel.released){ sentinel.released=true;
          bridge.wakeLock(false); }
        return Promise.resolve();
      },
      addEventListener:function(){},removeEventListener:function(){},
      onrelease:null};
    return Promise.resolve(sentinel);
  }
});
// Permissions query: honest states instead of throwing TypeError
if(navigator.permissions&&navigator.permissions.query){
  var originalQuery=navigator.permissions.query.bind(navigator.permissions);
  define(navigator.permissions,'query',function(desc){
    var name=desc&&desc.name;
    var known={
      'clipboard-write':'granted','clipboard-read':'prompt',
      'accelerometer':'prompt','gyroscope':'prompt',
      'magnetometer':'prompt','ambient-light-sensor':'prompt',
      'persistent-storage':'prompt','storage-access':'granted',
      'screen-wake-lock':'granted','fullscreen':'granted'
    };
    if(name==='notifications'){
      var st='default';
      try{ st=bridge.notificationState(); }catch(e){}
      return Promise.resolve({name:name,
        state:st==='default'?'prompt':st,
        onchange:null,addEventListener:function(){},
        removeEventListener:function(){}});
    }
    if(name in known){
      return Promise.resolve({name:name,state:known[name],
        onchange:null,addEventListener:function(){},
        removeEventListener:function(){}});
    }
    return originalQuery(desc).catch(function(){
      return {name:name,state:'prompt',onchange:null,
        addEventListener:function(){},removeEventListener:function(){}};
    });
  });
}
// Storage Access API (third-party cookies governed by profile setting)
if(document.hasStorageAccess===undefined){
  document.hasStorageAccess=function(){ return Promise.resolve(true); };
  document.requestStorageAccess=function(){ return Promise.resolve(); };
}
// Notification API routed to Android POST_NOTIFICATIONS on every
// surface. Permission state is read from Android truth, and
// requestPermission shows the real system prompt via the bridge.
(function(){
  var state='default';
  try{ state=bridge.notificationState()||'default'; }catch(e){}
  function ShanevNotification(title,options){
    options=options||{};
    if(state!=='granted'){
      throw new DOMException(
        'Notification permission is '+state,'NotAllowedError');
    }
    this.title=String(title||'');
    this.body=String(options.body||'');
    this.tag=String(options.tag||'');
    this.onclick=null; this.onclose=null;
    this.onerror=null; this.onshow=null;
    // Identical repeats collapse in-page first (sites re-fire
    // the same approval notice on every poll/reconnect); native
    // dedupe is the second layer. Different text always passes.
    var key=this.title+'\n'+this.body;
    var now=Date.now();
    window.__shanevNotifSeen=window.__shanevNotifSeen||{};
    if(now-(window.__shanevNotifSeen[key]||0)<30000) return;
    window.__shanevNotifSeen[key]=now;
    try{ bridge.postWebNotification(this.title,this.body); }catch(e){}
  }
  Object.defineProperty(ShanevNotification,'permission',{
    get:function(){ return state; },configurable:true});
  ShanevNotification.requestPermission=function(cb){
    return callNative(function(id){ bridge.notificationRequest(id); })
      .then(function(next){
        state=next||state;
        if(cb) cb(state);
        return state;
      }).catch(function(){
        if(cb) cb(state);
        return state;
      });
  };
  ShanevNotification.prototype.close=function(){
    if(this.onclose) this.onclose({}); };
  ShanevNotification.prototype.addEventListener=function(){};
  ShanevNotification.prototype.removeEventListener=function(){};
  ShanevNotification.prototype.dispatchEvent=function(){ return true; };
  define(window,'Notification',ShanevNotification);
})();
// getDisplayMedia: present for feature detection, honestly
// unsupported. Screen capture would need a MediaProjection
// foreground service feeding a synthetic stream into WebView,
// which is not wired; rejecting NotSupportedError is the correct
// web behaviour, unlike the old "not a function" TypeError.
try{
  if(navigator.mediaDevices&&
     !navigator.mediaDevices.getDisplayMedia){
    navigator.mediaDevices.getDisplayMedia=function(){
      return Promise.reject(new DOMException(
        'getDisplayMedia is not supported in Shanev Space '+
        '(Android WebView has no screen-capture stream)',
        'NotSupportedError'));
    };
  }
}catch(e){}
// DeviceOrientation / DeviceMotion backed by native sensors
function ensureSensorEvent(name){
  if(typeof window[name]==='undefined'){
    var Ctor=function(type,init){
      var e=new Event(type);
      if(init) for(var k in init) e[k]=init[k];
      return e;
    };
    window[name]=Ctor;
  }
  if(!window[name].requestPermission){
    window[name].requestPermission=function(){
      return callNative(function(id){ bridge.sensorStart(id); })
        .then(function(){ return 'granted'; })
        .catch(function(){ return 'denied'; });
    };
  }
}
ensureSensorEvent('DeviceOrientationEvent');
ensureSensorEvent('DeviceMotionEvent');
var sensorListeners=0;
var nativeSeen=false;
var origAdd=window.addEventListener.bind(window);
var origRemove=window.removeEventListener.bind(window);
var wrapped=new WeakMap();
function isSensorType(t){
  return t==='deviceorientation'||t==='deviceorientationabsolute'||
    t==='devicemotion';
}
window.addEventListener=function(type,listener,options){
  if(isSensorType(type)&&typeof listener==='function'){
    var fn=function(e){
      if(e.__shanev){ listener.call(window,e); return; }
      // A native event arrived: WebView sensor support works here,
      // stop the synthetic stream to avoid duplicates.
      if(!nativeSeen){ nativeSeen=true; bridge.sensorStop(); }
      listener.call(window,e);
    };
    wrapped.set(listener,fn);
    sensorListeners++;
    if(sensorListeners===1&&!nativeSeen){
      bridge.sensorStart('');
    }
    return origAdd(type,fn,options);
  }
  return origAdd(type,listener,options);
};
window.removeEventListener=function(type,listener,options){
  if(isSensorType(type)&&wrapped.has(listener)){
    var fn=wrapped.get(listener);
    wrapped.delete(listener);
    sensorListeners=Math.max(0,sensorListeners-1);
    if(sensorListeners===0) bridge.sensorStop();
    return origRemove(type,fn,options);
  }
  return origRemove(type,listener,options);
};
// Element fullscreen fallback to the surface fullscreen mode
if(window.Element&&!Element.prototype.__shanevFs){
  var origFs=Element.prototype.requestFullscreen;
  Element.prototype.requestFullscreen=function(options){
    var self=this;
    if(origFs){
      try{
        var r=origFs.call(self,options);
        if(r&&r.catch) return r.catch(function(){
          bridge.fullscreen(true); return undefined;
        });
        return Promise.resolve();
      }catch(e){ /* fall through */ }
    }
    bridge.fullscreen(true);
    return Promise.resolve();
  };
  Element.prototype.__shanevFs=true;
  var origExit=document.exitFullscreen;
  document.exitFullscreen=function(){
    bridge.fullscreen(false);
    if(origExit){ try{ return origExit.call(document); }catch(e){} }
    return Promise.resolve();
  };
}
// Video picture-in-picture fallback to activity PiP
if(window.HTMLVideoElement&&
   !HTMLVideoElement.prototype.__shanevPip){
  var origPip=HTMLVideoElement.prototype.requestPictureInPicture;
  HTMLVideoElement.prototype.requestPictureInPicture=function(){
    var self=this;
    if(origPip){
      try{
        var r=origPip.call(self);
        if(r&&r.catch) return r.catch(function(){
          bridge.pip();
          return {width:self.videoWidth||0,
            height:self.videoHeight||0,
            addEventListener:function(){},
            removeEventListener:function(){}};
        });
        return r;
      }catch(e){ /* fall through */ }
    }
    bridge.pip();
    return Promise.resolve({width:self.videoWidth||0,
      height:self.videoHeight||0,
      addEventListener:function(){},removeEventListener:function(){}});
  };
  HTMLVideoElement.prototype.__shanevPip=true;
}

// window.print -> Android print framework (WebView print is a no-op)
window.print=function(){ bridge.printPage(); };
// File System Access API backed by the real file picker / downloads
function pickFiles(opts,directory){
  return new Promise(function(resolve,reject){
    var input=document.createElement('input');
    input.type='file';
    input.multiple=!!(opts&&opts.multiple)||directory;
    if(directory) input.webkitdirectory=true;
    var types=(opts&&opts.types)||[];
    var accept=[];
    types.forEach(function(t){
      var a=t&&t.accept||{};
      Object.keys(a).forEach(function(mime){
        accept.push(mime);
        (a[mime]||[]).forEach(function(ext){ accept.push(ext); });
      });
    });
    if(accept.length) input.accept=accept.join(',');
    input.onchange=function(){
      var files=Array.prototype.slice.call(input.files||[]);
      if(!files.length){ reject(new DOMException('aborted','AbortError')); return; }
      resolve(files.map(function(f){
        return {kind:'file',name:f.name,
          getFile:function(){ return Promise.resolve(f); },
          queryPermission:function(){ return Promise.resolve('granted'); },
          requestPermission:function(){ return Promise.resolve('granted'); }};
      }));
    };
    input.oncancel=function(){
      reject(new DOMException('aborted','AbortError')); };
    input.click();
  });
}
if(!window.showOpenFilePicker){
  window.showOpenFilePicker=function(opts){ return pickFiles(opts,false); };
}
// showDirectoryPicker backed by SAF ACTION_OPEN_DOCUMENT_TREE.
// The previous <input webkitdirectory> route cannot work in Android
// WebView's file chooser (permission.site: DOMException). Native
// returns the tree as JSON; handles below are real File System
// Access shapes, and getFile() reads bytes through the bridge only
// for document URIs the picker itself returned.
function base64ToBytes(b64){
  var bin=atob(b64); var bytes=new Uint8Array(bin.length);
  for(var i=0;i<bin.length;i++) bytes[i]=bin.charCodeAt(i);
  return bytes;
}
function fileHandle(entry){
  return {kind:'file',name:entry.name,
    getFile:function(){
      return callNative(function(id){
        bridge.readDocument(id,entry.uri); })
      .then(function(b64){
        return new File([base64ToBytes(b64)],entry.name,
          {type:entry.mime||'application/octet-stream',
           lastModified:entry.modified||Date.now()});
      });
    },
    queryPermission:function(){ return Promise.resolve('granted'); },
    requestPermission:function(){ return Promise.resolve('granted'); }};
}
function dirHandle(name,prefix,entries){
  function directChildren(){
    var seen={}; var out=[];
    entries.forEach(function(e){
      if(prefix&&e.path.indexOf(prefix+'/')!==0) return;
      var rest=prefix?e.path.slice(prefix.length+1):e.path;
      var head=rest.split('/')[0];
      if(seen[head]) return; seen[head]=true;
      if(rest.indexOf('/')>=0){
        out.push(dirHandle(head,
          prefix?prefix+'/'+head:head,entries));
      } else if(e.kind==='file'){
        out.push(fileHandle(e));
      }
    });
    return out;
  }
  function iteratorOf(list){
    var i=0;
    var it={next:function(){
      return Promise.resolve(i<list.length?
        {value:list[i++],done:false}:{done:true}); }};
    it[Symbol.asyncIterator]=function(){ return it; };
    return it;
  }
  return {kind:'directory',name:name,
    values:function(){ return iteratorOf(directChildren()); },
    keys:function(){
      return iteratorOf(directChildren().map(function(h){
        return h.name; })); },
    entries:function(){
      return iteratorOf(directChildren().map(function(h){
        return [h.name,h]; })); },
    getFileHandle:function(child){
      var found=null;
      directChildren().forEach(function(h){
        if(h.kind==='file'&&h.name===child) found=h; });
      return found?Promise.resolve(found):
        Promise.reject(new DOMException(
          'file not found','NotFoundError'));
    },
    getDirectoryHandle:function(child){
      var found=null;
      directChildren().forEach(function(h){
        if(h.kind==='directory'&&h.name===child) found=h; });
      return found?Promise.resolve(found):
        Promise.reject(new DOMException(
          'directory not found','NotFoundError'));
    },
    queryPermission:function(){ return Promise.resolve('granted'); },
    requestPermission:function(){ return Promise.resolve('granted'); }};
}
if(!window.showDirectoryPicker){
  window.showDirectoryPicker=function(){
    return callNative(function(id){ bridge.directoryPicker(id); })
      .then(function(json){
        var tree=JSON.parse(json);
        return dirHandle(tree.name||'selected','',
          tree.entries||[]);
      });
  };
}
if(!window.showSaveFilePicker){
  window.showSaveFilePicker=function(opts){
    opts=opts||{};
    var name=opts.suggestedName||'download';
    var type='';
    try{
      var t=opts.types&&opts.types[0]&&opts.types[0].accept;
      if(t) type=Object.keys(t)[0]||'';
    }catch(e){}
    return Promise.resolve({kind:'file',name:name,
      createWritable:function(){
        // Byte-accurate writable: write/seek/truncate with a real
        // cursor, so random-access writers (zip/pdf generators)
        // produce a valid file instead of appended garbage.
        var parts=[]; var pos=0; var size=0;
        function toBytes(data){
          if(data==null) return Promise.resolve(new Uint8Array(0));
          if(data.type==='write') data=data.data;
          if(typeof data==='string')
            return Promise.resolve(new TextEncoder().encode(data));
          if(data instanceof Blob)
            return data.arrayBuffer().then(function(b){
              return new Uint8Array(b); });
          if(data instanceof ArrayBuffer)
            return Promise.resolve(new Uint8Array(data));
          if(ArrayBuffer.isView(data))
            return Promise.resolve(new Uint8Array(
              data.buffer,data.byteOffset,data.byteLength));
          return Promise.resolve(new Uint8Array(0));
        }
        function materialise(){
          var out=new Uint8Array(size);
          parts.forEach(function(part){
            out.set(part.bytes.subarray(
              0,Math.min(part.bytes.length,size-part.at)),part.at);
          });
          return out;
        }
        return Promise.resolve({
          write:function(data){
            var at=(data&&data.type==='write'&&
              typeof data.position==='number')?data.position:pos;
            return toBytes(data).then(function(bytes){
              parts.push({at:at,bytes:bytes});
              pos=at+bytes.length;
              if(pos>size) size=pos;
            }); },
          seek:function(position){
            pos=Math.max(0,Number(position)||0);
            return Promise.resolve(); },
          truncate:function(newSize){
            size=Math.max(0,Number(newSize)||0);
            if(pos>size) pos=size;
            return Promise.resolve(); },
          close:function(){
            var blob=new Blob([materialise()],
              {type:type||'application/octet-stream'});
            var url=URL.createObjectURL(blob);
            if(window.__shanevStartBlobDownload){
              window.__shanevStartBlobDownload(url,name,'save-picker');
            }else{
              var a=document.createElement('a');
              a.href=url; a.download=name;
              document.body.appendChild(a); a.click(); a.remove();
            }
            setTimeout(function(){ URL.revokeObjectURL(url); },4000);
            return Promise.resolve(); },
          abort:function(){ parts=[]; size=0; pos=0;
            return Promise.resolve(); }}); },
      queryPermission:function(){ return Promise.resolve('granted'); },
      requestPermission:function(){ return Promise.resolve('granted'); }});
  };
}
// Speech synthesis -> Android TextToSpeech
if(!window.speechSynthesis){
  var synth={speaking:false,pending:false,paused:false,
    speak:function(u){
      synth.speaking=true;
      bridge.speak(String(u&&u.text||''),
        String(u&&u.lang||''),Number(u&&u.rate||1),
        Number(u&&u.pitch||1));
      if(u&&u.onstart) setTimeout(function(){ u.onstart({}); },50);
      if(u&&u.onend) setTimeout(function(){
        synth.speaking=false; u.onend({}); },1500);
    },
    cancel:function(){ synth.speaking=false; bridge.speakCancel(); },
    pause:function(){},resume:function(){},
    getVoices:function(){ return []; },
    addEventListener:function(){},removeEventListener:function(){},
    onvoiceschanged:null};
  define(window,'speechSynthesis',synth);
  window.SpeechSynthesisUtterance=function(text){
    this.text=text||''; this.lang=''; this.rate=1; this.pitch=1;
    this.volume=1; this.voice=null;
    this.onstart=null; this.onend=null; this.onerror=null; };
}
// Speech recognition -> Android SpeechRecognizer (mic permission req.)
if(!window.SpeechRecognition&&!window.webkitSpeechRecognition){
  var Recognition=function(){
    this.lang=''; this.continuous=false; this.interimResults=false;
    this.maxAlternatives=1;
    this.onresult=null; this.onerror=null; this.onend=null;
    this.onstart=null; };
  Recognition.prototype.start=function(){
    var self=this;
    if(self.onstart) self.onstart({});
    callNative(function(id){
      bridge.recognize(id,String(self.lang||'')); })
    .then(function(text){
      if(self.onresult){
        var result=[{transcript:text,confidence:1}];
        result.isFinal=true;
        self.onresult({results:[result],resultIndex:0});
      }
      if(self.onend) self.onend({});
    }).catch(function(e){
      if(self.onerror) self.onerror({error:'not-allowed'});
      if(self.onend) self.onend({});
    });
  };
  Recognition.prototype.stop=function(){};
  Recognition.prototype.abort=function(){};
  window.SpeechRecognition=Recognition;
  window.webkitSpeechRecognition=Recognition;
}
// External drag-drop delivered by native (files from other apps).
window.__shanevDrop=function(files,text,x,y){
  try{
    var dt=new DataTransfer();
    (files||[]).forEach(function(f){
      dt.items.add(new File([base64ToBlob(f.base64,f.type)],
        f.name,{type:f.type}));
    });
    if(text) dt.setData('text/plain',text);
    var el=document.elementFromPoint(x,y)||document.body;
    ['dragenter','dragover','drop'].forEach(function(type){
      el.dispatchEvent(new DragEvent(type,{
        bubbles:true,cancelable:true,dataTransfer:dt,
        clientX:x,clientY:y}));
    });
  }catch(e){}
};
// Media Session -> Android MediaSession (lock screen / notification)
if(!navigator.mediaSession){
  var handlers={};
  window.__shanevMediaAction=function(action){
    var h=handlers[action];
    if(h) try{ h({action:action}); }catch(e){}
  };
  var session={metadata:null,playbackState:'none',
    setActionHandler:function(action,handler){
      handlers[action]=handler; },
    setPositionState:function(){}};
  Object.defineProperty(session,'metadata',{
    get:function(){ return session.__meta||null; },
    set:function(m){
      session.__meta=m;
      bridge.mediaSession(String(m&&m.title||''),
        String(m&&m.artist||''),String(m&&m.album||''));
    }});
  Object.defineProperty(session,'playbackState',{
    get:function(){ return session.__state||'none'; },
    set:function(v){
      session.__state=v; bridge.mediaSessionState(String(v||'none')); }});
  define(navigator,'mediaSession',session);
  window.MediaMetadata=function(init){
    init=init||{};
    this.title=init.title||''; this.artist=init.artist||'';
    this.album=init.album||''; this.artwork=init.artwork||[]; };
}

})();
""".trimIndent()
}

class WebCompatBridge(
    view: WebView,
    private val context: Context,
    private val callbacks: WebCompatCallbacks
) {
    private val viewRef = WeakReference(view)
    private val main = Handler(Looper.getMainLooper())
    private var sensorApprovedHost: String? = null
    private var sensorDeniedHost: String? = null
    private val sensors = SensorForwarder(context, viewRef)
    private var wakeLockHeld = false

    private fun resolve(id: String, ok: Boolean, value: String) {
        if (id.isEmpty()) return
        main.post {
            viewRef.get()?.evaluateJavascript(
                "window.__shanevCompatResolve&&" +
                    "__shanevCompatResolve(${JSONObject.quote(id)}," +
                    "$ok,${JSONObject.quote(value)})",
                null
            )
        }
    }

    @JavascriptInterface
    fun share(title: String, text: String, url: String) {
        main.post {
            val body = listOf(text, url).filter { it.isNotBlank() }
                .joinToString("\n")
            if (body.isBlank() && title.isBlank()) return@post
            runCatching {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    if (title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
                    putExtra(Intent.EXTRA_TEXT, body)
                }
                context.startActivity(Intent.createChooser(intent, "Share"))
            }
        }
    }

    @JavascriptInterface
    fun clipboardWrite(text: String) {
        main.post {
            runCatching {
                val clipboard =
                    context.getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(
                    ClipData.newPlainText("Shanev Space", text.take(1_000_000))
                )
            }
        }
    }

    @JavascriptInterface
    fun clipboardRead(id: String) {
        main.post {
            callbacks.onClipboardReadRequest { approved ->
                if (!approved) {
                    resolve(id, false, "clipboard read denied")
                    return@onClipboardReadRequest
                }
                val text = runCatching {
                    val clipboard =
                        context.getSystemService(ClipboardManager::class.java)
                    clipboard.primaryClip
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(context)?.toString()
                        ?: ""
                }.getOrDefault("")
                resolve(id, true, text.take(100_000))
            }
        }
    }

    private fun cacheSharedFile(
        name: String, bytes: ByteArray
    ): android.net.Uri? = runCatching {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(120).ifBlank { "file" }
        val file = File(dir, safe)
        file.writeBytes(bytes)
        FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", file
        )
    }.getOrNull()

    /** navigator.share({files}) -> ACTION_SEND(_MULTIPLE). */
    @JavascriptInterface
    fun shareFiles(filesJson: String, title: String, text: String) {
        Thread {
            runCatching {
                val array = JSONArray(filesJson)
                val uris = ArrayList<android.net.Uri>()
                var mime = "*/*"
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val bytes = Base64.decode(
                        item.optString("base64"), Base64.DEFAULT
                    )
                    cacheSharedFile(
                        item.optString("name", "file"), bytes
                    )?.let { uris.add(it) }
                    if (i == 0) mime =
                        item.optString("type", "*/*").ifBlank { "*/*" }
                }
                if (uris.isEmpty()) return@runCatching
                val intent = if (uris.size == 1) {
                    Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        putExtra(Intent.EXTRA_STREAM, uris[0])
                    }
                } else {
                    Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                        type = mime
                        putParcelableArrayListExtra(
                            Intent.EXTRA_STREAM, uris
                        )
                    }
                }
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (title.isNotBlank()) {
                    intent.putExtra(Intent.EXTRA_SUBJECT, title)
                }
                if (text.isNotBlank()) {
                    intent.putExtra(Intent.EXTRA_TEXT, text)
                }
                main.post {
                    runCatching {
                        context.startActivity(
                            Intent.createChooser(intent, "Share")
                        )
                    }
                }
            }
        }.start()
    }

    /** clipboard.write with image/html/text parts. */
    @JavascriptInterface
    fun clipboardWriteRich(partsJson: String) {
        Thread {
            runCatching {
                val array = JSONArray(partsJson)
                var text = ""
                var html: String? = null
                var imageUri: android.net.Uri? = null
                for (i in 0 until array.length()) {
                    val part = array.getJSONObject(i)
                    when {
                        part.optString("type").startsWith("image/") -> {
                            val ext = part.optString("type")
                                .substringAfter('/').take(8)
                            imageUri = cacheSharedFile(
                                "clipboard.$ext",
                                Base64.decode(
                                    part.optString("base64"),
                                    Base64.DEFAULT
                                )
                            )
                        }
                        part.optString("type") == "text/html" ->
                            html = part.optString("text")
                        part.optString("type") == "text/plain" ->
                            text = part.optString("text")
                    }
                }
                val clip = when {
                    imageUri != null -> ClipData.newUri(
                        context.contentResolver, "Shanev Space", imageUri
                    )
                    html != null -> ClipData.newHtmlText(
                        "Shanev Space", text, html
                    )
                    else -> ClipData.newPlainText("Shanev Space", text)
                }
                main.post {
                    runCatching {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(clip)
                    }
                }
            }
        }.start()
    }

    /** clipboard.read: text/html/image parts as JSON for JS. */
    @JavascriptInterface
    fun clipboardReadRich(id: String) {
        main.post {
            callbacks.onClipboardReadRequest { approved ->
                if (!approved) {
                    resolve(id, false, "clipboard read denied")
                    return@onClipboardReadRequest
                }
                Thread {
                    val parts = JSONArray()
                    runCatching {
                        val clip = context.getSystemService(
                            ClipboardManager::class.java
                        ).primaryClip
                        if (clip != null && clip.itemCount > 0) {
                            val item = clip.getItemAt(0)
                            item.uri?.let { uri ->
                                val type = context.contentResolver
                                    .getType(uri) ?: ""
                                if (type.startsWith("image/")) {
                                    val bytes = context.contentResolver
                                        .openInputStream(uri)?.use {
                                            it.readBytes()
                                        }
                                    if (bytes != null &&
                                        bytes.size <= 16 * 1024 * 1024
                                    ) {
                                        parts.put(JSONObject()
                                            .put("type", type)
                                            .put(
                                                "base64",
                                                Base64.encodeToString(
                                                    bytes, Base64.NO_WRAP
                                                )
                                            ))
                                    }
                                }
                            }
                            item.htmlText?.let {
                                parts.put(JSONObject()
                                    .put("type", "text/html")
                                    .put("text", it.take(100_000)))
                            }
                            val text = item.coerceToText(context)
                                ?.toString() ?: ""
                            if (text.isNotEmpty()) {
                                parts.put(JSONObject()
                                    .put("type", "text/plain")
                                    .put("text", text.take(100_000)))
                            }
                        }
                    }
                    resolve(id, true, parts.toString())
                }.start()
            }
        }
    }

    @JavascriptInterface
    fun vibrate(patternCsv: String) {
        main.post {
            runCatching {
                val pattern = patternCsv.split(',')
                    .mapNotNull { it.trim().toLongOrNull() }
                    .map { it.coerceIn(0, 1_000) }
                    .take(10)
                if (pattern.isEmpty() || pattern.all { it == 0L }) return@post
                val vibrator: Vibrator? =
                    if (Build.VERSION.SDK_INT >= 31) {
                        context.getSystemService(VibratorManager::class.java)
                            ?.defaultVibrator
                    } else {
                        @Suppress("DEPRECATION")
                        context.getSystemService(Vibrator::class.java)
                    }
                vibrator?.vibrate(
                    VibrationEffect.createWaveform(pattern.toLongArray(), -1)
                )
            }
        }
    }

    @JavascriptInterface
    fun wakeLock(acquire: Boolean) {
        main.post {
            val activity = context.findActivity() ?: return@post
            if (acquire && !wakeLockHeld) {
                wakeLockHeld = true
                activity.window.addFlags(
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                )
            } else if (!acquire && wakeLockHeld) {
                wakeLockHeld = false
                // The viewer keeps the flag for its own lifetime; only
                // clear when no viewer is open.
                if (!PipState.viewerOpen) {
                    activity.window.clearFlags(
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    )
                }
            }
        }
    }

    @JavascriptInterface
    fun sensorStart(id: String) {
        main.post {
            // Approval is scoped to the current host: navigating to a
            // different origin re-asks instead of inheriting it, while
            // repeat requests from the same host do not re-prompt.
            val host = viewRef.get()?.url
                ?.let { android.net.Uri.parse(it).host }
            when {
                host != null && host == sensorApprovedHost -> {
                    sensors.start()
                    resolve(id, true, "granted")
                }
                host != null && host == sensorDeniedHost ->
                    resolve(id, false, "denied")
                else -> callbacks.onSensorRequest { approved ->
                    if (approved) {
                        sensorApprovedHost = host
                        sensors.start()
                        resolve(id, true, "granted")
                    } else {
                        sensorDeniedHost = host
                        resolve(id, false, "denied")
                    }
                }
            }
        }
    }

    @JavascriptInterface
    fun sensorStop() {
        main.post { sensors.stop() }
    }

    @JavascriptInterface
    fun fullscreen(enter: Boolean) {
        main.post { callbacks.onFullscreenRequest(enter) }
    }


    private var tts: TextToSpeech? = null
    private var mediaSession: MediaSession? = null

    @JavascriptInterface
    fun printPage() {
        main.post {
            val view = viewRef.get() ?: return@post
            runCatching {
                val manager =
                    context.getSystemService(PrintManager::class.java)
                val name = view.title?.takeIf { it.isNotBlank() }
                    ?: "Shanev Space"
                manager.print(
                    name,
                    view.createPrintDocumentAdapter(name),
                    null
                )
            }
        }
    }

    @JavascriptInterface
    fun speak(text: String, lang: String, rate: Double, pitch: Double) {
        main.post {
            if (text.isBlank()) return@post
            val engine = tts ?: TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.let { speakNow(it, text, lang, rate, pitch) }
                }
            }.also { tts = it }
            speakNow(engine, text, lang, rate, pitch)
        }
    }

    private fun speakNow(
        engine: TextToSpeech, text: String, lang: String,
        rate: Double, pitch: Double
    ) {
        runCatching {
            if (lang.isNotBlank()) {
                engine.language = Locale.forLanguageTag(lang)
            }
            engine.setSpeechRate(rate.toFloat().coerceIn(0.1f, 3f))
            engine.setPitch(pitch.toFloat().coerceIn(0.1f, 2f))
            engine.speak(
                text.take(4_000), TextToSpeech.QUEUE_ADD, null,
                "shanev-tts"
            )
        }
    }

    @JavascriptInterface
    fun speakCancel() {
        main.post { runCatching { tts?.stop() } }
    }

    @JavascriptInterface
    fun recognize(id: String, lang: String) {
        main.post {
            // SpeechRecognizer needs RECORD_AUDIO; without the runtime
            // grant it just errors, which sites report as mic blocked.
            val micGranted = androidx.core.content.ContextCompat
                .checkSelfPermission(
                    context, android.Manifest.permission.RECORD_AUDIO
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!micGranted) {
                callbacks.onMicrophoneRequest { granted ->
                    if (granted) {
                        recognize(id, lang)
                    } else {
                        resolve(id, false, "microphone permission denied")
                    }
                }
                return@post
            }
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                resolve(id, false, "recognition unavailable")
                return@post
            }
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: android.os.Bundle?) {
                    val text = results
                        ?.getStringArrayList(
                            SpeechRecognizer.RESULTS_RECOGNITION
                        )?.firstOrNull() ?: ""
                    resolve(id, true, text)
                    recognizer.destroy()
                }
                override fun onError(error: Int) {
                    resolve(id, false, "recognition error $error")
                    recognizer.destroy()
                }
                override fun onReadyForSpeech(params: android.os.Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partial: android.os.Bundle?) = Unit
                override fun onEvent(eventType: Int, params: android.os.Bundle?) = Unit
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
            if (lang.isNotBlank()) {
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            }
            runCatching { recognizer.startListening(intent) }
                .onFailure {
                    resolve(id, false, "recognition failed")
                    recognizer.destroy()
                }
        }
    }

    @JavascriptInterface
    fun mediaSession(title: String, artist: String, album: String) {
        main.post {
            runCatching {
                val session = mediaSession ?: MediaSession(
                    context, "ShanevSpaceWeb"
                ).also { created ->
                    created.setCallback(object : MediaSession.Callback() {
                        override fun onPlay() = dispatchMedia("play")
                        override fun onPause() = dispatchMedia("pause")
                        override fun onSkipToNext() =
                            dispatchMedia("nexttrack")
                        override fun onSkipToPrevious() =
                            dispatchMedia("previoustrack")
                        override fun onStop() = dispatchMedia("stop")
                        override fun onSeekTo(pos: Long) =
                            dispatchMedia("seekto")
                    })
                    created.isActive = true
                    mediaSession = created
                }
                session.setMetadata(
                    MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                        .putString(MediaMetadata.METADATA_KEY_ALBUM, album)
                        .build()
                )
            }
        }
    }

    private fun dispatchMedia(action: String) {
        main.post {
            viewRef.get()?.evaluateJavascript(
                "window.__shanevMediaAction&&" +
                    "__shanevMediaAction(${JSONObject.quote(action)})",
                null
            )
        }
    }

    @JavascriptInterface
    fun mediaSessionState(state: String) {
        main.post {
            runCatching {
                val playback = when (state) {
                    "playing" -> PlaybackState.STATE_PLAYING
                    "paused" -> PlaybackState.STATE_PAUSED
                    else -> PlaybackState.STATE_STOPPED
                }
                mediaSession?.setPlaybackState(
                    PlaybackState.Builder()
                        .setState(playback, 0, 1f)
                        .setActions(
                            PlaybackState.ACTION_PLAY or
                                PlaybackState.ACTION_PAUSE or
                                PlaybackState.ACTION_SKIP_TO_NEXT or
                                PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                                PlaybackState.ACTION_STOP
                        )
                        .build()
                )
            }
        }
    }


    // Document URIs the SAF directory picker itself returned; the
    // page may read only these, never arbitrary content URIs.
    private val allowedDocuments: MutableSet<String> =
        java.util.Collections.newSetFromMap(
            java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        )

    @JavascriptInterface
    fun notificationState(): String {
        val activity = context.findActivity()
            as? id.web.shanev.space.MainActivity
        return PermissionLogic.notificationState(
            canPost = NotificationPoster.canPost(context),
            permanentlyDenied =
                activity?.notificationPermissionPermanentlyDenied()
                    ?: false
        )
    }

    @JavascriptInterface
    fun notificationRequest(id: String) {
        main.post {
            val host = viewRef.get()?.url
                ?.let { android.net.Uri.parse(it).host }
            if (NotificationPoster.canPost(context)) {
                PermissionDiagnostics.notification(
                    "webcompat", host, "granted"
                )
                resolve(id, true, "granted")
                return@post
            }
            callbacks.onNotificationRequest { granted ->
                val state = if (granted &&
                    NotificationPoster.canPost(context)
                ) {
                    "granted"
                } else {
                    notificationState()
                }
                PermissionDiagnostics.notification(
                    "webcompat", host, state
                )
                resolve(id, true, state)
            }
        }
    }

    @JavascriptInterface
    fun postWebNotification(title: String, body: String) {
        main.post {
            runCatching {
                callbacks.onWebNotification(
                    title.take(160), body.take(500)
                )
            }
        }
    }

    @JavascriptInterface
    fun directoryPicker(id: String) {
        main.post {
            callbacks.onDirectoryPickerRequest { json ->
                if (json == null) {
                    resolve(id, false, "aborted")
                } else {
                    // Remember exactly which documents the picker
                    // exposed so readDocument cannot be abused as
                    // an arbitrary content-URI reader.
                    runCatching {
                        val entries = JSONObject(json)
                            .optJSONArray("entries")
                        if (entries != null) {
                            for (i in 0 until entries.length()) {
                                entries.optJSONObject(i)
                                    ?.optString("uri")
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { allowedDocuments.add(it) }
                            }
                        }
                    }
                    resolve(id, true, json)
                }
            }
        }
    }

    @JavascriptInterface
    fun readDocument(id: String, uri: String) {
        if (uri !in allowedDocuments) {
            resolve(id, false, "document not granted by picker")
            return
        }
        Thread {
            val result = runCatching {
                val parsed = android.net.Uri.parse(uri)
                context.contentResolver.openInputStream(parsed)
                    ?.use { input ->
                        val bytes = input.readBytes()
                        require(bytes.size <= 32 * 1024 * 1024) {
                            "file too large"
                        }
                        Base64.encodeToString(bytes, Base64.NO_WRAP)
                    } ?: error("could not open document")
            }
            result.onSuccess { resolve(id, true, it) }
                .onFailure {
                    resolve(id, false, it.message ?: "read failed")
                }
        }.start()
    }

    @JavascriptInterface
    fun pip() {
        main.post { callbacks.onPipRequest() }
    }
}

private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return ctx as? Activity
}

/**
 * Streams accelerometer + magnetometer + gyroscope as synthetic
 * deviceorientation / devicemotion events, throttled to ~10 Hz.
 * Only runs between an approved sensorStart and sensorStop.
 */
private class SensorForwarder(
    context: Context,
    private val viewRef: WeakReference<WebView>
) : SensorEventListener {

    private val manager =
        context.getSystemService(SensorManager::class.java)
    private var running = false
    private var lastDispatch = 0L
    private var gravity: FloatArray? = null
    private var geomagnetic: FloatArray? = null
    private var gyro: FloatArray? = null
    private var accel: FloatArray? = null

    fun start() {
        if (running || manager == null) return
        running = true
        val delay = SensorManager.SENSOR_DELAY_UI
        manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            manager.registerListener(this, it, delay)
        }
        manager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let {
            manager.registerListener(this, it, delay)
        }
        manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            manager.registerListener(this, it, delay)
        }
    }

    fun stop() {
        if (!running) return
        running = false
        runCatching { manager?.unregisterListener(this) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                accel = event.values.clone()
                gravity = event.values.clone()
            }
            Sensor.TYPE_MAGNETIC_FIELD -> geomagnetic = event.values.clone()
            Sensor.TYPE_GYROSCOPE -> gyro = event.values.clone()
        }
        val now = System.currentTimeMillis()
        if (now - lastDispatch < 100) return
        lastDispatch = now
        dispatch()
    }

    private fun dispatch() {
        val view = viewRef.get() ?: run { stop(); return }
        var alpha = 0.0
        var beta = 0.0
        var gamma = 0.0
        val g = gravity
        val m = geomagnetic
        if (g != null && m != null) {
            val rotation = FloatArray(9)
            val orientation = FloatArray(3)
            if (SensorManager.getRotationMatrix(rotation, null, g, m)) {
                SensorManager.getOrientation(rotation, orientation)
                alpha = Math.toDegrees(orientation[0].toDouble())
                if (alpha < 0) alpha += 360.0
                beta = Math.toDegrees(orientation[1].toDouble())
                gamma = Math.toDegrees(orientation[2].toDouble())
            }
        }
        val a = accel
        val gy = gyro
        fun num(value: Double): String =
            ((value * 100).roundToInt() / 100.0).toString()
        val script = """
(function(){
function fire(type,props){
  var e=new Event(type); e.__shanev=true;
  for(var k in props) e[k]=props[k];
  window.dispatchEvent(e);
}
fire('deviceorientation',{alpha:${num(alpha)},beta:${num(beta)},
  gamma:${num(gamma)},absolute:true});
fire('deviceorientationabsolute',{alpha:${num(alpha)},
  beta:${num(beta)},gamma:${num(gamma)},absolute:true});
fire('devicemotion',{
  acceleration:{x:0,y:0,z:0},
  accelerationIncludingGravity:{
    x:${num((a?.get(0) ?: 0f).toDouble())},
    y:${num((a?.get(1) ?: 0f).toDouble())},
    z:${num((a?.get(2) ?: 0f).toDouble())}},
  rotationRate:{
    alpha:${num(Math.toDegrees((gy?.get(2) ?: 0f).toDouble()))},
    beta:${num(Math.toDegrees((gy?.get(0) ?: 0f).toDouble()))},
    gamma:${num(Math.toDegrees((gy?.get(1) ?: 0f).toDouble()))}},
  interval:100});

})();
""".trimIndent()
        view.post { view.evaluateJavascript(script, null) }
    }
}


/**
 * Enumerates a SAF document tree into the JSON the
 * showDirectoryPicker shim consumes. Bounded (entries/depth) so a
 * huge tree cannot hang the bridge; paths are relative, and each
 * file carries its document URI for bridge.readDocument.
 */
object DirectoryTreeJson {

    private const val MAX_ENTRIES = 500
    private const val MAX_DEPTH = 6

    fun build(context: Context, treeUri: android.net.Uri): String {
        val entries = JSONArray()
        val rootId = android.provider.DocumentsContract
            .getTreeDocumentId(treeUri)
        val rootName = queryName(context, treeUri, rootId)
            ?: "selected"
        walk(context, treeUri, rootId, "", 0, entries)
        return JSONObject()
            .put("name", rootName)
            .put("entries", entries)
            .toString()
    }

    private fun queryName(
        context: Context, treeUri: android.net.Uri, documentId: String
    ): String? {
        val uri = android.provider.DocumentsContract
            .buildDocumentUriUsingTree(treeUri, documentId)
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(
                    android.provider.DocumentsContract.Document
                        .COLUMN_DISPLAY_NAME
                ),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun walk(
        context: Context,
        treeUri: android.net.Uri,
        parentId: String,
        prefix: String,
        depth: Int,
        out: JSONArray
    ) {
        if (depth > MAX_DEPTH || out.length() >= MAX_ENTRIES) return
        val childrenUri = android.provider.DocumentsContract
            .buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
            android.provider.DocumentsContract.Document.COLUMN_SIZE,
            android.provider.DocumentsContract.Document
                .COLUMN_LAST_MODIFIED
        )
        runCatching {
            context.contentResolver.query(
                childrenUri, projection, null, null, null
            )?.use { cursor ->
                while (cursor.moveToNext() &&
                    out.length() < MAX_ENTRIES
                ) {
                    val documentId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2)
                    val path = if (prefix.isEmpty()) name
                        else "$prefix/$name"
                    if (mime == android.provider.DocumentsContract
                            .Document.MIME_TYPE_DIR
                    ) {
                        walk(
                            context, treeUri, documentId, path,
                            depth + 1, out
                        )
                    } else {
                        val docUri = android.provider.DocumentsContract
                            .buildDocumentUriUsingTree(
                                treeUri, documentId
                            )
                        out.put(
                            JSONObject()
                                .put("kind", "file")
                                .put("name", name)
                                .put("path", path)
                                .put("mime", mime ?: "")
                                .put(
                                    "size",
                                    if (cursor.isNull(3)) 0
                                    else cursor.getLong(3)
                                )
                                .put(
                                    "modified",
                                    if (cursor.isNull(4)) 0
                                    else cursor.getLong(4)
                                )
                                .put("uri", docUri.toString())
                        )
                    }
                }
            }
        }
    }
}

/** Toast helper shared by compat surfaces. */
fun compatToast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
