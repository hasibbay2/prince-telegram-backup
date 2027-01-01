package com.prince.tgbackup

import android.content.Context
import android.util.Base64
import java.security.SecureRandom

/**
 * App-private settings. api_id/api_hash: built into the APK at build
 * time (v0.5.0, for easy family/friend login) or entered by the user
 * on first run when no built-in credentials are present.
 */
class Prefs(context: Context) {
    private val sp = context.applicationContext
        .getSharedPreferences("settings", Context.MODE_PRIVATE)

    var apiId: Int
        get() = sp.getInt("api_id", 0).takeIf { it > 0 }
            ?: BuildConfig.TG_API_ID
        set(v) = sp.edit().putInt("api_id", v).apply()

    var apiHash: String
        get() = sp.getString("api_hash", "")?.takeIf { it.isNotBlank() }
            ?: BuildConfig.TG_API_HASH
        set(v) = sp.edit().putString("api_hash", v).apply()

    val isConfigured: Boolean get() = apiId > 0 && apiHash.isNotBlank()

    /** Random key encrypting the TDLib database, generated once and kept app-private. */
    fun tdlibDbKey(): ByteArray {
        val saved = sp.getString("tdlib_db_key", null)
        if (saved != null) return Base64.decode(saved, Base64.NO_WRAP)
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        sp.edit().putString("tdlib_db_key", Base64.encodeToString(key, Base64.NO_WRAP)).apply()
        return key
    }

    var vaultChatId: Long
        get() = sp.getLong("vault_chat_id", 0L)
        set(v) = sp.edit().putLong("vault_chat_id", v).apply()

    var vaultName: String
        get() = sp.getString("vault_name", "") ?: ""
        set(v) = sp.edit().putString("vault_name", v).apply()

    /**
     * ALL discovered "Prince Backup Vault" channels (v0.4.2). A reinstall
     * used to lose the stored chatId, the app then failed to find the old
     * channel and silently created a second same-named one. Now discovery
     * finds every vault channel, sync merges all of them, and uploads go
     * to the largest. Stored as strings (SharedPreferences has no Long set).
     */
    var vaultChatIds: Set<Long>
        get() = (sp.getStringSet("vault_chat_ids", emptySet()) ?: emptySet())
            .mapNotNull { it.toLongOrNull() }.toSet()
        set(v) = sp.edit()
            .putStringSet("vault_chat_ids", v.map { it.toString() }.toSet())
            .apply()

    /** Human-readable vault diagnostics for Settings (name, id suffix, counts). */
    var vaultDiag: String
        get() = sp.getString("vault_diag", "") ?: ""
        set(v) = sp.edit().putString("vault_diag", v).apply()

    /**
     * True once a full cloud sync has completed after login (v0.4.2).
     * Uploads are blocked until then, so a fresh install can never
     * re-upload files that are already in the vault.
     */
    var cloudSyncDoneOnce: Boolean
        get() = sp.getBoolean("cloud_sync_done_once", false)
        set(v) = sp.edit().putBoolean("cloud_sync_done_once", v).apply()

    var wifiOnly: Boolean
        get() = sp.getBoolean("wifi_only", true)
        set(v) = sp.edit().putBoolean("wifi_only", v).apply()

    var autoBackup: Boolean
        get() = sp.getBoolean("auto_backup", true)
        set(v) = sp.edit().putBoolean("auto_backup", v).apply()

    var selectedFolders: Set<String>
        get() = sp.getStringSet("selected_folders", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("selected_folders", v).apply()

    /**
     * Optional HTTPS address of a version.json for in-app updates, e.g.
     * https://example.com/version.json with content
     * {"versionCode":3,"versionName":"0.3","apkUrl":"https://.../app.apk"}
     * Empty = only check the Telegram vault channel.
     */
    var updateServerUrl: String
        get() = sp.getString("update_server_url", "") ?: ""
        set(v) = sp.edit().putString("update_server_url", v.trim()).apply()

    // ------------------------------------------------------ face engine
    /** Opt-in: face scanning only runs after the user turns it on. */
    var faceEnabled: Boolean
        get() = sp.getBoolean("face_enabled", false)
        set(v) = sp.edit().putBoolean("face_enabled", v).apply()

    var faceSkipScreenshots: Boolean
        get() = sp.getBoolean("face_skip_screenshots", true)
        set(v) = sp.edit().putBoolean("face_skip_screenshots", v).apply()

    /**
     * Scan-pipeline version. v0.4 (version 1) could mark photos "scanned"
     * even when detection failed (e.g. ML Kit module still downloading),
     * leaving zero faces. On upgrade to version 2 the worker clears those
     * wrongly-scanned rows so the photos are scanned again (self-heal).
     */
    var faceScanVersion: Int
        get() = sp.getInt("face_scan_version", 1)
        set(v) = sp.edit().putInt("face_scan_version", v).apply()

    // Last face-scan diagnostics, shown on the People screen so a failure
    // can be screenshotted instead of guessed at.
    var faceDiagAt: Long
        get() = sp.getLong("face_diag_at", 0L)
        set(v) = sp.edit().putLong("face_diag_at", v).apply()

    var faceDiagEligible: Int
        get() = sp.getInt("face_diag_eligible", 0)
        set(v) = sp.edit().putInt("face_diag_eligible", v).apply()

    var faceDiagAttempted: Int
        get() = sp.getInt("face_diag_attempted", 0)
        set(v) = sp.edit().putInt("face_diag_attempted", v).apply()

    var faceDiagErrors: Int
        get() = sp.getInt("face_diag_errors", 0)
        set(v) = sp.edit().putInt("face_diag_errors", v).apply()

    var faceDiagFaces: Int
        get() = sp.getInt("face_diag_faces", 0)
        set(v) = sp.edit().putInt("face_diag_faces", v).apply()

    var faceDiagFirstError: String
        get() = sp.getString("face_diag_first_error", "") ?: ""
        set(v) = sp.edit().putString("face_diag_first_error", v).apply()

    /** Photos skipped because the file itself could not be opened (v0.4.2). */
    var faceDiagSkipped: Int
        get() = sp.getInt("face_diag_skipped", 0)
        set(v) = sp.edit().putInt("face_diag_skipped", v).apply()

    /**
     * Cosine match threshold for grouping (v0.4.3, slider in People:
     * "মিলের মাত্রা"). Lower = more merging (same person reunites, but
     * different people may mix); higher = stricter. Default calibrated
     * offline on LFW with this model (see FaceEngine).
     */
    // v0.4.9: fixed at 50% by the user's choice; no slider any more.
    var faceThreshold: Float
        get() = FaceEngine.MATCH_THRESHOLD
        set(v) = sp.edit().putFloat("face_threshold", v).apply()

    /** Face-id pairs the user manually separated; never re-merge them. */
    var faceCannotLink: Set<String>
        get() = sp.getStringSet("face_cannot_link", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("face_cannot_link", v).apply()

    /** JSON name/hidden claims preserved across the v3 embedding heal. */
    var faceNameClaims: String
        get() = sp.getString("face_name_claims", "") ?: ""
        set(v) = sp.edit().putString("face_name_claims", v).apply()

    /** Merge-suggestion pairs the user dismissed ("idA:idB"). */
    var faceMergeDismissed: Set<String>
        get() = sp.getStringSet("face_merge_dismissed", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("face_merge_dismissed", v).apply()

    /** Set by the v3 heal; worker re-groups once the rescan completes. */
    var faceNeedsRegroup: Boolean
        get() = sp.getBoolean("face_needs_regroup", false)
        set(v) = sp.edit().putBoolean("face_needs_regroup", v).apply()

    // ------------------------------------------------------ index backup
    /**
     * User-set password encrypting the people/embedding section of the
     * index backup. Kept app-private like api_hash. Empty = index backup
     * contains no face data at all.
     */
    var backupPassword: String
        get() = sp.getString("backup_password", "") ?: ""
        set(v) = sp.edit().putString("backup_password", v).apply()

    var lastIndexBackupAt: Long
        get() = sp.getLong("last_index_backup_at", 0L)
        set(v) = sp.edit().putLong("last_index_backup_at", v).apply()

    /** Fresh-install restore offer shown/answered once. */
    var cloudLastSyncedMessageId: Long
        get() = sp.getLong("cloud_last_synced_message_id", 0L)
        set(v) = sp.edit().putLong("cloud_last_synced_message_id", v).apply()

    var indexRestoreOfferDone: Boolean
        get() = sp.getBoolean("index_restore_offer_done", false)
        set(v) = sp.edit().putBoolean("index_restore_offer_done", v).apply()

    var foldersInitialized: Boolean
        get() = sp.getBoolean("folders_initialized", false)
        set(v) = sp.edit().putBoolean("folders_initialized", v).apply()
}
