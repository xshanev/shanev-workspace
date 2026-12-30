package id.web.shanev.space.browser

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Saves blob:/data: downloads the way a real browser does. Those URLs only
 * exist inside the page, so injected JS fetches the blob, reads it as a
 * data URL and streams the base64 to [BlobDownloadBridge] in 512 KB
 * chunks (binder-safe). Native side appends to a temp file, then moves it
 * into Downloads via MediaStore (API 29+) or app external Downloads.
 *
 * The bridge exposes exactly one capability — save bytes the page itself
 * generated into Downloads. Filenames are sanitised and total size is
 * capped, so a page cannot write outside Downloads or fill the disk.
 */
object BlobDownload {

    const val BRIDGE_NAME = "ShanevDownload"
    private const val MAX_BYTES = 64L * 1024 * 1024

    /** Starts a blob:/data: download from [view]'s page. */
    fun start(
        view: WebView,
        url: String,
        contentDisposition: String?,
        mimeType: String?
    ) {
        val suggested = URLUtil.guessFileName(url, contentDisposition, mimeType)
        val script = """
            (function() {
              var url = ${JSONObject.quote(url)};
              var suggested = ${JSONObject.quote(suggested)};
              var fallbackMime = ${JSONObject.quote(mimeType ?: "")};
              function fail(msg) { ShanevDownload.onError(msg || 'Could not read the file from the page.'); }
              try {
                fetch(url).then(function(r) { return r.blob(); }).then(function(blob) {
                  var mime = blob.type || fallbackMime || 'application/octet-stream';
                  var reader = new FileReader();
                  reader.onerror = function() { fail(); };
                  reader.onload = function() {
                    var dataUrl = String(reader.result || '');
                    var comma = dataUrl.indexOf(',');
                    var b64 = comma >= 0 ? dataUrl.slice(comma + 1) : '';
                    var CHUNK = 512 * 1024;
                    ShanevDownload.begin(suggested, mime, blob.size);
                    if (b64.length === 0) { ShanevDownload.chunk('', true); return; }
                    for (var i = 0; i < b64.length; i += CHUNK) {
                      var last = i + CHUNK >= b64.length;
                      ShanevDownload.chunk(b64.slice(i, i + CHUNK), last);
                    }
                  };
                  reader.readAsDataURL(blob);
                }).catch(function() { fail(); });
              } catch (e) { fail(); }
            })();
        """.trimIndent()
        view.evaluateJavascript(script, null)
    }

    internal fun sanitiseFileName(raw: String?, mimeType: String?): String {
        var name = (raw ?: "")
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001f<>:\"|?*]"), "_")
            .trim()
            .trim('.')
        if (name.isBlank() || name == "downloadfile" || name == "download") {
            val ext = android.webkit.MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(mimeType ?: "")
            name = if (ext.isNullOrBlank()) "download" else "download.$ext"
        }
        if (!name.contains('.')) {
            val ext = android.webkit.MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(mimeType ?: "")
            if (!ext.isNullOrBlank()) name = "$name.$ext"
        }
        return name.take(180)
    }

    internal fun moveToDownloads(
        context: Context,
        temp: File,
        fileName: String,
        mimeType: String
    ): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
            ) ?: error("Could not create file in Downloads")
            try {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    temp.inputStream().use { it.copyTo(out) }
                } ?: error("Could not write file")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
            } catch (e: Exception) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                throw e
            }
            return "Downloads/$fileName"
        }
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
        var target = File(dir, fileName)
        var counter = 1
        while (target.exists()) {
            val base = fileName.substringBeforeLast('.', fileName)
            val ext = fileName.substringAfterLast('.', "")
            target = File(dir, if (ext.isEmpty()) "$base ($counter)" else "$base ($counter).$ext")
            counter++
        }
        temp.copyTo(target, overwrite = false)
        return target.absolutePath
    }

    internal val maxBytes: Long get() = MAX_BYTES
}

/** JS bridge receiving chunked base64 from the page. One download at a time. */
class BlobDownloadBridge(private val context: Context) {

    private val main = Handler(Looper.getMainLooper())
    private var tempFile: File? = null
    private var output: FileOutputStream? = null
    private var fileName: String = "download"
    private var mimeType: String = "application/octet-stream"
    private var written: Long = 0
    private var failed: Boolean = false

    private fun toast(message: String) {
        main.post { Toast.makeText(context, message, Toast.LENGTH_LONG).show() }
    }

    @JavascriptInterface
    @Synchronized
    fun begin(name: String?, mime: String?, size: Long) {
        cancelLocked()
        failed = false
        written = 0
        mimeType = mime?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        fileName = BlobDownload.sanitiseFileName(name, mimeType)
        if (size > BlobDownload.maxBytes) {
            failed = true
            toast("File is too large to save (over 64 MB).")
            return
        }
        runCatching {
            val temp = File.createTempFile("shanev-download-", ".part", context.cacheDir)
            tempFile = temp
            output = FileOutputStream(temp)
        }.onFailure {
            failed = true
            toast("Could not save the file.")
        }
    }

    @JavascriptInterface
    @Synchronized
    fun chunk(base64Chunk: String?, isLast: Boolean) {
        if (failed) {
            if (isLast) cancelLocked()
            return
        }
        val out = output
        if (out == null) {
            if (isLast) toast("Could not save the file.")
            return
        }
        runCatching {
            if (!base64Chunk.isNullOrEmpty()) {
                val bytes = Base64.decode(base64Chunk, Base64.DEFAULT)
                written += bytes.size
                if (written > BlobDownload.maxBytes) {
                    failed = true
                    cancelLocked()
                    toast("File is too large to save (over 64 MB).")
                    return
                }
                out.write(bytes)
            }
            if (isLast) {
                out.flush()
                out.close()
                output = null
                val temp = tempFile
                tempFile = null
                if (temp == null) {
                    toast("Could not save the file.")
                    return
                }
                Thread {
                    val result = runCatching {
                        BlobDownload.moveToDownloads(context, temp, fileName, mimeType)
                    }
                    runCatching { temp.delete() }
                    if (result.isSuccess) {
                        toast("Saved $fileName to Downloads")
                    } else {
                        toast("Could not save the file.")
                    }
                }.start()
            }
        }.onFailure {
            cancelLocked()
            toast("Could not save the file.")
        }
    }

    @JavascriptInterface
    @Synchronized
    fun onError(message: String?) {
        cancelLocked()
        toast(message?.take(160) ?: "Could not save the file.")
    }

    @Synchronized
    private fun cancelLocked() {
        runCatching { output?.close() }
        output = null
        runCatching { tempFile?.delete() }
        tempFile = null
    }
}
