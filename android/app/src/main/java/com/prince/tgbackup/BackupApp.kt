package com.prince.tgbackup

import android.app.Application
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore

class BackupApp : Application() {

    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            // New media appeared; let the worker scan + upload shortly after.
            if (Prefs(this@BackupApp).autoBackup) {
                BackupScheduler.enqueueNow(this@BackupApp, delaySeconds = 30)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        TdManager.init(this)
        BackupScheduler.schedulePeriodic(this)
        IndexBackupScheduler.schedulePeriodic(this)
        FaceScheduler.schedulePeriodic(this)
        val resolver = contentResolver
        listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        ).forEach { uri ->
            runCatching { resolver.registerContentObserver(uri, true, mediaObserver) }
        }
    }
}
