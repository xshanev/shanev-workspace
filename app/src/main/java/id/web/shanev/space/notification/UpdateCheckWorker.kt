package id.web.shanev.space.notification

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import id.web.shanev.space.BuildConfig
import id.web.shanev.space.data.preferences.SettingsStore
import id.web.shanev.space.util.AppLog
import id.web.shanev.space.util.UpdateChecker
import id.web.shanev.space.util.UpdateLogic
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Background update check: periodic (15 minutes, the WorkManager
 * minimum) plus an expedited one-time check after boot and after
 * the app itself is updated (UpdateBootReceiver). Posts one system
 * notification per new version without the app being opened.
 *
 * Honest limits: Android defers periodic work in Doze and in the
 * rare standby bucket, OEM battery savers can delay or drop it,
 * and a force-stopped app runs no work at all until reopened.
 * There is no push channel, so "within a few hours, usually much
 * sooner" is the real promise, not realtime.
 */
class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settingsStore = SettingsStore(applicationContext)
        val settings = settingsStore.settings.first()
        val checked = UpdateChecker.checkDetailed(BuildConfig.VERSION_NAME)
        val update = checked.getOrElse { error ->
            // Network failure or GitHub rate limit: retry with
            // backoff instead of silently waiting a full period.
            AppLog.log(
                "update",
                "background check failed attempt=$runAttemptCount " +
                    "${error.message}"
            )
            return if (runAttemptCount < 3) {
                Result.retry()
            } else {
                Result.success()
            }
        }
        if (update == null) {
            AppLog.log("update", "background check: up to date")
            return Result.success()
        }
        // Cache the notes so What's New can show them after the
        // user installs, even offline.
        settingsStore.update {
            it.copy(
                pendingWhatsNewVersion = update.versionName,
                pendingWhatsNewNotes = update.releaseNotes,
                pendingWhatsNewMeta = update.meta().encode()
            )
        }
        if (!UpdateLogic.shouldNotifyUpdate(
                update.versionName,
                settings.dismissedUpdateVersion,
                settings.lastNotifiedUpdateVersion
            )
        ) {
            AppLog.log(
                "update",
                "background check: ${update.versionName} already " +
                    "notified or dismissed"
            )
            return Result.success()
        }
        val result = NotificationPoster.postUpdateAvailable(
            applicationContext, update.versionName
        )
        AppLog.log(
            "update",
            "background check: ${update.versionName} notify=$result"
        )
        if (result == NotificationPoster.PostResult.POSTED) {
            settingsStore.update {
                it.copy(lastNotifiedUpdateVersion = update.versionName)
            }
        }
        return Result.success()
    }

    companion object {
        // v2: the v1 schedule used ExistingPeriodicWorkPolicy.UPDATE
        // with a 15-minute initial delay, re-enqueued on every app
        // start. UPDATE resets the period clock, so the check was
        // perpetually pushed past the last app open and in practice
        // only the in-app check ever fired. A new unique name forces
        // one clean schedule; KEEP then leaves it alone.
        private const val PERIODIC_WORK = "shanev_update_check_v2"
        private const val LEGACY_PERIODIC_WORK = "shanev_update_check"
        private const val ONE_TIME_WORK = "shanev_update_check_now"

        private fun constraints(): Constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun schedule(context: Context) {
            val manager = WorkManager.getInstance(context)
            manager.cancelUniqueWork(LEGACY_PERIODIC_WORK)
            val request =
                PeriodicWorkRequestBuilder<UpdateCheckWorker>(
                    15, TimeUnit.MINUTES
                )
                    .setConstraints(constraints())
                    .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES
                    )
                    .build()
            manager.enqueueUniquePeriodicWork(
                PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        /** Expedited single check (boot / app updated). */
        fun checkNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<UpdateCheckWorker>()
                .setConstraints(constraints())
                .setExpedited(
                    OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST
                )
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
