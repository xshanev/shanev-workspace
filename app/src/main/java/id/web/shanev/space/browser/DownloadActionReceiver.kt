package id.web.shanev.space.browser

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Notification actions for downloads (Cancel from the shade). */
class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DownloadStore.init(context)
        when (intent.action) {
            ACTION_CANCEL -> DownloadStore.cancel(
                intent.getLongExtra(EXTRA_ID, -1)
            )
        }
    }

    companion object {
        const val ACTION_CANCEL = "id.web.shanev.space.DOWNLOAD_CANCEL"
        const val EXTRA_ID = "download_id"
    }
}
