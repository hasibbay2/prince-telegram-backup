package com.prince.tgbackup

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

object MediaType {
    const val IMAGE = "IMAGE"
    const val VIDEO = "VIDEO"
    const val AUDIO = "AUDIO"
}

object BackupStatus {
    const val PENDING = "PENDING"
    const val UPLOADING = "UPLOADING"
    const val DONE = "DONE"
    const val FAILED = "FAILED"
}

@Entity(
    tableName = "media",
    indices = [Index(value = ["type", "mediaStoreId"], unique = true)]
)
data class MediaItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mediaStoreId: Long,
    val uri: String,
    val name: String,
    val mime: String,
    val type: String,
    val folder: String,
    val relativePath: String,
    val size: Long,
    val dateTaken: Long,
    val dateModified: Long,
    val place: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val status: String = BackupStatus.PENDING,
    val messageId: Long = 0,
    val chatId: Long = 0,
    val error: String? = null,
    val attempts: Int = 0,
    // True when the phone copy was deleted but the Telegram backup remains.
    // Such items stay in "আপলোড হয়েছে" and can be restored.
    // mediaStoreId is then set to -id so a reused MediaStore id cannot
    // collide with this entry.
    val localDeleted: Boolean = false,
    // Telegram document thumbnail (cloud-only items): file id + cached path.
    val thumbFileId: Int = 0,
    val thumbPath: String? = null
)

data class FolderStat(val folder: String, val count: Int, val totalSize: Long)
data class StatusStat(val status: String, val count: Int)

@Dao
interface MediaDao {
    @Query("SELECT * FROM media ORDER BY dateTaken DESC")
    fun observeAll(): Flow<List<MediaItem>>

    @Query("SELECT * FROM media")
    suspend fun all(): List<MediaItem>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(item: MediaItem): Long

    @Update
    suspend fun update(item: MediaItem)

    @Query(
        "SELECT * FROM media WHERE status IN ('PENDING','FAILED') AND localDeleted = 0 " +
            "AND folder IN (:folders) ORDER BY dateTaken ASC LIMIT :limit"
    )
    suspend fun pendingInFolders(folders: List<String>, limit: Int): List<MediaItem>

    @Query(
        "SELECT folder AS folder, COUNT(*) AS count, SUM(size) AS totalSize " +
            "FROM media WHERE localDeleted = 0 GROUP BY folder ORDER BY count DESC"
    )
    fun observeFolders(): Flow<List<FolderStat>>

    @Query("SELECT status AS status, COUNT(*) AS count FROM media GROUP BY status")
    fun observeStatusCounts(): Flow<List<StatusStat>>

    @Query("UPDATE media SET status='PENDING' WHERE status='UPLOADING'")
    suspend fun resetStuckUploading()

    @Query("UPDATE media SET status='PENDING', error=NULL WHERE id=:id")
    suspend fun resetToPending(id: Long)

    @Query("UPDATE media SET status='PENDING', error=NULL WHERE status='FAILED'")
    suspend fun resetAllFailed()

    @Query("SELECT * FROM media WHERE type=:type AND mediaStoreId=:mediaStoreId LIMIT 1")
    suspend fun findByTypeAndMediaId(type: String, mediaStoreId: Long): MediaItem?

    @Query("DELETE FROM media WHERE id=:id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM media WHERE id IN (:ids) ORDER BY dateTaken ASC")
    suspend fun byIds(ids: List<Long>): List<MediaItem>

    @Query("SELECT * FROM media WHERE messageId=:messageId AND messageId != 0 LIMIT 1")
    suspend fun byMessageId(messageId: Long): MediaItem?

    // Message ids are only unique inside one chat — with several vault
    // channels the lookup must be scoped by chatId (v0.4.2).
    @Query(
        "SELECT * FROM media WHERE chatId=:chatId AND messageId=:messageId " +
            "AND messageId != 0 LIMIT 1"
    )
    suspend fun byChatMessage(chatId: Long, messageId: Long): MediaItem?

    @Query("SELECT * FROM media WHERE name=:name AND size=:size ORDER BY localDeleted ASC LIMIT 1")
    suspend fun byNameSize(name: String, size: Long): MediaItem?

    @Query("SELECT * FROM media WHERE name=:name AND size=:size ORDER BY localDeleted ASC")
    suspend fun byNameSizeAll(name: String, size: Long): List<MediaItem>

    @Query("UPDATE media SET thumbPath=:path WHERE id=:id")
    suspend fun setThumbPath(id: Long, path: String)
}

@Database(entities = [MediaItem::class, Person::class, Face::class, FaceScanned::class], version = 3, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
    abstract fun faceDao(): FaceDao

    companion object {
        // v0.1 -> v0.2: only adds the localDeleted flag. The index, login and
        // settings must survive the update, so this migration is explicit
        // and non-destructive (never fallbackToDestructiveMigration).
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE media ADD COLUMN localDeleted INTEGER NOT NULL DEFAULT 0"
                )
            }
        }


        // v0.3 -> v0.4: face engine tables (people, faces, scan progress).
        // Face data lives only on this phone; it is never uploaded as-is
        // (index backup encrypts it with the user's backup password).
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE media ADD COLUMN thumbFileId INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE media ADD COLUMN thumbPath TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `persons` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT, `coverFaceId` INTEGER NOT NULL DEFAULT 0, " +
                        "`hidden` INTEGER NOT NULL DEFAULT 0, " +
                        "`createdAt` INTEGER NOT NULL DEFAULT 0)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `faces` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`mediaId` INTEGER NOT NULL, `personId` INTEGER, " +
                        "`left` REAL NOT NULL, `top` REAL NOT NULL, " +
                        "`right` REAL NOT NULL, `bottom` REAL NOT NULL, " +
                        "`embedding` BLOB NOT NULL, " +
                        "`excluded` INTEGER NOT NULL DEFAULT 0)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_faces_mediaId` ON `faces` (`mediaId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_faces_personId` ON `faces` (`personId`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `face_scanned` (" +
                        "`mediaId` INTEGER NOT NULL, `dateModified` INTEGER NOT NULL, " +
                        "`faceCount` INTEGER NOT NULL, `scannedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`mediaId`))"
                )
            }
        }

        @Volatile private var instance: AppDb? = null
        fun get(context: Context): AppDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, AppDb::class.java, "backup-index.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { instance = it }
        }
    }
}

// ------------------------------------------------------------------ faces

/** A person group found by the on-device face engine. Name is user-given. */
@Entity(tableName = "persons")
data class Person(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String? = null,
    val coverFaceId: Long = 0,
    val hidden: Boolean = false,
    val createdAt: Long = 0
)

/**
 * One detected face in one photo. Bounding box is normalized (0..1) to the
 * upright image. [embedding] is 256 L2-normalized floats (little-endian).
 * Biometric data: stays on the phone, never uploaded unencrypted.
 */
@Entity(
    tableName = "faces",
    indices = [Index(value = ["mediaId"]), Index(value = ["personId"])]
)
data class Face(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mediaId: Long,
    val personId: Long? = null,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val embedding: ByteArray,
    /** User removed this face from its group; never auto-assign again. */
    val excluded: Boolean = false
) {
    override fun equals(other: Any?): Boolean =
        other is Face && id == other.id && mediaId == other.mediaId &&
            personId == other.personId && embedding.contentEquals(other.embedding)

    override fun hashCode(): Int = (id * 31 + mediaId).hashCode()
}

/** Which photos the face engine has already processed (incremental scan). */
@Entity(tableName = "face_scanned")
data class FaceScanned(
    @PrimaryKey val mediaId: Long,
    val dateModified: Long,
    val faceCount: Int,
    val scannedAt: Long
)

data class PersonStat(
    val personId: Long,
    val faceCount: Int,
    val photoCount: Int
)

@Dao
interface FaceDao {
    @Query("SELECT * FROM persons ORDER BY hidden ASC, id ASC")
    fun observePersons(): Flow<List<Person>>

    @Query("SELECT * FROM persons")
    suspend fun allPersons(): List<Person>

    @Query("SELECT * FROM faces")
    fun observeFaces(): Flow<List<Face>>

    @Query("SELECT * FROM faces")
    suspend fun allFaces(): List<Face>

    @Query("SELECT * FROM faces WHERE mediaId = :mediaId")
    suspend fun facesForMedia(mediaId: Long): List<Face>

    @Query("SELECT * FROM faces WHERE personId = :personId")
    suspend fun facesForPerson(personId: Long): List<Face>

    @Query(
        "SELECT personId AS personId, COUNT(*) AS faceCount, " +
            "COUNT(DISTINCT mediaId) AS photoCount FROM faces " +
            "WHERE personId IS NOT NULL GROUP BY personId"
    )
    fun observePersonStats(): Flow<List<PersonStat>>

    @Query("SELECT DISTINCT mediaId FROM faces WHERE personId = :personId")
    fun observeMediaIdsForPerson(personId: Long): Flow<List<Long>>

    @Insert
    suspend fun insertPerson(person: Person): Long

    @Update
    suspend fun updatePerson(person: Person)

    @Query("DELETE FROM persons WHERE id = :id")
    suspend fun deletePerson(id: Long)

    @Insert
    suspend fun insertFace(face: Face): Long

    @Update
    suspend fun updateFace(face: Face)

    @Query("UPDATE faces SET personId = :toId WHERE personId = :fromId")
    suspend fun moveFaces(fromId: Long, toId: Long)

    @Query("UPDATE faces SET personId = NULL, excluded = 1 WHERE id = :faceId")
    suspend fun excludeFace(faceId: Long)

    @Query("DELETE FROM faces WHERE mediaId = :mediaId")
    suspend fun deleteFacesForMedia(mediaId: Long)

    @Query("SELECT * FROM face_scanned")
    suspend fun allScanned(): List<FaceScanned>

    // faceCount = -1 marks a photo skipped because the file could not be
    // opened (v0.4.2); it is not counted as scanned.
    @Query("SELECT COUNT(*) FROM face_scanned WHERE faceCount >= 0")
    fun observeScannedCount(): Flow<Int>

    @Query("DELETE FROM face_scanned WHERE faceCount < 0")
    suspend fun deleteSkippedScanned(): Int

    /**
     * Self-heal for v0.4: photos marked scanned with zero faces may never
     * have been detected at all (ML Kit module not downloaded yet, errors
     * swallowed). Clearing them makes the next scan retry those photos.
     * Photos that did produce faces keep their scanned mark.
     */
    @Query("DELETE FROM face_scanned WHERE faceCount = 0")
    suspend fun deleteScannedWithNoFaces(): Int

    /**
     * v0.4.3 heal: embeddings computed with mirrored alignment are
     * garbage, so photos that produced faces must be re-embedded.
     * Zero-face photos were detected correctly and keep their mark —
     * this is NOT a full rescan of the library.
     */
    @Query("DELETE FROM face_scanned WHERE faceCount > 0")
    suspend fun deleteScannedWithFaces(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertScanned(scanned: FaceScanned)

    @Query("DELETE FROM faces")
    suspend fun deleteAllFaces()

    @Query("DELETE FROM persons")
    suspend fun deleteAllPersons()

    @Query("DELETE FROM face_scanned")
    suspend fun deleteAllScanned()
}
