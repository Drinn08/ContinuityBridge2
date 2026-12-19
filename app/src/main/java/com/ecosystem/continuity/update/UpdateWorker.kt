package com.ecosystem.continuity.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ecosystem.continuity.MainActivity
import com.ecosystem.continuity.R
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Раз на шість годин дивиться, чи є нова версія, і показує сповіщення. */
class UpdateWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    companion object {
        private const val CHANNEL = "continuity_updates"
        private const val NOTIFICATION_ID = 4
        private const val HOURS = 6L

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<UpdateWorker>(HOURS, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("update", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }

    override suspend fun doWork(): Result {
        try {
            AppUpdate.check()?.let(::show)
        } catch (e: IOException) {
            // Нічого страшного: наступна перевірка за шість годин
        }
        return Result.success()
    }

    private fun show(info: UpdateInfo) {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Оновлення застосунку", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = Intent(applicationContext, MainActivity::class.java).putExtra(MainActivity.EXTRA_UPDATE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        manager.notify(
            NOTIFICATION_ID,
            Notification.Builder(applicationContext, CHANNEL)
                .setContentTitle("Доступна версія ${info.versionName}")
                .setContentText("Натисніть, щоб оновити Continuity Bridge")
                .setSmallIcon(R.drawable.ic_link)
                .setContentIntent(
                    PendingIntent.getActivity(
                        applicationContext, 4, open,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
        )
    }
}
