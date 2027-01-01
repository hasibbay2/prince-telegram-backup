package com.prince.tgbackup

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

/** Scans MediaStore (photos, videos, audio) into the Room index. */
object MediaScanner {
    private const val TAG = "MediaScanner"

    fun hasMediaPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            ).any {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        } else {
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    /**
     * Specifically the PHOTO permission (v0.4.2). hasMediaPermission() is
     * "any of images/video/audio", which let the face scan run with only
     * video/audio granted — then every photo open failed. Android 14
     * partial access (READ_MEDIA_VISUAL_USER_SELECTED) also counts.
     */
    fun hasImagePermission(context: Context): Boolean {
        fun granted(permission: String) =
            ContextCompat.checkSelfPermission(context, permission) ==
                PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT >= 34 ->
                granted(Manifest.permission.READ_MEDIA_IMAGES) ||
                    granted("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
            Build.VERSION.SDK_INT >= 33 ->
                granted(Manifest.permission.READ_MEDIA_IMAGES)
            else -> granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    suspend fun scan(context: Context): Int = withContext(Dispatchers.IO) {
        val dao = AppDb.get(context).mediaDao()
        val all = dao.all()
        val existing = all.associateBy { it.type to it.mediaStoreId }.toMutableMap()
        // Already backed-up files by (type, name, size): a restored copy or a
        // duplicate copy on the phone must not be queued for re-upload.
        val doneByKey = all.filter { it.status == BackupStatus.DONE }
            .groupBy { Triple(it.type, it.name, it.size) }
        var changed = 0
        val geocodeCache = mutableMapOf<String, String?>()

        changed += scanCollection(
            context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaType.IMAGE,
            existing, doneByKey, geocodeCache
        )
        changed += scanCollection(
            context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaType.VIDEO,
            existing, doneByKey, geocodeCache
        )
        changed += scanCollection(
            context, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, MediaType.AUDIO,
            existing, doneByKey, geocodeCache
        )
        Log.i(TAG, "scan done, changed=$changed")
        changed
    }

    /** Points an uploaded-but-locally-deleted entry at a copy that is back on the phone. */
    private suspend fun adoptRestored(
        dao: MediaDao,
        old: MediaItem,
        mediaId: Long,
        uri: Uri,
        folder: String,
        relativePath: String,
        dateModified: Long
    ) {
        dao.update(
            old.copy(
                mediaStoreId = mediaId,
                uri = uri.toString(),
                folder = folder,
                relativePath = relativePath,
                dateModified = dateModified,
                localDeleted = false,
                error = null
            )
        )
    }

    private suspend fun scanCollection(
        context: Context,
        collection: Uri,
        type: String,
        existing: MutableMap<Pair<String, Long>, MediaItem>,
        doneByKey: Map<Triple<String, String, Long>, List<MediaItem>>,
        geocodeCache: MutableMap<String, String?>
    ): Int {
        val dao = AppDb.get(context).mediaDao()
        val isAudio = type == MediaType.AUDIO
        val projection = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.MIME_TYPE
        )
        if (!isAudio) projection += MediaStore.MediaColumns.DATE_TAKEN
        else projection += MediaStore.MediaColumns.DATE_ADDED

        var changed = 0
        val cursor = try {
            context.contentResolver.query(collection, projection.toTypedArray(), null, null, null)
        } catch (e: SecurityException) {
            Log.w(TAG, "no permission for $type", e)
            null
        } ?: return 0

        cursor.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val modifiedCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val bucketCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            val pathCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            val mimeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val takenCol = c.getColumnIndex(
                if (isAudio) MediaStore.MediaColumns.DATE_ADDED
                else MediaStore.MediaColumns.DATE_TAKEN
            )

            while (c.moveToNext()) {
                val mediaId = c.getLong(idCol)
                val size = c.getLong(sizeCol)
                if (size <= 0) continue
                val name = c.getString(nameCol) ?: "file-$mediaId"
                val folder = c.getString(bucketCol) ?: "অজানা ফোল্ডার"
                val relativePath = c.getString(pathCol) ?: ""
                val dateModified = c.getLong(modifiedCol) * 1000
                val uri = ContentUris.withAppendedId(collection, mediaId)
                var old = existing[type to mediaId]

                if (old != null && old.localDeleted) {
                    if (old.size == size && old.name == name) {
                        // The phone copy is back (restored): adopt it, keep DONE.
                        adoptRestored(dao, old, mediaId, uri, folder, relativePath, dateModified)
                        existing[type to mediaId] = old.copy(localDeleted = false)
                        changed++
                        continue
                    }
                    // MediaStore reused this id for a different file. Free the
                    // id so the backup entry survives and the new file is new.
                    dao.update(old.copy(mediaStoreId = -old.id))
                    existing.remove(type to mediaId)
                    old = null
                }

                // Dedupe: same file (id + size + modified) already indexed.
                if (old != null && old.size == size && old.dateModified == dateModified) continue

                if (old == null) {
                    val doneMatch = doneByKey[Triple(type, name, size)]?.firstOrNull()
                    if (doneMatch != null) {
                        if (doneMatch.localDeleted) {
                            // Restored copy with a new MediaStore id: adopt it
                            // into the existing backup entry, do not re-upload.
                            adoptRestored(
                                dao, doneMatch, mediaId, uri, folder, relativePath, dateModified
                            )
                            existing[type to mediaId] = doneMatch.copy(localDeleted = false)
                            changed++
                        }
                        // Otherwise it is a duplicate copy of a file that is
                        // already backed up: skip it so it is not re-uploaded.
                        continue
                    }
                }

                var dateTaken = if (takenCol >= 0) c.getLong(takenCol) else 0L
                if (!isAudio && dateTaken in 1..9_999_999_999L) dateTaken *= 1000 // seconds -> ms guard
                if (isAudio) dateTaken *= 1000 // DATE_ADDED is seconds
                if (dateTaken <= 0) dateTaken = dateModified

                var place: String? = old?.place
                var lat: Double? = old?.latitude
                var lng: Double? = old?.longitude

                if (type == MediaType.IMAGE) {
                    val exif = readExif(context, uri)
                    if (exif != null) {
                        if (exif.dateTakenMs > 0) dateTaken = exif.dateTakenMs
                        if (exif.lat != null && exif.lng != null) {
                            lat = exif.lat
                            lng = exif.lng
                            place = placeName(context, exif.lat, exif.lng, geocodeCache) ?: place
                        }
                    }
                }

                // Same size as the backed-up copy: treat as the same file
                // (e.g. restored or touched), keep DONE instead of re-upload.
                val sameContent = old != null && old.size == size
                val keepDone = old?.status == BackupStatus.DONE && sameContent
                val item = MediaItem(
                    id = old?.id ?: 0,
                    mediaStoreId = mediaId,
                    uri = uri.toString(),
                    name = name,
                    mime = c.getString(mimeCol) ?: "",
                    type = type,
                    folder = folder,
                    relativePath = relativePath,
                    size = size,
                    dateTaken = dateTaken,
                    dateModified = dateModified,
                    place = place,
                    latitude = lat,
                    longitude = lng,
                    status = if (keepDone) BackupStatus.DONE else BackupStatus.PENDING,
                    messageId = if (sameContent) old?.messageId ?: 0 else 0,
                    chatId = if (sameContent) old?.chatId ?: 0 else 0,
                    error = if (keepDone) null else old?.error,
                    attempts = old?.attempts ?: 0,
                    localDeleted = false
                )
                if (old == null) dao.insert(item) else dao.update(item)
                existing[type to mediaId] = item
                changed++
            }
        }
        return changed
    }

    private data class ExifData(val dateTakenMs: Long, val lat: Double?, val lng: Double?)

    private fun readExif(context: Context, uri: Uri): ExifData? {
        return try {
            val canReadLocation = ContextCompat.checkSelfPermission(
                context, Manifest.permission.ACCESS_MEDIA_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val openUri = if (canReadLocation) {
                runCatching { MediaStore.setRequireOriginal(uri) }.getOrDefault(uri)
            } else uri
            context.contentResolver.openInputStream(openUri)?.use { stream ->
                val exif = ExifInterface(stream)
                val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                val ms = raw?.let {
                    runCatching {
                        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(it)?.time ?: 0L
                    }.getOrDefault(0L)
                } ?: 0L
                val latLng = exif.latLong
                ExifData(ms, latLng?.getOrNull(0), latLng?.getOrNull(1))
            }
        } catch (e: Exception) {
            Log.w(TAG, "EXIF read failed for $uri", e)
            null
        }
    }

    private fun placeName(
        context: Context,
        lat: Double,
        lng: Double,
        cache: MutableMap<String, String?>
    ): String? {
        val key = "%.2f,%.2f".format(Locale.US, lat, lng)
        if (cache.containsKey(key)) return cache[key]
        val name = try {
            if (!Geocoder.isPresent()) null
            else {
                @Suppress("DEPRECATION")
                val addresses = Geocoder(context, Locale.getDefault())
                    .getFromLocation(lat, lng, 1)
                val a = addresses?.firstOrNull()
                a?.locality ?: a?.subAdminArea ?: a?.adminArea
            }
        } catch (e: Exception) {
            Log.w(TAG, "geocode failed", e)
            null
        }
        cache[key] = name
        return name
    }
}
