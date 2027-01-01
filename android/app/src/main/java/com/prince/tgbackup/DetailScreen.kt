package com.prince.tgbackup

import android.app.Activity
import android.media.MediaPlayer
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class DeleteKind { PHONE_ONLY, TELEGRAM_ONLY, BOTH }

/**
 * Full-screen file view: open/play inside the app, share, download/restore
 * from Telegram, and delete (phone only / Telegram only / both).
 */
@Composable
fun DetailScreen(item: MediaItem, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busyText by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var localPresent by remember(item.id) { mutableStateOf<Boolean?>(null) }
    var playableUri by remember(item.id) { mutableStateOf<Uri?>(null) }
    var messageLink by remember(item.id) { mutableStateOf<String?>(null) }
    var showDeleteChoices by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<DeleteKind?>(null) }
    var pendingPhoneDelete by remember { mutableStateOf<DeleteKind?>(null) }

    BackHandler { onClose() }

    val dao = remember { AppDb.get(context).mediaDao() }
    val isDone = item.status == BackupStatus.DONE && item.messageId != 0L

    fun setProgress(downloaded: Long, total: Long) {
        progress = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else null
    }

    // Work out where the viewable copy is: phone first, else Telegram cache.
    LaunchedEffect(item.id, item.localDeleted, item.uri, item.status) {
        val present = withContext(Dispatchers.IO) { MediaActions.localExists(context, item) }
        localPresent = present
        when {
            present -> playableUri = Uri.parse(item.uri)
            isDone -> {
                busyText = "টেলিগ্রাম থেকে নামানো হচ্ছে…"
                try {
                    val file = MediaActions.downloadToCache(context, item, "view") { d, t ->
                        setProgress(d, t)
                    }
                    playableUri = FileProvider.getUriForFile(
                        context, "${context.packageName}.fileprovider", file
                    )
                } catch (e: Exception) {
                    error = "টেলিগ্রাম থেকে নামানো যায়নি: ${e.message}"
                } finally {
                    busyText = null
                    progress = null
                }
            }
            else -> playableUri = null
        }
    }

    LaunchedEffect(item.id, item.messageId) {
        if (isDone) {
            messageLink = withContext(Dispatchers.IO) {
                TdManager.messageLink(item.chatId, item.messageId)
            }
        }
    }

    fun runBusy(text: String, block: suspend () -> String?) {
        if (busyText != null) return
        busyText = text
        error = null
        message = null
        scope.launch {
            try {
                message = block()
            } catch (e: Exception) {
                error = e.message ?: "কিছু একটা ভুল হয়েছে"
            } finally {
                busyText = null
                progress = null
            }
        }
    }

    fun applyPhoneDelete(kind: DeleteKind) {
        scope.launch {
            withContext(Dispatchers.IO) {
                when (kind) {
                    DeleteKind.BOTH -> dao.deleteById(item.id)
                    DeleteKind.PHONE_ONLY ->
                        if (item.status == BackupStatus.DONE) {
                            dao.update(
                                item.copy(localDeleted = true, mediaStoreId = -item.id)
                            )
                        } else {
                            dao.deleteById(item.id)
                        }
                    DeleteKind.TELEGRAM_ONLY -> Unit
                }
            }
            if (kind == DeleteKind.BOTH || item.status != BackupStatus.DONE) {
                onClose()
            } else {
                localPresent = false
                playableUri = null
                message = "ফোন থেকে মুছে গেছে। টেলিগ্রামের ব্যাকআপ আছে — চাইলে রিস্টোর করতে পারবে।"
            }
        }
    }

    // After the system delete-confirmation dialog.
    val phoneDeleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val kind = pendingPhoneDelete
        pendingPhoneDelete = null
        if (kind == null) return@rememberLauncherForActivityResult
        if (result.resultCode != Activity.RESULT_OK) {
            message = "মোছা বাতিল হয়েছে"
            return@rememberLauncherForActivityResult
        }
        applyPhoneDelete(kind)
    }

    fun startPhoneDelete(kind: DeleteKind) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                MediaActions.requestPhoneDelete(context, item)
            }
            when (result) {
                is MediaActions.PhoneDeleteResult.Done -> applyPhoneDelete(kind)
                is MediaActions.PhoneDeleteResult.NeedsConfirmation -> {
                    pendingPhoneDelete = kind
                    phoneDeleteLauncher.launch(
                        IntentSenderRequest.Builder(result.sender).build()
                    )
                }
            }
        }
    }

    fun executeDelete(kind: DeleteKind) {
        confirmDelete = null
        showDeleteChoices = false
        when (kind) {
            DeleteKind.PHONE_ONLY -> startPhoneDelete(kind)
            DeleteKind.TELEGRAM_ONLY -> runBusy("টেলিগ্রাম থেকে মোছা হচ্ছে…") {
                withContext(Dispatchers.IO) {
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
                }
                if (item.localDeleted) {
                    onClose()
                    null
                } else {
                    "টেলিগ্রাম থেকে মুছে গেছে। ফোনের ফাইলটা আবার ব্যাকআপের বাকি তালিকায় গেছে।"
                }
            }
            DeleteKind.BOTH -> runBusy("দুই জায়গা থেকেই মোছা হচ্ছে…") {
                if (isDone) {
                    withContext(Dispatchers.IO) {
                        TdManager.deleteMessage(item.chatId, item.messageId)
                        // Mark pending first: if the phone-delete dialog is
                        // cancelled, the entry must not claim a backup exists.
                        dao.update(
                            item.copy(
                                status = BackupStatus.PENDING,
                                messageId = 0, chatId = 0, error = null
                            )
                        )
                    }
                }
                startPhoneDelete(kind)
                null
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose) { Text("← ফিরে যাও") }
            Spacer(Modifier.weight(1f))
            Text(
                when {
                    item.localDeleted && isDone -> "শুধু টেলিগ্রামে আছে"
                    isDone -> "আপলোড হয়েছে ✓"
                    item.status == BackupStatus.UPLOADING -> "আপলোড হচ্ছে…"
                    item.status == BackupStatus.FAILED -> "আপলোড ব্যর্থ"
                    else -> "আপলোড বাকি"
                },
                fontWeight = FontWeight.Bold,
                color = if (isDone) Color(0xFF2E9E5B) else MaterialTheme.colorScheme.onSurface
            )
        }

        // ------------------------------------------------ viewer
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(if (item.type == MediaType.AUDIO) 2.2f else 1f)
                .background(Color(0xFF101418)),
            contentAlignment = Alignment.Center
        ) {
            val uri = playableUri
            when {
                uri == null && busyText != null -> CircularProgressIndicator(color = Color.White)
                uri == null -> Text(
                    if (item.localDeleted) "ফোনে নেই — টেলিগ্রাম থেকে রিস্টোর করো"
                    else "ফাইলটা ফোনে পাওয়া যাচ্ছে না",
                    color = Color.White
                )
                item.type == MediaType.IMAGE -> ZoomableImage(uri, item.name)
                item.type == MediaType.VIDEO -> VideoPlayer(uri)
                else -> AudioPlayer(uri, item.name)
            }
        }

        busyText?.let { text ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(text, fontSize = 14.sp)
                val p = progress
                if (p != null) {
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                    Text("${bn((p * 100).toInt())}%", fontSize = 13.sp)
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
        message?.let { Text(it, color = Color(0xFF2E9E5B)) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        // ------------------------------------------------ actions
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    runBusy("শেয়ারের জন্য তৈরি হচ্ছে…") {
                        MediaActions.share(context, item) { d, t -> setProgress(d, t) }
                        null
                    }
                },
                enabled = busyText == null,
                modifier = Modifier.weight(1f)
            ) { Text("শেয়ার") }
            OutlinedButton(
                onClick = {
                    runBusy("খোলা হচ্ছে…") {
                        MediaActions.openExternal(context, item) { d, t -> setProgress(d, t) }
                        null
                    }
                },
                enabled = busyText == null,
                modifier = Modifier.weight(1f)
            ) { Text("অন্য অ্যাপে খোলো") }
        }
        if (isDone) {
            Button(
                onClick = {
                    runBusy("টেলিগ্রাম থেকে রিস্টোর হচ্ছে…") {
                        val result = MediaActions.restore(context, item) { d, t ->
                            setProgress(d, t)
                        }
                        localPresent = true
                        result
                    }
                },
                enabled = busyText == null,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (localPresent == true) "টেলিগ্রাম থেকে আবার ডাউনলোড করো"
                    else "ডাউনলোড / রিস্টোর করো"
                )
            }
        } else if (item.status == BackupStatus.FAILED || item.status == BackupStatus.PENDING) {
            Button(
                onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { dao.resetToPending(item.id) }
                        BackupScheduler.enqueueNow(context)
                        message = "আপলোডের কিউতে দেওয়া হয়েছে"
                    }
                },
                enabled = busyText == null,
                modifier = Modifier.fillMaxWidth()
            ) { Text("এখন আপলোড করো") }
        }
        OutlinedButton(
            onClick = { showDeleteChoices = true },
            enabled = busyText == null,
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error
            ),
            modifier = Modifier.fillMaxWidth()
        ) { Text("মুছো") }

        // ------------------------------------------------ info
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text("ফোল্ডার: ${item.folder}")
            Text("তারিখ: ${formatDate(item.dateTaken)}")
            Text("সাইজ: ${formatSize(item.size)}")
            item.place?.let { Text("জায়গা: $it") }
            Text(
                "ফোনে: " + when (localPresent) {
                    true -> "আছে"
                    false -> "নেই"
                    null -> "দেখা হচ্ছে…"
                }
            )
            Text(
                "টেলিগ্রামে: " + if (isDone) {
                    "আপলোড হয়েছে (Prince Backup Vault চ্যানেলে)"
                } else when (item.status) {
                    BackupStatus.UPLOADING -> "আপলোড হচ্ছে…"
                    BackupStatus.FAILED -> "আপলোড ব্যর্থ হয়েছে"
                    else -> "এখনো ওঠেনি"
                }
            )
            messageLink?.let { Text("টেলিগ্রাম লিংক: $it", fontSize = 13.sp) }
            // Faces found in this photo (on-device). Removing one marks it
            // excluded so the engine never groups it again.
            val faceDao = remember { AppDb.get(context).faceDao() }
            val allFaces by faceDao.observeFaces().collectAsState(initial = emptyList())
            val allPersons by faceDao.observePersons().collectAsState(initial = emptyList())
            val photoFaces = allFaces.filter { it.mediaId == item.id && !it.excluded }
            if (photoFaces.isNotEmpty()) {
                Text("এই ছবিতে মানুষ:", fontWeight = FontWeight.Bold)
                photoFaces.forEach { face ->
                    val person = allPersons.firstOrNull { it.id == face.personId }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FaceCropImage(
                            face = face, media = item,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            "  " + (person?.name?.takeIf { it.isNotBlank() }
                                ?: "নাম দেওয়া হয়নি"),
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    faceDao.excludeFace(face.id)
                                }
                                message = "এই মুখটা গ্রুপ থেকে সরানো হয়েছে"
                            }
                        }) { Text("ভুল গ্রুপ, সরাও") }
                    }
                }
            }
            item.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    // ------------------------------------------------ delete dialogs
    if (showDeleteChoices) {
        AlertDialog(
            onDismissRequest = { showDeleteChoices = false },
            title = { Text("কোথা থেকে মুছবে?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.name, fontWeight = FontWeight.Bold)
                    if (localPresent != false) {
                        OutlinedButton(
                            onClick = { confirmDelete = DeleteKind.PHONE_ONLY },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("শুধু ফোন থেকে মুছো") }
                        Text(
                            if (isDone) "টেলিগ্রামের ব্যাকআপ থাকবে, পরে রিস্টোর করতে পারবে।"
                            else "এটা এখনো টেলিগ্রামে ওঠেনি — ফোন থেকে মুছলে আর পাওয়া যাবে না।",
                            fontSize = 13.sp
                        )
                    }
                    if (isDone) {
                        OutlinedButton(
                            onClick = { confirmDelete = DeleteKind.TELEGRAM_ONLY },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("শুধু টেলিগ্রাম থেকে মুছো") }
                        Text(
                            "ব্যাকআপটা নষ্ট হয়ে যাবে। ফোনের ফাইল থাকবে।",
                            fontSize = 13.sp
                        )
                        OutlinedButton(
                            onClick = { confirmDelete = DeleteKind.BOTH },
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("দুই জায়গা থেকেই মুছো") }
                        Text(
                            "ফোন আর টেলিগ্রাম — দুই জায়গা থেকেই চিরদিনের জন্য যাবে।",
                            fontSize = 13.sp
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showDeleteChoices = false }) { Text("বাতিল") }
            }
        )
    }

    confirmDelete?.let { kind ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = {
                Text(
                    when (kind) {
                        DeleteKind.PHONE_ONLY -> "ফোন থেকে মুছবে?"
                        DeleteKind.TELEGRAM_ONLY -> "টেলিগ্রাম থেকে মুছবে?"
                        DeleteKind.BOTH -> "সব জায়গা থেকে মুছবে?"
                    }
                )
            },
            text = {
                Text(
                    when (kind) {
                        DeleteKind.PHONE_ONLY ->
                            if (isDone) {
                                "\"${item.name}\" ফোন থেকে মুছে যাবে। টেলিগ্রামের ব্যাকআপ " +
                                    "থাকবে, চাইলে পরে রিস্টোর করতে পারবে।"
                            } else {
                                "সাবধান: \"${item.name}\" এখনো টেলিগ্রামে ওঠেনি। " +
                                    "ফোন থেকে মুছলে ফাইলটা চিরদিনের জন্য হারিয়ে যাবে।"
                            }
                        DeleteKind.TELEGRAM_ONLY ->
                            "সাবধান: \"${item.name}\"-এর টেলিগ্রাম ব্যাকআপটা মুছে যাবে। " +
                                "পরে ফোনের ফাইল হারালে আর ফেরত পাওয়া যাবে না।"
                        DeleteKind.BOTH ->
                            "সাবধান: \"${item.name}\" ফোন আর টেলিগ্রাম দুই জায়গা থেকেই " +
                                "চিরদিনের জন্য মুছে যাবে। এটা ফেরানো যাবে না।"
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { executeDelete(kind) }) {
                    Text(
                        "হ্যাঁ, মুছো",
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) { Text("বাতিল") }
            }
        )
    }
}

@Composable
private fun ZoomableImage(uri: Uri, name: String) {
    var scale by remember(uri) { mutableFloatStateOf(1f) }
    var offset by remember(uri) { mutableStateOf(Offset.Zero) }
    AsyncImage(
        model = uri,
        contentDescription = name,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(uri) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    offset = if (scale > 1f) offset + pan else Offset.Zero
                }
            }
            .graphicsLayer(
                scaleX = scale,
                scaleY = scale,
                translationX = offset.x,
                translationY = offset.y
            )
    )
}

@Composable
private fun VideoPlayer(uri: Uri) {
    AndroidView(
        factory = { ctx ->
            VideoView(ctx).apply {
                val controller = MediaController(ctx)
                controller.setAnchorView(this)
                setMediaController(controller)
                setVideoURI(uri)
                setOnPreparedListener { player ->
                    player.isLooping = false
                    seekTo(1)
                }
            }
        },
        update = { view -> view.setVideoURI(uri) },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun AudioPlayer(uri: Uri, name: String) {
    val context = LocalContext.current
    var playing by remember(uri) { mutableStateOf(false) }
    var positionMs by remember(uri) { mutableIntStateOf(0) }
    var durationMs by remember(uri) { mutableIntStateOf(0) }
    val player = remember(uri) {
        MediaPlayer().apply {
            runCatching {
                setDataSource(context, uri)
                prepare()
                durationMs = duration
                setOnCompletionListener { playing = false; positionMs = 0 }
            }
        }
    }
    DisposableEffect(uri) {
        onDispose { runCatching { player.release() } }
    }
    LaunchedEffect(playing) {
        while (playing) {
            positionMs = runCatching { player.currentPosition }.getOrDefault(0)
            delay(500)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("♪", fontSize = 40.sp, color = Color.White)
        Text(name, color = Color.White, maxLines = 2)
        Spacer(Modifier.height(10.dp))
        if (durationMs > 0) {
            Slider(
                value = positionMs.toFloat(),
                onValueChange = { value ->
                    positionMs = value.toInt()
                    runCatching { player.seekTo(value.toInt()) }
                },
                valueRange = 0f..durationMs.toFloat(),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "${formatClock(positionMs)} / ${formatClock(durationMs)}",
                color = Color.White, fontSize = 13.sp
            )
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = {
            if (playing) {
                runCatching { player.pause() }
                playing = false
            } else {
                runCatching { player.start() }
                playing = true
            }
        }) { Text(if (playing) "থামাও" else "বাজাও") }
    }
}

private fun formatClock(ms: Int): String {
    val totalSeconds = ms / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
