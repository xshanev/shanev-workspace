package id.web.shanev.space.browser

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Notification actions for downloads (Cancel/Open from the shade). */
class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DownloadStore.init(context)
        val id = intent.getLongExtra(EXTRA_ID, -1)
        when (intent.action) {
            ACTION_CANCEL -> DownloadStore.cancel(id)
            ACTION_OPEN -> {
                // Opening the file clears its notification first;
                // action-button taps do not trigger autoCancel.
                DownloadStore.cancelNotification(context, id)
                val uri = intent.getStringExtra(EXTRA_URI) ?: return
                val open = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(
                        Uri.parse(uri),
                        intent.getStringExtra(EXTRA_MIME)
                            ?: "application/octet-stream"
                    )
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_ACTIVITY_NEW_TASK
                    )
                }
                runCatching { context.startActivity(open) }
            }
        }
    }

    companion object {
        const val ACTION_CANCEL = "id.web.shanev.space.DOWNLOAD_CANCEL"
        const val ACTION_OPEN = "id.web.shanev.space.DOWNLOAD_OPEN"
        const val EXTRA_ID = "download_id"
        const val EXTRA_URI = "download_uri"
        const val EXTRA_MIME = "download_mime"
    }
}
