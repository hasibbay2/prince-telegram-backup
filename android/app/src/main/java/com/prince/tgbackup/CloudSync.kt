package com.prince.tgbackup

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import org.drinkless.tdlib.TdApi
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Cloud-first library rebuild: page through the vault channel history and
 * create index entries for every backup document found, so the whole app
 * works on a phone that has none of the files locally. Works even for
 * uploads made by v0.1–v0.3 (no #indexbackup needed): metadata comes from
 * the document (name/size/mime/thumbnail) + caption ("date | folder | place"
 * + hashtags), falling back to the message date when the caption is absent.
 *
 * v0.4.2: merges ALL discovered "Prince Backup Vault" channels (a reinstall
 * bug in v0.4.1 created a second same-named channel; the old library lives
 * in the first one). Entries are deduped by name+size across channels, so
 * the same photo uploaded twice still shows once. Completing a sync sets
 * Prefs.cloudSyncDoneOnce, which unblocks uploads (see BackupWorker).
 */
object CloudSync {
    private const val TAG = "CloudSync"

    data class Progress(val running: Boolean = false, val found: Int = 0, val message: String? = null)

    val progress = MutableStateFlow(Progress())

    /**
     * Syncs every vault channel into the local index. A full pass (or the
     * first pass after login, or when several vault channels exist) pages
     * the whole history of each; later passes are incremental on the main
     * channel. Returns the number of cloud entries created/merged.
     */
    suspend fun sync(context: Context, full: Boolean = false): Int {
        // If another sync is already running (e.g. the UI started one and
        // BackupWorker asks too), WAIT for it instead of returning 0 —
        // returning early let uploads start against an empty index and
        // duplicate everything (v0.4.1, same-channel doubles).
        var waited = 0
        while (progress.value.running && waited < 600) {
            kotlinx.coroutines.delay(1_000)
            waited++
        }
        if (progress.value.running) {
            throw IllegalStateException("সিঙ্ক অনেকক্ষণ ধরে চলছে")
        }
        if (!full && Prefs(context).cloudSyncDoneOnce && waited > 0) {
            return 0
        }
        progress.value = Progress(
            running = true,
            message = "টেলিগ্রাম থেকে লাইব্রেরি আনা হচ্ছে…"
        )
        var merged = 0
        try {
            val prefs = Prefs(context)
            val dao = AppDb.get(context).mediaDao()
            // Discovery first (forced on full sync): finds the OLD vault
            // even if a newer empty same-named channel also exists.
            val vaults = TdManager.discoverVaults(context, force = full)
            val chatIds = if (vaults.isNotEmpty()) {
                vaults.map { it.chatId }
            } else {
                listOf(TdManager.ensureVault(context))
            }
            val mainChatId = chatIds.first()
            val fullPass = full || !prefs.cloudSyncDoneOnce ||
                chatIds.size > 1
            val uniqueKeys = HashSet<String>()
            var scanned = 0
            var newestSeen = prefs.cloudLastSyncedMessageId

            for (chatId in chatIds) {
                val stopAt = if (fullPass || chatId != mainChatId) {
                    0L
                } else {
                    prefs.cloudLastSyncedMessageId
                }
                val (enumerated, expected) = enumerateDocuments(
                    chatId, stopAt
                ) { msg, content, caption ->
                    if (chatId == mainChatId && msg.id > newestSeen) {
                        newestSeen = msg.id
                    }
                    if (caption.contains("#appupdate") ||
                        caption.contains("#indexbackup")
                    ) {
                        return@enumerateDocuments
                    }
                    val doc = content.document
                    val name = doc.fileName?.takeIf { it.isNotBlank() }
                        ?: return@enumerateDocuments
                    val size = if (doc.document.size > 0) {
                        doc.document.size
                    } else {
                        doc.document.expectedSize
                    }
                    // Same photo uploaded twice counts once in the total.
                    if (uniqueKeys.add("$name|$size")) scanned++
                    if (mergeMessage(
                            context, dao, chatId, msg, content, caption
                        )
                    ) {
                        merged++
                    }
                    if (scanned % 25 == 0) {
                        progress.value = Progress(
                            running = true, found = scanned,
                            message = "টেলিগ্রাম থেকে লাইব্রেরি আনা হচ্ছে… " +
                                "${bn(scanned)}টি ফাইল"
                        )
                    }
                }
                // Completeness gate (the v0.4.1 root cause): a fresh-login
                // history read returned a single message, the old code
                // stopped paging, claimed "মোট ১টি ফাইল", and stamped
                // cloudLastSyncedMessageId — so no later sync ever fetched
                // the rest, and uploads duplicated the whole library into
                // the same channel. Now an incomplete enumeration throws:
                // doneOnce/lastSynced are NOT stamped and uploads stay
                // blocked until a complete sync succeeds.
                if (stopAt == 0L && expected > 0 && enumerated < expected) {
                    throw IllegalStateException(
                        "লাইব্রেরি পুরোটা আনা যায়নি " +
                            "(${bn(enumerated)}/${bn(expected)}টি ডকুমেন্ট) — " +
                            "ইন্টারনেট চালু রেখে আবার সিঙ্ক করো"
                    )
                }
            }
            prefs.cloudLastSyncedMessageId = newestSeen
            prefs.cloudSyncDoneOnce = true
            val channelNote = if (chatIds.size > 1) {
                " (${bn(chatIds.size)}টি ভল্ট চ্যানেল থেকে)"
            } else {
                ""
            }
            progress.value = Progress(
                running = false, found = scanned,
                // Wording must not claim a total when incremental.
                message = when {
                    scanned == 0 && !fullPass -> "লাইব্রেরি আপ-টু-ডেট ✓"
                    fullPass ->
                        "টেলিগ্রাম থেকে মোট ${bn(scanned)}টি ফাইল " +
                            "পাওয়া গেছে ✓$channelNote"
                    else -> "নতুন ${bn(scanned)}টি ফাইল সিঙ্ক হয়েছে ✓"
                }
            )
            Log.i(
                TAG,
                "cloud sync done: chats=${chatIds.size} scanned=$scanned " +
                    "merged=$merged full=$fullPass"
            )
            return merged
        } catch (e: Exception) {
            Log.w(TAG, "cloud sync failed", e)
            progress.value = Progress(
                running = false, message = "সিঙ্ক হয়নি: ${e.message}"
            )
            throw e
        }
    }


    /**
     * Enumerates EVERY document message in a chat, newest first.
     *
     * Primary route: SearchChatMessages with the document filter — a
     * server-side search for channels, paged by nextFromMessageId, with a
     * totalCount to verify against. Fallback/fill route: GetChatHistory
     * paging that does NOT stop on a short page (TDLib chooses how many
     * messages to return; right after a fresh login it may return just
     * the last message while history loads — v0.4.1 treated that as the
     * whole channel). Short/empty progress is retried after OpenChat.
     *
     * Returns (documents enumerated, expected total or -1 if unknown).
     * [handler] is called once per document with id > [stopAt].
     */
    private suspend fun enumerateDocuments(
        chatId: Long,
        stopAt: Long,
        handler: suspend (
            TdApi.Message, TdApi.MessageDocument, String
        ) -> Unit
    ): Pair<Int, Int> {
        runCatching { TdManager.request(TdApi.OpenChat(chatId)) }
        val expected = runCatching {
            TdManager.request(
                TdApi.GetChatMessageCount(
                    chatId, null, TdApi.SearchMessagesFilterDocument(),
                    false
                )
            ).count
        }.getOrDefault(-1)
        val seen = HashSet<Long>()
        var enumerated = 0

        suspend fun offer(msg: TdApi.Message) {
            if (!seen.add(msg.id)) return
            val content = msg.content as? TdApi.MessageDocument ?: return
            enumerated++
            if (stopAt == 0L || msg.id > stopAt) {
                handler(msg, content, content.caption?.text ?: "")
            }
        }

        // Route 1: server-side document search.
        var searchTotal = -1
        runCatching {
            var from = 0L
            var guard = 0
            while (guard++ < 1000) {
                val found = TdManager.request(
                    TdApi.SearchChatMessages(
                        chatId, null, "", null, from, 0, 100,
                        TdApi.SearchMessagesFilterDocument()
                    )
                )
                if (searchTotal < 0) searchTotal = found.totalCount
                val messages = found.messages ?: emptyArray()
                if (messages.isEmpty()) break
                for (msg in messages) offer(msg)
                val next = found.nextFromMessageId
                if (next == 0L || next == from) break
                if (stopAt > 0 && messages.last().id <= stopAt) break
                from = next
            }
        }.onFailure { Log.w(TAG, "document search failed, using history", it) }

        val want = maxOf(expected, searchTotal)
        if (stopAt > 0 || want < 0 || enumerated >= want) {
            return enumerated to want
        }

        // Route 2: history paging fill. Never break on a short page;
        // break only on an empty page or repeated no-progress retries.
        var fromMessageId = 0L
        var noProgressRetries = 0
        var guard = 0
        while (guard++ < 1000 && enumerated < want) {
            val page = TdManager.request(
                TdApi.GetChatHistory(chatId, fromMessageId, 0, 100, false)
            )
            val messages = page.messages ?: emptyArray()
            if (messages.isEmpty()) {
                if (++noProgressRetries > 3) break
                kotlinx.coroutines.delay(2_000)
                runCatching { TdManager.request(TdApi.OpenChat(chatId)) }
                continue
            }
            val before = seen.size
            for (msg in messages) offer(msg)
            fromMessageId = messages.last().id
            if (seen.size == before) {
                if (++noProgressRetries > 3) break
                kotlinx.coroutines.delay(2_000)
            } else {
                noProgressRetries = 0
            }
        }
        Log.i(
            TAG,
            "enumerate chat=$chatId enumerated=$enumerated expected=$want"
        )
        return enumerated to want
    }

    private suspend fun mergeMessage(
        context: Context,
        dao: MediaDao,
        chatId: Long,
        msg: TdApi.Message,
        content: TdApi.MessageDocument,
        caption: String
    ): Boolean {
        val doc = content.document
        val name = doc.fileName?.takeIf { it.isNotBlank() } ?: return false
        val mime = doc.mimeType ?: "application/octet-stream"
        val size = if (doc.document.size > 0) doc.document.size else doc.document.expectedSize
        val type = when {
            mime.startsWith("image/") -> MediaType.IMAGE
            mime.startsWith("video/") -> MediaType.VIDEO
            mime.startsWith("audio/") -> MediaType.AUDIO
            caption.contains("#video") -> MediaType.VIDEO
            caption.contains("#audio") -> MediaType.AUDIO
            else -> MediaType.IMAGE
        }
        // Caption first line: "yyyy-MM-dd HH:mm | folder | place"
        val firstLine = caption.lineSequence().firstOrNull() ?: ""
        val parts = firstLine.split(" | ").map { it.trim() }
        val dateTaken = parts.getOrNull(0)?.let {
            runCatching {
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(it)?.time
            }.getOrNull()
        } ?: (msg.date.toLong() * 1000L)
        val folder = parts.getOrNull(1)?.takeIf { it.isNotBlank() && !it.startsWith("#") }
            ?: "টেলিগ্রাম ব্যাকআপ"
        val place = parts.getOrNull(2)?.takeIf { it.isNotBlank() && !it.startsWith("#") }
        val thumbFileId = doc.thumbnail?.file?.id ?: 0

        // Already known by (chat, message) → refresh thumbnail id if missing.
        dao.byChatMessage(chatId, msg.id)?.let { existing ->
            if (existing.thumbFileId == 0 && thumbFileId != 0) {
                dao.update(existing.copy(thumbFileId = thumbFileId))
            }
            return false
        }

        val sameFile = dao.byNameSizeAll(name, size)
        val local = sameFile.firstOrNull { !it.localDeleted }
        val cloudOnly = sameFile.firstOrNull { it.localDeleted }
        if (local != null) {
            if (local.messageId == 0L) {
                // Link the phone copy to this backup; drop any cloud-only
                // tile for the same file so it never shows twice.
                dao.update(
                    local.copy(
                        status = BackupStatus.DONE,
                        messageId = msg.id, chatId = chatId,
                        place = local.place ?: place,
                        error = null,
                        thumbFileId = if (local.thumbFileId == 0) {
                            thumbFileId
                        } else {
                            local.thumbFileId
                        }
                    )
                )
                if (cloudOnly != null && cloudOnly.id != local.id) {
                    dao.deleteById(cloudOnly.id)
                }
                return true
            }
            // Local copy already linked to a backup (maybe in the other
            // vault channel): this message is a duplicate copy, skip it.
            return false
        }
        if (cloudOnly != null) {
            // Already have a cloud tile for this file (other channel).
            return false
        }
        // Cloud-only entry: no local file, everything fetched from Telegram.
        // mediaStoreId is set to -rowId after insert: message ids repeat
        // across channels, so they cannot be the unique key.
        val inserted = MediaItem(
                mediaStoreId = Long.MIN_VALUE + msg.id,
                uri = "",
                name = name,
                mime = mime,
                type = type,
                folder = folder,
                relativePath = folder,
                size = size,
                dateTaken = dateTaken,
                dateModified = dateTaken,
                place = place,
                status = BackupStatus.DONE,
                messageId = msg.id,
                chatId = chatId,
                localDeleted = true,
                thumbFileId = thumbFileId
        )
        val newId = dao.insert(inserted)
        if (newId > 0) {
            dao.update(inserted.copy(id = newId, mediaStoreId = -newId))
        }
        return newId > 0
    }

    // ------------------------------------------------------ duplicates

    /** One extra copy of a file that exists more than once in the vault(s). */
    data class DuplicateCopy(
        val chatId: Long,
        val messageId: Long,
        val name: String,
        val size: Long,
        val date: Long
    )

    data class DuplicateReport(
        val groupCount: Int,
        val extras: List<DuplicateCopy>,
        val extraBytes: Long
    )

    /**
     * Scans every vault channel for duplicate documents (same name+size).
     * The oldest copy of each file is kept; the rest are reported as
     * extras. Nothing is deleted here — deletion needs the user's explicit
     * confirmation in Settings (see [deleteDuplicates]).
     */
    suspend fun findDuplicates(context: Context): DuplicateReport {
        val vaults = TdManager.discoverVaults(context, force = true)
        val chatIds = if (vaults.isNotEmpty()) {
            vaults.map { it.chatId }
        } else {
            listOf(TdManager.ensureVault(context))
        }
        val byKey = mutableMapOf<String, MutableList<DuplicateCopy>>()
        for (chatId in chatIds) {
            enumerateDocuments(chatId, 0L) { msg, content, caption ->
                if (caption.contains("#appupdate") ||
                    caption.contains("#indexbackup")
                ) {
                    return@enumerateDocuments
                }
                val doc = content.document
                val name = doc.fileName?.takeIf { it.isNotBlank() }
                    ?: return@enumerateDocuments
                val size = if (doc.document.size > 0) {
                    doc.document.size
                } else {
                    doc.document.expectedSize
                }
                byKey.getOrPut("$name|$size") { mutableListOf() } +=
                    DuplicateCopy(
                        chatId, msg.id, name, size,
                        msg.date.toLong() * 1000L
                    )
            }
        }
        val extras = mutableListOf<DuplicateCopy>()
        var groups = 0
        for ((_, copies) in byKey) {
            if (copies.size < 2) continue
            groups++
            // Keep the oldest copy, report the rest.
            extras += copies.sortedBy { it.date }.drop(1)
        }
        return DuplicateReport(
            groupCount = groups,
            extras = extras,
            extraBytes = extras.sumOf { it.size }
        )
    }

    /**
     * Deletes the extra copies from [findDuplicates] (confirmation-gated in
     * the UI, never automatic), repoints local index entries that referenced
     * a deleted copy at the kept copy, then re-syncs. Returns how many
     * messages were deleted.
     */
    suspend fun deleteDuplicates(
        context: Context,
        report: DuplicateReport
    ): Int {
        if (report.extras.isEmpty()) return 0
        val dao = AppDb.get(context).mediaDao()
        // Repoint index entries before deleting, using a fresh duplicate
        // scan to know which copy is kept for each extra.
        val fresh = findDuplicates(context)
        val extraKeys = fresh.extras
            .map { it.chatId to it.messageId }.toSet()
        val toDelete = report.extras
            .filter { (it.chatId to it.messageId) in extraKeys }
        for (extra in toDelete) {
            val entry = dao.byChatMessage(extra.chatId, extra.messageId)
                ?: continue
            // Another entry for the same file points at the kept copy.
            val kept = dao.byNameSizeAll(extra.name, extra.size)
                .firstOrNull {
                    it.id != entry.id && it.messageId != 0L &&
                        (it.chatId to it.messageId) !in extraKeys
                }
            if (kept != null) {
                if (entry.localDeleted) {
                    dao.deleteById(entry.id)
                } else {
                    dao.update(
                        entry.copy(
                            messageId = kept.messageId,
                            chatId = kept.chatId,
                            thumbFileId = kept.thumbFileId,
                            thumbPath = kept.thumbPath
                        )
                    )
                }
            }
            // If no kept entry exists locally, the full re-sync below
            // recreates the tile from the kept Telegram copy.
        }
        var deleted = 0
        for ((chatId, copies) in toDelete.groupBy { it.chatId }) {
            for (chunk in copies.chunked(100)) {
                TdManager.request(
                    TdApi.DeleteMessages(
                        chatId,
                        chunk.map { it.messageId }.toLongArray(),
                        true
                    )
                )
                deleted += chunk.size
            }
        }
        // Entries that pointed at deleted copies and had no kept twin are
        // now stale; a full sync rebuilds them from the kept copies. Drop
        // cloud-only stale tiles first so they do not linger as duplicates.
        for (extra in toDelete) {
            val entry = dao.byChatMessage(extra.chatId, extra.messageId)
            if (entry != null && entry.localDeleted) dao.deleteById(entry.id)
        }
        sync(context, full = true)
        Log.i(TAG, "duplicate cleanup deleted=$deleted")
        return deleted
    }

    /**
     * Downloads (once) and caches the Telegram thumbnail for a cloud item.
     * Returns the cached file, or null if the message has no thumbnail.
     */
    suspend fun thumbnail(context: Context, item: MediaItem): File? {
        item.thumbPath?.let { path ->
            val f = File(path)
            if (f.exists() && f.length() > 0) return f
        }
        if (item.thumbFileId == 0) return null
        return try {
            val file = TdManager.request(
                TdApi.DownloadFile(item.thumbFileId, 16, 0, 0, true)
            )
            val srcPath = file.local?.path?.takeIf { it.isNotBlank() } ?: return null
            val dir = File(context.cacheDir, "cloud_thumbs").apply { mkdirs() }
            val dest = File(dir, "thumb_${item.chatId}_${item.messageId}.jpg")
            File(srcPath).copyTo(dest, overwrite = true)
            AppDb.get(context).mediaDao().setThumbPath(item.id, dest.absolutePath)
            dest
        } catch (e: Exception) {
            Log.w(TAG, "thumbnail download failed for ${item.name}", e)
            null
        }
    }
}
