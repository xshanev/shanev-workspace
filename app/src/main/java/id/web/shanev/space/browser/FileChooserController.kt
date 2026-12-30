package id.web.shanev.space.browser

import android.net.Uri
import android.webkit.ValueCallback
import java.util.Collections
import java.util.WeakHashMap

/**
 * Single authoritative owner of the pending WebView file-chooser callback.
 *
 * Chromium throws IllegalStateException("Duplicate showFileChooser
 * result") if one callback is completed twice, which crashes the app.
 * Every completion in the app goes through [complete], which:
 * - holds exactly one pending callback,
 * - clears it before invoking, so re-entrant calls are no-ops,
 * - remembers completed callback objects and never invokes one twice,
 * - cancels a previous pending request when a new one begins.
 */
object FileChooserController {

    private var pending: ValueCallback<Array<Uri>>? = null

    private val completed: MutableSet<ValueCallback<Array<Uri>>> =
        Collections.newSetFromMap(
            WeakHashMap<ValueCallback<Array<Uri>>, Boolean>()
        )

    /** Registers [callback] as the one pending request. */
    @Synchronized
    fun begin(callback: ValueCallback<Array<Uri>>) {
        val previous = pending
        pending = null
        if (previous != null && previous !== callback) {
            invokeOnce(previous, null)
        }
        pending = callback
        PipState.suppressAutoPip = true
    }

    /** Completes the pending request exactly once; later calls no-op. */
    @Synchronized
    fun complete(uris: Array<Uri>?) {
        val callback = pending ?: return
        pending = null
        PipState.suppressAutoPip = false
        invokeOnce(callback, uris)
    }

    private fun invokeOnce(
        callback: ValueCallback<Array<Uri>>,
        uris: Array<Uri>?
    ) {
        synchronized(completed) {
            if (!completed.add(callback)) return
        }
        callback.onReceiveValue(uris)
    }
}
