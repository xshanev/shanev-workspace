package id.web.shanev.space.notification

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import id.web.shanev.space.BuildConfig
import id.web.shanev.space.data.preferences.SettingsStore
import id.web.shanev.space.util.UpdateChecker
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Periodic background update check (every 15 minutes (WorkManager minimum), network
 * required). Posts one system notification per new version even
 * when the app is closed or the user is inside a website, so an
 * update is never only visible after reopening the app. The
 * in-app dialog still appears on start/resume.
 */
class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settingsStore = SettingsStore(applicationContext)
        val settings = settingsStore.settings.first()
        val update = runCatching {
            UpdateChecker.check(BuildConfig.VERSION_NAME)
        }.getOrNull() ?: return Result.success()
        if (update.versionName == settings.dismissedUpdateVersion ||
            update.versionName == settings.lastNotifiedUpdateVersion
        ) {
            return Result.success()
        }
        val result = NotificationPoster.postUpdateAvailable(
            applicationContext, update.versionName
        )
        if (result == NotificationPoster.PostResult.POSTED) {
            settingsStore.update {
                it.copy(lastNotifiedUpdateVersion = update.versionName)
            }
        }
        return Result.success()
    }

    companion object {
        private const val PERIODIC_WORK = "shanev_update_check"

        fun schedule(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<UpdateCheckWorker>(
                    15, TimeUnit.MINUTES
                )
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build()
                    )
                    .setInitialDelay(15, TimeUnit.MINUTES)
                    .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(
                    PERIODIC_WORK,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request
                )
        }
    }
}
