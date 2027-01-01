package id.web.shanev.space.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import id.web.shanev.space.util.AppLog

/**
 * Re-arms the background update check after reboot and after the
 * app itself is updated, and runs one expedited check right away,
 * so update notifications never depend on opening the app.
 * WorkManager normally reschedules its own work after boot; this
 * receiver additionally covers schedules that were never enqueued
 * (fresh install updated in place, work cancelled by an OEM
 * cleaner) and the just-updated case.
 */
class UpdateBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        AppLog.init(context)
        AppLog.log("update", "receiver ${intent?.action}")
        if (intent?.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // The update is installed; its notification is obsolete.
            NotificationPoster.cancelUpdate(context)
        }
        UpdateCheckWorker.schedule(context)
        UpdateCheckWorker.checkNow(context)
    }
}
