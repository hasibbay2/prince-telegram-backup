package com.prince.tgbackup

import android.app.Activity
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.result.IntentSenderRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TdManager.init(this)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) { AppRoot() }
            }
        }
    }
}

@Composable
private fun AppRoot() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var configured by remember { mutableStateOf(prefs.isConfigured) }
    val authState by TdManager.authState.collectAsState()

    when {
        !configured -> SetupScreen { apiId, apiHash ->
            prefs.apiId = apiId
            prefs.apiHash = apiHash
            configured = true
            TdManager.init(context)
        }
        authState is AuthState.Ready -> MainScreen()
        else -> LoginScreen(authState)
    }
}

// ---------------------------------------------------------------- setup

@Composable
private fun SetupScreen(onSave: (Int, String) -> Unit) {
    val context = LocalContext.current
    var apiIdText by remember { mutableStateOf("") }
    var apiHashText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("টেলিগ্রাম ব্যাকআপ", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(
            "তোমার নিজের Telegram অ্যাকাউন্ট দিয়েই ব্যাকআপ হবে, ফাইলপ্রতি 2 GB পর্যন্ত। " +
                "এর জন্য Telegram-এর কাছ থেকে নিজের api_id আর api_hash লাগবে — একবারই বানাতে হয়, ফ্রি।"
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("কীভাবে বানাবে", fontWeight = FontWeight.Bold)
                Text("১. my.telegram.org-এ যাও, নিজের নম্বর দিয়ে লগইন করো")
                Text("২. \"API development tools\"-এ যাও")
                Text("৩. App title-এ যেকোনো নাম দাও (যেমন: My Backup), platform: Android")
                Text("৪. তৈরি হলে api_id আর api_hash দেখাবে — সেগুলো নিচে বসাও")
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://my.telegram.org"))
                    )
                }) { Text("my.telegram.org খোলো") }
            }
        }
        OutlinedTextField(
            value = apiIdText,
            onValueChange = { apiIdText = it.filter { ch -> ch.isDigit() } },
            label = { Text("api_id (শুধু সংখ্যা)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = apiHashText,
            onValueChange = { apiHashText = it.trim() },
            label = { Text("api_hash") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            onClick = {
                val id = apiIdText.toIntOrNull()
                when {
                    id == null || id <= 0 -> error = "api_id ঠিকমতো বসাও (শুধু সংখ্যা হবে)"
                    apiHashText.length < 16 -> error = "api_hash পুরোটা বসাও"
                    else -> onSave(id, apiHashText)
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("সেভ করে এগিয়ে যাও") }
        Text(
            "এই দুটো শুধু তোমার ফোনেই থাকবে, কারো সঙ্গে শেয়ার কোরো না।",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ---------------------------------------------------------------- login

@Composable
private fun LoginScreen(state: AuthState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phone by remember { mutableStateOf("+880") }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun run(block: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: Exception) {
                error = friendlyError(e)
            } finally {
                busy = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Telegram লগইন", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        when (state) {
            is AuthState.Starting, is AuthState.NotConfigured -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Spacer(Modifier.padding(8.dp))
                    Text("Telegram-এর সঙ্গে যুক্ত হচ্ছে…")
                }
            }
            is AuthState.WaitPhone -> {
                Text("তোমার Telegram নম্বরটা দাও। কোড আসবে Telegram অ্যাপে (বা SMS-এ)।")
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text("ফোন নম্বর (+880…)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { run { TdManager.setPhoneNumber(phone.trim()) } },
                    enabled = !busy && phone.trim().length >= 8,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (busy) "পাঠানো হচ্ছে…" else "কোড পাঠাও") }
            }
            is AuthState.WaitCode -> {
                Text("${state.phone} নম্বরে পাঠানো কোডটা বসাও।")
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.filter { ch -> ch.isDigit() } },
                    label = { Text("লগইন কোড") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { run { TdManager.checkCode(code.trim()) } },
                    enabled = !busy && code.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (busy) "যাচাই হচ্ছে…" else "লগইন করো") }
            }
            is AuthState.WaitPassword -> {
                Text("তোমার অ্যাকাউন্টে Two-Step Verification চালু আছে। পাসওয়ার্ডটা দাও।")
                if (state.hint.isNotBlank()) Text("হিন্ট: ${state.hint}")
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("পাসওয়ার্ড") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { run { TdManager.checkPassword(password) } },
                    enabled = !busy && password.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (busy) "যাচাই হচ্ছে…" else "লগইন করো") }
            }
            is AuthState.Closed -> {
                Text("লগআউট হয়ে গেছে। আবার লগইন করতে চাইলে নিচের বোতামে চাপ দাও।")
                Button(onClick = { TdManager.init(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text("আবার লগইন করো")
                }
            }
            is AuthState.Error -> {
                Text(state.message, color = MaterialTheme.colorScheme.error)
                Button(onClick = { TdManager.init(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text("আবার চেষ্টা করো")
                }
            }
            is AuthState.Ready -> Text("লগইন হয়ে গেছে।")
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Text(
            "লগইন সেশন শুধু এই ফোনেই থাকবে। কোড বা পাসওয়ার্ড কারো সঙ্গে শেয়ার কোরো না।",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun friendlyError(e: Exception): String {
    val msg = e.message ?: "কিছু একটা ভুল হয়েছে"
    return when {
        msg.contains("PHONE_NUMBER_INVALID") -> "নম্বরটা ঠিক নয়, +880 দিয়ে পুরো নম্বর দাও"
        msg.contains("PHONE_CODE_INVALID") -> "কোডটা ভুল, আবার দেখে বসাও"
        msg.contains("PHONE_CODE_EXPIRED") -> "কোডের মেয়াদ শেষ, আবার কোড পাঠাও"
        msg.contains("PASSWORD_HASH_INVALID") -> "পাসওয়ার্ড ভুল হয়েছে"
        msg.contains("FLOOD_WAIT") -> "অনেকবার চেষ্টা হয়েছে, একটু পরে আবার চেষ্টা করো"
        else -> msg
    }
}

// ---------------------------------------------------------------- main

private enum class Tab(val label: String) {
    PHOTOS("ছবি"), ALBUMS("অ্যালবাম"), EXPLORE("এক্সপ্লোর"), SETTINGS("সেটিংস")
}

/** A filter preset handed from Albums/Explore into the Photos timeline. */
private data class GalleryPreset(
    val title: String,
    val folder: String? = null,
    val place: String? = null,
    val type: String? = null,
    val query: String = "",
    val dateFrom: Long = 0L,
    val dateTo: Long = Long.MAX_VALUE,
    val personId: Long = 0L,
    val id: Long = 0L
)

@Composable
private fun MainScreen() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(Tab.PHOTOS) }
    var preset by remember { mutableStateOf<GalleryPreset?>(null) }
    var showFaces by remember { mutableStateOf(false) }
    var hasPermission by remember { mutableStateOf(MediaScanner.hasMediaPermission(context)) }
    var scanning by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var updateBusy by remember { mutableStateOf(false) }
    var restoreOffer by remember {
        mutableStateOf<IndexBackup.IndexInfo?>(null)
    }
    var restoreOfferPassword by remember { mutableStateOf("") }
    var restoreOfferBusy by remember { mutableStateOf(false) }

    val dao = remember { AppDb.get(context).mediaDao() }
    val items by dao.observeAll().collectAsState(initial = emptyList())
    val folders by dao.observeFolders().collectAsState(initial = emptyList())
    val statusCounts by dao.observeStatusCounts().collectAsState(initial = emptyList())


    fun checkUpdate(manual: Boolean) {
        if (updateBusy) return
        updateBusy = true
        if (manual) updateStatus = "আপডেট খোঁজা হচ্ছে…"
        scope.launch {
            try {
                // Check both sources: Telegram vault channel + HTTPS
                // version.json (if configured in Settings). Newest wins.
                var lastError: Exception? = null
                val candidates = mutableListOf<UpdateInfo>()
                try {
                    withContext(Dispatchers.IO) { Updater.checkForUpdate(context) }
                        ?.let { candidates += it }
                } catch (e: Exception) {
                    lastError = e
                }
                try {
                    withContext(Dispatchers.IO) { Updater.checkHttpsUpdate(context) }
                        ?.let { candidates += it }
                } catch (e: Exception) {
                    lastError = e
                }
                val found = candidates.maxByOrNull { it.versionCode }
                when {
                    found != null -> {
                        updateInfo = found
                        updateStatus = null
                    }
                    manual && candidates.isEmpty() && lastError != null ->
                        updateStatus = "আপডেট চেক করা যায়নি: ${lastError.message}"
                    manual ->
                        updateStatus = "তুমি সর্বশেষ ভার্সনেই আছো (v${BuildConfig.VERSION_NAME})"
                }
            } finally {
                updateBusy = false
            }
        }
    }

    LaunchedEffect(Unit) { checkUpdate(manual = false) }

    // Cloud-first: rebuild/refresh the library from the vault channel on
    // every login (incremental after the first full pass), so all features
    // work even on a phone with none of the files. Then offer the encrypted
    // index restore for what captions cannot carry (people, names).
    LaunchedEffect(Unit) {
        runCatching {
            withContext(Dispatchers.IO) {
                CloudSync.sync(
                    context,
                    full = !prefs.cloudSyncDoneOnce
                )
            }
        }
        if (!prefs.indexRestoreOfferDone) {
            val localCount = withContext(Dispatchers.IO) { dao.all().size }
            val info = runCatching {
                withContext(Dispatchers.IO) { IndexBackup.latestIndexInfo(context) }
            }.getOrNull()
            when {
                info != null && (info.fileCount > 0 || info.hasPeople) &&
                    (localCount == 0 || info.hasPeople) -> restoreOffer = info
                info == null -> prefs.indexRestoreOfferDone = true
            }
        }
    }
    val cloudSync by CloudSync.progress.collectAsState()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasPermission = result.values.any { it } || MediaScanner.hasMediaPermission(context)
        if (!hasPermission) message = "পারমিশন না দিলে ব্যাকআপ করা যাবে না"
    }

    fun scanAndBackup() {
        if (!hasPermission || scanning) return
        scanning = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { MediaScanner.scan(context) }
                if (prefs.autoBackup) BackupScheduler.enqueueNow(context)
            } catch (e: Exception) {
                message = "স্ক্যানে সমস্যা: ${e.message}"
            } finally {
                scanning = false
            }
        }
    }

    LaunchedEffect(hasPermission) { if (hasPermission) scanAndBackup() }

    // First time: pre-select the Camera folder so backup can start right away.
    LaunchedEffect(folders) {
        if (!prefs.foldersInitialized && folders.isNotEmpty()) {
            val camera = folders.map { it.folder }
                .filter { it.contains("Camera", ignoreCase = true) }
            if (camera.isNotEmpty()) {
                prefs.selectedFolders = camera.toSet()
                if (prefs.autoBackup) BackupScheduler.enqueueNow(context)
            }
            prefs.foldersInitialized = true
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = {
                            // Tapping a tab always goes to that tab, even
                            // from a sub-screen. v0.4 bug: People was an
                            // overlay (showFaces) independent of `tab`, so
                            // tab taps changed nothing visible until Back.
                            // Also clear any album/person/place preset so
                            // ছবি opens as the full gallery.
                            tab = t
                            showFaces = false
                            preset = null
                        },
                        icon = { Text(t.label.take(1), fontWeight = FontWeight.Bold) },
                        label = { Text(t.label) }
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(12.dp))
            Text("টেলিগ্রাম ব্যাকআপ", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            message?.let {
                Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            }
            cloudSync.message?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 13.sp
                )
            }
            Spacer(Modifier.height(8.dp))

            if (!hasPermission) {
                PermissionCard {
                    permissionLauncher.launch(mediaPermissions())
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "ফোনের ছবির পারমিশন ছাড়াও টেলিগ্রামের লাইব্রেরি দেখা যাবে।",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
            }
            if (showFaces) {
                BackHandler { showFaces = false }
                Column(modifier = Modifier.fillMaxSize()) {
                    TextButton(onClick = { showFaces = false }) { Text("← ফিরে যাও") }
                    PeopleScreen(
                        items = items,
                        onOpenPerson = { person ->
                            preset = GalleryPreset(
                                title = person.name?.takeIf { it.isNotBlank() }
                                    ?: "মানুষের ছবি",
                                personId = person.id,
                                id = System.currentTimeMillis()
                            )
                            showFaces = false
                            tab = Tab.PHOTOS
                        }
                    )
                }
            } else when (tab) {
                Tab.PHOTOS -> GalleryTab(
                    items = items,
                    statusCounts = statusCounts,
                    scanning = scanning,
                    preset = preset,
                    onBackupNow = {
                        BackupScheduler.enqueueNow(context)
                        message = null
                    },
                    onRescan = { scanAndBackup() }
                )
                Tab.ALBUMS -> AlbumsTab(
                    items = items,
                    folders = folders,
                    onOpenFolder = { folder ->
                        preset = GalleryPreset(
                            title = folder,
                            folder = folder,
                            id = System.currentTimeMillis()
                        )
                        tab = Tab.PHOTOS
                    }
                )
                Tab.EXPLORE -> ExploreTab(
                    items = items,
                    onOpenPreset = { p ->
                        preset = p.copy(id = System.currentTimeMillis())
                        tab = Tab.PHOTOS
                    },
                    onOpenFaces = { showFaces = true }
                )
                Tab.SETTINGS -> SettingsTab(
                    onRescan = { scanAndBackup() },
                    onCheckUpdate = { checkUpdate(manual = true) },
                    updateStatus = updateStatus,
                    updateBusy = updateBusy
                )
            }
        }
    }

    updateInfo?.let { update ->
        AlertDialog(
            onDismissRequest = { if (!updateBusy) updateInfo = null },
            title = { Text("নতুন আপডেট আছে") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "ভার্সন ${update.versionName} তৈরি। ডাউনলোড করে ইনস্টল করলে অ্যাপটা " +
                            "আপডেট হয়ে যাবে — আবার ইনস্টল করতে হবে না, ডেটা আর Telegram লগইন থাকবে।"
                    )
                    update.notes?.let { Text(it, fontSize = 13.sp) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !updateBusy,
                    onClick = {
                        updateBusy = true
                        scope.launch {
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    Updater.downloadAndInstall(context, update)
                                }
                                updateStatus = result
                                updateInfo = null
                            } catch (e: Exception) {
                                updateStatus = "আপডেট ডাউনলোডে সমস্যা: ${e.message}"
                            } finally {
                                updateBusy = false
                            }
                        }
                    }
                ) { Text(if (updateBusy) "ডাউনলোড হচ্ছে…" else "আপডেট করো") }
            },
            dismissButton = {
                TextButton(
                    enabled = !updateBusy,
                    onClick = { updateInfo = null }
                ) { Text("পরে") }
            }
        )
    }

    restoreOffer?.let { info ->
        AlertDialog(
            onDismissRequest = {
                if (!restoreOfferBusy) {
                    prefs.indexRestoreOfferDone = true
                    restoreOffer = null
                }
            },
            title = { Text("আগের ব্যাকআপের হিসাব ফিরিয়ে আনবে?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "টেলিগ্রাম ভল্টে আগের ইনডেক্স ব্যাকআপ পাওয়া গেছে " +
                            "(${bn(info.fileCount)}টি ফাইলের হিসাব" +
                            (if (info.hasPeople) ", মানুষের গ্রুপসহ" else "") +
                            ")। ফিরিয়ে আনলে আপলোড হওয়া ফাইল, ফোল্ডার/তারিখ/জায়গার " +
                            "হিসাব" +
                            (if (info.hasPeople) " আর মানুষের গ্রুপ" else "") +
                            " এই ফোনেই দেখা যাবে — ফাইলগুলো টেলিগ্রাম থেকে " +
                            "নামিয়ে খোলা/রিস্টোর করা যাবে।"
                    )
                    if (info.hasPeople) {
                        OutlinedTextField(
                            value = restoreOfferPassword,
                            onValueChange = { restoreOfferPassword = it },
                            label = { Text("ব্যাকআপ পাসওয়ার্ড") },
                            singleLine = true,
                            visualTransformation =
                                PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "পাসওয়ার্ড না দিলে ফাইলের হিসাব ফিরবে, কিন্তু " +
                                "মানুষের গ্রুপ/নাম ফিরবে না।",
                            fontSize = 13.sp
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !restoreOfferBusy,
                    onClick = {
                        restoreOfferBusy = true
                        scope.launch {
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    IndexBackup.restoreLatest(
                                        context,
                                        restoreOfferPassword.ifBlank { null },
                                        replacePeople = true
                                    )
                                }
                                prefs.indexRestoreOfferDone = true
                                message = "ফিরে এসেছে: " +
                                    "${bn(result.mediaRestored)}টি ফাইলের হিসাব" +
                                    if (result.peopleRestored > 0) {
                                        ", ${bn(result.peopleRestored)}জন মানুষের গ্রুপ"
                                    } else if (result.peopleSkippedNoPassword) {
                                        "। মানুষের গ্রুপ আসেনি — পাসওয়ার্ড লাগবে, " +
                                            "সেটিংস থেকে আবার চেষ্টা করা যাবে"
                                    } else {
                                        ""
                                    }
                                restoreOffer = null
                                if (prefs.autoBackup) {
                                    BackupScheduler.enqueueNow(context)
                                }
                            } catch (e: Exception) {
                                message = "ফিরিয়ে আনা যায়নি: ${e.message}"
                            } finally {
                                restoreOfferBusy = false
                            }
                        }
                    }
                ) {
                    Text(
                        if (restoreOfferBusy) "ফিরিয়ে আনা হচ্ছে…"
                        else "ফিরিয়ে আনো"
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !restoreOfferBusy,
                    onClick = {
                        prefs.indexRestoreOfferDone = true
                        restoreOffer = null
                    }
                ) { Text("না, নতুন করে শুরু করো") }
            }
        )
    }
}

private fun mediaPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 34) {
        arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS
        )
    } else if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS
        )
    } else {
        arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.ACCESS_MEDIA_LOCATION
        )
    }

@Composable
private fun PermissionCard(onRequest: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("ছবি-ভিডিওর পারমিশন লাগবে", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(
                "অটোমেটিক ব্যাকআপের জন্য অ্যাপটাকে তোমার ছবি, ভিডিও আর অডিও দেখতে দিতে হবে। " +
                    "জায়গা অনুযায়ী সাজাতে ছবির লোকেশন পারমিশনটাও লাগবে। " +
                    "ফাইল যাবে শুধু তোমার নিজের Telegram অ্যাকাউন্টের প্রাইভেট ভল্টে।"
            )
            Button(onClick = onRequest, modifier = Modifier.fillMaxWidth()) {
                Text("পারমিশন দাও")
            }
        }
    }
}

// ---------------------------------------------------------------- gallery

private enum class Section(val label: String) {
    ALL("সব ফাইল"),
    UPLOADED("আপলোড হয়েছে"),
    PENDING("বাকি আছে")
}

private enum class GroupMode(val label: String, val columns: Int) {
    YEAR("বছর", 6),
    MONTH("মাস", 5),
    DAY("দিন", 4),
    ALL("সব", 4)
}

private enum class BulkDeleteKind { PHONE_ONLY, TELEGRAM_ONLY, BOTH }

private data class MediaGroup(
    val key: String,
    val label: String,
    val items: List<MediaItem>
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryTab(
    items: List<MediaItem>,
    statusCounts: List<StatusStat>,
    scanning: Boolean,
    preset: GalleryPreset? = null,
    onBackupNow: () -> Unit,
    onRescan: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var section by remember { mutableStateOf(Section.ALL) }
    var groupMode by remember { mutableStateOf(GroupMode.DAY) }
    var query by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf<String?>(null) }
    var folderFilter by remember { mutableStateOf<String?>(null) }
    var monthFilter by remember { mutableStateOf<String?>(null) }
    var placeFilter by remember { mutableStateOf<String?>(null) }
    var showMoreFilters by remember { mutableStateOf(false) }
    var presetTitle by remember { mutableStateOf<String?>(null) }
    var dateFrom by remember { mutableStateOf(0L) }
    var dateTo by remember { mutableStateOf(Long.MAX_VALUE) }
    var personFilter by remember { mutableStateOf(0L) }

    var detailId by remember { mutableStateOf<Long?>(null) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var bulkStatus by remember { mutableStateOf<String?>(null) }
    var bulkBusy by remember { mutableStateOf(false) }
    var showDeleteChoices by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<BulkDeleteKind?>(null) }
    var pendingBulkDelete by remember {
        mutableStateOf<Pair<BulkDeleteKind, List<MediaItem>>?>(null)
    }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showSummary by remember { mutableStateOf(false) }

    // Preset handed in from Albums/Explore (folder, place, tag, memory…).
    LaunchedEffect(preset?.id) {
        preset?.let { p ->
            section = Section.ALL
            folderFilter = p.folder
            placeFilter = p.place
            typeFilter = p.type
            query = p.query
            dateFrom = p.dateFrom
            dateTo = p.dateTo
            personFilter = p.personId
            presetTitle = p.title
            selectionMode = false
            selectedIds = emptySet()
        }
    }

    val uploadedItems = remember(items) { items.filter { it.status == BackupStatus.DONE } }
    val pendingItems = remember(items) { items.filter { it.status != BackupStatus.DONE } }
    val failed = remember(items) { items.count { it.status == BackupStatus.FAILED } }
    val uploading = remember(items) { items.count { it.status == BackupStatus.UPLOADING } }

    val sectionItems = when (section) {
        Section.ALL -> items
        Section.UPLOADED -> uploadedItems
        Section.PENDING -> pendingItems
    }

    val folderNames = remember(items) { items.map { it.folder }.distinct().sorted() }
    val months = remember(items) {
        items.map { monthKey(it.dateTaken) }.distinct().sortedDescending()
    }
    val places = remember(items) { items.mapNotNull { it.place }.distinct().sorted() }

    // People: media ids of the selected person + names for search.
    val galleryContext = LocalContext.current
    val galleryFaceDao = remember { AppDb.get(galleryContext).faceDao() }
    val personMediaIds by galleryFaceDao.observeMediaIdsForPerson(personFilter)
        .collectAsState(initial = emptyList())
    val allFacesForSearch by galleryFaceDao.observeFaces()
        .collectAsState(initial = emptyList())
    val allPersonsForSearch by galleryFaceDao.observePersons()
        .collectAsState(initial = emptyList())
    val personNamesByMedia = remember(allFacesForSearch, allPersonsForSearch) {
        val nameById = allPersonsForSearch
            .filter { !it.name.isNullOrBlank() }
            .associate { it.id to it.name!!.lowercase() }
        allFacesForSearch.groupBy { it.mediaId }
            .mapValues { (_, faces) ->
                faces.mapNotNull { nameById[it.personId] }.distinct()
                    .joinToString(" ")
            }
    }

    val filtered = remember(
        sectionItems, typeFilter, folderFilter, monthFilter, placeFilter, query,
        dateFrom, dateTo, personFilter, personMediaIds, personNamesByMedia
    ) {
        val q = query.trim().lowercase()
        val qAscii = q.map { ch ->
            val idx = "০১২৩৪৫৬৭৮৯".indexOf(ch)
            if (idx >= 0) '0' + idx else ch
        }.joinToString("")
        sectionItems.filter { item ->
            (typeFilter == null || item.type == typeFilter) &&
                (folderFilter == null || item.folder == folderFilter) &&
                (monthFilter == null || monthKey(item.dateTaken) == monthFilter) &&
                (placeFilter == null || item.place == placeFilter) &&
                item.dateTaken in dateFrom..dateTo &&
                (personFilter == 0L || item.id in personMediaIds) &&
                (q.isEmpty() || searchHaystack(item).contains(q) ||
                    searchHaystack(item).contains(qAscii) ||
                    (personNamesByMedia[item.id]?.contains(q) == true))
        }
    }
    val groups = remember(filtered, groupMode) { groupItems(filtered, groupMode) }
    val selectedItems = remember(items, selectedIds) {
        items.filter { it.id in selectedIds }
    }

    fun exitSelection() {
        selectionMode = false
        selectedIds = emptySet()
    }

    fun toggleSelected(id: Long) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    // ------------------------------------------------------------ bulk ops

    fun bulkShare() {
        val targets = selectedItems
        if (targets.isEmpty()) return
        bulkBusy = true
        scope.launch {
            try {
                bulkStatus = "শেয়ারের জন্য তৈরি হচ্ছে…"
                MediaActions.shareMultiple(context, targets) { done, total ->
                    bulkStatus = "টেলিগ্রাম থেকে নামানো হচ্ছে ${bn(done)}/${bn(total)}…"
                }
                bulkStatus = null
                exitSelection()
            } catch (e: Exception) {
                bulkStatus = "শেয়ার করা যায়নি: ${e.message}"
            } finally {
                bulkBusy = false
            }
        }
    }

    fun bulkBackup() {
        val targets = selectedItems.filter {
            !it.localDeleted &&
                (it.status == BackupStatus.PENDING || it.status == BackupStatus.FAILED)
        }
        if (targets.isEmpty()) {
            bulkStatus = "বাছাই করাগুলোর সবই আপলোড হয়ে গেছে, ব্যাকআপ লাগবে না।"
            return
        }
        scope.launch {
            withContext(Dispatchers.IO) {
                val dao = AppDb.get(context).mediaDao()
                targets.filter { it.status == BackupStatus.FAILED }
                    .forEach { dao.resetToPending(it.id) }
            }
            BackupScheduler.enqueueSelected(context, targets.map { it.id })
            bulkStatus = "${bn(targets.size)}টি ব্যাকআপের লাইনে দেওয়া হয়েছে — " +
                "Wi-Fi/নেট পেলেই আপলোড শুরু হবে।"
            exitSelection()
        }
    }

    fun bulkRestore() {
        val targets = selectedItems.filter {
            it.status == BackupStatus.DONE && it.localDeleted
        }
        val skipped = selectedIds.size - targets.size
        if (targets.isEmpty()) {
            bulkStatus = "বাছাই করাগুলো ফোনেই আছে, রিস্টোর লাগবে না। " +
                "শুধু টেলিগ্রামে থাকা ফাইল বাছো।"
            return
        }
        bulkBusy = true
        scope.launch {
            var doneCount = 0
            var failCount = 0
            targets.forEachIndexed { index, target ->
                bulkStatus = "রিস্টোর হচ্ছে ${bn(index + 1)}/${bn(targets.size)}: ${target.name}"
                try {
                    MediaActions.restore(context, target)
                    doneCount++
                } catch (e: Exception) {
                    failCount++
                }
            }
            bulkStatus = buildString {
                append("${bn(doneCount)}টি রিস্টোর হয়ে গেছে")
                if (failCount > 0) append(" · ${bn(failCount)}টি হয়নি")
                if (skipped > 0) append(" · ${bn(skipped)}টি ফোনেই ছিল বলে বাদ")
            }
            bulkBusy = false
            exitSelection()
        }
    }

    fun applyBulkPhoneDelete(kind: BulkDeleteKind, snapshot: List<MediaItem>) {
        scope.launch {
            withContext(Dispatchers.IO) {
                val dao = AppDb.get(context).mediaDao()
                snapshot.forEach { item ->
                    when (kind) {
                        BulkDeleteKind.BOTH -> dao.deleteById(item.id)
                        BulkDeleteKind.PHONE_ONLY ->
                            if (item.status == BackupStatus.DONE) {
                                dao.update(
                                    item.copy(localDeleted = true, mediaStoreId = -item.id)
                                )
                            } else {
                                dao.deleteById(item.id)
                            }
                        BulkDeleteKind.TELEGRAM_ONLY -> Unit
                    }
                }
            }
            bulkStatus = when (kind) {
                BulkDeleteKind.BOTH -> "${bn(snapshot.size)}টি দুই জায়গা থেকেই মুছে গেছে"
                else -> "${bn(snapshot.size)}টি ফোন থেকে মুছে গেছে। " +
                    "আপলোড হওয়াগুলোর ব্যাকআপ টেলিগ্রামে আছে।"
            }
            bulkBusy = false
            exitSelection()
        }
    }

    // After the system phone-delete confirmation dialog (one dialog for all).
    val bulkPhoneDeleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val pending = pendingBulkDelete
        pendingBulkDelete = null
        if (pending == null) return@rememberLauncherForActivityResult
        val (kind, snapshot) = pending
        if (result.resultCode != Activity.RESULT_OK) {
            bulkStatus = if (kind == BulkDeleteKind.BOTH) {
                "ফোন থেকে মোছা বাতিল হয়েছে। তবে টেলিগ্রামের ব্যাকআপ আগেই মুছে গেছে — " +
                    "ফাইলগুলো আবার ব্যাকআপের বাকি তালিকায় আছে।"
            } else {
                "মোছা বাতিল হয়েছে"
            }
            bulkBusy = false
            return@rememberLauncherForActivityResult
        }
        applyBulkPhoneDelete(kind, snapshot)
    }

    fun startBulkPhoneDelete(kind: BulkDeleteKind, snapshot: List<MediaItem>) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                MediaActions.requestPhoneDeleteMultiple(context, snapshot)
            }
            when (result) {
                is MediaActions.PhoneDeleteResult.Done ->
                    applyBulkPhoneDelete(kind, snapshot)
                is MediaActions.PhoneDeleteResult.NeedsConfirmation -> {
                    pendingBulkDelete = kind to snapshot
                    bulkPhoneDeleteLauncher.launch(
                        IntentSenderRequest.Builder(result.sender).build()
                    )
                }
            }
        }
    }

    fun executeBulkDelete(kind: BulkDeleteKind) {
        confirmDelete = null
        showDeleteChoices = false
        val snapshot = selectedItems
        if (snapshot.isEmpty()) return
        bulkBusy = true
        when (kind) {
            BulkDeleteKind.PHONE_ONLY -> startBulkPhoneDelete(kind, snapshot)
            BulkDeleteKind.TELEGRAM_ONLY -> scope.launch {
                var doneCount = 0
                var failCount = 0
                withContext(Dispatchers.IO) {
                    val dao = AppDb.get(context).mediaDao()
                    snapshot.filter { it.status == BackupStatus.DONE }
                        .forEach { item ->
                            try {
                                TdManager.deleteMessage(item.chatId, item.messageId)
                                if (item.localDeleted) {
                                    dao.deleteById(item.id)
                                } else {
                                    dao.update(
                                        item.copy(
                                            status = BackupStatus.PENDING,
                                            messageId = 0, chatId = 0, error = null
                                        )
                                    )
                                }
                                doneCount++
                            } catch (e: Exception) {
                                failCount++
                            }
                        }
                }
                bulkStatus = buildString {
                    append("${bn(doneCount)}টির ব্যাকআপ টেলিগ্রাম থেকে মুছে গেছে")
                    if (failCount > 0) append(" · ${bn(failCount)}টি মোছা যায়নি")
                    append("। ফোনের ফাইলগুলো আবার বাকি তালিকায় আছে।")
                }
                bulkBusy = false
                exitSelection()
            }
            BulkDeleteKind.BOTH -> scope.launch {
                // Telegram copies first; mark pending so a cancelled phone
                // dialog never leaves an entry claiming a backup exists.
                val phoneSnapshot = withContext(Dispatchers.IO) {
                    val dao = AppDb.get(context).mediaDao()
                    val remaining = mutableListOf<MediaItem>()
                    snapshot.forEach { item ->
                        if (item.status == BackupStatus.DONE) {
                            runCatching {
                                TdManager.deleteMessage(item.chatId, item.messageId)
                            }
                            if (item.localDeleted) {
                                dao.deleteById(item.id)
                            } else {
                                val marked = item.copy(
                                    status = BackupStatus.PENDING,
                                    messageId = 0, chatId = 0, error = null
                                )
                                dao.update(marked)
                                remaining += marked
                            }
                        } else if (!item.localDeleted) {
                            remaining += item
                        }
                    }
                    remaining
                }
                if (phoneSnapshot.isEmpty()) {
                    bulkStatus = "সব মুছে গেছে"
                    bulkBusy = false
                    exitSelection()
                } else {
                    startBulkPhoneDelete(kind, phoneSnapshot)
                }
            }
        }
    }

    BackHandler(enabled = selectionMode) { exitSelection() }

    // ------------------------------------------------------------ layout

    Column(modifier = Modifier.fillMaxSize()) {
        if (selectionMode) {
            // Selection top bar, like the stock gallery.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.clickable(enabled = !bulkBusy) { exitSelection() }
                ) {
                    Text(
                        "বাতিল",
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                    )
                }
                Text(
                    "${bn(selectedIds.size)}টি সিলেক্ট করা হয়েছে",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = { selectedIds = filtered.map { it.id }.toSet() },
                    enabled = !bulkBusy
                ) { Text("সব বাছো") }
            }
        } else {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("সময়, জায়গা, ফাইলের নাম…") },
                leadingIcon = { Text("⌕", fontSize = 20.sp) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        TextButton(onClick = { query = "" }) { Text("✕") }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(10.dp))

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    "আপলোড হয়েছে ${bn(uploadedItems.size)}টি · " +
                        "বাকি ${bn(pendingItems.size)}টি" +
                        if (failed > 0) " · ব্যর্থ ${bn(failed)}টি" else "",
                    fontWeight = FontWeight.Bold
                )
                if (scanning) Text("নতুন ফাইল খোঁজা হচ্ছে…", fontSize = 13.sp)
                if (uploading > 0) Text("এখন আপলোড হচ্ছে ${bn(uploading)}টি…", fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onBackupNow, modifier = Modifier.weight(1f)) {
                        Text("এখন ব্যাকআপ করো")
                    }
                    OutlinedButton(onClick = onRescan, enabled = !scanning) {
                        Text("আবার স্ক্যান")
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        presetTitle?.let { title ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = true,
                    onClick = {
                        presetTitle = null
                        dateFrom = 0L
                        dateTo = Long.MAX_VALUE
                        folderFilter = null
                        placeFilter = null
                        typeFilter = null
                        query = ""
                    },
                    label = { Text("✕ $title") }
                )
            }
            Spacer(Modifier.height(6.dp))
        }

        // Sections: everything / uploaded only / still pending.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Section.entries.forEach { sec ->
                val count = when (sec) {
                    Section.ALL -> items.size
                    Section.UPLOADED -> uploadedItems.size
                    Section.PENDING -> pendingItems.size
                }
                FilterChip(
                    selected = section == sec,
                    onClick = {
                        section = sec
                        exitSelection()
                    },
                    label = { Text("${sec.label} (${bn(count)})") }
                )
            }
        }

        if (section == Section.PENDING && failed > 0 && !selectionMode) {
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            AppDb.get(context).mediaDao().resetAllFailed()
                        }
                        BackupScheduler.enqueueNow(context)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("ব্যর্থ ${bn(failed)}টি আবার চেষ্টা করো") }
        }

        bulkStatus?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(6.dp))

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FilterChip(
                    selected = typeFilter == null,
                    onClick = { typeFilter = null },
                    label = { Text("সব") }
                )
            }
            items(
                listOf(
                    MediaType.IMAGE to "ছবি",
                    MediaType.VIDEO to "ভিডিও",
                    MediaType.AUDIO to "অডিও"
                )
            ) { (type, label) ->
                FilterChip(
                    selected = typeFilter == type,
                    onClick = { typeFilter = if (typeFilter == type) null else type },
                    label = { Text(label) }
                )
            }
            item {
                FilterChip(
                    selected = showMoreFilters ||
                        folderFilter != null || monthFilter != null || placeFilter != null,
                    onClick = { showMoreFilters = !showMoreFilters },
                    label = { Text("আরও ফিল্টার") }
                )
            }
        }
        if (showMoreFilters) {
            if (folderNames.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = folderFilter == null,
                            onClick = { folderFilter = null },
                            label = { Text("সব ফোল্ডার") }
                        )
                    }
                    items(folderNames) { folder ->
                        FilterChip(
                            selected = folderFilter == folder,
                            onClick = {
                                folderFilter = if (folderFilter == folder) null else folder
                            },
                            label = { Text(folder) }
                        )
                    }
                }
            }
            if (months.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = monthFilter == null,
                            onClick = { monthFilter = null },
                            label = { Text("সব মাস") }
                        )
                    }
                    items(months) { month ->
                        FilterChip(
                            selected = monthFilter == month,
                            onClick = {
                                monthFilter = if (monthFilter == month) null else month
                            },
                            label = { Text(monthLabel(month)) }
                        )
                    }
                }
            }
            if (places.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = placeFilter == null,
                            onClick = { placeFilter = null },
                            label = { Text("সব জায়গা") }
                        )
                    }
                    items(places) { place ->
                        FilterChip(
                            selected = placeFilter == place,
                            onClick = {
                                placeFilter = if (placeFilter == place) null else place
                            },
                            label = { Text(place) }
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        if (filtered.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    when {
                        items.isEmpty() ->
                            "এখনো কোনো ফাইল পাওয়া যায়নি। স্ক্যান শেষ হলে এখানে দেখাবে।"
                        query.isNotBlank() -> "খুঁজে কিছু পাওয়া যায়নি।"
                        section == Section.UPLOADED -> "এখনো কিছু আপলোড হয়নি।"
                        section == Section.PENDING -> "সব ফাইল আপলোড হয়ে গেছে ✓"
                        else -> "এই ফিল্টারে কিছু নেই।"
                    }
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(groupMode.columns),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                groups.forEach { group ->
                    if (groupMode != GroupMode.ALL) {
                        item(
                            key = "header-${group.key}",
                            span = { GridItemSpan(maxLineSpan) }
                        ) {
                            val groupIds = group.items.map { it.id }
                            val allSelected = groupIds.all { it in selectedIds }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 14.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    group.label,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    "${bn(group.items.size)}টি",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (selectionMode) {
                                    Checkbox(
                                        checked = allSelected,
                                        onCheckedChange = { checked ->
                                            selectedIds = if (checked) {
                                                selectedIds + groupIds
                                            } else {
                                                selectedIds - groupIds.toSet()
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                    items(group.items, key = { it.id }) { item ->
                        MediaTile(
                            item = item,
                            selectionMode = selectionMode,
                            selected = item.id in selectedIds,
                            onClick = {
                                if (selectionMode) toggleSelected(item.id)
                                else detailId = item.id
                            },
                            onLongClick = {
                                if (!selectionMode) {
                                    selectionMode = true
                                    selectedIds = setOf(item.id)
                                }
                            }
                        )
                    }
                }
            }
        }

        // Footer count, like the stock gallery.
        val imageCount = items.count { it.type == MediaType.IMAGE }
        val videoCount = items.count { it.type == MediaType.VIDEO }
        val audioCount = items.count { it.type == MediaType.AUDIO }
        Text(
            "${bn(imageCount)}টি ছবি · ${bn(videoCount)}টি ভিডিও · " +
                "${bn(audioCount)}টি অডিও · আপলোড হয়েছে ${bn(uploadedItems.size)}টি",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(vertical = 8.dp)
        )

        if (selectionMode) {
            // Bottom action bar for the selection.
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    SelectionAction("⤴", "শেয়ার", !bulkBusy && selectedIds.isNotEmpty()) {
                        bulkShare()
                    }
                    SelectionAction("☁↑", "ব্যাকআপ", !bulkBusy && selectedIds.isNotEmpty()) {
                        bulkBackup()
                    }
                    SelectionAction("⬇", "রিস্টোর", !bulkBusy && selectedIds.isNotEmpty()) {
                        bulkRestore()
                    }
                    SelectionAction("🗑", "মুছো", !bulkBusy && selectedIds.isNotEmpty()) {
                        showDeleteChoices = true
                    }
                    Box {
                        SelectionAction("⋯", "আরও", !bulkBusy) { showMoreMenu = true }
                        DropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("সব বাছো") },
                                onClick = {
                                    showMoreMenu = false
                                    selectedIds = filtered.map { it.id }.toSet()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("উল্টো বাছো") },
                                onClick = {
                                    showMoreMenu = false
                                    selectedIds =
                                        filtered.map { it.id }.toSet() - selectedIds
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("বিস্তারিত") },
                                onClick = {
                                    showMoreMenu = false
                                    showSummary = true
                                }
                            )
                        }
                    }
                }
            }
        } else {
            // Years / Months / Days / All pill toggle.
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(50),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
            ) {
                Row(modifier = Modifier.padding(4.dp)) {
                    GroupMode.entries.forEach { mode ->
                        val isSelected = groupMode == mode
                        Surface(
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                Color.Transparent
                            },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { groupMode = mode }
                        ) {
                            Text(
                                mode.label,
                                fontWeight = if (isSelected) FontWeight.Bold
                                else FontWeight.Normal,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 9.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ dialogs

    if (showSummary) {
        val totalSize = selectedItems.sumOf { it.size }
        val up = selectedItems.count { it.status == BackupStatus.DONE }
        val pend = selectedItems.count { it.status == BackupStatus.PENDING }
        val fail = selectedItems.count { it.status == BackupStatus.FAILED }
        val onlyTelegram = selectedItems.count { it.localDeleted }
        AlertDialog(
            onDismissRequest = { showSummary = false },
            title = { Text("বাছাই করা ফাইলের বিস্তারিত") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("মোট ${bn(selectedItems.size)}টি · ${formatSize(totalSize)}")
                    Text("আপলোড হয়েছে ${bn(up)}টি · বাকি ${bn(pend)}টি · ব্যর্থ ${bn(fail)}টি")
                    Text("শুধু টেলিগ্রামে আছে ${bn(onlyTelegram)}টি")
                }
            },
            confirmButton = {
                TextButton(onClick = { showSummary = false }) { Text("ঠিক আছে") }
            }
        )
    }

    if (showDeleteChoices) {
        val phoneCount = selectedItems.count { !it.localDeleted }
        val telegramCount = selectedItems.count { it.status == BackupStatus.DONE }
        AlertDialog(
            onDismissRequest = { showDeleteChoices = false },
            title = { Text("${bn(selectedItems.size)}টি ফাইল মুছবে?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("কোথা থেকে মুছবে বেছে নাও:")
                    Text(
                        "ফোনে আছে ${bn(phoneCount)}টি · টেলিগ্রামে ব্যাকআপ আছে ${bn(telegramCount)}টি",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Column {
                    TextButton(onClick = { confirmDelete = BulkDeleteKind.PHONE_ONLY }) {
                        Text("শুধু ফোন থেকে মুছো")
                    }
                    TextButton(
                        onClick = { confirmDelete = BulkDeleteKind.TELEGRAM_ONLY },
                        enabled = telegramCount > 0
                    ) { Text("শুধু টেলিগ্রাম থেকে মুছো") }
                    TextButton(onClick = { confirmDelete = BulkDeleteKind.BOTH }) {
                        Text("দুই জায়গা থেকেই মুছো")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteChoices = false }) { Text("বাতিল") }
            }
        )
    }

    confirmDelete?.let { kind ->
        val phoneCount = selectedItems.count { !it.localDeleted }
        val telegramCount = selectedItems.count { it.status == BackupStatus.DONE }
        val notUploaded = selectedItems.count { it.status != BackupStatus.DONE }
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("নিশ্চিত তো?") },
            text = {
                Text(
                    when (kind) {
                        BulkDeleteKind.PHONE_ONLY -> buildString {
                            append("${bn(phoneCount)}টি ফাইল ফোন থেকে মুছে যাবে। ")
                            append("আপলোড হওয়া ${bn(telegramCount)}টির ব্যাকআপ টেলিগ্রামে থাকবে, ")
                            append("চাইলে রিস্টোর করতে পারবে।")
                            if (notUploaded > 0) {
                                append(
                                    "\n\n⚠ সাবধান: ${bn(notUploaded)}টি এখনো আপলোড হয়নি — " +
                                        "ফোন থেকে মুছলে সেগুলো চিরতরে হারিয়ে যাবে!"
                                )
                            }
                        }
                        BulkDeleteKind.TELEGRAM_ONLY ->
                            "${bn(telegramCount)}টি ফাইলের ব্যাকআপ টেলিগ্রাম থেকে মুছে যাবে, " +
                                "ফেরানো যাবে না। ফোনের কপি থাকবে, সেগুলো আবার ব্যাকআপের " +
                                "বাকি তালিকায় যাবে।"
                        BulkDeleteKind.BOTH ->
                            "${bn(selectedItems.size)}টি ফাইল ফোন আর টেলিগ্রাম দুই জায়গা " +
                                "থেকেই মুছে যাবে। এটা ফেরানো যাবে না!"
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { executeBulkDelete(kind) }) { Text("মুছো") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) { Text("বাতিল") }
            }
        )
    }

    // Full-screen detail / viewer / actions for the tapped file.
    detailId?.let { id ->
        val item = items.firstOrNull { it.id == id }
        if (item == null) {
            detailId = null
        } else {
            Dialog(
                onDismissRequest = { detailId = null },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    DetailScreen(item = item, onClose = { detailId = null })
                }
            }
        }
    }
}

@Composable
private fun SelectionAction(
    icon: String,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Text(
            icon,
            fontSize = 20.sp,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            label,
            fontSize = 12.sp,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun searchHaystack(item: MediaItem): String {
    val date = Date(item.dateTaken)
    val parts = listOf(
        item.name,
        item.folder,
        item.relativePath,
        item.place ?: "",
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date),
        SimpleDateFormat("d MMM yyyy", Locale.US).format(date),
        SimpleDateFormat("MMMM yyyy", Locale.US).format(date),
        formatDate(item.dateTaken),
        monthLabel(monthKey(item.dateTaken))
    )
    return parts.joinToString(" ").lowercase()
}

private fun groupItems(items: List<MediaItem>, mode: GroupMode): List<MediaGroup> {
    if (mode == GroupMode.ALL) {
        return listOf(MediaGroup("all", "", items))
    }
    val keyFormat = when (mode) {
        GroupMode.YEAR -> "yyyy"
        GroupMode.MONTH -> "yyyy-MM"
        else -> "yyyy-MM-dd"
    }
    val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    val yesterdayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        .format(Date(System.currentTimeMillis() - 86_400_000L))
    return items.groupBy {
        SimpleDateFormat(keyFormat, Locale.US).format(Date(it.dateTaken))
    }.map { (key, groupItems) ->
        val label = when (mode) {
            GroupMode.YEAR -> bn(key.toLongOrNull() ?: 0)
            GroupMode.MONTH -> monthLabel(key)
            else -> when (key) {
                todayKey -> "আজ"
                yesterdayKey -> "গতকাল"
                else -> SimpleDateFormat("d MMMM yyyy", Locale("bn", "BD"))
                    .format(Date(groupItems.first().dateTaken))
            }
        }
        MediaGroup(key, label, groupItems)
    }
}

@OptIn(ExperimentalFoundationApi::class)

/**
 * Thumbnail for any item: local file if present, otherwise the Telegram
 * document thumbnail (downloaded lazily, disk-cached) so cloud-only items
 * are browsable on a phone with zero local photos.
 */
@Composable
internal fun ThumbImage(item: MediaItem, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var cloudThumb by remember(item.id, item.thumbPath) {
        mutableStateOf(item.thumbPath?.let { java.io.File(it) }?.takeIf { it.exists() })
    }
    LaunchedEffect(item.id, item.localDeleted, item.thumbFileId) {
        if (item.localDeleted && cloudThumb == null && item.thumbFileId != 0) {
            cloudThumb = withContext(Dispatchers.IO) { CloudSync.thumbnail(context, item) }
        }
    }
    Box(modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        when {
            !item.localDeleted && item.uri.isNotBlank() -> AsyncImage(
                model = Uri.parse(item.uri),
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            cloudThumb != null -> AsyncImage(
                model = cloudThumb,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            else -> Column(
                modifier = Modifier.fillMaxSize().padding(8.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("☁", fontSize = 24.sp)
                Text(item.name, fontSize = 10.sp, maxLines = 2)
                Text("শুধু টেলিগ্রামে", fontSize = 9.sp, color = Color(0xFF2E9E5B))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaTile(
    item: MediaItem,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    val primary = MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(
                MaterialTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(6.dp)
            )
            .then(
                if (selected) {
                    Modifier.border(3.dp, primary, RoundedCornerShape(6.dp))
                } else {
                    Modifier
                }
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        if (item.type == MediaType.AUDIO) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(8.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("♪", fontSize = 24.sp)
                Text(item.name, fontSize = 10.sp, maxLines = 2)
                if (item.localDeleted) {
                    Text("শুধু টেলিগ্রামে", fontSize = 9.sp, color = Color(0xFF2E9E5B))
                }
            }
        } else {
            ThumbImage(item = item, modifier = Modifier.fillMaxSize())
            if (item.localDeleted) {
                Text(
                    "☁",
                    color = Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp)
                )
            }
            if (item.type == MediaType.VIDEO) {
                Text(
                    "▶",
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(5.dp)
                )
            }
        }
        if (selected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(primary.copy(alpha = 0.18f))
            )
        }
        // Status badge, visible at a glance in every section. In selection
        // mode it moves to the bottom corner so the checkbox owns the top.
        val (badge, color) = when {
            item.status == BackupStatus.DONE -> "☁✓" to Color(0xFF2E9E5B)
            item.status == BackupStatus.UPLOADING -> "↑" to Color(0xFF229ED9)
            item.status == BackupStatus.FAILED -> "!" to Color(0xFFD64545)
            else -> "◷" to Color(0xFF9AA7B1)
        }
        Surface(
            color = color,
            shape = RoundedCornerShape(50),
            modifier = Modifier
                .align(if (selectionMode) Alignment.BottomEnd else Alignment.TopEnd)
                .padding(4.dp)
        ) {
            Text(
                badge,
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
            )
        }
        if (selectionMode) {
            // Square checkbox like the stock gallery, blue when selected.
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(24.dp)
                    .background(
                        if (selected) primary else Color(0x66000000),
                        RoundedCornerShape(6.dp)
                    )
                    .border(2.dp, Color.White, RoundedCornerShape(6.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (selected) {
                    Text(
                        "✓",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}


// ---------------------------------------------------------------- albums

@Composable
private fun AlbumsTab(
    items: List<MediaItem>,
    folders: List<FolderStat>,
    onOpenFolder: (String) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var selected by remember { mutableStateOf(prefs.selectedFolders) }
    val covers = remember(items) {
        items.filter { it.type != MediaType.AUDIO }
            .groupBy { it.folder }
            .mapValues { (_, list) -> list.maxByOrNull { it.dateTaken } }
    }
    val allFolders = remember(items, folders) {
        val localNames = folders.map { it.folder }.toSet()
        val cloudOnly = items.filter { it.localDeleted && it.folder !in localNames }
            .groupBy { it.folder }
            .map { (folder, list) ->
                FolderStat(folder, list.size, list.sumOf { it.size })
            }
        (folders + cloudOnly).sortedByDescending { it.count }
    }
    val uploadedByFolder = remember(items) {
        items.filter { it.status == BackupStatus.DONE }
            .groupingBy { it.folder }.eachCount()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            "ফোল্ডারগুলোই অ্যালবাম। চাপ দিলে ওই ফোল্ডারের ছবি-ভিডিও খুলবে। " +
                "সুইচ চালু থাকলে ওই ফোল্ডার অটোমেটিক ব্যাকআপ হবে।",
            fontSize = 14.sp
        )
        Spacer(Modifier.height(10.dp))
        if (allFolders.isEmpty()) {
            Text("স্ক্যান শেষ হলে অ্যালবামের তালিকা এখানে আসবে।")
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(allFolders, key = { it.folder }) { stat ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenFolder(stat.folder) }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val cover = covers[stat.folder]
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant,
                                    RoundedCornerShape(12.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (cover != null) {
                                ThumbImage(item = cover, modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(12.dp))
                                )
                            } else {
                                Text("🗂", fontSize = 26.sp)
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stat.folder, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Text(
                                "${bn(stat.count)}টি ফাইল · ${formatSize(stat.totalSize)}",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "আপলোড হয়েছে ${bn(uploadedByFolder[stat.folder] ?: 0)}টি",
                                fontSize = 13.sp,
                                color = Color(0xFF2E9E5B)
                            )
                        }
                        Switch(
                            checked = stat.folder in selected,
                            onCheckedChange = { on ->
                                selected = if (on) selected + stat.folder
                                else selected - stat.folder
                                prefs.selectedFolders = selected
                                prefs.foldersInitialized = true
                                if (on && prefs.autoBackup) {
                                    BackupScheduler.enqueueNow(context)
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- explore

private data class SmartTag(
    val label: String,
    val count: Int,
    val cover: MediaItem?,
    val preset: GalleryPreset
)

private data class MemoryCard(
    val title: String,
    val subtitle: String,
    val count: Int,
    val cover: MediaItem?,
    val dateFrom: Long,
    val dateTo: Long
)

@Composable
private fun ExploreTab(
    items: List<MediaItem>,
    onOpenPreset: (GalleryPreset) -> Unit,
    onOpenFaces: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var showPlaces by remember { mutableStateOf(false) }

    val places = remember(items) {
        items.filter { !it.place.isNullOrBlank() }
            .groupBy { it.place!! }
            .map { (place, list) ->
                Triple(
                    place,
                    list.size,
                    list.filter { it.type != MediaType.AUDIO }
                        .maxByOrNull { it.dateTaken }
                )
            }
            .sortedByDescending { it.second }
    }
    val smartTags = remember(items) { buildSmartTags(items) }
    val memories = remember(items) { buildMemories(items) }

    BackHandler(enabled = showPlaces) { showPlaces = false }

    if (showPlaces) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { showPlaces = false }) { Text("← ফিরে যাও") }
                Text("জায়গা", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            if (places.isEmpty()) {
                Text(
                    "এখনো কোনো ছবিতে জায়গার তথ্য (GPS) পাওয়া যায়নি। " +
                        "লোকেশন চালু রেখে তোলা ছবি থাকলে এখানে জায়গা অনুযায়ী সাজানো থাকবে।"
                )
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(places, key = { it.first }) { (place, count, cover) ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onOpenPreset(
                                    GalleryPreset(
                                        title = place,
                                        place = place
                                    )
                                )
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .background(
                                        MaterialTheme.colorScheme.surfaceVariant,
                                        RoundedCornerShape(12.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (cover != null) {
                                    ThumbImage(item = cover, modifier = Modifier
                                            .fillMaxSize()
                                            .clip(RoundedCornerShape(12.dp))
                                    )
                                } else {
                                    Text("📍", fontSize = 24.sp)
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(place, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                Text(
                                    "${bn(count)}টি ফাইল",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text("›", fontSize = 22.sp)
                        }
                    }
                }
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("সময়, জায়গা, ফাইলের নাম…") },
                leadingIcon = { Text("⌕", fontSize = 20.sp) },
                singleLine = true,
                shape = RoundedCornerShape(50),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        if (query.isNotBlank()) {
                            onOpenPreset(
                                GalleryPreset(title = "খোঁজা: $query", query = query)
                            )
                        }
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // People & places
        item {
            Text("মানুষ ও জায়গা", fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // People: real groups from the on-device face engine.
                val exploreContext = LocalContext.current
                val exploreFaceDao = remember {
                    AppDb.get(exploreContext).faceDao()
                }
                val explorePersons by exploreFaceDao.observePersons()
                    .collectAsState(initial = emptyList())
                val exploreFaces by exploreFaceDao.observeFaces()
                    .collectAsState(initial = emptyList())
                val exploreStats by exploreFaceDao.observePersonStats()
                    .collectAsState(initial = emptyList())
                val peopleWithPhotos = explorePersons
                    .filter { !it.hidden }
                    .sortedByDescending { person ->
                        exploreStats.firstOrNull { it.personId == person.id }
                            ?.photoCount ?: 0
                    }
                    .filter { person ->
                        exploreFaces.any { it.personId == person.id }
                    }
                Card(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onOpenFaces() }
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val covers = peopleWithPhotos.take(4).map { person ->
                                exploreFaces.firstOrNull {
                                    it.id == person.coverFaceId
                                } ?: exploreFaces.firstOrNull {
                                    it.personId == person.id
                                }
                            }
                            repeat(4) { index ->
                                val cover = covers.getOrNull(index)
                                if (cover != null) {
                                    FaceCropImage(
                                        face = cover,
                                        media = items.firstOrNull {
                                            it.id == cover.mediaId
                                        },
                                        modifier = Modifier.size(34.dp)
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .background(
                                                MaterialTheme.colorScheme
                                                    .surfaceVariant,
                                                RoundedCornerShape(50)
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) { Text("👤", fontSize = 16.sp) }
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("মানুষ", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            if (peopleWithPhotos.isEmpty()) {
                                "ফেস ইঞ্জিন চালু করো"
                            } else {
                                "${bn(peopleWithPhotos.size)}জন মানুষ"
                            },
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                // Places: real, from EXIF GPS place names.
                Card(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { showPlaces = true }
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        val covers = places.mapNotNull { it.third }.take(4)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                CollageCell(covers.getOrNull(0), Modifier.weight(1f))
                                CollageCell(covers.getOrNull(1), Modifier.weight(1f))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                CollageCell(covers.getOrNull(2), Modifier.weight(1f))
                                CollageCell(covers.getOrNull(3), Modifier.weight(1f))
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("জায়গা", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            if (places.isEmpty()) "এখনো জায়গার তথ্য নেই"
                            else "${bn(places.size)}টি জায়গা",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Smart tags (derived from real metadata: folder + type).
        if (smartTags.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "স্মার্ট ট্যাগ",
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "${bn(smartTags.size)}টি",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(smartTags, key = { it.label }) { tag ->
                        Card(
                            modifier = Modifier
                                .size(width = 132.dp, height = 132.dp)
                                .clickable { onOpenPreset(tag.preset) }
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                if (tag.cover != null) {
                                    ThumbImage(item = tag.cover, modifier = Modifier.fillMaxSize())
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(
                                                MaterialTheme.colorScheme.surfaceVariant
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) { Text("🏷", fontSize = 30.sp) }
                                }
                                Column(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .fillMaxWidth()
                                        .background(Color(0x88000000))
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        tag.label,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        "${bn(tag.count)}টি",
                                        color = Color.White,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Memories from real date ranges in the library.
        if (memories.isNotEmpty()) {
            item {
                Text("স্মৃতি", fontSize = 19.sp, fontWeight = FontWeight.Bold)
            }
            items(memories, key = { it.title }) { memory ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clickable {
                            onOpenPreset(
                                GalleryPreset(
                                    title = memory.title,
                                    dateFrom = memory.dateFrom,
                                    dateTo = memory.dateTo
                                )
                            )
                        }
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (memory.cover != null) {
                            ThumbImage(item = memory.cover, modifier = Modifier.fillMaxSize())
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center
                            ) { Text("✨", fontSize = 40.sp) }
                        }
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .background(Color(0x88000000))
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Text(
                                memory.title,
                                color = Color.White,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "${memory.subtitle} · ${bn(memory.count)}টি ফাইল",
                                color = Color.White,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun CollageCell(item: MediaItem?, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .background(
                MaterialTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(8.dp)
            ),
        contentAlignment = Alignment.Center
    ) {
        if (item != null && !item.localDeleted) {
            ThumbImage(item = item, modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(8.dp))
            )
        } else {
            Text("📍", fontSize = 16.sp)
        }
    }
}

private fun buildSmartTags(items: List<MediaItem>): List<SmartTag> {
    fun tag(
        label: String,
        matched: List<MediaItem>,
        preset: GalleryPreset
    ): SmartTag? {
        if (matched.isEmpty()) return null
        val cover = matched.filter { it.type != MediaType.AUDIO }
            .maxByOrNull { it.dateTaken }
        return SmartTag(label, matched.size, cover, preset)
    }
    fun folderContains(vararg needles: String): List<MediaItem> =
        items.filter { item ->
            needles.any { item.folder.contains(it, ignoreCase = true) }
        }
    return listOfNotNull(
        tag(
            "স্ক্রিনশট",
            folderContains("screenshot"),
            GalleryPreset(title = "স্ক্রিনশট", query = "screenshot")
        ),
        tag(
            "ক্যামেরা",
            folderContains("camera", "dcim"),
            GalleryPreset(title = "ক্যামেরা", query = "camera")
        ),
        tag(
            "ভিডিও",
            items.filter { it.type == MediaType.VIDEO },
            GalleryPreset(title = "ভিডিও", type = MediaType.VIDEO)
        ),
        tag(
            "অডিও",
            items.filter { it.type == MediaType.AUDIO },
            GalleryPreset(title = "অডিও", type = MediaType.AUDIO)
        ),
        tag(
            "ডাউনলোড",
            folderContains("download"),
            GalleryPreset(title = "ডাউনলোড", query = "download")
        ),
        tag(
            "WhatsApp",
            folderContains("whatsapp"),
            GalleryPreset(title = "WhatsApp", query = "whatsapp")
        )
    )
}

private fun buildMemories(items: List<MediaItem>): List<MemoryCard> {
    if (items.isEmpty()) return emptyList()
    val now = System.currentTimeMillis()
    val dayMs = 86_400_000L
    val cal = java.util.Calendar.getInstance()

    fun coverOf(list: List<MediaItem>): MediaItem? =
        list.filter { it.type == MediaType.IMAGE }
            .maxByOrNull { it.dateTaken }
            ?: list.maxByOrNull { it.dateTaken }

    fun card(
        title: String,
        subtitle: String,
        from: Long,
        to: Long,
        minCount: Int
    ): MemoryCard? {
        val matched = items.filter { it.dateTaken in from..to }
        if (matched.size < minCount) return null
        return MemoryCard(title, subtitle, matched.size, coverOf(matched), from, to)
    }

    val memories = mutableListOf<MemoryCard>()

    // This week.
    card(
        "এই সপ্তাহের স্মৃতি",
        "গত ৭ দিন",
        now - 7 * dayMs, now, minCount = 3
    )?.let { memories += it }

    // This month.
    cal.timeInMillis = now
    cal.set(java.util.Calendar.DAY_OF_MONTH, 1)
    cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
    cal.set(java.util.Calendar.MINUTE, 0)
    cal.set(java.util.Calendar.SECOND, 0)
    cal.set(java.util.Calendar.MILLISECOND, 0)
    val monthStart = cal.timeInMillis
    card(
        "এই মাসের স্মৃতি",
        monthLabel(monthKey(now)),
        monthStart, now, minCount = 3
    )?.let { memories += it }

    // Last month.
    cal.timeInMillis = monthStart
    cal.add(java.util.Calendar.MONTH, -1)
    val lastMonthStart = cal.timeInMillis
    card(
        "গত মাসের স্মৃতি",
        monthLabel(monthKey(lastMonthStart)),
        lastMonthStart, monthStart - 1, minCount = 3
    )?.let { memories += it }

    // One year ago today (±3 days).
    cal.timeInMillis = now
    cal.add(java.util.Calendar.YEAR, -1)
    val yearAgo = cal.timeInMillis
    card(
        "এক বছর আগে আজ",
        formatDate(yearAgo).substringBefore(","),
        yearAgo - 3 * dayMs, yearAgo + 3 * dayMs, minCount = 1
    )?.let { memories += it }

    return memories
}


// ---------------------------------------------------------------- settings

@Composable
private fun SettingsTab(
    onRescan: () -> Unit,
    onCheckUpdate: () -> Unit,
    updateStatus: String?,
    updateBusy: Boolean
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()
    var wifiOnly by remember { mutableStateOf(prefs.wifiOnly) }
    var autoBackup by remember { mutableStateOf(prefs.autoBackup) }
    var confirmLogout by remember { mutableStateOf(false) }
    var faceEnabled by remember { mutableStateOf(prefs.faceEnabled) }
    var faceSkipScreenshots by remember {
        mutableStateOf(prefs.faceSkipScreenshots)
    }
    var confirmDeleteFaceData by remember { mutableStateOf(false) }
    var backupPassword by remember { mutableStateOf(prefs.backupPassword) }
    var indexBusy by remember { mutableStateOf(false) }
    var indexStatus by remember { mutableStateOf<String?>(null) }
    var showRestoreDialog by remember { mutableStateOf(false) }
    var restorePassword by remember { mutableStateOf("") }
    var dupBusy by remember { mutableStateOf(false) }
    var dupStatus by remember { mutableStateOf<String?>(null) }
    var dupReport by remember {
        mutableStateOf<CloudSync.DuplicateReport?>(null)
    }
    var confirmDupDelete by remember { mutableStateOf(false) }
    val faceProgress by FaceEngine.progress.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingRow(
            title = "শুধু Wi-Fi-তে ব্যাকআপ",
            subtitle = "চালু থাকলে মোবাইল ডেটা খরচ হবে না",
            checked = wifiOnly
        ) { on ->
            wifiOnly = on
            prefs.wifiOnly = on
            BackupScheduler.schedulePeriodic(context)
        }
        SettingRow(
            title = "অটোমেটিক ব্যাকআপ",
            subtitle = "নতুন ছবি-ভিডিও এলেই নিজে থেকে আপলোড হবে",
            checked = autoBackup
        ) { on ->
            autoBackup = on
            prefs.autoBackup = on
            if (on) {
                BackupScheduler.schedulePeriodic(context)
                BackupScheduler.enqueueNow(context)
            } else {
                BackupScheduler.cancelPeriodic(context)
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("ব্যাকআপের জায়গা", fontWeight = FontWeight.Bold)
                Text(
                    if (prefs.vaultChatId != 0L)
                        "Telegram-এর প্রাইভেট চ্যানেল: ${prefs.vaultName}"
                    else "প্রথম ব্যাকআপের সময় \"Prince Backup Vault\" নামে প্রাইভেট চ্যানেল তৈরি হবে"
                )
                if (prefs.vaultDiag.isNotBlank()) {
                    Text(
                        prefs.vaultDiag,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text("api_id: ${prefs.apiId}", fontSize = 13.sp)
                Text("ভার্সন: ${BuildConfig.VERSION_NAME}", fontSize = 13.sp)
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("অ্যাপ আপডেট", fontWeight = FontWeight.Bold)
                Text(
                    "আপডেট আসতে পারে টেলিগ্রাম ভল্ট চ্যানেল থেকে, অথবা নিচের " +
                        "সার্ভারের ঠিকানা থেকে (version.json)। ঠিকানাটা একবার বসালেই " +
                        "অ্যাপ নিজে থেকে নতুন ভার্সন খুঁজে জানাবে।",
                    fontSize = 13.sp
                )
                var serverUrl by remember { mutableStateOf(prefs.updateServerUrl) }
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("আপডেট সার্ভারের ঠিকানা (version.json)") },
                    placeholder = { Text("https://…/version.json") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        prefs.updateServerUrl = serverUrl
                        onCheckUpdate()
                    },
                    enabled = !updateBusy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("ঠিকানা সেভ করে আপডেট চেক করো") }
            }
        }
        OutlinedButton(
            onClick = onCheckUpdate,
            enabled = !updateBusy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (updateBusy) "আপডেট খোঁজা হচ্ছে…" else "আপডেট চেক করো")
        }
        updateStatus?.let {
            Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(onClick = onRescan, modifier = Modifier.fillMaxWidth()) {
            Text("আবার স্ক্যান করো")
        }

        // ------------------------------------------------ face engine
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("ফেস ইঞ্জিন (মানুষ অনুযায়ী সাজানো)", fontWeight = FontWeight.Bold)
                Text(
                    "ফোনেই মুখ চিনে একই মানুষের ছবি গ্রুপ করে। মুখের ডেটা " +
                        "টেলিগ্রামে যায় না। ফেস মডেল অ্যাপের ভেতরেই আছে; " +
                        "মুখ চেনার অংশটা প্রথমবার Play Services থেকে নামতে পারে।",
                    fontSize = 13.sp
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("ফেস ইঞ্জিন চালু", modifier = Modifier.weight(1f))
                    Switch(
                        checked = faceEnabled,
                        onCheckedChange = { on ->
                            faceEnabled = on
                            prefs.faceEnabled = on
                            if (on) {
                                FaceScheduler.enqueueNow(context)
                                FaceScheduler.schedulePeriodic(context)
                            } else {
                                FaceScheduler.cancelAll(context)
                            }
                        }
                    )
                }
                if (faceEnabled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "স্ক্রিনশট স্ক্যান কোরো না",
                            modifier = Modifier.weight(1f),
                            fontSize = 14.sp
                        )
                        Switch(
                            checked = faceSkipScreenshots,
                            onCheckedChange = { on ->
                                faceSkipScreenshots = on
                                prefs.faceSkipScreenshots = on
                            }
                        )
                    }
                    Text(
                        when {
                            faceProgress.running && faceProgress.total > 0 ->
                                "স্ক্যান হচ্ছে: ${bn(faceProgress.scanned)}/" +
                                    "${bn(faceProgress.total)}টি ছবি"
                            faceProgress.message != null -> faceProgress.message!!
                            else -> "স্ক্যান বাকি থাকলে চার্জে থাকা অবস্থায় নিজে থেকে হবে"
                        },
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { FaceScheduler.enqueueNow(context) },
                            enabled = !faceProgress.running
                        ) { Text("এখন স্ক্যান করো") }
                        if (faceProgress.running) {
                            OutlinedButton(
                                onClick = { FaceScheduler.pause(context) }
                            ) { Text("থামাও") }
                        }
                    }
                    OutlinedButton(
                        onClick = { confirmDeleteFaceData = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("মুখের সব ডেটা মুছে ফেলো") }
                }
            }
        }

        // ------------------------------------------------ cloud sync
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("টেলিগ্রাম লাইব্রেরি সিঙ্ক", fontWeight = FontWeight.Bold)
                Text(
                    "এই ফোনে ফাইল না থাকলেও ভল্ট চ্যানেল থেকে পুরো লাইব্রেরি " +
                        "এনে দেখানো হয় — ছবি, অ্যালবাম, জায়গা, স্মৃতি সব। " +
                        "লগইনের পর নিজে থেকে সিঙ্ক হয়।",
                    fontSize = 13.sp
                )
                val cloudSyncState by CloudSync.progress.collectAsState()
                cloudSyncState.message?.let {
                    Text(it, fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton(
                    enabled = !cloudSyncState.running,
                    onClick = {
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    CloudSync.sync(context, full = true)
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (cloudSyncState.running) "সিঙ্ক হচ্ছে…"
                        else "টেলিগ্রাম থেকে সিঙ্ক করো"
                    )
                }
            }
        }

        // ------------------------------------------------ duplicates
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("ডুপ্লিকেট পরিষ্কার করো", fontWeight = FontWeight.Bold)
                Text(
                    "একই ছবি ভুল করে দুইবার আপলোড হয়ে থাকলে এখানে খুঁজে " +
                        "পাওয়া যাবে। সবচেয়ে পুরনো কপিটা রেখে বাকিগুলো " +
                        "মোছা হবে — তোমার অনুমতি ছাড়া কিছুই মুছবে না।",
                    fontSize = 13.sp
                )
                dupStatus?.let {
                    Text(
                        it, fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    enabled = !dupBusy,
                    onClick = {
                        dupBusy = true
                        dupStatus = "ডুপ্লিকেট খোঁজা হচ্ছে…"
                        scope.launch {
                            try {
                                val report = withContext(Dispatchers.IO) {
                                    CloudSync.findDuplicates(context)
                                }
                                dupReport = report
                                dupStatus = if (report.extras.isEmpty()) {
                                    "কোনো ডুপ্লিকেট পাওয়া যায়নি ✓"
                                } else {
                                    "${bn(report.groupCount)}টি ফাইলের " +
                                        "অতিরিক্ত ${bn(report.extras.size)}টি " +
                                        "কপি পাওয়া গেছে " +
                                        "(${formatSize(report.extraBytes)})"
                                }
                            } catch (e: Exception) {
                                dupStatus = "খোঁজা যায়নি: ${e.message}"
                            }
                            dupBusy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (dupBusy) "খোঁজা হচ্ছে…"
                        else "ডুপ্লিকেট খোঁজো"
                    )
                }
                val report = dupReport
                if (report != null && report.extras.isNotEmpty()) {
                    Button(
                        enabled = !dupBusy,
                        onClick = { confirmDupDelete = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "অতিরিক্ত ${bn(report.extras.size)}টি কপি " +
                                "মুছে ফেলো"
                        )
                    }
                }
            }
        }

        // ------------------------------------------------ index backup
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("ইনডেক্স ব্যাকআপ (নতুন ফোনের জন্য)", fontWeight = FontWeight.Bold)
                Text(
                    "কোন ফাইল টেলিগ্রামের কোথায় আছে, ফোল্ডার/তারিখ/জায়গার " +
                        "হিসাব আর মানুষের গ্রুপ — এই হিসাবটা ভল্ট চ্যানেলে " +
                        "ব্যাকআপ থাকে। নতুন ফোনে লগইন করলেই সব ফিরিয়ে আনা যাবে। " +
                        "প্রতিদিন নিজে থেকে ব্যাকআপ হয়।",
                    fontSize = 13.sp
                )
                Text(
                    "ব্যাকআপ পাসওয়ার্ড দিলে মানুষের গ্রুপ এনক্রিপ্ট হয়ে " +
                        "ব্যাকআপে থাকবে। পাসওয়ার্ড ভুলে গেলে নতুন ফোনে ফাইল " +
                        "ফিরবে, কিন্তু মানুষের গ্রুপ/নাম ফিরবে না। পাসওয়ার্ড " +
                        "না দিলে গ্রুপ ব্যাকআপেই যাবে না।",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = backupPassword,
                    onValueChange = { backupPassword = it },
                    label = { Text("ব্যাকআপ পাসওয়ার্ড") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    enabled = !indexBusy,
                    onClick = {
                        prefs.backupPassword = backupPassword
                        indexBusy = true
                        indexStatus = "ইনডেক্স ব্যাকআপ হচ্ছে…"
                        scope.launch {
                            indexStatus = try {
                                withContext(Dispatchers.IO) {
                                    IndexBackup.backupNow(context)
                                }
                            } catch (e: Exception) {
                                "ইনডেক্স ব্যাকআপ হয়নি: ${e.message}"
                            }
                            indexBusy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("পাসওয়ার্ড সেভ করে ইনডেক্স ব্যাকআপ করো") }
                OutlinedButton(
                    enabled = !indexBusy,
                    onClick = { showRestoreDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("টেলিগ্রাম থেকে হিসাব ফিরিয়ে আনো") }
                if (prefs.lastIndexBackupAt > 0) {
                    Text(
                        "শেষ ইনডেক্স ব্যাকআপ: ${formatDate(prefs.lastIndexBackupAt)}",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                indexStatus?.let {
                    Text(
                        it, fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        OutlinedButton(
            onClick = { confirmLogout = true },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Telegram থেকে লগআউট") }
        Text(
            "মনে রেখো: Telegram ক্লাউড অফিসিয়াল ব্যাকআপ সার্ভিস নয়। " +
                "খুব জরুরি ফাইলের আরেকটা কপি অন্য কোথাও রেখো।",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
    }

    if (confirmDupDelete) {
        val report = dupReport
        AlertDialog(
            onDismissRequest = { if (!dupBusy) confirmDupDelete = false },
            title = { Text("ডুপ্লিকেট মুছবে?") },
            text = {
                Text(
                    if (report == null) {
                        ""
                    } else {
                        "${bn(report.groupCount)}টি ফাইলের অতিরিক্ত " +
                            "${bn(report.extras.size)}টি কপি " +
                            "(${formatSize(report.extraBytes)}) টেলিগ্রাম " +
                            "থেকে মুছে যাবে। প্রতিটা ফাইলের সবচেয়ে পুরনো " +
                            "কপিটা থেকে যাবে, তাই কোনো ছবি হারাবে না। " +
                            "মোছা ফেরানো যাবে না।"
                    }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !dupBusy && report != null,
                    onClick = {
                        if (report == null) return@TextButton
                        dupBusy = true
                        scope.launch {
                            dupStatus = try {
                                val deleted = withContext(Dispatchers.IO) {
                                    CloudSync.deleteDuplicates(
                                        context, report
                                    )
                                }
                                dupReport = null
                                "পরিষ্কার হয়ে গেছে — অতিরিক্ত " +
                                    "${bn(deleted)}টি কপি মোছা হয়েছে ✓"
                            } catch (e: Exception) {
                                "পরিষ্কার করা যায়নি: ${e.message}"
                            }
                            dupBusy = false
                            confirmDupDelete = false
                        }
                    }
                ) { Text(if (dupBusy) "মোছা হচ্ছে…" else "হ্যাঁ, মুছে ফেলো") }
            },
            dismissButton = {
                TextButton(
                    enabled = !dupBusy,
                    onClick = { confirmDupDelete = false }
                ) { Text("বাতিল") }
            }
        )
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("লগআউট করবে?") },
            text = { Text("ব্যাকআপ বন্ধ হয়ে যাবে। Telegram-এ ওঠা ফাইল মুছবে না।") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    scope.launch {
                        withContext(Dispatchers.IO) { TdManager.logOut() }
                        prefs.vaultChatId = 0
                        prefs.vaultChatIds = emptySet()
                        prefs.vaultName = ""
                        prefs.vaultDiag = ""
                        prefs.cloudSyncDoneOnce = false
                        prefs.cloudLastSyncedMessageId = 0
                        prefs.indexRestoreOfferDone = false
                    }
                }) { Text("লগআউট") }
            },
            dismissButton = {
                TextButton(onClick = { confirmLogout = false }) { Text("বাতিল") }
            }
        )
    }

    if (confirmDeleteFaceData) {
        AlertDialog(
            onDismissRequest = { confirmDeleteFaceData = false },
            title = { Text("মুখের ডেটা মুছবে?") },
            text = {
                Text(
                    "সব মানুষের গ্রুপ, নাম আর মুখের হিসাব এই ফোন থেকে মুছে যাবে। " +
                        "ছবি বা টেলিগ্রামের ব্যাকআপ মুছবে না। আবার স্ক্যান করলে " +
                        "গ্রুপ নতুন করে তৈরি হবে, নাম আবার দিতে হবে।"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteFaceData = false
                    FaceScheduler.cancelAll(context)
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            val dao = AppDb.get(context).faceDao()
                            dao.deleteAllFaces()
                            dao.deleteAllPersons()
                            dao.deleteAllScanned()
                        }
                        indexStatus = "মুখের ডেটা মুছে গেছে"
                    }
                }) { Text("মুছে ফেলো") }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmDeleteFaceData = false }
                ) { Text("বাতিল") }
            }
        )
    }

    if (showRestoreDialog) {
        AlertDialog(
            onDismissRequest = { if (!indexBusy) showRestoreDialog = false },
            title = { Text("হিসাব ফিরিয়ে আনবে?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "টেলিগ্রাম ভল্টের সর্বশেষ ইনডেক্স ব্যাকআপ থেকে ফাইলের " +
                            "হিসাব আর মানুষের গ্রুপ এই ফোনে ফিরিয়ে আনা হবে। " +
                            "এই ফোনে মানুষের গ্রুপ থাকলে সেগুলো বদলে যাবে।"
                    )
                    OutlinedTextField(
                        value = restorePassword,
                        onValueChange = { restorePassword = it },
                        label = { Text("ব্যাকআপ পাসওয়ার্ড (থাকলে)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !indexBusy,
                    onClick = {
                        indexBusy = true
                        indexStatus = "হিসাব ফিরিয়ে আনা হচ্ছে…"
                        scope.launch {
                            indexStatus = try {
                                val result = withContext(Dispatchers.IO) {
                                    IndexBackup.restoreLatest(
                                        context,
                                        restorePassword.ifBlank { null },
                                        replacePeople = true
                                    )
                                }
                                buildString {
                                    append(
                                        "ফিরে এসেছে: ${bn(result.mediaRestored)}টি " +
                                            "ফাইলের হিসাব"
                                    )
                                    if (result.mediaMatchedLocal > 0) {
                                        append(
                                            ", ফোনে থাকা ${bn(result.mediaMatchedLocal)}টির " +
                                                "সঙ্গে মিলেছে"
                                        )
                                    }
                                    if (result.peopleRestored > 0) {
                                        append(
                                            ", ${bn(result.peopleRestored)}জন মানুষের গ্রুপ"
                                        )
                                    }
                                    if (result.peopleSkippedNoPassword) {
                                        append(
                                            "। মানুষের গ্রুপ আসেনি — পাসওয়ার্ড লাগবে"
                                        )
                                    }
                                }
                            } catch (e: Exception) {
                                "ফিরিয়ে আনা যায়নি: ${e.message}"
                            }
                            indexBusy = false
                            showRestoreDialog = false
                        }
                    }
                ) { Text("ফিরিয়ে আনো") }
            },
            dismissButton = {
                TextButton(
                    enabled = !indexBusy,
                    onClick = { showRestoreDialog = false }
                ) { Text("বাতিল") }
            }
        )
    }
}

@Composable
private fun SettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold)
                Text(
                    subtitle,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = checked, onCheckedChange = onChange)
        }
    }
}

// ---------------------------------------------------------------- helpers

internal fun bn(number: Int): String = bn(number.toLong())

internal fun bn(number: Long): String {
    val digits = charArrayOf('০', '১', '২', '৩', '৪', '৫', '৬', '৭', '৮', '৯')
    return number.toString().map { ch ->
        if (ch.isDigit()) digits[ch - '0'] else ch
    }.joinToString("")
}

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(Locale.US, bytes / 1e9)
    bytes >= 1_000_000 -> "%.1f MB".format(Locale.US, bytes / 1e6)
    bytes >= 1_000 -> "%.0f KB".format(Locale.US, bytes / 1e3)
    else -> "$bytes B"
}

internal fun formatDate(ms: Long): String =
    SimpleDateFormat("d MMMM yyyy, h:mm a", Locale("bn", "BD")).format(Date(ms))

private fun monthKey(ms: Long): String =
    SimpleDateFormat("yyyy-MM", Locale.US).format(Date(ms))

private fun monthLabel(key: String): String {
    val parsed = runCatching {
        SimpleDateFormat("yyyy-MM", Locale.US).parse(key)
    }.getOrNull() ?: return key
    return SimpleDateFormat("MMMM yyyy", Locale("bn", "BD")).format(parsed)
}
