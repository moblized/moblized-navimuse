package app.navimuse.mixes

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.navimuse.NaviMuseApp
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Early each morning: makes the day's Daily Mixes and caches them (on Wi-Fi), so they're ready
 * before you open the app. Opening the app does the same if this hasn't run yet.
 */
class DailyMixWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as NaviMuseApp
        val api = app.api() ?: return Result.success()
        return try {
            val settings = app.settings.value
            val day = DailyMixes.refresh(
                api,
                settings.mixSize,
                genres = app.store.tasteGenres(DailyMixes.account),
                skipFactor = if (settings.skipLearning) SkipMemory.factor(settings.skipStrength) else null,
            )
            if (day != null) DailyMixCache.cache(app, day)
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val NAME = "daily-mixes"

        /** When the day's mixes are made, about. */
        private val AT: LocalTime = LocalTime.of(4, 30)

        fun schedule(context: Context) {
            val now = ZonedDateTime.now()
            var next = now.with(AT)
            if (!next.isAfter(now)) next = next.plusDays(1)
            val request = PeriodicWorkRequestBuilder<DailyMixWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(Duration.between(now, next).toMinutes(), TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
