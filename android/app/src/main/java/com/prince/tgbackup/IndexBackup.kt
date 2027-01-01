package com.prince.tgbackup

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Index backup (v0.4): the app's own index — which file is where in
 * Telegram, folder/date/place tags, folder selections, and people groups
 * — uploaded to the vault channel as a JSON document:
 *   #indexbackup version=1 date=2027-01-01 files=1234 people=yes
 *
 * Why: on a new phone, logging into Telegram gives the files back, but
 * without this index the app would not know which message is which photo,
 * and face groups/names would be lost. With it, the whole library —
 * uploaded section, filters, people — is restored.
 *
 * Privacy: face embeddings are biometric data. The people section is
 * encrypted with AES-256-GCM using a key derived (PBKDF2-HMAC-SHA256,
 * 120k iterations) from a password the user sets. Without a password,
 * the index backup contains NO people data at all. Without the password
 * on the new phone, files/index still restore, face groups do not.
 */
object IndexBackup {
    private const val TAG = "IndexBackup"
    const val FORMAT_VERSION = 1
    private const val PBKDF2_ITERATIONS = 120_000

    data class IndexInfo(
        val messageId: Long,
        val chatId: Long,
        val date: Long,
        val fileCount: Int,
        val hasPeople: Boolean
    )

    data class RestoreResult(
        val mediaRestored: Int,
        val mediaMatchedLocal: Int,
        val peopleRestored: Int,
        val facesRestored: Int,
        val peopleSkippedNoPassword: Boolean
    )

    private fun mediaKey(type: String, name: String, size: Long, dateTaken: Long) =
        "$type|$name|$size|$dateTaken"

    private fun mediaKey(item: MediaItem) =
        mediaKey(item.type, item.name, item.size, item.dateTaken)

    // ------------------------------------------------------------ backup

    suspend fun buildIndexJson(context: Context): JSONObject {
        val db = AppDb.get(context)
        val prefs = Prefs(context)
        val media = db.mediaDao().all()
        val root = JSONObject()
        root.put("version", FORMAT_VERSION)
        root.put("createdAt", System.currentTimeMillis())
        root.put("appVersion", BuildConfig.VERSION_NAME)
        root.put("selectedFolders", JSONArray(prefs.selectedFolders.toList()))

        val mediaArray = JSONArray()
        for (item in media) {
            val obj = JSONObject()
            obj.put("key", mediaKey(item))
            obj.put("name", item.name)
            obj.put("size", item.size)
            obj.put("type", item.type)
            obj.put("mime", item.mime)
            obj.put("folder", item.folder)
            obj.put("relativePath", item.relativePath)
            obj.put("dateTaken", item.dateTaken)
            obj.put("dateModified", item.dateModified)
            item.place?.let { obj.put("place", it) }
            item.latitude?.let { obj.put("latitude", it) }
            item.longitude?.let { obj.put("longitude", it) }
            obj.put("status", item.status)
            obj.put("messageId", item.messageId)
            obj.put("chatId", item.chatId)
            mediaArray.put(obj)
        }
        root.put("media", mediaArray)

        val password = prefs.backupPassword
        val persons = db.faceDao().allPersons()
        val faces = db.faceDao().allFaces()
        if (password.isNotBlank() && persons.isNotEmpty()) {
            val people = JSONObject()
            val mediaById = media.associateBy { it.id }
            val personsArray = JSONArray()
            for (person in persons) {
                val obj = JSONObject()
                obj.put("ref", person.id)
                person.name?.let { obj.put("name", it) }
                obj.put("hidden", person.hidden)
                obj.put("createdAt", person.createdAt)
                personsArray.put(obj)
            }
            people.put("persons", personsArray)
            val facesArray = JSONArray()
            for (face in faces) {
                val item = mediaById[face.mediaId] ?: continue
                val obj = JSONObject()
                obj.put("mediaKey", mediaKey(item))
                obj.put("messageId", item.messageId)
                face.personId?.let { obj.put("personRef", it) }
                obj.put("left", face.left.toDouble())
                obj.put("top", face.top.toDouble())
                obj.put("right", face.right.toDouble())
                obj.put("bottom", face.bottom.toDouble())
                obj.put("excluded", face.excluded)
                obj.put(
                    "embedding",
                    Base64.encodeToString(face.embedding, Base64.NO_WRAP)
                )
                facesArray.put(obj)
            }
            people.put("faces", facesArray)
            root.put("peopleEncrypted", encryptJson(people, password))
            root.put("peopleIncluded", true)
        } else {
            root.put("peopleIncluded", false)
        }
        return root
    }

    /** Uploads the index to the vault channel; keeps the two newest copies. */
    suspend fun backupNow(context: Context): String {
        val prefs = Prefs(context)
        val chatId = TdManager.ensureVault(context)
        val json = buildIndexJson(context)
        val fileCount = json.getJSONArray("media").length()
        val hasPeople = json.optBoolean("peopleIncluded", false)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val file = File(context.cacheDir, "prince-index-$stamp.json")
        file.writeText(json.toString())
        try {
            val caption = "#indexbackup version=$FORMAT_VERSION " +
                "date=${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())} " +
                "files=$fileCount people=${if (hasPeople) "yes" else "no"}"
            TdManager.sendDocument(chatId, file, caption)
        } finally {
            file.delete()
        }
        prefs.lastIndexBackupAt = System.currentTimeMillis()
        // Prune older index backups, keep the two newest as safety.
        runCatching {
            val found = findIndexBackups(chatId)
            found.drop(2).forEach { old ->
                runCatching { TdManager.deleteMessage(chatId, old.messageId) }
            }
        }
        return if (hasPeople) {
            "ইনডেক্স ব্যাকআপ হয়ে গেছে (${fileCount}টি ফাইলের হিসাব + মানুষের গ্রুপ, পাসওয়ার্ডে এনক্রিপ্ট করা)"
        } else if (prefs.backupPassword.isBlank()) {
            "ইনডেক্স ব্যাকআপ হয়ে গেছে (${fileCount}টি ফাইলের হিসাব)। " +
                "ব্যাকআপ পাসওয়ার্ড দেওয়া নেই বলে মানুষের গ্রুপ এতে নেই।"
        } else {
            "ইনডেক্স ব্যাকআপ হয়ে গেছে (${fileCount}টি ফাইলের হিসাব)"
        }
    }

    // ------------------------------------------------------------ restore

    suspend fun findIndexBackups(chatId: Long): List<IndexInfo> {
        val found = TdManager.request(
            TdApi.SearchChatMessages(
                chatId, null, "#indexbackup", null, 0, 0, 20,
                TdApi.SearchMessagesFilterDocument()
            )
        )
        return found.messages.mapNotNull { message ->
            val content = message.content as? TdApi.MessageDocument
                ?: return@mapNotNull null
            val caption = content.caption?.text ?: return@mapNotNull null
            if (!caption.contains("#indexbackup")) return@mapNotNull null
            val version = Regex("version\\s*=\\s*(\\d+)")
                .find(caption)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            if (version > FORMAT_VERSION) return@mapNotNull null
            IndexInfo(
                messageId = message.id,
                chatId = chatId,
                date = message.date.toLong() * 1000,
                fileCount = Regex("files\\s*=\\s*(\\d+)")
                    .find(caption)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                hasPeople = caption.contains("people=yes")
            )
        }.sortedByDescending { it.date }
    }

    suspend fun latestIndexInfo(context: Context): IndexInfo? {
        // Search EVERY vault channel (v0.4.2): the index backup may live
        // in the old channel while uploads went to a newer same-named one.
        val vaults = TdManager.discoverVaults(context)
        val chatIds = if (vaults.isNotEmpty()) {
            vaults.map { it.chatId }
        } else {
            listOf(TdManager.ensureVault(context))
        }
        return chatIds.flatMap { chatId ->
            runCatching { findIndexBackups(chatId) }.getOrDefault(emptyList())
        }.maxByOrNull { it.date }
    }

    /**
     * Downloads the latest index and rebuilds the local database from it.
     * Existing local entries are matched (by messageId, then by
     * type+name+size+date) and never duplicated. People are restored only
     * when the password decrypts them; if local people already exist the
     * caller must confirm replacement first ([replacePeople]).
     */
    suspend fun restoreLatest(
        context: Context,
        password: String?,
        replacePeople: Boolean
    ): RestoreResult {
        val info = latestIndexInfo(context)
            ?: throw IllegalStateException("টেলিগ্রামে কোনো ইনডেক্স ব্যাকআপ পাওয়া যায়নি")
        val chatId = info.chatId
        val file = TdManager.downloadMessageFile(chatId, info.messageId)
        val root = try {
            JSONObject(file.readText())
        } catch (e: Exception) {
            throw IllegalStateException("ইনডেক্স ফাইলটা পড়া যাচ্ছে না, হয়তো নষ্ট হয়ে গেছে")
        }
        val version = root.optInt("version", 0)
        if (version > FORMAT_VERSION) {
            throw IllegalStateException(
                "এই ইনডেক্স নতুন ভার্সনের অ্যাপ দিয়ে তৈরি — আগে অ্যাপ আপডেট করো"
            )
        }

        val db = AppDb.get(context)
        val mediaDao = db.mediaDao()
        val faceDao = db.faceDao()
        val prefs = Prefs(context)

        // Folder selections (only if this phone has none yet).
        if (prefs.selectedFolders.isEmpty()) {
            val folders = root.optJSONArray("selectedFolders")
            if (folders != null) {
                prefs.selectedFolders = (0 until folders.length())
                    .map { folders.getString(it) }.toSet()
                prefs.foldersInitialized = true
            }
        }

        val existing = mediaDao.all()
        val byMessage = existing.filter { it.messageId != 0L }
            .associateBy { it.chatId to it.messageId }.toMutableMap()
        val byKey = existing.associateBy { mediaKey(it) }.toMutableMap()
        val restoredByKey = mutableMapOf<String, MediaItem>()
        var restored = 0
        var matchedLocal = 0

        val mediaArray = root.optJSONArray("media") ?: JSONArray()
        for (i in 0 until mediaArray.length()) {
            val obj = mediaArray.getJSONObject(i)
            val status = obj.optString("status", BackupStatus.PENDING)
            val messageId = obj.optLong("messageId", 0)
            // Only backed-up files can be restored from Telegram.
            if (status != BackupStatus.DONE || messageId == 0L) continue
            val key = obj.optString("key").ifBlank {
                mediaKey(
                    obj.optString("type"), obj.optString("name"),
                    obj.optLong("size"), obj.optLong("dateTaken")
                )
            }
            val local = byMessage[
                obj.optLong("chatId", chatId) to messageId
            ] ?: byKey[key]
            if (local != null) {
                if (!local.localDeleted) matchedLocal++
                val updated = local.copy(
                    status = BackupStatus.DONE,
                    messageId = messageId,
                    chatId = obj.optLong("chatId", chatId),
                    place = local.place ?: obj.optString("place").ifBlank { null },
                    error = null
                )
                mediaDao.update(updated)
                restoredByKey[key] = updated
                byMessage[updated.chatId to messageId] = updated
                byKey[key] = updated
                continue
            }
            val inserted = MediaItem(
                mediaStoreId = -(System.nanoTime() % 1_000_000_000L) - i,
                uri = "",
                name = obj.optString("name"),
                mime = obj.optString("mime", "application/octet-stream"),
                type = obj.optString("type", MediaType.IMAGE),
                folder = obj.optString("folder"),
                relativePath = obj.optString("relativePath"),
                size = obj.optLong("size"),
                dateTaken = obj.optLong("dateTaken"),
                dateModified = obj.optLong("dateModified"),
                place = obj.optString("place").ifBlank { null },
                latitude = if (obj.has("latitude")) obj.optDouble("latitude") else null,
                longitude = if (obj.has("longitude")) obj.optDouble("longitude") else null,
                status = BackupStatus.DONE,
                messageId = messageId,
                chatId = obj.optLong("chatId", chatId),
                localDeleted = true
            )
            val newId = mediaDao.insert(inserted)
            if (newId > 0) {
                val saved = inserted.copy(id = newId, mediaStoreId = -newId)
                mediaDao.update(saved)
                restoredByKey[key] = saved
                byMessage[saved.chatId to messageId] = saved
                byKey[key] = saved
                restored++
            }
        }

        // People (encrypted section).
        var peopleRestored = 0
        var facesRestored = 0
        var peopleSkipped = false
        val encrypted = root.optJSONObject("peopleEncrypted")
        if (encrypted != null) {
            if (password.isNullOrBlank()) {
                peopleSkipped = true
            } else {
                val people = decryptJson(encrypted, password)
                    ?: throw IllegalStateException(
                        "পাসওয়ার্ড মিলছে না — মানুষের গ্রুপ ফেরানো যায়নি। " +
                            "ফাইলের হিসাব ঠিকই ফিরে এসেছে।"
                    )
                val localPersons = faceDao.allPersons()
                if (localPersons.isNotEmpty() && !replacePeople) {
                    peopleSkipped = true
                } else {
                    if (replacePeople) {
                        faceDao.deleteAllFaces()
                        faceDao.deleteAllPersons()
                    }
                    val refToNewId = mutableMapOf<Long, Long>()
                    val personsArray = people.optJSONArray("persons") ?: JSONArray()
                    for (i in 0 until personsArray.length()) {
                        val obj = personsArray.getJSONObject(i)
                        val newId = faceDao.insertPerson(
                            Person(
                                name = obj.optString("name").ifBlank { null },
                                hidden = obj.optBoolean("hidden", false),
                                createdAt = obj.optLong("createdAt", 0)
                            )
                        )
                        refToNewId[obj.optLong("ref")] = newId
                        peopleRestored++
                    }
                    val allMedia = mediaDao.all()
                    val mediaByKey = allMedia.associateBy { mediaKey(it) }
                    val mediaByMessage = allMedia.filter { it.messageId != 0L }
                        .associateBy { it.messageId }
                    val firstFaceOfPerson = mutableMapOf<Long, Long>()
                    val facesArray = people.optJSONArray("faces") ?: JSONArray()
                    for (i in 0 until facesArray.length()) {
                        val obj = facesArray.getJSONObject(i)
                        val item = mediaByKey[obj.optString("mediaKey")]
                            ?: mediaByMessage[obj.optLong("messageId")]
                            ?: restoredByKey[obj.optString("mediaKey")]
                            ?: continue
                        val personId = if (obj.has("personRef")) {
                            refToNewId[obj.optLong("personRef")]
                        } else null
                        val embedding = runCatching {
                            Base64.decode(obj.optString("embedding"), Base64.NO_WRAP)
                        }.getOrNull() ?: continue
                        if (embedding.size != FaceEngine.EMBEDDING_DIM * 4) continue
                        val faceId = faceDao.insertFace(
                            Face(
                                mediaId = item.id,
                                personId = personId,
                                left = obj.optDouble("left", 0.0).toFloat(),
                                top = obj.optDouble("top", 0.0).toFloat(),
                                right = obj.optDouble("right", 1.0).toFloat(),
                                bottom = obj.optDouble("bottom", 1.0).toFloat(),
                                embedding = embedding,
                                excluded = obj.optBoolean("excluded", false)
                            )
                        )
                        if (personId != null && personId !in firstFaceOfPerson) {
                            firstFaceOfPerson[personId] = faceId
                        }
                        facesRestored++
                    }
                    for ((personId, faceId) in firstFaceOfPerson) {
                        faceDao.allPersons().firstOrNull { it.id == personId }
                            ?.let { faceDao.updatePerson(it.copy(coverFaceId = faceId)) }
                    }
                    if (peopleRestored > 0) prefs.faceEnabled = true
                }
            }
        }

        Log.i(
            TAG,
            "restore done: media=$restored matched=$matchedLocal " +
                "people=$peopleRestored faces=$facesRestored skipped=$peopleSkipped"
        )
        return RestoreResult(
            mediaRestored = restored,
            mediaMatchedLocal = matchedLocal,
            peopleRestored = peopleRestored,
            facesRestored = facesRestored,
            peopleSkippedNoPassword = peopleSkipped
        )
    }

    // ------------------------------------------------------------ crypto

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
        return SecretKeySpec(key, "AES")
    }

    private fun encryptJson(json: JSONObject, password: String): JSONObject {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE, deriveKey(password, salt),
            GCMParameterSpec(128, iv)
        )
        val data = cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        return JSONObject()
            .put("kdf", "PBKDF2-HMAC-SHA256")
            .put("iterations", PBKDF2_ITERATIONS)
            .put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(data, Base64.NO_WRAP))
    }

    private fun decryptJson(obj: JSONObject, password: String): JSONObject? =
        runCatching {
            val salt = Base64.decode(obj.getString("salt"), Base64.NO_WRAP)
            val iv = Base64.decode(obj.getString("iv"), Base64.NO_WRAP)
            val data = Base64.decode(obj.getString("data"), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, deriveKey(password, salt),
                GCMParameterSpec(128, iv)
            )
            JSONObject(String(cipher.doFinal(data), Charsets.UTF_8))
        }.getOrNull()
}

// ------------------------------------------------------------------ worker

object IndexBackupScheduler {
    private const val UNIQUE = "index-backup"
    private const val UNIQUE_PERIODIC = "index-backup-periodic"

    fun enqueueNow(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<IndexBackupWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE, ExistingWorkPolicy.KEEP, request
        )
    }

    /** Daily index backup so a new phone can always rebuild the library. */
    fun schedulePeriodic(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<IndexBackupWorker>(1, TimeUnit.DAYS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request
        )
    }
}

class IndexBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val prefs = Prefs(context)
        if (!prefs.isConfigured) return Result.success()
        if (TdManager.authState.value !is AuthState.Ready) return Result.success()
        return try {
            IndexBackup.backupNow(context)
            Result.success()
        } catch (e: Exception) {
            Log.w("IndexBackupWorker", "index backup failed", e)
            Result.retry()
        }
    }
}
