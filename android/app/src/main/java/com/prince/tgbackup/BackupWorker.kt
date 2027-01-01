package com.prince.tgbackup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object BackupScheduler {
    private const val UNIQUE_BACKUP = "telegram-backup"
    private const val UNIQUE_PERIODIC = "telegram-backup-periodic"
    const val KEY_SELECTED_IDS = "selected_ids"

    private fun constraints(context: Context): Constraints {
        val wifiOnly = Prefs(context).wifiOnly
        return Constraints.Builder()
            .setRequiredNetworkType(
                if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .build()
    }

    fun enqueueNow(context: Context, delaySeconds: Long = 0) {
        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints(context))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .apply { if (delaySeconds > 0) setInitialDelay(delaySeconds, TimeUnit.SECONDS) }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_BACKUP, ExistingWorkPolicy.KEEP, request
        )
    }

    /**
     * Backs up exactly these files now (multi-select "ব্যাকআপ" action),
     * even if their folder is not enabled for automatic backup. Chained
     * after any running backup so the same file never uploads twice.
     */
    fun enqueueSelected(context: Context, ids: List<Long>) {
        if (ids.isEmpty()) return
        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints(context))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .setInputData(workDataOf(KEY_SELECTED_IDS to ids.toLongArray()))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_BACKUP, ExistingWorkPolicy.APPEND_OR_REPLACE, request
        )
    }

    fun schedulePeriodic(context: Context) {
        if (!Prefs(context).autoBackup) return
        val request = PeriodicWorkRequestBuilder<BackupWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints(context))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request
        )
    }

    fun cancelPeriodic(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_PERIODIC)
    }
}

/** Sequential upload queue: scan -> take pending files in selected folders -> send as documents. */
class BackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val prefs = Prefs(context)
        if (!prefs.isConfigured) return Result.success()
        if (!MediaScanner.hasMediaPermission(context)) return Result.success()

        TdManager.init(context)
        val ready = withTimeoutOrNull(60_000) {
            TdManager.authState.first { it is AuthState.Ready || it is AuthState.WaitPhone ||
                it is AuthState.WaitCode || it is AuthState.WaitPassword || it is AuthState.Error }
        }
        if (ready !is AuthState.Ready) {
            Log.i(TAG, "not logged in yet, skipping backup")
            return Result.success()
        }

        runCatching { setForeground(foregroundInfo("ব্যাকআপ চলছে…")) }

        // v0.4.2: NEVER upload before the first cloud sync after login.
        // On a fresh install the local index is empty, so without this the
        // app re-uploaded everything already in the vault as duplicates.
        if (!prefs.cloudSyncDoneOnce) {
            runCatching {
                setForeground(
                    foregroundInfo(
                        "আগে টেলিগ্রাম থেকে হিসাব আনা হচ্ছে, " +
                            "তারপর ব্যাকআপ শুরু হবে…"
                    )
                )
            }
            try {
                CloudSync.sync(context, full = true)
            } catch (e: Exception) {
                Log.w(TAG, "pre-upload cloud sync failed, retrying later", e)
                return Result.retry()
            }
        }

        val dao = AppDb.get(context).mediaDao()
        dao.resetStuckUploading()
        runCatching { MediaScanner.scan(context) }
            .onFailure { Log.w(TAG, "scan failed", it) }

        val selectedIds = inputData.getLongArray(BackupScheduler.KEY_SELECTED_IDS)
        val folders = prefs.selectedFolders.toList()
        if ((selectedIds == null || selectedIds.isEmpty()) && folders.isEmpty()) return Result.success()

        val chatId = try {
            TdManager.ensureVault(context)
        } catch (e: Exception) {
            Log.e(TAG, "vault failed", e)
            return Result.retry()
        }

        // Multi-select backup: only the chosen files, folder setting aside.
        if (selectedIds != null && selectedIds.isNotEmpty()) {
            val targets = dao.byIds(selectedIds.toList()).filter {
                !it.localDeleted &&
                    (it.status == BackupStatus.PENDING || it.status == BackupStatus.FAILED)
            }
            var selectedFailures = 0
            for (item in targets) {
                if (!uploadOne(context, chatId, item)) selectedFailures++
            }
            if (selectedFailures == 0) IndexBackupScheduler.enqueueNow(context)
            return if (selectedFailures > 0) Result.retry() else Result.success()
        }

        var failures = 0
        while (true) {
            val batch = dao.pendingInFolders(folders, 20)
            if (batch.isEmpty()) break
            for (item in batch) {
                val ok = uploadOne(context, chatId, item)
                if (!ok) failures++
            }
            // Avoid an endless loop when everything keeps failing.
            if (failures >= 10) return Result.retry()
        }
        if (failures == 0) IndexBackupScheduler.enqueueNow(context)
        return if (failures > 0) Result.retry() else Result.success()
    }

    private suspend fun uploadOne(context: Context, chatId: Long, item: MediaItem): Boolean {
        val dao = AppDb.get(context).mediaDao()
        // Pre-upload dedupe against the cloud index (v0.4.2): if this exact
        // file (name+size) is already in a vault channel, link the local
        // entry to that copy instead of uploading a duplicate.
        val alreadyBackedUp = dao.byNameSizeAll(item.name, item.size)
            .firstOrNull {
                it.id != item.id && it.status == BackupStatus.DONE &&
                    it.messageId != 0L
            }
        if (alreadyBackedUp != null) {
            dao.update(
                item.copy(
                    status = BackupStatus.DONE,
                    messageId = alreadyBackedUp.messageId,
                    chatId = alreadyBackedUp.chatId,
                    place = item.place ?: alreadyBackedUp.place,
                    error = null,
                    thumbFileId = if (item.thumbFileId == 0) {
                        alreadyBackedUp.thumbFileId
                    } else {
                        item.thumbFileId
                    }
                )
            )
            if (alreadyBackedUp.localDeleted) {
                dao.deleteById(alreadyBackedUp.id)
            }
            Log.i(TAG, "skip duplicate upload: ${item.name}")
            return true
        }
        dao.update(item.copy(status = BackupStatus.UPLOADING, error = null))
        val uploadDir = File(context.cacheDir, "upload").apply { mkdirs() }
        val safeName = item.name.replace(Regex("[/\\\\]"), "_")
        val cacheFile = File(uploadDir, safeName)
        return try {
            val uri = Uri.parse(item.uri)
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("ফাইলটি খোলা যায়নি")
            input.use { stream ->
                cacheFile.outputStream().use { out -> stream.copyTo(out, 1024 * 1024) }
            }
            runCatching {
                setForeground(foregroundInfo("আপলোড হচ্ছে: ${item.name}"))
            }
            val message = TdManager.sendDocument(chatId, cacheFile, captionFor(item))
            dao.update(
                item.copy(
                    status = BackupStatus.DONE,
                    messageId = message.id,
                    chatId = chatId,
                    error = null,
                    attempts = item.attempts + 1
                )
            )
            Log.i(TAG, "uploaded ${item.name} -> message ${message.id}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "upload failed: ${item.name}", e)
            dao.update(
                item.copy(
                    status = BackupStatus.FAILED,
                    error = e.message ?: e.javaClass.simpleName,
                    attempts = item.attempts + 1
                )
            )
            false
        } finally {
            cacheFile.delete()
        }
    }

    private fun captionFor(item: MediaItem): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(item.dateTaken))
        val monthTag = SimpleDateFormat("yyyy_MM", Locale.US).format(Date(item.dateTaken))
        val parts = mutableListOf(date, item.folder)
        item.place?.let { parts += it }
        val tags = mutableListOf("#backup", "#$monthTag", "#${hashtag(item.folder)}")
        tags += when (item.type) {
            MediaType.IMAGE -> "#image"
            MediaType.VIDEO -> "#video"
            else -> "#audio"
        }
        item.place?.let { tags += "#${hashtag(it)}" }
        return parts.joinToString(" | ") + "\n" + tags.joinToString(" ")
    }

    private fun hashtag(text: String): String =
        text.lowercase(Locale.US)
            .replace(Regex("[^\\p{L}\\p{N}_]+"), "_")
            .trim('_')
            .ifBlank { "misc" }

    private fun foregroundInfo(text: String): ForegroundInfo {
        val context = applicationContext
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "ব্যাকআপ", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("টেলিগ্রাম ব্যাকআপ")
            .setContentText(text)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 34) {
            ForegroundInfo(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "BackupWorker"
        private const val CHANNEL_ID = "backup"
        private const val NOTIFICATION_ID = 1001
    }
}
