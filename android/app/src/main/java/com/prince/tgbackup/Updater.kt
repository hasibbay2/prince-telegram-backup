package com.prince.tgbackup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import org.drinkless.tdlib.TdApi
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val fileId: Int = 0,
    val fileName: String = "",
    /** Set when the update comes from the HTTPS version.json source. */
    val apkUrl: String? = null,
    val notes: String? = null
)

/**
 * In-app updater. A new version is published by sending the APK as a document
 * to the "Prince Backup Vault" channel with a caption like:
 *   #appupdate versionCode=2 versionName=0.2
 * The app finds it, downloads it through TDLib and opens the system installer.
 * Android still asks the user to tap "Install" once — silent install is not
 * allowed for normal apps — but the update installs over the old version,
 * keeping data and the Telegram login.
 *
 * Second source (v0.2): an HTTPS version.json whose address the user pastes
 * once in Settings, e.g. hosted on GitHub Releases:
 *   {"versionCode":3,"versionName":"0.3",
 *    "apkUrl":"https://github.com/.../Prince_Telegram_Backup_v0.3.apk",
 *    "notes":"কী নতুন"}
 * Both sources are checked; the newest versionCode wins.
 */
object Updater {
    private const val TAG = "Updater"

    suspend fun checkForUpdate(context: Context): UpdateInfo? {
        val chatId = TdManager.ensureVault(context)
        val found = TdManager.request(
            TdApi.SearchChatMessages(
                chatId, null, "#appupdate", null, 0, 0, 20,
                TdApi.SearchMessagesFilterDocument()
            )
        )
        var best: UpdateInfo? = null
        for (message in found.messages) {
            val content = message.content as? TdApi.MessageDocument ?: continue
            val caption = content.caption?.text ?: continue
            if (!caption.contains("#appupdate")) continue
            val fileName = content.document.fileName ?: continue
            if (!fileName.endsWith(".apk", ignoreCase = true)) continue
            val versionCode = Regex("versionCode\\s*=\\s*(\\d+)")
                .find(caption)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val versionName = Regex("versionName\\s*=\\s*([\\w.\\-]+)")
                .find(caption)?.groupValues?.get(1) ?: versionCode.toString()
            if (versionCode > BuildConfig.VERSION_CODE &&
                (best == null || versionCode > best.versionCode)
            ) {
                best = UpdateInfo(versionCode, versionName, content.document.document.id, fileName)
            }
        }
        Log.i(TAG, "update check: current=${BuildConfig.VERSION_CODE}, found=$best")
        return best
    }

    /** Checks the HTTPS version.json source, if one is configured. */
    suspend fun checkHttpsUpdate(context: Context): UpdateInfo? {
        val url = Prefs(context).updateServerUrl
        if (url.isBlank()) return null
        val json = withContextIo {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "PrinceBackup/${BuildConfig.VERSION_NAME}")
            }
            try {
                if (conn.responseCode !in 200..299) {
                    throw IllegalStateException("সার্ভার উত্তর দিল ${conn.responseCode}")
                }
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
        val obj = JSONObject(json)
        val versionCode = obj.optInt("versionCode", 0)
        val apkUrl = obj.optString("apkUrl").takeIf { it.isNotBlank() } ?: return null
        if (versionCode <= BuildConfig.VERSION_CODE) return null
        return UpdateInfo(
            versionCode = versionCode,
            versionName = obj.optString("versionName").ifBlank { versionCode.toString() },
            apkUrl = apkUrl,
            notes = obj.optString("notes").takeIf { it.isNotBlank() }
        )
    }

    private suspend fun <T> withContextIo(block: () -> T): T =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { block() }

    /**
     * Downloads the update APK and launches the installer.
     * Returns a Bengali status message for the UI.
     */
    suspend fun downloadAndInstall(context: Context, update: UpdateInfo): String {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, "update-${update.versionCode}.apk")
        if (update.apkUrl != null) {
            // HTTPS source: plain download, no extra dependencies.
            withContextIo {
                val conn = (URL(update.apkUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "PrinceBackup/${BuildConfig.VERSION_NAME}")
                }
                try {
                    if (conn.responseCode !in 200..299) {
                        throw IllegalStateException("ডাউনলোড ব্যর্থ (সার্ভার ${conn.responseCode})")
                    }
                    conn.inputStream.use { input ->
                        apk.outputStream().use { output -> input.copyTo(output, 256 * 1024) }
                    }
                } finally {
                    conn.disconnect()
                }
            }
            if (!apk.exists() || apk.length() < 100_000) {
                return "আপডেট ডাউনলোড ঠিকমতো হয়নি, আবার চেষ্টা করো"
            }
        } else {
            val file = TdManager.request(
                TdApi.DownloadFile(update.fileId, 32, 0, 0, true)
            )
            val localPath = file.local?.path
            if (localPath.isNullOrBlank() || file.local?.isDownloadingCompleted != true) {
                return "আপডেট ডাউনলোড শেষ হয়নি, আবার চেষ্টা করো"
            }
            File(localPath).inputStream().use { input ->
                apk.outputStream().use { output -> input.copyTo(output) }
            }
        }

        if (!context.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settingsIntent)
            return "আগে এই অ্যাপকে আপডেট ইনস্টল করার অনুমতি দাও, তারপর আবার আপডেট চেক করো"
        }

        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", apk
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return "ইনস্টলার খুলেছে — \"Install\" চাপলেই আপডেট হয়ে যাবে, ডেটা আর লগইন থাকবে"
    }
}
