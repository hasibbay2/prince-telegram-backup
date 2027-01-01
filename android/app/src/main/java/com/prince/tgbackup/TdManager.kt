package com.prince.tgbackup

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class TdException(val code: Int, message: String) : Exception(message)

sealed interface AuthState {
    data object NotConfigured : AuthState
    data object Starting : AuthState
    data object WaitPhone : AuthState
    data class WaitCode(val phone: String) : AuthState
    data class WaitPassword(val hint: String) : AuthState
    data object Ready : AuthState
    data object Closed : AuthState
    data class Error(val message: String) : AuthState
}

/**
 * Single TDLib client for the user's own Telegram account.
 * Files are sent as documents, so originals are kept (up to 2 GB per file,
 * 4 GB with Premium).
 */
object TdManager {
    private const val TAG = "TdManager"
    const val VAULT_TITLE = "Prince Backup Vault"

    private val _authState = MutableStateFlow<AuthState>(AuthState.NotConfigured)
    val authState: StateFlow<AuthState> = _authState

    @Volatile private var client: Client? = null
    @Volatile private var appContext: Context? = null

    // oldMessageId -> waiter for UpdateMessageSendSucceeded/Failed
    private val sendWaiters = ConcurrentHashMap<Long, CompletableDeferred<TdApi.Message>>()
    private val sendResults = ConcurrentHashMap<Long, Result<TdApi.Message>>()

    // fileId -> progress callback (downloadedBytes, totalBytes)
    private val downloadListeners =
        ConcurrentHashMap<Int, (Long, Long) -> Unit>()

    @Synchronized
    fun init(context: Context) {
        appContext = context.applicationContext
        val prefs = Prefs(context)
        if (!prefs.isConfigured) {
            _authState.value = AuthState.NotConfigured
            return
        }
        if (client != null) return
        _authState.value = AuthState.Starting
        try {
            Client.setLogMessageHandler(1) { level, msg -> Log.w(TAG, "TDLib[$level] $msg") }
        } catch (e: Throwable) {
            Log.w(TAG, "log handler failed", e)
        }
        client = Client.create(
            { update -> onUpdate(update) },
            { e -> Log.e(TAG, "update handler error", e) },
            { e -> Log.e(TAG, "default handler error", e) }
        )
    }

    private fun onUpdate(update: TdApi.Object) {
        when (update) {
            is TdApi.UpdateAuthorizationState -> onAuthState(update.authorizationState)
            is TdApi.UpdateMessageSendSucceeded -> completeSend(update.oldMessageId, Result.success(update.message))
            is TdApi.UpdateMessageSendFailed -> completeSend(
                update.oldMessageId,
                Result.failure(TdException(update.error.code, update.error.message))
            )
            is TdApi.UpdateFile -> {
                val f = update.file
                downloadListeners[f.id]?.invoke(
                    f.local?.downloadedSize ?: 0L,
                    if (f.size > 0) f.size else f.expectedSize
                )
            }
        }
    }

    private fun completeSend(oldMessageId: Long, result: Result<TdApi.Message>) {
        val waiter = sendWaiters.remove(oldMessageId)
        if (waiter != null) {
            result.fold({ waiter.complete(it) }, { waiter.completeExceptionally(it) })
        } else {
            // Result arrived before the waiter was registered; keep it briefly.
            sendResults[oldMessageId] = result
        }
    }

    private fun onAuthState(state: TdApi.AuthorizationState) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> sendParameters()
            is TdApi.AuthorizationStateWaitPhoneNumber -> _authState.value = AuthState.WaitPhone
            is TdApi.AuthorizationStateWaitCode ->
                _authState.value = AuthState.WaitCode(state.codeInfo.phoneNumber)
            is TdApi.AuthorizationStateWaitPassword ->
                _authState.value = AuthState.WaitPassword(state.passwordHint ?: "")
            is TdApi.AuthorizationStateReady -> _authState.value = AuthState.Ready
            is TdApi.AuthorizationStateClosed -> {
                client = null
                _authState.value = AuthState.Closed
            }
            is TdApi.AuthorizationStateWaitRegistration ->
                _authState.value = AuthState.Error(
                    "এই নম্বরে Telegram অ্যাকাউন্ট নেই। আগে Telegram অ্যাপে অ্যাকাউন্ট খুলে নাও।"
                )
            else -> Log.i(TAG, "auth state: ${state.javaClass.simpleName}")
        }
    }

    private fun sendParameters() {
        val context = appContext ?: return
        val prefs = Prefs(context)
        val params = TdApi.SetTdlibParameters(
            false,
            File(context.filesDir, "tdlib").absolutePath,
            File(context.filesDir, "tdlib-files").absolutePath,
            prefs.tdlibDbKey(),
            true,  // useFileDatabase
            true,  // useChatInfoDatabase
            true,  // useMessageDatabase
            false, // useSecretChats
            prefs.apiId,
            prefs.apiHash,
            "en",
            Build.MODEL ?: "Android",
            Build.VERSION.RELEASE ?: "",
            BuildConfig.VERSION_NAME
        )
        client?.send(params) { result ->
            if (result is TdApi.Error) {
                _authState.value = AuthState.Error(
                    "TDLib চালু করা যায়নি: ${result.message} (api_id/api_hash ঠিক আছে তো?)"
                )
            }
        }
    }

    suspend fun <T : TdApi.Object> request(function: TdApi.Function<T>): T {
        val c = client ?: throw IllegalStateException("TDLib চালু হয়নি")
        return suspendCancellableCoroutine { cont ->
            c.send(function) { result ->
                when (result) {
                    is TdApi.Error ->
                        cont.resumeWithException(TdException(result.code, result.message))
                    else -> {
                        @Suppress("UNCHECKED_CAST")
                        cont.resume(result as T)
                    }
                }
            }
        }
    }

    suspend fun setPhoneNumber(phone: String) {
        request(
            TdApi.SetAuthenticationPhoneNumber(
                phone,
                TdApi.PhoneNumberAuthenticationSettings(false, false, false, false, false, null, emptyArray())
            )
        )
    }

    suspend fun checkCode(code: String) {
        request(TdApi.CheckAuthenticationCode(code))
    }

    suspend fun checkPassword(password: String) {
        request(TdApi.CheckAuthenticationPassword(password))
    }

    suspend fun logOut() {
        cachedVaults = null
        runCatching { request(TdApi.LogOut()) }
    }

    /** One discovered vault channel. */
    data class VaultInfo(
        val chatId: Long,
        val title: String,
        val documentCount: Int,
        val createdAt: Int, // supergroup creation date, unix seconds
        val isCreator: Boolean
    )

    @Volatile private var cachedVaults: List<VaultInfo>? = null

    /**
     * Exhaustively finds every existing "Prince Backup Vault" channel.
     *
     * v0.4.1 bug (the serious one): after an uninstall/reinstall the stored
     * chatId was gone and the old code did a single GetChats(null, 100)
     * right after login — before TDLib had loaded the chat list — found
     * nothing, swallowed the failure in runCatching, and silently created
     * a SECOND same-named channel. Cloud sync then read the empty new
     * channel ("মোট ১টি ফাইল") and re-uploads went there as duplicates.
     *
     * Now: LoadChats main + archive until TDLib says 404 (all loaded),
     * SearchChats by title, plus any previously stored ids. Candidates are
     * channels with the exact title; own (creator/admin) ones are preferred.
     * Sorted by document count desc, then oldest first — the first entry is
     * the upload target, but sync merges ALL of them. If discovery itself
     * fails (network), this throws instead of returning empty, so callers
     * can never "helpfully" create a duplicate vault.
     */
    suspend fun discoverVaults(
        context: Context,
        force: Boolean = false
    ): List<VaultInfo> {
        if (!force) cachedVaults?.let { return it }
        val prefs = Prefs(context)
        val candidateIds = LinkedHashSet<Long>()
        if (prefs.vaultChatId != 0L) candidateIds += prefs.vaultChatId
        candidateIds += prefs.vaultChatIds

        var searchOk = false
        var loadOk = false
        var lastError: Exception? = null

        // Server-side title search (works before the chat list is loaded).
        try {
            val found = request(
                TdApi.SearchChats(
                    VAULT_TITLE, TdApi.SearchChatTypeFilterChannel(), 100
                )
            )
            candidateIds += found.chatIds.toList()
            searchOk = true
        } catch (e: Exception) {
            lastError = e
            Log.w(TAG, "vault SearchChats failed", e)
        }

        // Load the whole chat list (main + archive), then read it back.
        for (list in listOf(TdApi.ChatListMain(), TdApi.ChatListArchive())) {
            try {
                var guard = 0
                while (guard++ < 100) {
                    try {
                        request(TdApi.LoadChats(list, 100))
                    } catch (e: TdException) {
                        if (e.code == 404) break // all chats loaded
                        throw e
                    }
                }
                val chats = request(TdApi.GetChats(list, 1000))
                candidateIds += chats.chatIds.toList()
                loadOk = true
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "vault LoadChats failed", e)
            }
        }

        if (!searchOk && !loadOk) {
            // Discovery failed entirely: NEVER fall through to creating a
            // new channel — that is exactly how duplicates were born.
            throw lastError ?: IllegalStateException("ভল্ট চ্যানেল খোঁজা যায়নি")
        }

        val vaults = mutableListOf<VaultInfo>()
        for (chatId in candidateIds) {
            val chat = runCatching { request(TdApi.GetChat(chatId)) }
                .getOrNull() ?: continue
            val type = chat.type as? TdApi.ChatTypeSupergroup ?: continue
            if (!type.isChannel) continue
            if (!chat.title.trim().equals(VAULT_TITLE, ignoreCase = true)) {
                continue
            }
            val group = runCatching {
                request(TdApi.GetSupergroup(type.supergroupId))
            }.getOrNull()
            val status = group?.status
            val isCreator = status is TdApi.ChatMemberStatusCreator
            val isAdmin = status is TdApi.ChatMemberStatusAdministrator
            val docCount = runCatching {
                request(
                    TdApi.GetChatMessageCount(
                        chat.id, null,
                        TdApi.SearchMessagesFilterDocument(), false
                    )
                ).count
            }.getOrDefault(0)
            vaults += VaultInfo(
                chatId = chat.id,
                title = chat.title,
                documentCount = docCount,
                createdAt = group?.date ?: 0,
                isCreator = isCreator || isAdmin
            )
        }

        // Prefer channels the user owns; only if none are owned (status
        // unknown) keep every title match rather than creating a new one.
        val owned = vaults.filter { it.isCreator }
        val result = (if (owned.isNotEmpty()) owned else vaults)
            .sortedWith(
                compareByDescending<VaultInfo> { it.documentCount }
                    .thenBy { it.createdAt }
                    .thenBy { it.chatId }
            )

        if (result.isNotEmpty()) {
            prefs.vaultChatId = result.first().chatId
            prefs.vaultChatIds = result.map { it.chatId }.toSet()
            prefs.vaultName = result.first().title
            prefs.vaultDiag = result.joinToString("\n") { v ->
                "${v.title} · আইডি …${v.chatId.toString().takeLast(6)} · " +
                    "${v.documentCount}টি ডকুমেন্ট"
            } + if (result.size > 1) {
                "\n(${result.size}টি একই নামের ভল্ট চ্যানেল পাওয়া গেছে — " +
                    "সবগুলো থেকেই লাইব্রেরি আনা হয়, আপলোড যায় সবচেয়ে বড়টায়)"
            } else {
                ""
            }
        }
        Log.i(TAG, "vault discovery: ${result.size} channel(s) $result")
        cachedVaults = result
        return result
    }

    /**
     * Returns the main vault channel id, discovering existing channels
     * first. Creates a channel ONLY when discovery completed and found
     * none. Falls back to Saved Messages if creation itself fails.
     */
    suspend fun ensureVault(
        context: Context,
        forceDiscovery: Boolean = false
    ): Long {
        val prefs = Prefs(context)
        val vaults = discoverVaults(context, force = forceDiscovery)
        if (vaults.isNotEmpty()) return vaults.first().chatId

        // A previously chosen Saved Messages fallback stays valid.
        if (prefs.vaultChatId != 0L && prefs.vaultName == "Saved Messages") {
            val existing = runCatching {
                request(TdApi.GetChat(prefs.vaultChatId))
            }.getOrNull()
            if (existing != null) return existing.id
        }

        val created = runCatching {
            request(
                TdApi.CreateNewSupergroupChat(
                    VAULT_TITLE, false, true,
                    "প্রিন্সের মিডিয়া ব্যাকআপ ভল্ট — টেলিগ্রাম ব্যাকআপ অ্যাপ দিয়ে তৈরি",
                    null, 0, false
                )
            )
        }.getOrNull()
        if (created != null) {
            prefs.vaultChatId = created.id
            prefs.vaultChatIds = setOf(created.id)
            prefs.vaultName = created.title
            prefs.vaultDiag = "${created.title} · আইডি " +
                "…${created.id.toString().takeLast(6)} · নতুন তৈরি"
            cachedVaults = listOf(
                VaultInfo(created.id, created.title, 0, 0, true)
            )
            return created.id
        }
        // Fallback: Saved Messages (private chat with self).
        val me = request(TdApi.GetMe())
        val saved = request(TdApi.CreatePrivateChat(me.id, true))
        prefs.vaultChatId = saved.id
        prefs.vaultName = "Saved Messages"
        prefs.vaultDiag = "Saved Messages (চ্যানেল তৈরি করা যায়নি)"
        return saved.id
    }

    /**
     * Sends a local file as a document (original quality) and waits until
     * Telegram confirms the send. Returns the final message.
     */
    suspend fun sendDocument(chatId: Long, file: File, caption: String): TdApi.Message {
        val content = TdApi.InputMessageDocument(
            TdApi.InputDocument(TdApi.InputFileLocal(file.absolutePath), null, true),
            TdApi.FormattedText(caption, emptyArray())
        )
        val options = TdApi.MessageSendOptions(
            null, true, false, false, false, 0, false, null, 0, 0, false
        )
        val sent = request(TdApi.SendMessage(chatId, null, null, options, null, content))
        if (sent.sendingState == null) return sent
        val tempId = sent.id
        sendResults.remove(tempId)?.let { return it.getOrThrow() }
        val waiter = CompletableDeferred<TdApi.Message>()
        sendWaiters[tempId] = waiter
        // Re-check in case the update landed between the two steps.
        sendResults.remove(tempId)?.let {
            sendWaiters.remove(tempId)
            return it.getOrThrow()
        }
        try {
            return withTimeoutOrNull(12 * 60 * 60 * 1000L) { waiter.await() }
                ?: throw TdException(0, "আপলোড অনেকক্ষণ ধরে শেষ হচ্ছে না")
        } finally {
            sendWaiters.remove(tempId)
        }
    }

    /**
     * Downloads the document of a vault message to TDLib's local file cache
     * and returns the local file. [onProgress] receives (downloaded, total).
     */
    suspend fun downloadMessageFile(
        chatId: Long,
        messageId: Long,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): File {
        val message = request(TdApi.GetMessage(chatId, messageId))
        val content = message.content as? TdApi.MessageDocument
            ?: throw TdException(0, "টেলিগ্রামে এই ফাইলটা পাওয়া যায়নি")
        val tdFile = content.document.document
        val total = if (tdFile.size > 0) tdFile.size else tdFile.expectedSize
        tdFile.local?.let { local ->
            if (local.isDownloadingCompleted && local.path.isNotBlank()) {
                val existing = File(local.path)
                if (existing.exists() && existing.length() > 0) {
                    onProgress(total, total)
                    return existing
                }
            }
        }
        downloadListeners[tdFile.id] = onProgress
        try {
            // Synchronous download: returns when the file is complete,
            // UpdateFile updates drive the progress callback meanwhile.
            val file = request(TdApi.DownloadFile(tdFile.id, 32, 0, 0, true))
            val path = file.local?.path
            if (path.isNullOrBlank() || file.local?.isDownloadingCompleted != true) {
                throw TdException(0, "ডাউনলোড শেষ হয়নি, আবার চেষ্টা করো")
            }
            onProgress(total, total)
            return File(path)
        } finally {
            downloadListeners.remove(tdFile.id)
        }
    }

    /** Deletes a message for everyone (revoke). Used for "টেলিগ্রাম থেকে মুছো". */
    suspend fun deleteMessage(chatId: Long, messageId: Long) {
        request(TdApi.DeleteMessages(chatId, longArrayOf(messageId), true))
    }

    /** Link to the vault message, if Telegram provides one (private channels may not). */
    suspend fun messageLink(chatId: Long, messageId: Long): String? =
        runCatching {
            request(TdApi.GetMessageLink(chatId, messageId, 0, 0, null, false, false)).link
        }.getOrNull()?.takeIf { it.isNotBlank() }
}
