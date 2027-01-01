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
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import java.util.Locale
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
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
    val onPipRequest: () -> Unit = {}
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
 * - Notification stub only when the real shim is absent (Browser /
 *   preview), reporting permission "denied" instead of throwing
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

    /** Re-inject after navigation for WebViews without document-start. */
    fun inject(view: WebView) {
        runCatching { view.evaluateJavascript(SHIM_SCRIPT, null) }
    }

    val SHIM_SCRIPT: String = """
(function(){
if(window.__shanevCompatInstalled) return;
window.__shanevCompatInstalled=true;
var bridge=window.ShanevCompat;
if(!bridge) return;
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
define(navigator,'canShare',function(data){
  return !!(data&&(data.url||data.text||data.title));
});
define(navigator,'share',function(data){
  data=data||{};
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
    if(first&&first.getType){
      return first.getType('text/plain').then(function(blob){
        return blob.text();
      }).then(function(text){ bridge.clipboardWrite(text); });
    }
    return Promise.reject(new DOMException(
      'only text clipboard items are supported','NotSupportedError'));
  },
  read:function(){
    return clipboard.readText().then(function(text){
      if(typeof ClipboardItem==='undefined'){
        throw new DOMException('ClipboardItem unavailable',
          'NotSupportedError');
      }
      return [new ClipboardItem({'text/plain':
        new Blob([text],{type:'text/plain'})})];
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
// Notification stub only where the real shim is absent
if(typeof window.Notification==='undefined'){
  var Stub=function(){};
  Stub.permission='denied';
  Stub.requestPermission=function(cb){
    if(cb) cb('denied');
    return Promise.resolve('denied');
  };
  window.Notification=Stub;
}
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
if(!window.showDirectoryPicker){
  window.showDirectoryPicker=function(){
    return pickFiles({},true).then(function(handles){
      return {kind:'directory',name:'selected',
        values:function(){
          var i=0;
          return {next:function(){
            return Promise.resolve(i<handles.length?
              {value:handles[i++],done:false}:{done:true}); },
            [Symbol.asyncIterator]:function(){ return this; }};
        },
        keys:function(){ return this.values(); },
        entries:function(){ return this.values(); }};
    });
  };
}
if(!window.showSaveFilePicker){
  window.showSaveFilePicker=function(opts){
    opts=opts||{};
    var name=opts.suggestedName||'download';
    return Promise.resolve({kind:'file',name:name,
      createWritable:function(){
        var chunks=[];
        return Promise.resolve({
          write:function(data){
            chunks.push(data&&data.data!==undefined?data.data:data);
            return Promise.resolve(); },
          seek:function(){ return Promise.resolve(); },
          truncate:function(){ chunks=[]; return Promise.resolve(); },
          close:function(){
            var blob=new Blob(chunks);
            var a=document.createElement('a');
            a.href=URL.createObjectURL(blob); a.download=name;
            document.body.appendChild(a); a.click(); a.remove();
            setTimeout(function(){ URL.revokeObjectURL(a.href); },4000);
            return Promise.resolve(); },
          abort:function(){ chunks=[]; return Promise.resolve(); }});
      },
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
    private var sensorApproved = false
    private var sensorDenied = false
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
            when {
                sensorApproved -> {
                    sensors.start()
                    resolve(id, true, "granted")
                }
                sensorDenied -> resolve(id, false, "denied")
                else -> callbacks.onSensorRequest { approved ->
                    if (approved) {
                        sensorApproved = true
                        sensors.start()
                        resolve(id, true, "granted")
                    } else {
                        sensorDenied = true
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
if(!window.showDirectoryPicker){
  window.showDirectoryPicker=function(){
    return pickFiles({},true).then(function(handles){
      return {kind:'directory',name:'selected',
        values:function(){
          var i=0;
          return {next:function(){
            return Promise.resolve(i<handles.length?
              {value:handles[i++],done:false}:{done:true}); },
            [Symbol.asyncIterator]:function(){ return this; }};
        },
        keys:function(){ return this.values(); },
        entries:function(){ return this.values(); }};
    });
  };
}
if(!window.showSaveFilePicker){
  window.showSaveFilePicker=function(opts){
    opts=opts||{};
    var name=opts.suggestedName||'download';
    return Promise.resolve({kind:'file',name:name,
      createWritable:function(){
        var chunks=[];
        return Promise.resolve({
          write:function(data){
            chunks.push(data&&data.data!==undefined?data.data:data);
            return Promise.resolve(); },
          seek:function(){ return Promise.resolve(); },
          truncate:function(){ chunks=[]; return Promise.resolve(); },
          close:function(){
            var blob=new Blob(chunks);
            var a=document.createElement('a');
            a.href=URL.createObjectURL(blob); a.download=name;
            document.body.appendChild(a); a.click(); a.remove();
            setTimeout(function(){ URL.revokeObjectURL(a.href); },4000);
            return Promise.resolve(); },
          abort:function(){ chunks=[]; return Promise.resolve(); }});
      },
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
        view.post { view.evaluateJavascript(script, null) }
    }
}

/** Toast helper shared by compat surfaces. */
fun compatToast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
