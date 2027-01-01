package com.prince.tgbackup

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Open / share / download-restore / delete actions for indexed media.
 * Telegram copies live as documents in the private vault channel; the Room
 * index keeps chatId + messageId so any uploaded file can be fetched back.
 */
object MediaActions {

    /** True when the phone copy is actually readable right now. */
    fun localExists(context: Context, item: MediaItem): Boolean {
        if (item.localDeleted) return false
        return try {
            context.contentResolver.openFileDescriptor(Uri.parse(item.uri), "r")?.use { true }
                ?: false
        } catch (e: Exception) {
            false
        }
    }

    fun mimeOf(item: MediaItem): String = item.mime.ifBlank {
        when (item.type) {
            MediaType.IMAGE -> "image/*"
            MediaType.VIDEO -> "video/*"
            else -> "audio/*"
        }
    }

    /**
     * Downloads the Telegram copy into cache/<subdir>/<name> (for viewing or
     * sharing when the phone copy is gone) and returns the cache file.
     */
    suspend fun downloadToCache(
        context: Context,
        item: MediaItem,
        subdir: String,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        require(item.chatId != 0L && item.messageId != 0L) {
            "এই ফাইলটা এখনো টেলিগ্রামে ওঠেনি"
        }
        val downloaded = TdManager.downloadMessageFile(item.chatId, item.messageId, onProgress)
        val dir = File(context.cacheDir, subdir).apply { mkdirs() }
        val safeName = item.name.replace(Regex("[/\\\\]"), "_")
        val target = File(dir, safeName)
        if (downloaded.absolutePath != target.absolutePath) {
            downloaded.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output, 1024 * 1024) }
            }
        }
        target
    }

    private fun cacheUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    /**
     * Uri + mime ready for viewing/sharing: the phone copy when present,
     * otherwise a freshly downloaded cache copy from Telegram.
     */
    suspend fun viewableUri(
        context: Context,
        item: MediaItem,
        subdir: String,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Uri {
        if (localExists(context, item)) return Uri.parse(item.uri)
        val file = downloadToCache(context, item, subdir, onProgress)
        return cacheUri(context, file)
    }

    suspend fun share(
        context: Context,
        item: MediaItem,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ) {
        val uri = viewableUri(context, item, "shared", onProgress)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeOf(item)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(intent, "শেয়ার করো")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /**
     * Shares many files at once (ACTION_SEND_MULTIPLE). Files whose phone
     * copy is gone are downloaded from Telegram into cache first.
     * onProgress(done, total) reports cache downloads.
     */
    suspend fun shareMultiple(
        context: Context,
        items: List<MediaItem>,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ) {
        val uris = ArrayList<Uri>()
        items.forEachIndexed { index, item ->
            onProgress(index, items.size)
            uris += viewableUri(context, item, "shared")
        }
        onProgress(items.size, items.size)
        val categories = items.map { mimeOf(it).substringBefore('/') }.distinct()
        val type = if (categories.size == 1) "${categories.first()}/*" else "*/*"
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            this.type = type
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(intent, "শেয়ার করো")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    suspend fun openExternal(
        context: Context,
        item: MediaItem,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ) {
        val uri = viewableUri(context, item, "view", onProgress)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeOf(item))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    /**
     * Restore: download the original from Telegram and put it back into
     * MediaStore (Pictures/Movies/Music -> PrinceBackup) so it reappears in
     * the phone gallery. The index entry is repointed at the new phone copy
     * and stays DONE, so the restored file is never re-uploaded.
     * Returns a Bengali completion message.
     */
    suspend fun restore(
        context: Context,
        item: MediaItem,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): String = withContext(Dispatchers.IO) {
        require(item.chatId != 0L && item.messageId != 0L) {
            "এই ফাইলটা এখনো টেলিগ্রামে ওঠেনি"
        }
        val downloaded = TdManager.downloadMessageFile(item.chatId, item.messageId, onProgress)

        val (collection, relativePath, folderName) = when (item.type) {
            MediaType.VIDEO -> Triple(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                "Movies/PrinceBackup", "PrinceBackup"
            )
            MediaType.AUDIO -> Triple(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                "Music/PrinceBackup", "PrinceBackup"
            )
            else -> Triple(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                "Pictures/PrinceBackup", "PrinceBackup"
            )
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
            if (item.mime.isNotBlank()) put(MediaStore.MediaColumns.MIME_TYPE, item.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            if (item.type != MediaType.AUDIO && item.dateTaken > 0) {
                put(MediaStore.MediaColumns.DATE_TAKEN, item.dateTaken)
            }
            // Stay invisible to other apps (and the scanner) until the index
            // has been repointed, so the copy is never queued for re-upload.
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val newUri = context.contentResolver.insert(collection, values)
            ?: throw IllegalStateException("ফোনে ফাইলটা রাখা যায়নি")
        try {
            context.contentResolver.openOutputStream(newUri)?.use { output ->
                downloaded.inputStream().use { input -> input.copyTo(output, 1024 * 1024) }
            } ?: throw IllegalStateException("ফোনে ফাইলটা লেখা যায়নি")

            // Read back what MediaStore recorded (id, size, modified time).
            var newId = ContentUris.parseId(newUri)
            var newSize = item.size
            var newModified = System.currentTimeMillis()
            context.contentResolver.query(
                newUri,
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED
                ),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    newId = c.getLong(0)
                    if (c.getLong(1) > 0) newSize = c.getLong(1)
                    if (c.getLong(2) > 0) newModified = c.getLong(2) * 1000
                }
            }

            val dao = AppDb.get(context).mediaDao()
            // A scan may already have indexed the restored copy as a new
            // pending file; drop that duplicate before repointing this entry.
            dao.findByTypeAndMediaId(item.type, newId)?.let { duplicate ->
                if (duplicate.id != item.id) dao.deleteById(duplicate.id)
            }
            dao.update(
                item.copy(
                    mediaStoreId = newId,
                    uri = newUri.toString(),
                    folder = folderName,
                    relativePath = "$relativePath/",
                    size = newSize,
                    dateModified = newModified,
                    status = BackupStatus.DONE,
                    localDeleted = false,
                    error = null
                )
            )
            // Publish now that the index points at it as DONE.
            context.contentResolver.update(
                newUri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null, null
            )
        } catch (e: Exception) {
            runCatching { context.contentResolver.delete(newUri, null, null) }
            throw e
        }
        "রিস্টোর হয়ে গেছে — ফাইলটা এখন গ্যালারির PrinceBackup ফোল্ডারে আছে"
    }

    sealed interface PhoneDeleteResult {
        /** Already deleted (or already gone); update the index now. */
        data object Done : PhoneDeleteResult
        /** System confirmation dialog must be shown via this sender. */
        data class NeedsConfirmation(val sender: IntentSender) : PhoneDeleteResult
    }

    /**
     * Starts deleting the phone copy. On Android 11+ this returns a system
     * confirmation request; the caller launches it and updates the index
     * only when the user approves.
     */
    fun requestPhoneDelete(context: Context, item: MediaItem): PhoneDeleteResult {
        if (item.localDeleted || !localExists(context, item)) return PhoneDeleteResult.Done
        val uri = Uri.parse(item.uri)
        if (Build.VERSION.SDK_INT >= 30) {
            val pending = MediaStore.createDeleteRequest(
                context.contentResolver, listOf(uri)
            )
            return PhoneDeleteResult.NeedsConfirmation(pending.intentSender)
        }
        return try {
            context.contentResolver.delete(uri, null, null)
            PhoneDeleteResult.Done
        } catch (e: RecoverableSecurityException) {
            PhoneDeleteResult.NeedsConfirmation(e.userAction.actionIntent.intentSender)
        }
    }

    /**
     * Bulk version of [requestPhoneDelete]: on Android 11+ one system
     * confirmation dialog covers every phone copy at once.
     */
    fun requestPhoneDeleteMultiple(
        context: Context,
        items: List<MediaItem>
    ): PhoneDeleteResult {
        val uris = items
            .filter { !it.localDeleted && localExists(context, it) }
            .map { Uri.parse(it.uri) }
        if (uris.isEmpty()) return PhoneDeleteResult.Done
        if (Build.VERSION.SDK_INT >= 30) {
            val pending = MediaStore.createDeleteRequest(
                context.contentResolver, uris
            )
            return PhoneDeleteResult.NeedsConfirmation(pending.intentSender)
        }
        var confirmation: IntentSender? = null
        uris.forEach { uri ->
            try {
                context.contentResolver.delete(uri, null, null)
            } catch (e: RecoverableSecurityException) {
                if (confirmation == null) {
                    confirmation = e.userAction.actionIntent.intentSender
                }
            }
        }
        return confirmation?.let { PhoneDeleteResult.NeedsConfirmation(it) }
            ?: PhoneDeleteResult.Done
    }
}
