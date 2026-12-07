package com.example.folderbridge.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.folderbridge.MainActivity
import com.example.folderbridge.R
import com.example.folderbridge.data.SyncStore
import com.example.folderbridge.media.AlbumScanner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class AlbumWatchWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = SyncStore(applicationContext)
        if (!store.autoSyncEnabled) return Result.success()

        val scanner = AlbumScanner(applicationContext)
        val newItems = scanner.scanAlbumFolders(store.includeVideos)
            .filterNot { store.isSynced(it.uniqueKey) }

        val time = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
        if (newItems.isNotEmpty()) {
            val folders = newItems.map { it.albumFolderName }.distinct()
            store.lastStatusSummary =
                "Auto-Sync ($time): ${newItems.size} new file(s) in ${folders.joinToString(", ")} ready"
            showNewAlbumNotification(folders, newItems.size)
        } else {
            store.lastStatusSummary = "Auto-Sync ($time): All album folders up to date"
        }
        return Result.success()
    }

    private fun showNewAlbumNotification(folders: List<String>, count: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "New Album Auto-Sync Alerts",
            NotificationManager.IMPORTANCE_HIGH
        )
        manager.createNotificationChannel(channel)

        val openIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, MainActivity::class.java).apply {
                putExtra("auto_trigger_upload", true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("New album folder ready for OneDrive")
            .setContentText("$count file(s) in ${folders.joinToString(", ")} — tap to send to OneDrive")
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()

        manager.notify(1001, notification)
    }

    companion object {
        private const val CHANNEL_ID = "folderbridge_album_alerts"
        private const val PERIODIC_WORK_NAME = "folderbridge_album_watcher"
        private const val IMMEDIATE_WORK_NAME = "folderbridge_album_immediate"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<AlbumWatchWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                req
            )
        }

        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<AlbumWatchWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                req
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
        }
    }
}
